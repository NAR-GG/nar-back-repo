package com.toy.nar.app.riot;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.toy.nar.app.riot.dto.PlayerRiotAccountSyncResult;
import com.toy.nar.app.riot.dto.RiotAccountResolveResponse;
import com.toy.nar.domain.participant.entity.Player;
import com.toy.nar.domain.participant.entity.PlayerRiotAccount;
import com.toy.nar.domain.participant.entity.PlayerRiotAccountChangeSource;
import com.toy.nar.domain.participant.entity.PlayerRiotAccountHistory;
import com.toy.nar.domain.participant.entity.PlayerRiotAccountLiveStatus;
import com.toy.nar.domain.participant.repository.PlayerRepository;
import com.toy.nar.domain.participant.repository.PlayerRiotAccountHistoryRepository;
import com.toy.nar.domain.participant.repository.PlayerRiotAccountRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import static org.springframework.transaction.TransactionDefinition.PROPAGATION_REQUIRES_NEW;

@Slf4j
@Service
@RequiredArgsConstructor
public class PlayerRiotAccountSyncService {

	private static final String KR_PLATFORM = "KR";

	/** 이 기간 안에 솔랭이 한 판도 없으면 쓰지 않는 계정으로 본다. */
	private static final Duration ACTIVITY_WINDOW = Duration.ofDays(30);

	private final PlayerRepository playerRepository;
	private final PlayerRiotAccountRepository playerRiotAccountRepository;
	private final PlayerRiotAccountHistoryRepository playerRiotAccountHistoryRepository;
	private final RiotApiClient riotApiClient;
	private final RiotMonitorProperties riotMonitorProperties;
	private final ObjectMapper objectMapper;
	private final PlatformTransactionManager transactionManager;

	public PlayerRiotAccountSyncResult syncPrimaryAccounts(PlayerRiotAccountChangeSource source) {
		riotApiClient.assertConfigured();

		List<Player> players = playerRepository.findSoloRankSyncTargets(riotMonitorProperties.getTargetLeague());
		List<String> skippedPlayers = new ArrayList<>();
		List<String> failedPlayers = new ArrayList<>();
		int syncedCount = 0;

		for (Player player : players) {
			try {
				List<PrimaryAccountCandidate> candidates = extractCandidates(player);
				if (candidates.isEmpty()) {
					skippedPlayers.add(player.getName());
					continue;
				}

				PlayerRiotAccount current = playerRiotAccountRepository
						.findByPlayerIdAndPrimaryAccountTrue(player.getId()).orElse(null);
				String currentPuuid = current == null ? null : current.getPuuid();
				Optional<ResolvedAccount> selected = selectPrimaryAccount(player, candidates, current);
				if (selected.isEmpty() || !persistIfUnchanged(player, selected.get(), currentPuuid, source)) {
					skippedPlayers.add(player.getName());
					continue;
				}
				syncedCount++;
			} catch (IllegalArgumentException e) {
				failedPlayers.add(player.getName());
				log.warn("Invalid Riot ID format for player={} rawGameAccounts={}", player.getName(), player.getGameAccounts(), e);
			} catch (Exception e) {
				failedPlayers.add(player.getName());
				log.warn("Failed to sync Riot account for player={}", player.getName(), e);
			}
		}

		return new PlayerRiotAccountSyncResult(
				players.size(),
				syncedCount,
				skippedPlayers.size(),
				failedPlayers.size(),
				skippedPlayers,
				failedPlayers);
	}

