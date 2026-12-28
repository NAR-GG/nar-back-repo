package com.toy.nar.app.riot;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.toy.nar.app.image.ImageCdn;
import com.toy.nar.app.participant.service.PlayerAdminService;
import com.toy.nar.api.admin.BackofficeController.GameAccountEntry;
import com.toy.nar.app.riot.dto.RiotAccountResolveResponse;
import com.toy.nar.domain.participant.entity.Player;
import com.toy.nar.domain.participant.entity.PlayerRiotAccount;
import com.toy.nar.domain.participant.entity.PlayerRiotAccountChangeSource;
import com.toy.nar.domain.participant.entity.PlayerRiotAccountHistory;
import com.toy.nar.domain.participant.repository.PlayerRepository;
import com.toy.nar.domain.participant.repository.PlayerRiotAccountHistoryRepository;
import com.toy.nar.domain.participant.repository.PlayerRiotAccountRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Arrays;
import java.util.List;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;

/**
 * 추적 계정 변경 이력이 실제 트랜잭션에서 계정 변경과 함께 남고 함께 사라지는지 본다.
 * 동기화가 REQUIRES_NEW 를 쓰므로 테스트 트랜잭션을 끄고 실제로 커밋한다(뒷정리는 직접).
 */
@DataJpaTest(properties = {
		"spring.flyway.enabled=false",
		"spring.jpa.hibernate.ddl-auto=create-drop"})
