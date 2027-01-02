package com.toy.nar.app.mobile.push;

import com.toy.nar.common.i18n.AppLanguage;
import com.toy.nar.common.i18n.LocalizedText;
import com.toy.nar.app.mobile.notification.MemberNotificationService;
import com.toy.nar.domain.member.entity.Member;
import com.toy.nar.domain.member.entity.MemberDevice;
import com.toy.nar.domain.member.entity.MobileDevicePlatform;
import com.toy.nar.domain.member.repository.MemberDeviceRepository;
import com.toy.nar.domain.member.repository.PlayerSoloRankPushDeliveryRepository;
import com.toy.nar.domain.participant.entity.Player;
import com.toy.nar.domain.participant.repository.PlayerSoloRankCheerRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PlayerSoloRankPushServiceTest {

	@Mock
	private MemberDeviceRepository deviceRepository;

	@Mock
	private PlayerSoloRankPushDeliveryRepository deliveryRepository;

	@Mock
	private MobilePushGateway pushGateway;

	@Mock
	private MemberNotificationService notificationService;

	@Mock
	private QuietAwarePushSender quietAwarePushSender;

	@Mock
	private PlayerSoloRankCheerRepository cheerRepository;

	private PlayerSoloRankPushService service;

	@BeforeEach
	void setUp() {
		service = new PlayerSoloRankPushService(
				deviceRepository, deliveryRepository, pushGateway, notificationService, quietAwarePushSender,
				cheerRepository, null);
		when(pushGateway.isAvailable()).thenReturn(true);
	}

	@Test
	void sendsOncePerSubscribedMemberAndDeactivatesInvalidTokens() {
		Player player = player(10L, "Faker");
		MemberDevice first = device(1L, member(7L), "token-1");
		MemberDevice second = device(2L, member(8L), "token-2");

		when(deviceRepository.findActiveDevicesBySubscribedPlayerId(10L, "START"))
				.thenReturn(List.of(first, second));
		when(deliveryRepository.reserveAll(any(), eq(10L), eq("game-1"), eq("START"))).thenReturn(List.of(7L, 8L));
		when(quietAwarePushSender.send(any(), any(), any()))
				.thenReturn(new QuietAwarePushSender.Outcome(new MobilePushResult(1, 1, List.of("token-2"), List.of("token-1")), List.of()));

		service.notifySubscribers(player, "game-1", "아리", "ahri.png", "솔로 랭크", "https://www.op.gg/summoners/kr/Faker-KR1");

		verify(deliveryRepository).markSentAll(List.of(7L), 10L, "game-1", "START");
		verify(deliveryRepository).markFailedAll(List.of(8L), 10L, "game-1", "START", "FCM 전송 성공 기기가 없습니다.");
		verify(deviceRepository).deactivateByFcmTokenIn(List.of("token-2"));
	}

	@Test
	void 발송은_회원별_토큰맵으로_sender_에_위임한다() {
		Player player = player(10L, "Faker");
		MemberDevice first = device(1L, member(7L), "token-1");
		MemberDevice second = device(2L, member(8L), "token-2");

		when(deviceRepository.findActiveDevicesBySubscribedPlayerId(10L, "START"))
				.thenReturn(List.of(first, second));
		when(deliveryRepository.reserveAll(any(), eq(10L), eq("game-1"), eq("START"))).thenReturn(List.of(7L, 8L));
		when(quietAwarePushSender.send(any(), any(), any()))
				.thenReturn(new QuietAwarePushSender.Outcome(new MobilePushResult(2, 0, List.of(), List.of("token-1", "token-2")), List.of()));

		service.notifySubscribers(player, "game-1", "아리", "ahri.png", "솔로 랭크", "https://www.op.gg/summoners/kr/Faker-KR1");

		verify(quietAwarePushSender).send(
				Map.of(7L, List.of("token-1"), 8L, List.of("token-2")),
				new MobilePushMessage(
						"Faker 선수가 솔랭을 시작했어요",
						"아리로 솔로 랭크 플레이 중 · 응원을 보내 주세요!",
						Map.of(
								"type", "PLAYER_SOLO_RANK_STARTED",
								"eventType", "START",
								"playerId", "10",
								"playerName", "Faker",
								"gameId", "game-1",
								"championName", "아리",
								"queueType", "솔로 랭크",
								"deepLink", "nar://players/10",
								"championImageUrl", "ahri.png",
								"opggUrl", "https://www.op.gg/summoners/kr/Faker-KR1"),
						// 번역 기기용. 챔피언 번역명 표가 없으면(테스트는 null 주입) 받은 이름 그대로.
						Map.of(
								AppLanguage.EN, new LocalizedText(
										"Faker started a ranked game", "Playing 아리 · Send a cheer!"),
								AppLanguage.VI, new LocalizedText(
										"Faker đã bắt đầu một trận xếp hạng", "Đang chơi 아리 · Hãy gửi lời cổ vũ!"))),
				List.of());
	}

	@Test
	void 종료_알림은_data_에_eventType_승패_KDA_를_싣는다() {
		Player player = player(10L, "Faker");
		MemberDevice device = device(1L, member(7L), "token-1");

		when(deviceRepository.findActiveDevicesBySubscribedPlayerId(10L, "END")).thenReturn(List.of(device));
		when(deliveryRepository.reserveAll(any(), eq(10L), eq("game-1"), eq("END"))).thenReturn(List.of(7L));
		when(quietAwarePushSender.send(any(), any(), any()))
				.thenReturn(new QuietAwarePushSender.Outcome(
						new MobilePushResult(1, 0, List.of(), List.of("token-1")), List.of()));

		service.notifySubscribersPostGame(
				player, "game-1", "아리", "ahri.png", "아리로 승리 · 18/1/11", true, "18/1/11", 1694,
				"https://www.op.gg/summoners/kr/Faker-KR1");

		ArgumentCaptor<MobilePushMessage> captor = ArgumentCaptor.forClass(MobilePushMessage.class);
		verify(quietAwarePushSender).send(eq(Map.of(7L, List.of("token-1"))), captor.capture(), any());
		MobilePushMessage sent = captor.getValue();
		assertThat(sent.title()).isEqualTo("Faker 선수가 솔랭을 끝냈어요");
		assertThat(sent.body()).isEqualTo("아리로 승리 · 18/1/11");
		assertThat(sent.data())
				// data.type 은 딥링크 라우팅 키라 시작 알림과 같은 값을 유지한다.
				.containsEntry("type", "PLAYER_SOLO_RANK_STARTED")
				.containsEntry("eventType", "END")
				.containsEntry("win", "true")
				.containsEntry("kda", "18/1/11")
				// 초 단위로 싣는다 — "28분"으로 줄일지 "28:14"로 쓸지는 앱이 고른다.
				.containsEntry("gameDurationSeconds", "1694")
				.containsEntry("playerName", "Faker")
				.containsEntry("championName", "아리")
				.containsEntry("gameId", "game-1");
	}

	@Test
	void 종료_알림은_판_응원_합계를_문구와_data_에_싣는다() {
		Player player = player(10L, "Faker");
		when(deviceRepository.findActiveDevicesBySubscribedPlayerId(10L, "END"))
				.thenReturn(List.of(device(1L, member(7L), "token-1")));
		when(deliveryRepository.reserveAll(any(), eq(10L), eq("game-1"), eq("END"))).thenReturn(List.of(7L));
		when(quietAwarePushSender.send(any(), any(), any()))
				.thenReturn(new QuietAwarePushSender.Outcome(
						new MobilePushResult(1, 0, List.of(), List.of("token-1")), List.of()));
		when(cheerRepository.totals(List.of(10L), List.of("game-1")))
				.thenReturn(Map.of(new PlayerSoloRankCheerRepository.GameKey(10L, "game-1"), 1234L));

		service.notifySubscribersPostGame(
				player, "game-1", "아리", "ahri.png", "아리로 승리 · 18/1/11", true, "18/1/11", 1694, null);

		ArgumentCaptor<MobilePushMessage> captor = ArgumentCaptor.forClass(MobilePushMessage.class);
		verify(quietAwarePushSender).send(any(), captor.capture(), any());
		assertThat(captor.getValue().body()).isEqualTo("아리로 승리 · 18/1/11 · 응원 1,234개");
		assertThat(captor.getValue().translations().get(AppLanguage.EN).body())
				.isEqualTo("아리 Win · 18/1/11 · 28m · 1,234 cheers");
		assertThat(captor.getValue().translations().get(AppLanguage.VI)).isEqualTo(new LocalizedText(
				"Faker đã kết thúc trận xếp hạng", "아리 thắng · 18/1/11 · 28 phút · 1.234 lượt cổ vũ"));
		assertThat(captor.getValue().data()).containsEntry("cheerTotal", "1234");

		// 스포일러 방지용: 승패·KDA 만 빠지고 경기 시간·응원 합계는 남는다.
		MobilePushMessage spoilerFree = captor.getValue().spoilerFree();
		assertThat(spoilerFree.title()).isEqualTo(captor.getValue().title());
		assertThat(spoilerFree.body()).isEqualTo("아리 경기 종료 · 28분 · 응원 1,234개");
		assertThat(spoilerFree.translations().get(AppLanguage.EN).body())
				.isEqualTo("아리 game ended · 28m · 1,234 cheers");
		assertThat(spoilerFree.translations().get(AppLanguage.VI).body())
				.isEqualTo("아리 · trận đấu đã kết thúc · 28 phút · 1.234 lượt cổ vũ");
		assertThat(spoilerFree.data()).doesNotContainKeys("win", "kda")
				.containsEntry("eventType", "END").containsEntry("gameDurationSeconds", "1694");
	}

	@Test
	void 결과를_모르면_승패_KDA_경기시간_키를_빼고_보낸다() {
		Player player = player(10L, "Faker");
		MemberDevice device = device(1L, member(7L), "token-1");

		when(deviceRepository.findActiveDevicesBySubscribedPlayerId(10L, "END")).thenReturn(List.of(device));
		when(deliveryRepository.reserveAll(any(), eq(10L), eq("game-1"), eq("END"))).thenReturn(List.of(7L));
		when(quietAwarePushSender.send(any(), any(), any()))
				.thenReturn(new QuietAwarePushSender.Outcome(
						new MobilePushResult(1, 0, List.of(), List.of("token-1")), List.of()));

		service.notifySubscribersPostGame(
				player, "game-1", "아리", "ahri.png", "아리 경기 종료", null, null, null,
				"https://www.op.gg/summoners/kr/Faker-KR1");

		ArgumentCaptor<MobilePushMessage> captor = ArgumentCaptor.forClass(MobilePushMessage.class);
		verify(quietAwarePushSender).send(any(), captor.capture(), any());
		assertThat(captor.getValue().data())
				.containsEntry("eventType", "END")
				.doesNotContainKeys("win", "kda", "gameDurationSeconds");
		assertThat(captor.getValue().spoilerFree()).isNull();
	}

	@Test
	void skipsAlreadyReservedDelivery() {
		Player player = player(10L, "Faker");
		MemberDevice device = device(1L, member(7L), "token");
		when(deviceRepository.findActiveDevicesBySubscribedPlayerId(10L, "START")).thenReturn(List.of(device));
		when(deliveryRepository.reserveAll(any(), eq(10L), eq("game-1"), eq("START"))).thenReturn(List.of());

		service.notifySubscribers(player, "game-1", "아리", "ahri.png", "솔로 랭크", "https://www.op.gg/summoners/kr/Faker-KR1");

		verify(quietAwarePushSender, never()).send(any(), any(), any());
	}

	@Test
	void pushFailureDoesNotEscapeMonitorFlow() {
		Player player = player(10L, "Faker");
		MemberDevice device = device(1L, member(7L), "token");
		when(deviceRepository.findActiveDevicesBySubscribedPlayerId(10L, "START")).thenReturn(List.of(device));
		when(deliveryRepository.reserveAll(any(), eq(10L), eq("game-1"), eq("START"))).thenReturn(List.of(7L));
		when(quietAwarePushSender.send(any(), any(), any())).thenThrow(new IllegalStateException("firebase down"));

		assertThatCode(() -> service.notifySubscribers(player, "game-1", "아리", "ahri.png", "솔로 랭크", "https://www.op.gg/summoners/kr/Faker-KR1"))
				.doesNotThrowAnyException();
		verify(deliveryRepository).markFailedAll(List.of(7L), 10L, "game-1", "START", "firebase down");
	}

	private Member member(Long id) {
		Member member = Member.builder().name("member-" + id).tag("0000").email("test@example.com").build();
		ReflectionTestUtils.setField(member, "id", id);
		return member;
	}

	private Player player(Long id, String name) {
		Player player = Player.builder().name(name).imageUrl("faker.png").build();
		ReflectionTestUtils.setField(player, "id", id);
		return player;
	}

	private MemberDevice device(Long id, Member member, String token) {
		MemberDevice device = MemberDevice.builder()
				.member(member)
				.fcmToken(token)
				.platform(MobileDevicePlatform.ANDROID)
				.build();
		ReflectionTestUtils.setField(device, "id", id);
		return device;
	}

}
