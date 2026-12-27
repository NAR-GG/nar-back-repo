package com.toy.nar.app.participant.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Spy;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.toy.nar.api.admin.BackofficeController;
import com.toy.nar.app.riot.PlayerRiotAccountSyncService;
import com.toy.nar.app.riot.RiotApiException;
import com.toy.nar.domain.participant.entity.Player;
import com.toy.nar.domain.participant.entity.PlayerRiotAccountChangeSource;
import com.toy.nar.domain.participant.entity.Team;
import com.toy.nar.domain.participant.repository.PlayerRepository;
import com.toy.nar.domain.participant.repository.TeamRepository;

@ExtendWith(MockitoExtension.class)
class PlayerAdminServiceTest {

	@Mock
	private PlayerRepository playerRepository;
	@Mock
	private TeamRepository teamRepository;
	@Mock
	private ObjectMapper objectMapper;
	@Mock
	private PlayerRiotAccountSyncService playerRiotAccountSyncService;
	// cloud name 이 비어 있어 원본 URL 을 그대로 통과시킨다 — 기존 기대값을 그대로 둘 수 있다.
	@Spy
	private com.toy.nar.app.image.ImageCdn imageCdn =
			new com.toy.nar.app.image.ImageCdn(new com.toy.nar.config.CloudinaryProperties());
	@InjectMocks
	private PlayerAdminService playerAdminService;

	@Test
	@DisplayName("LCK 출전 이력이 없어도 소속팀을 지정할 수 있다(신규 영입·승격) — 출전 기록을 조회하지 않는다")
	void assignsTeamWithoutLckParticipation() {
		Player rookie = Player.builder().name("Haetae").build();
		Team krx = Team.builder().name("Kiwoom Drx").code("KRX").build();
		when(playerRepository.findWithCurrentTeamById(1L)).thenReturn(Optional.of(rookie));
		when(teamRepository.findById(9L)).thenReturn(Optional.of(krx));

		Player updated = playerAdminService.update(1L, null, null, 9L, null, null, null);

		assertThat(updated.getCurrentTeam()).isSameAs(krx);
	}

	@Test
	@DisplayName("clearCurrentTeam=true 면 소속을 비운다(FA·은퇴·코치 전향)")
	void clearsCurrentTeam() {
		Player player = Player.builder().name("Lehends").build();
		player.changeCurrentTeam(Team.builder().name("Nongshim Redforce").code("NS").build());
		when(playerRepository.findWithCurrentTeamById(1L)).thenReturn(Optional.of(player));

		Player updated = playerAdminService.update(1L, null, null, null, true, null, null);

		assertThat(updated.getCurrentTeam()).isNull();
		verify(teamRepository, never()).findById(any());
	}

	@Test
	@DisplayName("소속 해제와 팀 지정을 함께 보내면 IllegalArgumentException, 아무것도 안 바꾼다")
	void rejectsClearWithTeam() {
		assertThatThrownBy(() -> playerAdminService.update(1L, null, null, 2L, true, null, null))
				.isInstanceOf(IllegalArgumentException.class);
		verify(playerRepository, never()).findWithCurrentTeamById(any());
	}

	@Test
	@DisplayName("이미지 수정 시 잠금, 팀 변경 시 currentTeam 교체")
	void updatesImageAndTeam() {
		Player player = Player.builder().name("Faker").build();
		Team team = Team.builder().name("Gen.G").build();
		when(playerRepository.findWithCurrentTeamById(1L)).thenReturn(Optional.of(player));
		when(teamRepository.findById(2L)).thenReturn(Optional.of(team));

		Player updated = playerAdminService.update(1L, "manual.png", null, 2L, null, null, null);

		assertThat(updated.getImageUrl()).isEqualTo("manual.png");
		assertThat(updated.isImageLocked()).isTrue();
		assertThat(updated.getCurrentTeam()).isEqualTo(team);
	}

	@Test
	@DisplayName("unlockImage=true면 잠금 해제(이미지 값은 유지)")
	void unlocksImage() {
		Player player = Player.builder().name("Faker").build();
		player.overrideImage("manual.png");
		when(playerRepository.findWithCurrentTeamById(1L)).thenReturn(Optional.of(player));

		Player updated = playerAdminService.update(1L, null, true, null, null, null, null);

		assertThat(updated.isImageLocked()).isFalse();
		assertThat(updated.getImageUrl()).isEqualTo("manual.png");
	}