@Import({PlayerRiotAccountSyncService.class, PlayerAdminService.class, RiotMonitorProperties.class, ObjectMapper.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@ExtendWith(OutputCaptureExtension.class)
class PlayerRiotAccountHistoryTest {

	@Autowired
	private PlayerRiotAccountSyncService syncService;
	@Autowired
	private PlayerAdminService adminService;
	@Autowired
	private PlayerRepository playerRepository;
	@Autowired
	private PlayerRiotAccountRepository accountRepository;
	@Autowired
	private PlayerRiotAccountHistoryRepository historyRepository;
	@Autowired
	private PlatformTransactionManager transactionManager;
	@MockitoBean
	private RiotApiClient riotApiClient;
	@MockitoBean
	private ImageCdn imageCdn;

	@Autowired
	private JdbcTemplate jdbc;

	private Player zeka;

	@BeforeEach
	void setUp() {
		// H2 의 JSON 컬럼은 문자열을 JSON 문자열 리터럴로 감싸 돌려줘 계정 파싱이 안 된다(MySQL 은 원문 그대로).
		jdbc.execute("ALTER TABLE players ALTER COLUMN game_accounts VARCHAR(4000)");
		// 이 테스트는 이력만 본다. 계정 선택은 PlayerRiotAccountSyncServiceTest 가 본다.
		when(riotApiClient.hasSoloRankMatchSince(any(), any(), any())).thenReturn(true);
		riotAccount("suis", "kr7", "puuid-suis");
		riotAccount("suis2", "kr7", "puuid-suis"); // 같은 계정, 닉만 변경
		riotAccount("95190213del", "KR1", "puuid-dead");
		when(riotApiClient.resolveAccountByPuuid("puuid-suis"))
				.thenReturn(new RiotAccountResolveResponse("puuid-suis", "suis", "kr7"));
		when(riotApiClient.resolveAccountByPuuid("puuid-dead"))
				.thenReturn(new RiotAccountResolveResponse("puuid-dead", "95190213del", "KR1"));
		zeka = playerRepository.save(Player.builder().name("Zeka").build());
		adminService.attachSoloRankAccount(zeka.getId(), "suis#kr7", "KR", null);
	}

	@AfterEach
	void tearDown() {
		historyRepository.deleteAll();
		accountRepository.deleteAll();
		playerRepository.deleteAll();
	}

	private void riotAccount(String gameName, String tagLine, String puuid) {
		when(riotApiClient.resolveAccountByRiotId(gameName, tagLine))
				.thenReturn(new RiotAccountResolveResponse(puuid, gameName, tagLine));
	}

	/** 프로필 크롤러가 game_accounts 를 갈아 끼운 상태를 만든다. */
	private void crawled(String... riotIds) {
		String accounts = Arrays.stream(riotIds)
				.map(riotId -> "{\"region\":\"KR\",\"riotId\":\"" + riotId + "\"}")
				.collect(Collectors.joining(",", "[", "]"));
		Player player = playerRepository.findById(zeka.getId()).orElseThrow();
		player.unlockGameAccounts();
		player.updateProfile(null, null, null, null, accounts);
		playerRepository.save(player);
	}

	private PlayerRiotAccountHistory latest() {
		List<PlayerRiotAccountHistory> all = historyRepository.findAll();
		return all.get(all.size() - 1);
	}

	@Test
	void 계정이_새로_생기면_이전_값_없이_한_줄_남는다() {
		assertThat(historyRepository.findAll()).singleElement().satisfies(h -> {
			PlayerRiotAccount account = accountRepository.findByPuuid("puuid-suis").orElseThrow();
			assertThat(h.getPlayerId()).isEqualTo(zeka.getId());
			assertThat(h.getPlayerRiotAccountId()).isEqualTo(account.getId());
			assertThat(h.getPreviousRiotId()).isNull();
			assertThat(h.getPreviousPlatform()).isNull();
			assertThat(h.getPreviousPuuid()).isNull();
			assertThat(h.getNewRiotId()).isEqualTo("suis#kr7");
			assertThat(h.getNewPlatform()).isEqualTo("KR");
			assertThat(h.getNewPuuid()).isEqualTo("puuid-suis");
			assertThat(h.isPrimaryAccount()).isTrue();
			assertThat(h.getSource()).isEqualTo(PlayerRiotAccountChangeSource.ADMIN_REPLACE);
			assertThat(h.getChangedAt()).isNotNull();
		});
	}

	@Test
	void 일일_동기화가_다른_계정으로_바꾸면_전후_값이_한_줄_남는다(CapturedOutput output) {
		crawled("95190213del#KR1");

		syncService.syncPrimaryAccounts(PlayerRiotAccountChangeSource.DAILY_SYNC);

		assertThat(historyRepository.count()).isEqualTo(2);
		PlayerRiotAccountHistory h = latest();
		assertThat(h.getPreviousRiotId()).isEqualTo("suis#kr7");
		assertThat(h.getPreviousPlatform()).isEqualTo("KR");
		assertThat(h.getPreviousPuuid()).isEqualTo("puuid-suis");
		assertThat(h.getNewRiotId()).isEqualTo("95190213del#KR1");
		assertThat(h.getNewPuuid()).isEqualTo("puuid-dead");
		assertThat(h.getSource()).isEqualTo(PlayerRiotAccountChangeSource.DAILY_SYNC);
		assertThat(output).contains("[riot-account-change] type=PUUID_CHANGED source=DAILY_SYNC");
	}

	@Test
	void 값이_같으면_매일_돌아도_남지_않는다() {
		assertThat(syncService.syncPrimaryAccounts(PlayerRiotAccountChangeSource.DAILY_SYNC).syncedCount()).isEqualTo(1);
		assertThat(syncService.syncPrimaryAccounts(PlayerRiotAccountChangeSource.DAILY_SYNC).syncedCount()).isEqualTo(1);

		assertThat(historyRepository.count()).isEqualTo(1); // setUp 의 신규 생성뿐
	}

	@Test
	void 잠근_선수의_옛_이름을_남이_가져가도_이틀_내내_지키고_어드민_수정은_바로_바뀐다() {
		riotAccount("suis", "kr7", "puuid-squatter");
		when(riotApiClient.resolveAccountByPuuid("puuid-suis"))
				.thenReturn(new RiotAccountResolveResponse("puuid-suis", "renamed", "0010"));

		for (int day = 1; day <= 2; day++) {
			assertThat(syncService.syncPrimaryAccounts(PlayerRiotAccountChangeSource.DAILY_SYNC).syncedCount())
					.isEqualTo(1);
			PlayerRiotAccount account = primary();
			assertThat(account.getPuuid()).isEqualTo("puuid-suis");
			assertThat(account.currentRiotId()).isEqualTo("renamed#0010");
			assertThat(playerRepository.findById(zeka.getId()).orElseThrow().getGameAccounts()).contains("suis#kr7");
			// 닉네임 변경은 바뀐 날 한 번만 남는다.
			assertThat(historyRepository.count()).isEqualTo(2);
			assertThat(latest().getPreviousRiotId()).isEqualTo("suis#kr7");
			assertThat(latest().getNewRiotId()).isEqualTo("renamed#0010");
			assertThat(latest().isPuuidChanged()).isFalse();
		}

		// 같은 이름이라도 관리자가 직접 넣으면 지금 그 이름을 쓰는 계정으로 바뀐다.
		adminService.attachSoloRankAccount(zeka.getId(), "suis#kr7", "KR", null);
		assertThat(primary().getPuuid()).isEqualTo("puuid-squatter");

		adminService.update(zeka.getId(), null, null, null, null, null,
				List.of(new GameAccountEntry("KR", "95190213del#KR1", null)));
		assertThat(primary().getPuuid()).isEqualTo("puuid-dead");
	}

	// ── 안 잠긴 선수: 목록이 새 이름으로 바뀐 뒤에도 옛 이름을 이 선수 것으로 알아본다 ──

	@Test
	void 새_이름_뒤에_남은_옛_이름을_남이_써도_쉬는_동안_옮기지_않는다() {
		renamed("suis", "kr7", "renamed", "0010");
		crawled("renamed#0010", "suis#kr7");
		syncDays(1, "puuid-suis");
		assertThat(primary().getRiotId()).isEqualTo("renamed#0010");

		active("puuid-suis", false); // 30일 쉰다

		syncDays(3, "puuid-suis");
	}

	@ParameterizedTest
	@ValueSource(booleans = {true, false})
	void 목록이_뒤집혀_남이_쓰는_옛_이름이_첫_줄에_와도_옮기지_않는다(boolean playing) {
		renamed("suis", "kr7", "renamed", "0010");
		crawled("renamed#0010", "suis#kr7");
		syncDays(1, "puuid-suis");

		active("puuid-suis", playing);
		crawled("suis#kr7", "renamed#0010");
		syncDays(3, "puuid-suis");

		crawled("renamed#0010", "suis#kr7");
		syncDays(2, "puuid-suis");
	}

	@Test
	void 목록에_없던_동안_거쳐_간_이름도_이_선수_것으로_알아본다() {
		renamed("suis", "kr7", "middle", "1");
		crawled("suis#kr7");
		syncDays(2, "puuid-suis");

		renamed("middle", "1", "last", "2");
		syncDays(1, "puuid-suis");
		active("puuid-suis", false);
		crawled("last#2", "middle#1", "suis#kr7");

		syncDays(3, "puuid-suis");
	}

	@Test
	void 예전에_쓰던_다른_계정으로_돌아갈_때도_이름이_아니라_그때_puuid_로_찾는다() {
		crawled("95190213del#KR1", "suis#kr7");
		syncDays(1, "puuid-dead");

		renamed("suis", "kr7", "renamed", "0010");
		active("puuid-dead", false);

		syncDays(3, "puuid-suis");
	}

	// ── 동기화가 고르는 사이 어드민이 바꾼 계정은 되돌리지 않는다 ──

	@Test
	void 고르는_사이_어드민이_다른_계정으로_바꾸면_저장하지_않는다() {
		riotAccount("other", "KR1", "puuid-other");
		crawled("other#KR1");
		when(riotApiClient.hasSoloRankMatchSince(eq("puuid-other"), any(), any())).thenAnswer(invocation -> {
			adminService.attachSoloRankAccount(zeka.getId(), "95190213del#KR1", "KR", null);
			return true;
		});

		assertThat(syncService.syncPrimaryAccounts(PlayerRiotAccountChangeSource.DAILY_SYNC).skippedPlayers())
				.containsExactly("Zeka");

		assertThat(primary().getPuuid()).isEqualTo("puuid-dead");
		assertThat(latest().getSource()).isEqualTo(PlayerRiotAccountChangeSource.ADMIN_REPLACE);
	}

	@Test
	void 고르는_사이_어드민이_같은_이름의_새_주인으로_바꿔도_저장하지_않는다() {
		when(riotApiClient.resolveAccountByPuuid("puuid-suis")).thenAnswer(invocation -> {
			riotAccount("suis", "kr7", "puuid-new-owner");
			adminService.attachSoloRankAccount(zeka.getId(), "suis#kr7", "KR", null);
			return new RiotAccountResolveResponse("puuid-suis", "suis", "kr7");
		});

		assertThat(syncService.syncPrimaryAccounts(PlayerRiotAccountChangeSource.DAILY_SYNC).skippedPlayers())
				.containsExactly("Zeka");

		assertThat(primary().getPuuid()).isEqualTo("puuid-new-owner");
	}

	/** puuid-suis 의 이름이 바뀌고, 비게 된 옛 이름은 솔랭을 하는 다른 사람이 가져간다. */
	private void renamed(String oldName, String oldTag, String newName, String newTag) {
		riotAccount(oldName, oldTag, "puuid-squatter");
		riotAccount(newName, newTag, "puuid-suis");
		when(riotApiClient.resolveAccountByPuuid("puuid-suis"))
				.thenReturn(new RiotAccountResolveResponse("puuid-suis", newName, newTag));
	}

	private void active(String puuid, boolean active) {
		when(riotApiClient.hasSoloRankMatchSince(eq(puuid), any(), any())).thenReturn(active);
	}

	private void syncDays(int days, String expectedPuuid) {
		for (int day = 1; day <= days; day++) {
			assertThat(syncService.syncPrimaryAccounts(PlayerRiotAccountChangeSource.DAILY_SYNC).failedPlayers())
					.isEmpty();
			assertThat(primary().getPuuid()).as("%d일째", day).isEqualTo(expectedPuuid);
		}
	}

	private PlayerRiotAccount primary() {
		return accountRepository.findByPlayerIdAndPrimaryAccountTrue(zeka.getId()).orElseThrow();
	}

	@Test
	void 닉이나_플랫폼만_바뀌어도_남고_로그에서_puuid_변경과_구분된다(CapturedOutput output) {
		crawled("suis2#kr7");
		syncService.syncPrimaryAccounts(PlayerRiotAccountChangeSource.MANUAL_SYNC);

		assertThat(historyRepository.count()).isEqualTo(2);
		assertThat(latest().getNewRiotId()).isEqualTo("suis2#kr7");
		assertThat(latest().getSource()).isEqualTo(PlayerRiotAccountChangeSource.MANUAL_SYNC);

		adminService.attachSoloRankAccount(zeka.getId(), "suis2#kr7", "EUW", null);

		assertThat(historyRepository.count()).isEqualTo(3);
		assertThat(latest().getPreviousPlatform()).isEqualTo("KR");
		assertThat(latest().getNewPlatform()).isEqualTo("EUW1");
		assertThat(output).contains("type=UPDATED").doesNotContain("type=PUUID_CHANGED");
	}

	@Test
	void 어드민_경로가_각각_구분된다() {
		adminService.update(zeka.getId(), null, null, null, null, null,
				List.of(new GameAccountEntry("KR", "95190213del#KR1", null)));
		assertThat(latest().getSource()).isEqualTo(PlayerRiotAccountChangeSource.ADMIN_UPDATE);

		riotAccount("Deft", "8366", "puuid-deft");
		Player deft = adminService.createSoloRankPlayer("Deft", null, "Deft#8366", null);
		assertThat(latest().getSource()).isEqualTo(PlayerRiotAccountChangeSource.ADMIN_CREATE);
		assertThat(latest().getPlayerId()).isEqualTo(deft.getId());

		riotAccount("bootcamp", "NA1", "puuid-na");
		adminService.addExtraRiotAccount(zeka.getId(), "bootcamp#NA1", "NA");
		assertThat(latest().getSource()).isEqualTo(PlayerRiotAccountChangeSource.ADMIN_ADD_SECONDARY);
		assertThat(latest().isPrimaryAccount()).isFalse();

		long before = historyRepository.count();
		adminService.addExtraRiotAccount(zeka.getId(), "bootcamp#NA1", "NA"); // 다시 켜기 — 식별자는 그대로
		assertThat(historyRepository.count()).isEqualTo(before);
	}

	@Test
	void 트랜잭션이_롤백되면_계정도_이력도_남지_않는다() {
		assertThatThrownBy(() -> new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
			adminService.attachSoloRankAccount(zeka.getId(), "95190213del#KR1", "KR", null);
			assertThat(historyRepository.count()).isEqualTo(2);
			throw new IllegalStateException("롤백");
		})).hasMessage("롤백");

		assertThat(historyRepository.count()).isEqualTo(1);
		assertThat(accountRepository.findByPuuid("puuid-dead")).isEmpty();
		assertThat(accountRepository.findByPuuid("puuid-suis")).isPresent();
	}
}