	/**
	 * 일일 동기화가 저장할 계정을 고른다. empty 면 지금 주 계정을 그대로 둔다.
	 *
	 * <p>크롤링 목록의 순서와 표시 티어는 실제 사용 여부와 무관하다. 첫 줄이 죽은 계정이거나 순서만 뒤바뀌어도
	 * 주 계정이 넘어가 솔랭 알림이 끊겼다(2026-12). 그래서 첫 계정에 최근 솔랭이 있을 때만 목록을 따르고,
	 * 없으면 지금 주 계정 → 목록의 나머지 계정 순으로 최근 솔랭이 있는 것을 쓴다.
	 *
	 * <p>Riot 조회 실패(429 포함)는 "활동 없음"이 아니다. 예외를 그대로 올려 이 선수를 건너뛰게 한다.
	 */
	private Optional<ResolvedAccount> selectPrimaryAccount(
			Player player, List<PrimaryAccountCandidate> candidates, PlayerRiotAccount current) {
		PrimaryAccountCandidate first = candidates.get(0);
		if (current == null || player.isGameAccountsLocked() || !KR_PLATFORM.equals(first.platform())) {
			// 관리자가 잠근 계정, KR 계정이 없는 해외 선수, 신규 선수는 활동을 따지지 않고 첫 계정을 쓴다.
			return Optional.of(resolveCandidate(player, first, current));
		}

		Optional<ResolvedAccount> firstResolved = resolveIfExists(player, first, current);
		if (firstResolved.isPresent() && hasRecentSoloRank(firstResolved.get().puuid(), first.platform())) {
			return firstResolved;
		}

		boolean firstIsCurrent = firstResolved.isPresent()
				&& Objects.equals(firstResolved.get().puuid(), current.getPuuid());
		if (!firstIsCurrent && hasRecentSoloRank(current.getPuuid(), current.getPlatform())) {
			log.info("Keeping active primary account player={} current={} inactiveFirst={}",
					player.getName(), current.getRiotId(), first.riotId());
			return Optional.empty();
		}

		for (PrimaryAccountCandidate candidate : candidates.subList(1, candidates.size())) {
			if (RiotIdParser.parse(candidate.riotId()).isEmpty()) {
				continue;
			}
			Optional<ResolvedAccount> resolved = resolveIfExists(player, candidate, current);
			// 지금 주 계정은 위에서 이미 활동 없음으로 확인했다.
			if (resolved.isPresent()
					&& !Objects.equals(resolved.get().puuid(), current.getPuuid())
					&& hasRecentSoloRank(resolved.get().puuid(), candidate.platform())) {
				log.info("Replacing inactive primary account player={} current={} active={}",
						player.getName(), current.getRiotId(), resolved.get().riotId());
				return resolved;
			}
		}

		log.info("No active KR account; keeping primary account player={} current={}", player.getName(), current.getRiotId());
		// 같은 계정이면 저장해도 바뀌는 것은 닉네임뿐이다.
		return firstIsCurrent ? firstResolved : Optional.empty();
	}

	private boolean hasRecentSoloRank(String puuid, String platform) {
		return riotApiClient.hasSoloRankMatchSince(puuid, platform, Instant.now().minus(ACTIVITY_WINDOW));
	}

	/**
	 * 주 계정으로 쓸 수 있는 후보만 돌려준다. 크롤링 목록에는 닉네임이 바뀌어 더는 없는 Riot ID 가 남고(404),
	 * 이미 보조 계정이나 다른 선수로 등록된 계정은 puuid 유니크 제약 때문에 저장할 수 없다. 나머지 조회 실패는 그대로 올린다.
	 */
	private Optional<ResolvedAccount> resolveIfExists(
			Player player, PrimaryAccountCandidate candidate, PlayerRiotAccount current) {
		try {
			ResolvedAccount resolved = resolveCandidate(player, candidate, current);
			if (!Objects.equals(resolved.puuid(), current.getPuuid())
					&& playerRiotAccountRepository.findByPuuid(resolved.puuid()).isPresent()) {
				log.info("Skipping account registered elsewhere player={} riotId={}", player.getName(), resolved.riotId());
				return Optional.empty();
			}
			return Optional.of(resolved);
		} catch (RiotApiException e) {
			if (e.getStatusCode() == 404) {
				return Optional.empty();
			}
			throw e;
		}
	}

