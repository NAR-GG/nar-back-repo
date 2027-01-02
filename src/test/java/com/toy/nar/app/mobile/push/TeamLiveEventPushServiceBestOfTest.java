package com.toy.nar.app.mobile.push;

import com.toy.nar.domain.participant.entity.Team;
import com.toy.nar.domain.participant.entity.TeamExternalIdentity;
import com.toy.nar.common.i18n.AppLanguage;
import com.toy.nar.common.i18n.LocalizedText;
import java.util.Map;
import com.toy.nar.app.lolesports.NaverEsportsScoreClient;
import com.toy.nar.app.lolesports.WorldsService;
import com.toy.nar.app.lolesports.repository.LeagueMatch;
import com.toy.nar.app.lolesports.repository.LeagueMatchRepository;
import com.toy.nar.app.mobile.notification.MemberNotificationService;
import com.toy.nar.domain.member.entity.Member;
import com.toy.nar.domain.member.entity.MemberDevice;
import com.toy.nar.domain.member.repository.MemberDeviceRepository;
import com.toy.nar.domain.member.repository.MemberTeamEventPushDeliveryRepository;
import com.toy.nar.domain.participant.repository.TeamExternalIdentityRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * 세트 이벤트 푸시의 bestOf 반영 검증.
 * Bo1(KeSPA Cup 그룹 스테이지 전체)은 세트 개념이 없어 "1세트 종료" 가 아니라 "경기 종료" 여야 하고,
 * payload 의 bestOf·스코어로 앱이 마지막 세트를 판정한다.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class TeamLiveEventPushServiceBestOfTest {

	@Mock
	private MemberDeviceRepository deviceRepository;
	@Mock
	private MemberTeamEventPushDeliveryRepository deliveryRepository;
	@Mock
	private TeamExternalIdentityRepository teamExternalIdentityRepository;
	@Mock
	private LeagueMatchRepository leagueMatchRepository;
	@Mock
	private MobilePushGateway pushGateway;
	@Mock
	private MemberNotificationService notificationService;
	@Mock
	private WorldsService worldsService;
	@Mock
	private NaverEsportsScoreClient naverEsportsScoreClient;
	@Mock
	private QuietAwarePushSender quietAwarePushSender;

	private TeamLiveEventPushService service;

	@BeforeEach
	void setUp() {
		service = new TeamLiveEventPushService(
				deviceRepository, deliveryRepository, teamExternalIdentityRepository,
				leagueMatchRepository, pushGateway, notificationService, worldsService,
				naverEsportsScoreClient, quietAwarePushSender,
				org.mockito.Mockito.mock(com.toy.nar.app.lolesports.LeagueMatchService.class));
		ReflectionTestUtils.setField(service, "fcmNotificationEnabled", true);
		ReflectionTestUtils.setField(service, "scoreRetryAttempts", 1);
		ReflectionTestUtils.setField(service, "scoreRetryDelayMs", 0L);

		Member member = Member.builder().build();
		ReflectionTestUtils.setField(member, "id", 1L);
		MemberDevice device = MemberDevice.builder()
				.member(member)
				.fcmToken("token-1")
				.platform(com.toy.nar.domain.member.entity.MobileDevicePlatform.IOS)
				.build();
		when(deviceRepository.findActiveDevicesBySubscribedMatchId(anyString(), anyString(), any()))
				.thenReturn(List.of(device));
		when(deliveryRepository.reserveAll(any(), anyString(), anyInt(), anyString(), anyLong()))
				.thenReturn(List.of(1L));
		when(pushGateway.isAvailable()).thenReturn(true);
		when(quietAwarePushSender.send(any(), any(), any()))
				.thenReturn(new QuietAwarePushSender.Outcome(new MobilePushResult(1, 0, List.of(), List.of("token-1")), List.of()));
	}

	private LeagueMatch match(Integer bestOf, int blueScore, int redScore) {
		return LeagueMatch.builder()
				.id("m1")
				.leagueName("KESPA")
				.blueTeamCode("BRO")
				.blueTeamName("OK저축은행 브리온")
				.redTeamCode("DNS")
				.redTeamName("DN SOOPers")
				.blueScore(blueScore)
				.redScore(redScore)
				.bestOf(bestOf)
				.matchDate(java.time.LocalDateTime.of(2026, 7, 20, 8, 15))
				.build();
	}

	private MobilePushMessage captureSentMessage() {
		ArgumentCaptor<MobilePushMessage> captor = ArgumentCaptor.forClass(MobilePushMessage.class);
		org.mockito.Mockito.verify(quietAwarePushSender).send(any(), captor.capture(), any());
		return captor.getValue();
	}

	@Test
	@DisplayName("Bo1 세트 종료는 '경기 종료' 로 표기한다")
	void bo1SetEndReadsAsMatchEnd() {
		when(leagueMatchRepository.findById("m1")).thenReturn(Optional.of(match(1, 1, 0)));

		service.notifyMatchEvent("SET_END", "m1", 1, null, null, "OK저축은행 브리온", "DN SOOPers");

		MobilePushMessage message = captureSentMessage();
		assertThat(message.title()).isEqualTo("OK저축은행 브리온 vs DN SOOPers 경기 종료");
		assertThat(message.body()).contains("경기 종료").doesNotContain("세트");
	}

	@Test
	@DisplayName("Bo3 세트 종료는 기존처럼 'N세트 종료' 로 표기한다")
	void bo3SetEndKeepsSetWording() {
		when(leagueMatchRepository.findById("m1")).thenReturn(Optional.of(match(3, 1, 1)));

		service.notifyMatchEvent("SET_END", "m1", 2, null, null, "OK저축은행 브리온", "DN SOOPers");

		assertThat(captureSentMessage().title()).isEqualTo("OK저축은행 브리온 vs DN SOOPers 2세트 종료");
	}

	@Test
	@DisplayName("payload 에 bestOf 와 스코어를 실어 앱이 마지막 세트를 판정할 수 있게 한다")
	void payloadCarriesBestOfAndScore() {
		when(leagueMatchRepository.findById("m1")).thenReturn(Optional.of(match(3, 1, 1)));

		service.notifyMatchEvent("SET_END", "m1", 2, null, null, "OK저축은행 브리온", "DN SOOPers");

		assertThat(captureSentMessage().data())
				.containsEntry("bestOf", "3")
				.containsEntry("blueScore", "1")
				.containsEntry("redScore", "1")
				.containsEntry("setNumber", "2");
	}

	@Test
	@DisplayName("bestOf 를 모르면 관련 키를 넣지 않고 기존 세트 문구를 유지한다")
	void unknownBestOfKeepsLegacyWording() {
		when(leagueMatchRepository.findById("m1")).thenReturn(Optional.of(match(null, 1, 1)));

		service.notifyMatchEvent("SET_END", "m1", 2, null, null, "OK저축은행 브리온", "DN SOOPers");

		MobilePushMessage message = captureSentMessage();
		assertThat(message.title()).isEqualTo("OK저축은행 브리온 vs DN SOOPers 2세트 종료");
		assertThat(message.data()).doesNotContainKey("bestOf");
	}

	@Test
	@DisplayName("SET_START 도 bestOf 를 payload 에 싣는다")
	void setStartCarriesBestOf() {
		when(leagueMatchRepository.findById("m1")).thenReturn(Optional.of(match(5, 2, 1)));

		service.notifyMatchEvent("SET_START", "m1", 4, null, null, "OK저축은행 브리온", "DN SOOPers");

		assertThat(captureSentMessage().data()).containsEntry("bestOf", "5");
	}

	@Test
	@DisplayName("세트 알림은 영어·베트남어 문구를 함께 싣는다")
	void carriesTranslations() {
		when(leagueMatchRepository.findById("m1")).thenReturn(Optional.of(match(3, 1, 1)));

		service.notifyMatchEvent("SET_END", "m1", 2, null, null, "BRO", "DNS");

		assertThat(captureSentMessage().translations()).isEqualTo(Map.of(
				AppLanguage.EN, new LocalizedText("BRO vs DNS Game 2 ended", "OK저축은행 브리온 1 vs 1 DN SOOPers · Game 2 ended"),
				AppLanguage.VI, new LocalizedText("BRO vs DNS: Ván 2 đã kết thúc",
						"OK저축은행 브리온 1 vs 1 DN SOOPers · Ván 2 đã kết thúc")));
	}

	@Test
	@DisplayName("Bo1 시작은 베트남어로 Trận đấu 로 표기한다")
	void bo1StartInVietnamese() {
		when(leagueMatchRepository.findById("m1")).thenReturn(Optional.of(match(1, 0, 0)));

		service.notifyMatchEvent("SET_START", "m1", 1, null, null, "BRO", "DNS");

		assertThat(captureSentMessage().translations()).isEqualTo(Map.of(
				AppLanguage.EN, new LocalizedText("BRO vs DNS Match started", "BRO vs DNS · Match started"),
				AppLanguage.VI, new LocalizedText("BRO vs DNS: Trận đấu đã bắt đầu", "BRO vs DNS · Trận đấu đã bắt đầu")));
	}

	/** 경기 예약 구독자를 비우고 T1 팀 구독자 한 명만 둔다. */
	private MobilePushMessage teamSubscriberStartMessage(int bestOf) {
		Team team = org.mockito.Mockito.mock(Team.class);
		when(team.getId()).thenReturn(10L);
		when(team.getCode()).thenReturn("T1");
		when(teamExternalIdentityRepository.findBySourceAndExternalTeamId(anyString(), org.mockito.ArgumentMatchers.eq("t1")))
				.thenReturn(Optional.of(TeamExternalIdentity.builder()
						.source("LOLESPORTS").externalTeamId("t1").team(team).build()));
		List<MemberDevice> subscribers = deviceRepository.findActiveDevicesBySubscribedMatchId("m1", "SET_START", null);
		when(deviceRepository.findActiveDevicesBySubscribedMatchId(anyString(), anyString(), any())).thenReturn(List.of());
		when(deviceRepository.findActiveDevicesBySubscribedTeamId(any(), anyString(), any())).thenReturn(subscribers);
		when(leagueMatchRepository.findById("m1")).thenReturn(Optional.of(match(bestOf, 0, 0)));

		service.notifyMatchEvent("SET_START", "m1", 1, "t1", null, "T1", "GEN");

		return captureSentMessage();
	}

	@Test
	@DisplayName("팀 구독자의 세트 시작 제목은 세트 번호 없이 팀명으로 표기한다")
	void teamSubscriberStartTitle() {
		MobilePushMessage message = teamSubscriberStartMessage(3);

		assertThat(message.title()).isEqualTo("T1 세트 시작");
		assertThat(message.body()).isEqualTo("T1 vs GEN · 1세트 시작");
		assertThat(message.translations()).isEqualTo(Map.of(
				AppLanguage.EN, new LocalizedText("T1 game started", "T1 vs GEN · Game 1 started"),
				AppLanguage.VI, new LocalizedText("T1: Ván đấu đã bắt đầu", "T1 vs GEN · Ván 1 đã bắt đầu")));
	}

	@Test
	@DisplayName("단판이면 팀 구독자의 시작 제목은 경기 시작으로 표기한다")
	void teamSubscriberBo1StartTitle() {
		MobilePushMessage message = teamSubscriberStartMessage(1);

		assertThat(message.title()).isEqualTo("T1 경기 시작");
		assertThat(message.body()).isEqualTo("T1 vs GEN · 경기 시작");
		assertThat(message.translations()).isEqualTo(Map.of(
				AppLanguage.EN, new LocalizedText("T1 match started", "T1 vs GEN · Match started"),
				AppLanguage.VI, new LocalizedText("T1: Trận đấu đã bắt đầu", "T1 vs GEN · Trận đấu đã bắt đầu")));
	}

	@Test
	@DisplayName("스포일러 방지용 세트 종료는 세 언어 문구와 data 어디에도 스코어가 없다")
	void spoilerFreeSetEndHasNoScoreAnywhere() {
		when(leagueMatchRepository.findById("m1")).thenReturn(Optional.of(match(3, 1, 1)));

		service.notifyMatchEvent("SET_END", "m1", 2, null, null, "BRO", "DNS");

		assertThat(captureSentMessage().spoilerFree()).isEqualTo(new MobilePushMessage(
				"BRO vs DNS 2세트 종료", "BRO vs DNS · 2세트 종료",
				Map.of("type", "SET_END", "matchId", "m1", "setNumber", "2", "bestOf", "3"),
				Map.of(AppLanguage.EN, new LocalizedText("BRO vs DNS Game 2 ended", "BRO vs DNS · Game 2 ended"),
						AppLanguage.VI, new LocalizedText("BRO vs DNS: Ván 2 đã kết thúc",
								"BRO vs DNS · Ván 2 đã kết thúc"))));
	}

	@Test
	@DisplayName("세트 시작은 문구가 같고 data 의 스코어만 빠진다")
	void spoilerFreeSetStartDropsScoreFromData() {
		when(leagueMatchRepository.findById("m1")).thenReturn(Optional.of(match(5, 2, 1)));

		service.notifyMatchEvent("SET_START", "m1", 4, null, null, "BRO", "DNS");

		MobilePushMessage message = captureSentMessage();
		assertThat(message.data()).containsEntry("blueScore", "2");
		assertThat(message.spoilerFree().data()).doesNotContainKeys("blueScore", "redScore").containsEntry("bestOf", "5");
		assertThat(message.spoilerFree().title()).isEqualTo(message.title());
		assertThat(message.spoilerFree().body()).isEqualTo(message.body());
	}

	@Test
	@DisplayName("1세트 시작처럼 스코어가 없으면 가릴 메시지도 없다")
	void noScoreMeansNoSpoilerFreeMessage() {
		assertThat(teamSubscriberStartMessage(3).spoilerFree()).isNull();
	}
}