	@Test
	@DisplayName("gameAccounts 수정 시 JSON 직렬화·잠금, riotId 형식(#) 검증")
	void updatesGameAccounts() throws Exception {
		Player player = Player.builder().name("Faker").build();
		when(playerRepository.findWithCurrentTeamById(1L)).thenReturn(Optional.of(player));
		when(objectMapper.writeValueAsString(any()))
				.thenReturn("[{\"region\":\"KR\",\"riotId\":\"Hide on bush#KR1\",\"tier\":null}]");

		Player updated = playerAdminService.update(1L, null, null, null, null, null,
				List.of(new BackofficeController.GameAccountEntry("KR", "Hide on bush#KR1", null)));

		assertThat(updated.getGameAccounts()).contains("Hide on bush#KR1");
		assertThat(updated.isGameAccountsLocked()).isTrue();
		verify(playerRiotAccountSyncService).syncPlayerAccountNow(player);
	}

	@Test
	@DisplayName("riotId에 #이 없으면 IllegalArgumentException")
	void rejectsInvalidRiotId() {
		Player player = Player.builder().name("Faker").build();
		when(playerRepository.findWithCurrentTeamById(1L)).thenReturn(Optional.of(player));

		assertThatThrownBy(() -> playerAdminService.update(1L, null, null, null, null, null,
				List.of(new BackofficeController.GameAccountEntry("KR", "NoTagLine", null))))
				.isInstanceOf(IllegalArgumentException.class);
	}

	@Test
	@DisplayName("gameAccounts 수정 시 syncPlayerAccountNow 호출됨")
	void callsSyncOnGameAccountsUpdate() throws Exception {
		Player player = Player.builder().name("Faker").build();
		when(playerRepository.findWithCurrentTeamById(1L)).thenReturn(Optional.of(player));
		when(objectMapper.writeValueAsString(any()))
				.thenReturn("[{\"region\":\"KR\",\"riotId\":\"Hide on bush#KR1\",\"tier\":null}]");

		playerAdminService.update(1L, null, null, null, null, null,
				List.of(new BackofficeController.GameAccountEntry("KR", "Hide on bush#KR1", null)));

		verify(playerRiotAccountSyncService).syncPlayerAccountNow(player);
	}

	@Test
	@DisplayName("syncPlayerAccountNow가 RiotApiException 던지면 update가 그대로 전파")
	void propagatesRiotApiException() throws Exception {
		Player player = Player.builder().name("Faker").build();
		when(playerRepository.findWithCurrentTeamById(1L)).thenReturn(Optional.of(player));
		when(objectMapper.writeValueAsString(any()))
				.thenReturn("[{\"region\":\"KR\",\"riotId\":\"Ghost#KR1\",\"tier\":null}]");
		doThrow(new RiotApiException("계정 없음", 404))
				.when(playerRiotAccountSyncService).syncPlayerAccountNow(any());

		assertThatThrownBy(() -> playerAdminService.update(1L, null, null, null, null, null,
				List.of(new BackofficeController.GameAccountEntry("KR", "Ghost#KR1", null))))
				.isInstanceOf(RiotApiException.class);
	}

	@Test
	@DisplayName("unlockGameAccounts=true 경로에서는 syncPlayerAccountNow 호출 안 됨")
	void doesNotSyncOnUnlock() throws Exception {
		Player player = Player.builder().name("Faker").build();
		player.overrideGameAccounts("[{\"region\":\"KR\",\"riotId\":\"Hide on bush#KR1\"}]");
		when(playerRepository.findWithCurrentTeamById(1L)).thenReturn(Optional.of(player));

		playerAdminService.update(1L, null, null, null, null, true, null);

		verify(playerRiotAccountSyncService, never()).syncPlayerAccountNow(any());
	}