	/**
	 * 후보가 이 선수의 계정에 붙었던 이름이면 이름으로 다시 찾지 않고 그때의 puuid 를 그대로 쓴다.
	 *
	 * <p>선수가 닉네임을 바꾸면 비게 된 옛 이름을 다른 사람이 가져갈 수 있다. 이름으로 다시 찾으면 그 사람 계정으로
	 * 덮인다(Viper, 2026-12: 잠근 Blue#KR33 이 남의 계정이 됐다). 현재 이름은 puuid 로 물어 gameName·tagLine 에만
	 * 적는다. riotId 는 목록에 적힌 이름 그대로 둬야 다음 날에도 같은 계정으로 알아본다.
	 */
	private ResolvedAccount resolveCandidate(
			Player player, PrimaryAccountCandidate candidate, PlayerRiotAccount current) {
		RiotIdParser.ParsedRiotId parsed = RiotIdParser.parse(candidate.riotId()).orElse(null);
		String knownPuuid = current == null || parsed == null
				? null
				: knownPuuid(player, parsed.normalizedRiotId(), current);
		if (knownPuuid == null) {
			return resolve(candidate.riotId(), candidate.platform());
		}

		boolean isCurrent = knownPuuid.equals(current.getPuuid());
		String gameName = isCurrent ? current.getGameName() : parsed.gameName();
		String tagLine = isCurrent ? current.getTagLine() : parsed.tagLine();
		try {
			RiotAccountResolveResponse latest = riotApiClient.resolveAccountByPuuid(knownPuuid);
			// Riot 은 이름 없는 계정에 빈 값을 준다. 컬럼이 NOT NULL 이라 그때는 아는 이름을 둔다.
			if (latest.gameName() != null && !latest.gameName().isBlank()
					&& latest.tagLine() != null && !latest.tagLine().isBlank()) {
				gameName = latest.gameName();
				tagLine = latest.tagLine();
			}
		} catch (RiotApiException e) {
			// 지금 주 계정은 404 여도 지킨다. 예전 계정이면 없는 후보다.
			if (!isCurrent || e.getStatusCode() != 404) {
				throw e;
			}
		}
		return new ResolvedAccount(parsed.normalizedRiotId(), gameName, tagLine,
				RiotPlatform.toPlatform(candidate.platform()), knownPuuid);
	}

	/**
	 * 이 선수의 계정에 {@code name} 이 붙어 있었으면 그 puuid. 지금 주 계정에 붙었던 이름이면 언제나 지금 주 계정이다.
	 *
	 * <p>다른 puuid 에 붙었던 이름을 지금 주 계정으로 치면 안 된다. 선수가 예전에 쓰던 본인 계정으로 돌아가는 길이 막힌다.
	 */
	private String knownPuuid(Player player, String name, PlayerRiotAccount current) {
		if (name.equalsIgnoreCase(current.getRiotId()) || name.equalsIgnoreCase(current.currentRiotId())) {
			return current.getPuuid();
		}
		String latest = null;
		for (PlayerRiotAccountHistory history : playerRiotAccountHistoryRepository.findByPlayerIdOrderByIdDesc(player.getId())) {
			if (history.links(name, current.getPuuid())) {
				return current.getPuuid();
			}
			if (latest == null) {
				latest = history.puuidOf(name);
			}
		}
		return latest;
	}

	/**
	 * 고를 때 본 주 계정이 그대로일 때만 저장한다. 고르는 동안 Riot 을 여러 번 부르므로 그 사이 어드민이 계정을
	 * 바꿀 수 있고, 그대로 저장하면 어드민 변경을 되돌린다.
	 *
	 * @return 저장했으면 true
	 */
	private boolean persistIfUnchanged(
			Player player, ResolvedAccount resolved, String expectedPuuid, PlayerRiotAccountChangeSource source) {
		TransactionTemplate transactionTemplate = new TransactionTemplate(transactionManager);
		transactionTemplate.setPropagationBehavior(PROPAGATION_REQUIRES_NEW);
		return Boolean.TRUE.equals(transactionTemplate.execute(status -> {
			String puuid = playerRiotAccountRepository.findByPlayerIdAndPrimaryAccountTrue(player.getId())
					.map(PlayerRiotAccount::getPuuid)
					.orElse(null);
			if (!Objects.equals(puuid, expectedPuuid)) {
				log.info("Primary account changed during sync; keeping it player={}", player.getName());
				return false;
			}
			persist(player, resolved, source);
			return true;
		}));
	}

