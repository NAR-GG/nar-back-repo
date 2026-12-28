package com.toy.nar.app.riot;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.toy.nar.app.riot.dto.PlayerRiotAccountSyncResult;
import com.toy.nar.app.riot.dto.RiotAccountResolveResponse;
import com.toy.nar.domain.participant.entity.Player;
import com.toy.nar.domain.participant.entity.PlayerRiotAccount;
import com.toy.nar.domain.participant.entity.PlayerRiotAccountChangeSource;
import com.toy.nar.domain.participant.repository.PlayerRepository;
import com.toy.nar.domain.participant.repository.PlayerRiotAccountHistoryRepository;
import com.toy.nar.domain.participant.repository.PlayerRiotAccountRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PlayerRiotAccountSyncServiceTest {

	private final PlayerRepository playerRepository = mock(PlayerRepository.class);
	private final PlayerRiotAccountRepository playerRiotAccountRepository = mock(PlayerRiotAccountRepository.class);
	private final PlayerRiotAccountHistoryRepository playerRiotAccountHistoryRepository =
			mock(PlayerRiotAccountHistoryRepository.class);
	private final RiotApiClient riotApiClient = mock(RiotApiClient.class);
	private final PlatformTransactionManager transactionManager = new NoOpTransactionManager();

	private PlayerRiotAccountSyncService syncService;

	@BeforeEach
	void setUp() {
		RiotMonitorProperties riotMonitorProperties = new RiotMonitorProperties();
		riotMonitorProperties.setTargetLeague("LCK");
		syncService = new PlayerRiotAccountSyncService(
				playerRepository,
				playerRiotAccountRepository,
				playerRiotAccountHistoryRepository,
				riotApiClient,
				riotMonitorProperties,
				new ObjectMapper(),
				transactionManager);
	}

	@Test
	void createsAccountWithLegacySafeEmptySummonerId() {
		Player player = Player.builder()
				.name("Peyz")
				.imageUrl(null)
				.build();
		player.updateProfile(null, null, null, null,
				"[{\"region\":\"KR\",\"riotId\":\"Peyz#KR11 Unranked\"}]");

		when(playerRepository.findSoloRankSyncTargets("LCK")).thenReturn(List.of(player));
		when(playerRiotAccountRepository.findByPlayerIdAndPrimaryAccountTrue(any())).thenReturn(Optional.empty());
		when(riotApiClient.resolveAccountByRiotId("Peyz", "KR11"))
				.thenReturn(new RiotAccountResolveResponse("puuid-1", "Peyz", "KR11"));
		when(playerRiotAccountRepository.saveAndFlush(any(PlayerRiotAccount.class)))
				.thenAnswer(invocation -> invocation.getArgument(0));
		when(playerRiotAccountHistoryRepository.saveAndFlush(any()))
				.thenAnswer(invocation -> invocation.getArgument(0));

		PlayerRiotAccountSyncResult result = syncService.syncPrimaryAccounts(PlayerRiotAccountChangeSource.DAILY_SYNC);

		ArgumentCaptor<PlayerRiotAccount> captor = ArgumentCaptor.forClass(PlayerRiotAccount.class);
		verify(playerRiotAccountRepository).saveAndFlush(captor.capture());
		assertThat(result.syncedCount()).isEqualTo(1);
		assertThat(captor.getValue().getSummonerId()).isEmpty();
		assertThat(captor.getValue().getRiotId()).isEqualTo("Peyz#KR11");
	}

	@Test
	void addsSecondaryAccountBesidePrimaryAndAlertsFromFirstGame() {
		Player player = Player.builder().name("Faker").imageUrl(null).build();
		when(riotApiClient.resolveAccountByRiotId("Hide in bush", "NYKR"))
				.thenReturn(new RiotAccountResolveResponse("puuid-na", "Hide in bush", "NYKR"));
		when(playerRiotAccountRepository.findByPuuid("puuid-na")).thenReturn(Optional.empty());
		when(playerRiotAccountRepository.saveAndFlush(any(PlayerRiotAccount.class)))
				.thenAnswer(invocation -> invocation.getArgument(0));
		when(playerRiotAccountHistoryRepository.saveAndFlush(any()))
				.thenAnswer(invocation -> invocation.getArgument(0));

		PlayerRiotAccount saved = syncService.addSecondaryAccount(player, "Hide in bush#NYKR", "NA");

		assertThat(saved.isPrimaryAccount()).isFalse();
		assertThat(saved.isEnabled()).isTrue();
		assertThat(saved.getPlatform()).isEqualTo("NA1");
		assertThat(saved.getRiotId()).isEqualTo("Hide in bush#NYKR");
		assertThat(saved.getLastCheckedMatchId()).isEmpty();
		verify(playerRiotAccountRepository, never()).findByPlayerIdAndPrimaryAccountTrue(any());
	}

	@Test
	void rejectsSecondaryAccountAlreadyOwnedByAnotherPlayer() {
		Player owner = Player.builder().name("Oner").imageUrl(null).build();
		ReflectionTestUtils.setField(owner, "id", 1L);
		Player other = Player.builder().name("Faker").imageUrl(null).build();
		ReflectionTestUtils.setField(other, "id", 2L);
		PlayerRiotAccount existing = PlayerRiotAccount.builder()
				.player(owner).riotId("worlds#111").gameName("worlds").tagLine("111")
				.platform("NA1").puuid("puuid-na").primaryAccount(false).enabled(true)
				.build();
		when(riotApiClient.resolveAccountByRiotId("worlds", "111"))
				.thenReturn(new RiotAccountResolveResponse("puuid-na", "worlds", "111"));
		when(playerRiotAccountRepository.findByPuuid("puuid-na")).thenReturn(Optional.of(existing));

		assertThatThrownBy(() -> syncService.addSecondaryAccount(other, "worlds#111", "NA"))
				.isInstanceOf(IllegalArgumentException.class)
				.hasMessageContaining("다른 선수에 등록된 계정");
		verify(playerRiotAccountRepository, never()).saveAndFlush(any());
	}

	@Test
	void failsFastWhenRiotApiIsNotConfigured() {
		doThrow(new RiotApiException(
				"Riot API is not configured. Set RIOT_API_ENABLED=true and provide RIOT_API_KEY.",
				500))
				.when(riotApiClient).assertConfigured();

		assertThatThrownBy(() -> syncService.syncPrimaryAccounts(PlayerRiotAccountChangeSource.DAILY_SYNC))
				.isInstanceOf(RiotApiException.class)
				.hasMessageContaining("RIOT_API_ENABLED=true")
				.hasMessageContaining("RIOT_API_KEY");
		verify(playerRepository, never()).findSoloRankSyncTargets(any());
	}

	// ── 주 계정 선택: 실제로 쓰는 계정만 고른다 ──

	@Test
	void 쵸비_목록_순서가_뒤바뀌어도_활동_중인_주_계정을_지킨다() {
		PlayerRiotAccount current = tracked("Chovy", "main#KR1", "KR",
				kr("dead#KR1") + "," + kr("main#KR1"), false);
		active("puuid-main#KR1");

		PlayerRiotAccountSyncResult result = sync();

		assertKept(current, "main#KR1");
		assertThat(result.skippedPlayers()).containsExactly("Chovy");
	}

	@Test
	void 룰러_표시_티어가_높은_첫_줄이_죽은_계정이면_고르지_않는다() {
		PlayerRiotAccount current = tracked("Ruler", "main#KR1", "KR",
				"{\"region\":\"KR\",\"riotId\":\"dead#KR1\",\"tier\":\"Ch 1,149LP\"}", false);
		active("puuid-main#KR1");

		sync();

		assertKept(current, "main#KR1");
	}

	@Test
	void 이미_죽은_계정이_주_계정이면_목록에서_활동_중인_계정으로_옮긴다() {
		PlayerRiotAccount current = tracked("Rich", "dead#KR1", "KR",
				kr("dead#KR1") + "," + kr("dead2#KR1") + "," + kr("main#8686"), false);
		active("puuid-main#8686");

		PlayerRiotAccountSyncResult result = sync();

		assertSaved(current, "main#8686");
		assertThat(result.syncedCount()).isEqualTo(1);
	}

	@Test
	void 첫_계정이_활동_중이면_목록을_따라_바꾼다() {
		PlayerRiotAccount current = tracked("Scout", "old#KR1", "KR", kr("new#KR1") + "," + kr("old#KR1"), false);
		active("puuid-new#KR1");
		active("puuid-old#KR1");

		sync();

		assertSaved(current, "new#KR1");
	}

	@Test
	void 후보가_전부_비활동이면_주_계정을_유지한다() {
		PlayerRiotAccount current = tracked("Kanavi", "main#KR1", "KR",
				kr("dead#KR1") + "," + kr("main#KR1") + "," + kr("dead2#KR1"), false);

		sync();

		assertKept(current, "main#KR1");
	}

	@ParameterizedTest
	@ValueSource(ints = {429, 500})
	void 활동_조회가_실패하면_비활동으로_보지_않고_주_계정을_유지한다(int status) {
		// 첫 계정(지금 주 계정)의 조회만 실패한다. 비활동으로 봤다면 활동 중인 other 로 넘어간다.
		PlayerRiotAccount current = tracked("Chovy", "main#KR1", "KR", kr("main#KR1") + "," + kr("other#KR1"), false);
		active("puuid-other#KR1");
		when(riotApiClient.hasSoloRankMatchSince(eq("puuid-main#KR1"), any(), any()))
				.thenThrow(new RiotApiException("failed", status));

		PlayerRiotAccountSyncResult result = sync();

		assertKept(current, "main#KR1");
		assertThat(result.failedPlayers()).containsExactly("Chovy");
	}

	@Test
	void 첫_Riot_ID_가_없어진_이름이면_활동_중인_주_계정을_지킨다() {
		PlayerRiotAccount current = tracked("Viper", "main#KR1", "KR", kr("gone#KR1") + "," + kr("other#KR1"), false);
		when(riotApiClient.resolveAccountByRiotId("gone", "KR1")).thenThrow(new RiotApiException("not found", 404));
		active("puuid-main#KR1");
		active("puuid-other#KR1");

		sync();

		assertKept(current, "main#KR1");
	}

	@Test
	void 쉬는_중인_같은_계정의_닉네임_변경은_따라간다() {
		PlayerRiotAccount current = tracked("Faker", "old#KR1", "KR", kr("renamed#KR1"), false);
		when(riotApiClient.resolveAccountByRiotId("renamed", "KR1"))
				.thenReturn(new RiotAccountResolveResponse("puuid-old#KR1", "renamed", "KR1"));

		sync();

		assertThat(current.getRiotId()).isEqualTo("renamed#KR1");
		assertThat(current.getPuuid()).isEqualTo("puuid-old#KR1");
	}

	@Test
	void 잠긴_선수는_활동을_묻지_않고_첫_계정을_쓴다() {
		PlayerRiotAccount current = tracked("Zeka", "old#KR1", "KR", kr("locked#KR1") + "," + kr("old#KR1"), true);

		sync();

		assertSaved(current, "locked#KR1");
		verify(riotApiClient, never()).hasSoloRankMatchSince(any(), any(), any());
	}

	@Test
	void KR_계정이_없는_해외_선수는_활동을_묻지_않고_첫_지역_계정을_쓴다() {
		PlayerRiotAccount current = tracked("Caps", "old#EUW", "EUW1",
				"{\"region\":\"EUW\",\"riotId\":\"new#EUW\"},{\"region\":\"NA\",\"riotId\":\"old#NA\"}", false);

		sync();

		assertSaved(current, "new#EUW");
		assertThat(current.getPlatform()).isEqualTo("EUW1");
		verify(riotApiClient, never()).hasSoloRankMatchSince(any(), any(), any());
	}

	// ── 닉네임 변경: 옛 이름을 남이 가져가도 저장된 puuid 를 지킨다 ──

	@ParameterizedTest
	@ValueSource(booleans = {true, false})
	void 바이퍼_옛_이름을_활동_중인_남이_가져가도_이틀_내내_지킨다(boolean locked) {
		PlayerRiotAccount current = tracked("Viper", "Blue#KR33", "KR", kr("Blue#KR33"), locked);
		renamedAndSquatted();

		for (int day = 1; day <= 2; day++) {
			assertThat(sync().syncedCount()).isEqualTo(1);
			assertThat(current.getPuuid()).isEqualTo("puuid-Blue#KR33");
			assertThat(current.currentRiotId()).isEqualTo("KRX Viper#0010");
			assertThat(current.getRiotId()).isEqualTo("Blue#KR33");
		}

		// 목록이 새 이름으로 갱신돼도 같은 계정이다.
		current.getPlayer().overrideGameAccounts("[" + kr("KRX Viper#0010") + "]");
		sync();
		assertThat(current.getPuuid()).isEqualTo("puuid-Blue#KR33");
		assertThat(current.getRiotId()).isEqualTo("KRX Viper#0010");
	}

	@Test
	void 옛_이름이_목록_뒤쪽에_있어도_남의_계정으로_옮기지_않는다() {
		PlayerRiotAccount current = tracked("Viper", "Blue#KR33", "KR", kr("dead#KR1") + "," + kr("Blue#KR33"), false);
		renamedAndSquatted();

		sync();

		assertKept(current, "Blue#KR33");
	}

	@ParameterizedTest
	@ValueSource(booleans = {true, false})
	void 이름과_계정이_404_여도_저장된_계정을_유지한다(boolean locked) {
		PlayerRiotAccount current = tracked("Viper", "Blue#KR33", "KR", kr("Blue#KR33"), locked);
		when(riotApiClient.resolveAccountByRiotId("Blue", "KR33")).thenThrow(new RiotApiException("not found", 404));
		when(riotApiClient.resolveAccountByPuuid("puuid-Blue#KR33")).thenThrow(new RiotApiException("not found", 404));

		assertThat(sync().failedPlayers()).isEmpty();

		assertSaved(current, "Blue#KR33");
		assertThat(current.currentRiotId()).isEqualTo("Blue#KR33");
	}

	@ParameterizedTest
	@ValueSource(ints = {429, 500})
	void 현재_이름_조회가_실패하면_아무것도_바꾸지_않는다(int status) {
		PlayerRiotAccount current = tracked("Viper", "Blue#KR33", "KR", kr("Blue#KR33"), true);
		when(riotApiClient.resolveAccountByPuuid("puuid-Blue#KR33")).thenThrow(new RiotApiException("failed", status));

		assertThat(sync().failedPlayers()).containsExactly("Viper");

		assertKept(current, "Blue#KR33");
	}

	// ── 이미 다른 행에 등록된 계정 ──

	@Test
	void 이미_다른_행에_등록된_후보는_건너뛰고_다음_후보를_쓴다() {
		PlayerRiotAccount current = tracked("Smash", "dead#KR1", "KR",
				kr("dead#KR1") + "," + kr("owned#KR1") + "," + kr("other#KR1"), false);
		ownedByAnotherRow("puuid-owned#KR1");
		active("puuid-owned#KR1");
		active("puuid-other#KR1");

		sync();

		assertSaved(current, "other#KR1");
	}

	@Test
	void 첫_후보가_이미_다른_행에_등록돼_있으면_활동_중인_주_계정을_지킨다() {
		PlayerRiotAccount current = tracked("Smash", "main#KR1", "KR", kr("owned#KR1") + "," + kr("main#KR1"), false);
		ownedByAnotherRow("puuid-owned#KR1");
		active("puuid-owned#KR1");
		active("puuid-main#KR1");

		assertThat(sync().failedPlayers()).isEmpty();

		assertKept(current, "main#KR1");
	}

	private void ownedByAnotherRow(String puuid) {
		when(playerRiotAccountRepository.findByPuuid(puuid)).thenReturn(Optional.of(mock(PlayerRiotAccount.class)));
	}

	/** 선수는 KRX Viper#0010 으로 바꿨고, 비게 된 Blue#KR33 은 활동 중인 다른 사람이 쓴다. */
	private void renamedAndSquatted() {
		when(riotApiClient.resolveAccountByPuuid("puuid-Blue#KR33"))
				.thenReturn(new RiotAccountResolveResponse("puuid-Blue#KR33", "KRX Viper", "0010"));
		when(riotApiClient.resolveAccountByRiotId("Blue", "KR33"))
				.thenReturn(new RiotAccountResolveResponse("puuid-squatter", "Blue", "KR33"));
		active("puuid-Blue#KR33");
		active("puuid-squatter");
	}

	private static String kr(String riotId) {
		return "{\"region\":\"KR\",\"riotId\":\"" + riotId + "\"}";
	}

	/** 주 계정이 등록된 선수를 동기화 대상으로 만든다. Riot ID 는 "puuid-" + Riot ID 로 해석되고, 기본은 전부 비활동이다. */
	private PlayerRiotAccount tracked(String name, String riotId, String platform, String accounts, boolean locked) {
		Player player = Player.builder().name(name).build();
		if (locked) {
			player.overrideGameAccounts("[" + accounts + "]");
		} else {
			player.updateProfile(null, null, null, null, "[" + accounts + "]");
		}
		String[] parts = riotId.split("#");
		PlayerRiotAccount current = PlayerRiotAccount.builder()
				.player(player).riotId(riotId).gameName(parts[0]).tagLine(parts[1])
				.platform(platform).puuid("puuid-" + riotId).primaryAccount(true).enabled(true)
				.build();
		when(playerRepository.findSoloRankSyncTargets("LCK")).thenReturn(List.of(player));
		when(playerRiotAccountRepository.findByPlayerIdAndPrimaryAccountTrue(any())).thenReturn(Optional.of(current));
		when(playerRiotAccountRepository.saveAndFlush(any(PlayerRiotAccount.class)))
				.thenAnswer(invocation -> invocation.getArgument(0));
		when(playerRiotAccountHistoryRepository.saveAndFlush(any())).thenAnswer(invocation -> invocation.getArgument(0));
		when(riotApiClient.resolveAccountByRiotId(any(), any())).thenAnswer(invocation -> {
			String gameName = invocation.getArgument(0);
			String tagLine = invocation.getArgument(1);
			return new RiotAccountResolveResponse("puuid-" + gameName + "#" + tagLine, gameName, tagLine);
		});
		when(riotApiClient.resolveAccountByPuuid(any())).thenAnswer(invocation -> {
			String puuid = invocation.getArgument(0);
			String[] stored = puuid.substring("puuid-".length()).split("#");
			return new RiotAccountResolveResponse(puuid, stored[0], stored[1]);
		});
		return current;
	}

	private void active(String puuid) {
		when(riotApiClient.hasSoloRankMatchSince(eq(puuid), any(), any())).thenReturn(true);
	}

	private PlayerRiotAccountSyncResult sync() {
		return syncService.syncPrimaryAccounts(PlayerRiotAccountChangeSource.DAILY_SYNC);
	}

	private void assertKept(PlayerRiotAccount current, String riotId) {
		assertThat(current.getRiotId()).isEqualTo(riotId);
		assertThat(current.getPuuid()).isEqualTo("puuid-" + riotId);
		verify(playerRiotAccountRepository, never()).saveAndFlush(any());
	}

	private void assertSaved(PlayerRiotAccount current, String riotId) {
		assertThat(current.getRiotId()).isEqualTo(riotId);
		assertThat(current.getPuuid()).isEqualTo("puuid-" + riotId);
		verify(playerRiotAccountRepository).saveAndFlush(current);
	}

	private static final class NoOpTransactionManager implements PlatformTransactionManager {

		@Override
		public TransactionStatus getTransaction(TransactionDefinition definition) {
			return new SimpleTransactionStatus();
		}

		@Override
		public void commit(TransactionStatus status) {
		}

		@Override
		public void rollback(TransactionStatus status) {
		}
	}
}