	@Test
	@DisplayName("솔랭 전용 선수 생성: Player 저장 + 계정 해석 호출")
	void createsSoloRankPlayer() throws Exception {
		when(playerRepository.findByName("Deft")).thenReturn(java.util.Optional.empty());
		when(playerRepository.save(any(Player.class))).thenAnswer(inv -> inv.getArgument(0));
		when(objectMapper.writeValueAsString(any()))
				.thenReturn("[{\"region\":\"KR\",\"riotId\":\"Deft#8366\",\"tier\":null}]");

		Player created = playerAdminService.createSoloRankPlayer("Deft", null, "Deft#8366", null);

		assertThat(created.getName()).isEqualTo("Deft");
		assertThat(created.getGameAccounts()).contains("Deft#8366");
		assertThat(created.isGameAccountsLocked()).isTrue();
		verify(playerRiotAccountSyncService).resolveAndSaveInCurrentTransaction(created, "Deft#8366", "KR",
				PlayerRiotAccountChangeSource.ADMIN_CREATE);
	}

	@Test
	@DisplayName("attach: 기존 선수에 계정 부착(EUW→EUW1)")
	void attachesSoloRankAccountToExistingPlayer() throws Exception {
		Player player = Player.builder().name("Way").build();
		when(playerRepository.findWithCurrentTeamById(554L)).thenReturn(Optional.of(player));
		when(objectMapper.writeValueAsString(any()))
				.thenReturn("[{\"region\":\"EUW\",\"riotId\":\"gromp#1508\",\"tier\":null}]");

		Player result = playerAdminService.attachSoloRankAccount(554L, "gromp#1508", "EUW", "https://cdn/x.png");

		assertThat(result.getGameAccounts()).contains("gromp#1508");
		assertThat(result.getImageUrl()).isEqualTo("https://cdn/x.png");
		verify(playerRiotAccountSyncService).resolveAndSaveInCurrentTransaction(player, "gromp#1508", "EUW1",
				PlayerRiotAccountChangeSource.ADMIN_REPLACE);
	}

	@Test
	@DisplayName("attach: riotId 형식 오류면 IllegalArgumentException, 계정해석 안 함")
	void attachRejectsInvalidRiotId() {
		Player player = Player.builder().name("Way").build();
		when(playerRepository.findWithCurrentTeamById(554L)).thenReturn(Optional.of(player));

		assertThatThrownBy(() -> playerAdminService.attachSoloRankAccount(554L, "noHash", "EUW", null))
				.isInstanceOf(IllegalArgumentException.class);
		verify(playerRiotAccountSyncService, never()).resolveAndSaveInCurrentTransaction(any(), any(), any(), any());
	}

	@Test
	@DisplayName("중복 이름이면 IllegalStateException")
	void rejectsDuplicateName() {
		when(playerRepository.findByName("Deft")).thenReturn(java.util.Optional.of(new Player("Deft", null)));

		assertThatThrownBy(() -> playerAdminService.createSoloRankPlayer("Deft", null, "Deft#8366", null))
				.isInstanceOf(IllegalStateException.class);
		verify(playerRepository, never()).save(any());
	}

	@Test
	@DisplayName("riotId 형식 오류면 IllegalArgumentException")
	void rejectsInvalidSoloRankRiotId() {
		assertThatThrownBy(() -> playerAdminService.createSoloRankPlayer("Deft", null, "NoHashTag", null))
				.isInstanceOf(IllegalArgumentException.class);
		verify(playerRiotAccountSyncService, never()).resolveAndSaveInCurrentTransaction(any(), any(), any(), any());
	}

	@Test
	@DisplayName("뒤 공백 포함 이름이 trim 후 기존 선수명과 충돌하면 IllegalStateException")
	void rejectsDuplicateNameWithTrailingSpace() {
		// "Deft " 입력 → trim 후 "Deft" 로 중복 검사 → 기존 선수 존재 → IllegalStateException
		when(playerRepository.findByName("Deft")).thenReturn(java.util.Optional.of(new Player("Deft", null)));

		assertThatThrownBy(() -> playerAdminService.createSoloRankPlayer("Deft ", null, "Deft#8366", null))
				.isInstanceOf(IllegalStateException.class)
				.hasMessageContaining("Deft");
		verify(playerRepository, never()).save(any());
	}
}