	private void persistInNewTransaction(
			Player player, ResolvedAccount resolved, PlayerRiotAccountChangeSource source) {
		TransactionTemplate transactionTemplate = new TransactionTemplate(transactionManager);
		transactionTemplate.setPropagationBehavior(PROPAGATION_REQUIRES_NEW);
		transactionTemplate.executeWithoutResult(status -> persist(player, resolved, source));
	}

	// 현재 트랜잭션에 참여해 Riot ID를 검증·해석하고 PlayerRiotAccount를 저장한다.
	// 신규 선수 등록처럼 player가 아직 커밋 전인 경우 REQUIRES_NEW를 쓰면 FK가 안 보이므로 이 경로를 쓴다.
	public void resolveAndSaveInCurrentTransaction(
			Player player, String riotId, String platform, PlayerRiotAccountChangeSource source) {
		riotApiClient.assertConfigured();
		persist(player, resolve(riotId, platform), source);
	}

	private ResolvedAccount resolve(String riotId, String platform) {
		RiotIdParser.ParsedRiotId parsedRiotId = RiotIdParser.parse(riotId)
				.orElseThrow(() -> new IllegalArgumentException("Invalid Riot ID: " + riotId));
		RiotAccountResolveResponse response = riotApiClient.resolveAccountByRiotId(
				parsedRiotId.gameName(),
				parsedRiotId.tagLine());
		return new ResolvedAccount(
				parsedRiotId.normalizedRiotId(),
				response.gameName(),
				response.tagLine(),
				RiotPlatform.toPlatform(platform),
				response.puuid());
	}

	private void persist(Player player, ResolvedAccount resolved, PlayerRiotAccountChangeSource source) {
		Optional<PlayerRiotAccount> existing =
				playerRiotAccountRepository.findByPlayerIdAndPrimaryAccountTrue(player.getId());
		PlayerRiotAccountHistory.Identity previous = existing.map(PlayerRiotAccountHistory.Identity::of).orElse(null);
		PlayerRiotAccountHistory.Identity previousName =
				existing.map(PlayerRiotAccountHistory.Identity::ofCurrentName).orElse(null);
		PlayerRiotAccount playerRiotAccount = existing
				.orElseGet(() -> PlayerRiotAccount.builder()
						.player(player)
						.riotId(resolved.riotId())
						.gameName(resolved.gameName())
						.tagLine(resolved.tagLine())
						.platform(resolved.platform())
						.puuid(resolved.puuid())
						.summonerId("")
						.primaryAccount(true)
						.enabled(true)
						.liveStatus(PlayerRiotAccountLiveStatus.OFFLINE)
						.build());

		playerRiotAccount.updateResolvedAccount(
				resolved.riotId(),
				resolved.gameName(),
				resolved.tagLine(),
				resolved.platform(),
				resolved.puuid());
		playerRiotAccount.markPrimaryAccount(true);
		playerRiotAccount.setEnabled(true);
		PlayerRiotAccount saved = playerRiotAccountRepository.saveAndFlush(playerRiotAccount);
		recordChange(saved, previous, source);
		recordRename(saved, previousName, source);
	}

	// 현재 이름이 목록의 이름(riot_id)과 다르면 처음 본 날 한 번 남긴다. riot_id 에 한 번도 안 적힌 이름도 나중에 이 선수 것으로 알아보려는 것이다.
	private void recordRename(
			PlayerRiotAccount account,
			PlayerRiotAccountHistory.Identity previousName,
			PlayerRiotAccountChangeSource source) {
		PlayerRiotAccountHistory.Identity currentName = PlayerRiotAccountHistory.Identity.ofCurrentName(account);
		PlayerRiotAccountHistory.Identity before =
				previousName != null && previousName.puuid().equals(currentName.puuid())
						? previousName
						: PlayerRiotAccountHistory.Identity.of(account);
		if (before.riotId().equalsIgnoreCase(currentName.riotId())
				|| currentName.riotId().equalsIgnoreCase(account.getRiotId())) {
			return;
		}
		saveHistory(account, new PlayerRiotAccountHistory(account, before, currentName, source, LocalDateTime.now()));
	}

	// 식별자(riot_id·platform·puuid)가 실제로 바뀌었거나 행이 새로 생겼을 때만 이력을 남긴다.
	// 호출자와 같은 트랜잭션이라 계정 변경이 롤백되면 이력도 함께 사라진다.
	private void recordChange(
			PlayerRiotAccount account,
			PlayerRiotAccountHistory.Identity previous,
			PlayerRiotAccountChangeSource source) {
		if (PlayerRiotAccountHistory.Identity.of(account).equals(previous)) {
			return;
		}
		saveHistory(account, new PlayerRiotAccountHistory(account, previous, source, LocalDateTime.now()));
	}

	private void saveHistory(PlayerRiotAccount account, PlayerRiotAccountHistory change) {
		PlayerRiotAccountHistory history = playerRiotAccountHistoryRepository.saveAndFlush(change);
		String type = history.isCreated() ? "CREATED" : history.isPuuidChanged() ? "PUUID_CHANGED" : "UPDATED";
		log.info("[riot-account-change] type={} source={} player={}({}) accountId={} primary={} "
						+ "riotId={} -> {} platform={} -> {} puuid={} -> {}",
				type, history.getSource(), account.getPlayer().getName(), history.getPlayerId(), history.getPlayerRiotAccountId(),
				history.isPrimaryAccount(),
				history.getPreviousRiotId(), history.getNewRiotId(),
				history.getPreviousPlatform(), history.getNewPlatform(),
				history.getPreviousPuuid(), history.getNewPuuid());
	}

	// 기간 한정 보조 계정(월즈 부트캠프 현지 계정 등)을 주계정 옆에 추가한다. 현재 트랜잭션에 참여한다.
	// primary=false 라 일일 sync·구독 쿼리(전부 primary_account = true 조건)는 이 행을 보지 않고, 라이브 폴링만 함께 돈다.
	// 이미 등록된 계정(같은 puuid)이면 새 행 대신 그 행을 다시 켠다. 끝나면 enabled=false 로 끈다.
	public PlayerRiotAccount addSecondaryAccount(Player player, String riotId, String platform) {
		riotApiClient.assertConfigured();
		String normalizedPlatform = RiotPlatform.toPlatform(platform);
		RiotIdParser.ParsedRiotId parsedRiotId = RiotIdParser.parse(riotId)
				.orElseThrow(() -> new IllegalArgumentException("Invalid Riot ID: " + riotId));

		RiotAccountResolveResponse accountResponse = riotApiClient.resolveAccountByRiotId(
				parsedRiotId.gameName(),
				parsedRiotId.tagLine());

		Optional<PlayerRiotAccount> existing = playerRiotAccountRepository.findByPuuid(accountResponse.puuid());
		PlayerRiotAccountHistory.Identity previous = existing.map(PlayerRiotAccountHistory.Identity::of).orElse(null);
		PlayerRiotAccount account = existing
				.orElseGet(() -> PlayerRiotAccount.builder()
						.player(player)
						.riotId(parsedRiotId.normalizedRiotId())
						.gameName(accountResponse.gameName())
						.tagLine(accountResponse.tagLine())
						.platform(normalizedPlatform)
						.puuid(accountResponse.puuid())
						.summonerId("")
						.primaryAccount(false)
						.enabled(true)
						.liveStatus(PlayerRiotAccountLiveStatus.OFFLINE)
						// 모니터는 lastCheckedMatchId 가 null 인 계정의 첫 게임을 기준선으로만 잡고 알리지 않는다.
						// 보조 계정은 등록 직후 첫 게임부터 알려야 하므로 빈 값으로 시작한다(어떤 gameId 와도 다르다).
						.lastCheckedMatchId("")
						.build());
		if (!Objects.equals(account.getPlayer().getId(), player.getId())) {
			throw new IllegalArgumentException(
					"다른 선수에 등록된 계정입니다: " + riotId + " (player=" + account.getPlayer().getName() + ")");
		}

		account.updateResolvedAccount(
				parsedRiotId.normalizedRiotId(),
				accountResponse.gameName(),
				accountResponse.tagLine(),
				normalizedPlatform,
				accountResponse.puuid());
		account.setEnabled(true);
		PlayerRiotAccount saved = playerRiotAccountRepository.saveAndFlush(account);
		recordChange(saved, previous, PlayerRiotAccountChangeSource.ADMIN_ADD_SECONDARY);
		return saved;
	}

	// 백오피스 수동 수정 직후 단일 선수 즉시 동기화(실존 검증 겸용).
	// KR 주계정이 없으면 검증할 게 없어 조용히 통과. 존재하지 않는 Riot ID면 RiotApiException(404) 전파.
	public void syncPlayerAccountNow(Player player) {
		riotApiClient.assertConfigured();
		extractCandidates(player).stream().findFirst().ifPresent(first -> persistInNewTransaction(
				player, resolve(first.riotId(), first.platform()), PlayerRiotAccountChangeSource.ADMIN_UPDATE));
	}

	// 주 계정 후보. KR 계정 전부(목록 순서)이고, 없으면 첫 유효 지역 계정(해외 선수 EUW/NA 등) 하나다.
	private List<PrimaryAccountCandidate> extractCandidates(Player player) {
		if (player.getGameAccounts() == null || player.getGameAccounts().isBlank()) {
			return List.of();
		}

		try {
			List<Map<String, Object>> accounts = objectMapper.readValue(
					player.getGameAccounts(),
					new TypeReference<List<Map<String, Object>>>() {
					});
			if (accounts == null || accounts.isEmpty()) {
				return List.of();
			}

			List<PrimaryAccountCandidate> krAccounts = new ArrayList<>();
			String fallbackRegion = null;
			String fallbackRiotId = null;
			for (Map<String, Object> account : accounts) {
				String region = toText(account.get("region"));
				String riotId = toText(account.get("riotId"));
				if (riotId == null) {
					continue;
				}
				if (KR_PLATFORM.equalsIgnoreCase(region)) {
					krAccounts.add(new PrimaryAccountCandidate(KR_PLATFORM, riotId));
				} else if (fallbackRiotId == null) {
					fallbackRegion = region;
					fallbackRiotId = riotId;
				}
			}

			if (!krAccounts.isEmpty()) {
				return krAccounts;
			}
			if (fallbackRiotId != null) {
				String platform = RiotPlatform.toPlatform(fallbackRegion);
				log.info("No KR account; tracking player={} on platform={}", player.getName(), platform);
				return List.of(new PrimaryAccountCandidate(platform, fallbackRiotId));
			}
			return List.of();
		} catch (Exception e) {
			log.warn("Failed to parse game accounts for player={}", player.getName(), e);
			return List.of();
		}
	}

	private String toText(Object value) {
		return value == null ? null : value.toString().trim();
	}

	private record PrimaryAccountCandidate(String platform, String riotId) {
	}

	private record ResolvedAccount(String riotId, String gameName, String tagLine, String platform, String puuid) {
	}
}
