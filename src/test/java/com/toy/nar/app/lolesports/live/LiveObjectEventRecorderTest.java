package com.toy.nar.app.lolesports.live;

import com.toy.nar.common.i18n.AppLanguage;
import com.toy.nar.common.i18n.LocalizedText;
import java.util.Map;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.toy.nar.app.data.source.NotificationService;
import com.toy.nar.app.lolesports.live.entity.LiveGameObjectEvent;
import com.toy.nar.app.lolesports.live.repository.LiveGameObjectEventRepository;
import com.toy.nar.app.mobile.push.MobilePushMessage;
import com.toy.nar.app.mobile.push.TeamLiveEventPushService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionOperations;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LiveObjectEventRecorderTest {

	private final LiveGameObjectEventRepository objectEventRepository = mock(LiveGameObjectEventRepository.class);
	private final com.toy.nar.app.lolesports.LeagueConfigService leagueConfigService =
			mock(com.toy.nar.app.lolesports.LeagueConfigService.class);
	private final LiveObjectEventRecorder recorder = new LiveObjectEventRecorder(
			objectEventRepository, mock(NotificationService.class), mock(TeamLiveEventPushService.class),
			leagueConfigService,
				TransactionOperations.withoutTransaction());
	private final ObjectMapper objectMapper = new ObjectMapper();

	@Test
	void killPushShowsWindowSideTeamsWhenSidesSwapBetweenSets() throws Exception {
		TeamLiveEventPushService pushService = mock(TeamLiveEventPushService.class);
		when(pushService.isEnabled()).thenReturn(true);
		LiveObjectEventRecorder swapRecorder = new LiveObjectEventRecorder(
				objectEventRepository, mock(NotificationService.class), pushService, leagueConfigService,
				TransactionOperations.withoutTransaction());
		when(leagueConfigService.isNotificationEnabled("LCK")).thenReturn(true);
		when(objectEventRepository.existsByGameIdAndTeamSideAndEventTypeAndEventOrder(any(), any(), any(), any()))
				.thenReturn(false);
		when(objectEventRepository.save(any(LiveGameObjectEvent.class))).thenAnswer(invocation -> {
			LiveGameObjectEvent saved = invocation.getArgument(0);
			ReflectionTestUtils.setField(saved, "id", 42L);
			return saved;
		});

		// 매치 기준 Blue=HLE, Red=BLG. 이번 세트는 진영이 스왑되어 window 기준 Blue=BLG, Red=HLE.
		ActiveLiveGame game = new ActiveLiveGame("game-2", "match-2", "LCK",
				"Hanwha Life Esports", "BILIBILI GAMING",
				LocalDateTime.now(ZoneOffset.UTC), 0,
				4, "team-hle", "team-blg");
		JsonNode window = objectMapper.readTree("""
				{
				  "gameMetadata": {
				    "blueTeamMetadata": {
				      "esportsTeamId": "team-blg",
				      "participantMetadata": [
				        { "participantId": 1, "summonerName": "ON", "championId": "Alistar" }
				      ]
				    },
				    "redTeamMetadata": {
				      "esportsTeamId": "team-hle",
				      "participantMetadata": [
				        { "participantId": 6, "summonerName": "Zeus", "championId": "Rumble" }
				      ]
				    }
				  },
				  "frames": [
				    {
				      "rfc460Timestamp": "2026-07-09T11:20:00.000Z",
				      "blueTeam": { "totalKills": 0, "dragons": [],
				        "participants": [ { "participantId": 1, "kills": 0, "deaths": 0 } ] },
				      "redTeam": { "totalKills": 1, "dragons": [],
				        "participants": [ { "participantId": 6, "kills": 1, "deaths": 0 } ] }
				    },
				    {
				      "rfc460Timestamp": "2026-07-09T11:20:10.000Z",
				      "blueTeam": { "totalKills": 1, "dragons": [],
				        "participants": [ { "participantId": 1, "kills": 1, "deaths": 0 } ] },
				      "redTeam": { "totalKills": 1, "dragons": [],
				        "participants": [ { "participantId": 6, "kills": 1, "deaths": 1 } ] }
				    }
				  ]
				}
				""");

		swapRecorder.record(game, window);

		// 킬러 ON 은 window 기준 Blue=BLG 소속 → 구독 대상 팀은 team-blg.
		// 문구는 선수명(summonerName)만 쓴다 — 태그가 이미 포함되고 정식 팀명을 붙이면 중복돼 보인다.
		ArgumentCaptor<String> title = ArgumentCaptor.forClass(String.class);
		@SuppressWarnings("unchecked")
		ArgumentCaptor<Map<AppLanguage, LocalizedText>> translations = ArgumentCaptor.forClass(Map.class);
		verify(pushService).notifyLiveEvent(
				eq("match-2"), eq(4), anyLong(), eq("team-blg"), eq("KILL"), title.capture(), any(), translations.capture(), any());
		assertThat(title.getValue()).isEqualTo("ON님이 Zeus님을 처치했습니다");
		assertThat(translations.getValue()).isEqualTo(Map.of(
				AppLanguage.EN, new LocalizedText("ON slew Zeus", "Kills BILIBILI GAMING 1 vs 1 Hanwha Life Esports · Game 4"),
				AppLanguage.VI, new LocalizedText("ON đã hạ gục Zeus",
						"Mạng hạ gục: BILIBILI GAMING 1 vs 1 Hanwha Life Esports · Ván 4")));
	}

	@Test
	void replayingSameWindowDoesNotSaveDuplicateObjectEvents() throws Exception {
		when(objectEventRepository.existsByGameIdAndTeamSideAndEventTypeAndEventOrder(any(), any(), any(), any()))
				.thenReturn(false);
		ActiveLiveGame game = new ActiveLiveGame("game-1", "match-1", "LCK", "KT", "HLE",
				LocalDateTime.now(ZoneOffset.UTC), 0);
		JsonNode window = objectMapper.readTree("""
				{
				  "frames": [
				    {
				      "rfc460Timestamp": "2026-05-17T08:18:00.000Z",
				      "blueTeam": { "towers": 0, "barons": 0, "inhibitors": 0, "dragons": [] },
				      "redTeam": { "towers": 0, "barons": 0, "inhibitors": 0, "dragons": [] }
				    },
				    {
				      "rfc460Timestamp": "2026-05-17T08:18:10.000Z",
				      "blueTeam": { "towers": 1, "barons": 0, "inhibitors": 0, "dragons": ["mountain"] },
				      "redTeam": { "towers": 0, "barons": 0, "inhibitors": 0, "dragons": [] }
				    }
				  ]
				}
				""");

		recorder.record(game, window);
		recorder.record(game, window);

		verify(objectEventRepository, times(2)).save(any(LiveGameObjectEvent.class));
	}

	@Test
	void pushIsSentAfterTransactionCommits() throws Exception {
		// FCM 왕복 동안 DB 커넥션을 쥐지 않도록, 발송은 저장 트랜잭션이 끝난 뒤에 나가야 한다.
		AtomicBoolean inTransaction = new AtomicBoolean();
		TransactionOperations tx =
				new TransactionOperations() {
					@Override
					public <T> T execute(TransactionCallback<T> action) {
						inTransaction.set(true);
						try {
							return action.doInTransaction(
									new SimpleTransactionStatus());
						} finally {
							inTransaction.set(false);
						}
					}
				};
		List<Boolean> sentInTransaction = new ArrayList<>();
		TeamLiveEventPushService pushService = mock(TeamLiveEventPushService.class);
		when(pushService.isEnabled()).thenReturn(true);
		doAnswer(invocation -> sentInTransaction.add(inTransaction.get()))
				.when(pushService).notifyLiveEvent(any(), anyInt(), anyLong(),
						any(), any(), any(), any(), any(), any());
		LiveObjectEventRecorder txRecorder = new LiveObjectEventRecorder(
				objectEventRepository, mock(NotificationService.class), pushService, leagueConfigService, tx);
		when(leagueConfigService.isNotificationEnabled("LCK")).thenReturn(true);
		when(objectEventRepository.save(any(LiveGameObjectEvent.class))).thenAnswer(invocation -> {
			LiveGameObjectEvent saved = invocation.getArgument(0);
			ReflectionTestUtils.setField(saved, "id", 7L);
			return saved;
		});
		ActiveLiveGame game = new ActiveLiveGame("game-3", "match-3", "LCK", "KT", "HLE",
				LocalDateTime.now(ZoneOffset.UTC), 0, 1, "team-kt", "team-hle");
		JsonNode window = objectMapper.readTree("""
				{
				  "gameMetadata": {
				    "blueTeamMetadata": { "esportsTeamId": "team-kt" },
				    "redTeamMetadata": { "esportsTeamId": "team-hle" }
				  },
				  "frames": [
				    {
				      "rfc460Timestamp": "2026-07-09T11:20:00.000Z",
				      "blueTeam": { "towers": 0, "dragons": [] },
				      "redTeam": { "towers": 0, "dragons": [] }
				    },
				    {
				      "rfc460Timestamp": "2026-07-09T11:20:10.000Z",
				      "blueTeam": { "towers": 1, "dragons": [] },
				      "redTeam": { "towers": 0, "dragons": [] }
				    }
				  ]
				}
				""");

		txRecorder.record(game, window);

		assertThat(sentInTransaction).containsExactly(false);
		verify(pushService).notifyLiveEvent(
				"match-3", 1, 7L, "team-kt", "TOWER", "KT 1번째 포탑 파괴", "KT 포탑 1 vs 0 HLE · 1세트", Map.of(
						AppLanguage.EN, new LocalizedText("KT took their 1st tower", "KT Towers 1 vs 0 HLE · Game 1"),
						AppLanguage.VI, new LocalizedText("KT đã phá hủy trụ đầu tiên", "Trụ: KT 1 vs 0 HLE · Ván 1")),
				new MobilePushMessage("KT 포탑 파괴", "KT vs HLE · 1세트", Map.of(), Map.of(
						AppLanguage.EN, new LocalizedText("KT took a tower", "KT vs HLE · Game 1"),
						AppLanguage.VI, new LocalizedText("KT đã phá hủy một trụ", "KT vs HLE · Ván 1"))));
	}

	private record Sent(String title, String body, LocalizedText en, LocalizedText vi) {
	}

	/** {@link #sentTexts} 로 나간 푸시의 스포일러 방지용 문구(순서 동일). */
	private final List<MobilePushMessage> spoilerFree = new ArrayList<>();

	/** T1(Blue) vs GEN(Red) 3세트. 10초 간격 프레임을 넣고 나간 푸시 문구를 순서대로 돌려준다. */
	private List<Sent> sentTexts(String... frames) throws Exception {
		TeamLiveEventPushService pushService = mock(TeamLiveEventPushService.class);
		when(pushService.isEnabled()).thenReturn(true);
		when(leagueConfigService.isNotificationEnabled("LCK")).thenReturn(true);
		when(objectEventRepository.save(any(LiveGameObjectEvent.class))).thenAnswer(invocation -> {
			LiveGameObjectEvent saved = invocation.getArgument(0);
			ReflectionTestUtils.setField(saved, "id", 1L);
			return saved;
		});
		List<Sent> sent = new ArrayList<>();
		doAnswer(invocation -> {
			Map<AppLanguage, LocalizedText> translations = invocation.getArgument(7);
			spoilerFree.add(invocation.getArgument(8));
			return sent.add(new Sent(invocation.getArgument(5), invocation.getArgument(6),
					translations.get(AppLanguage.EN), translations.get(AppLanguage.VI)));
		}).when(pushService).notifyLiveEvent(any(), anyInt(), anyLong(), any(), any(), any(), any(), any(), any());
		List<String> stamped = new ArrayList<>();
		for (int i = 0; i < frames.length; i++) {
			stamped.add("{\"rfc460Timestamp\":\"2026-07-09T11:%02d:%02d.000Z\",%s}".formatted(i / 6, i % 6 * 10, frames[i]));
		}
		JsonNode window = objectMapper.readTree("""
				{"gameMetadata":{
				  "blueTeamMetadata":{"esportsTeamId":"t1","participantMetadata":[
				    {"participantId":1,"summonerName":"T1 Faker","championId":"Ahri"}]},
				  "redTeamMetadata":{"esportsTeamId":"gen","participantMetadata":[
				    {"participantId":6,"summonerName":"GEN Chovy","championId":"Azir"}]}},
				 "frames":[%s]}""".formatted(String.join(",", stamped)));

		new LiveObjectEventRecorder(objectEventRepository, mock(NotificationService.class), pushService,
				leagueConfigService, TransactionOperations.withoutTransaction())
				.record(new ActiveLiveGame("game-text", "match-text", "LCK", "T1", "GEN",
						LocalDateTime.now(ZoneOffset.UTC), 0, 3, "t1", "gen"), window);
		return sent;
	}

	@Test
	void 용_종류별_문구() throws Exception {
		List<String> types = List.of("cloud", "ocean", "mountain", "infernal", "hextech", "chemtech", "elder", "unknown");
		String[] frames = new String[types.size() + 1];
		for (int i = 0; i <= types.size(); i++) {
			String dragons = types.subList(0, i).stream().map(type -> "\"" + type + "\"")
					.collect(java.util.stream.Collectors.joining(","));
			frames[i] = "\"blueTeam\":{\"dragons\":[" + dragons + "]},\"redTeam\":{\"dragons\":[\"cloud\"]}";
		}

		List<Sent> sent = sentTexts(frames);

		assertThat(sent).extracting(Sent::title).containsExactly(
				"T1 바람용 처치", "T1 바다용 처치", "T1 대지용 처치", "T1 화염용 처치",
				"T1 마공학용 처치", "T1 화학공학용 처치", "T1 장로용 처치", "T1 드래곤 처치");
		assertThat(sent).extracting(each -> each.en().title()).containsExactly(
				"T1 slew the Cloud Drake", "T1 slew the Ocean Drake", "T1 slew the Mountain Drake",
				"T1 slew the Infernal Drake", "T1 slew the Hextech Drake", "T1 slew the Chemtech Drake",
				"T1 slew the Elder Dragon", "T1 slew the Dragon");
		assertThat(sent).extracting(each -> each.vi().title()).containsExactly(
				"T1 đã hạ gục Rồng Gió", "T1 đã hạ gục Rồng Nước", "T1 đã hạ gục Rồng Đất",
				"T1 đã hạ gục Rồng Lửa", "T1 đã hạ gục Rồng Hextech", "T1 đã hạ gục Rồng Hóa Kỹ",
				"T1 đã hạ gục Rồng Ngàn Tuổi", "T1 đã hạ gục Rồng");
		assertThat(sent.get(1).body()).isEqualTo("T1 2용 vs 1용 GEN · 3세트");
		assertThat(sent.get(1).en().body()).isEqualTo("T1 Dragons 2 vs 1 GEN · Game 3");
		assertThat(sent.get(1).vi().body()).isEqualTo("Rồng: T1 2 vs 1 GEN · Ván 3");
		assertThat(spoilerFree).extracting(MobilePushMessage::title)
				.containsExactlyElementsOf(sent.stream().map(Sent::title).toList());
		assertThat(spoilerFree).extracting(MobilePushMessage::body).containsOnly("T1 vs GEN · 3세트");
	}

	@Test
	void 바론과_억제기_문구() throws Exception {
		assertThat(sentTexts(
				"\"blueTeam\":{},\"redTeam\":{}",
				"\"blueTeam\":{\"barons\":1},\"redTeam\":{}",
				"\"blueTeam\":{\"barons\":1,\"inhibitors\":1},\"redTeam\":{}")).containsExactly(
				new Sent("T1 바론 처치", "T1 바론 1 vs 0 GEN · 3세트",
						new LocalizedText("T1 slew Baron", "T1 Barons 1 vs 0 GEN · Game 3"),
						new LocalizedText("T1 đã hạ gục Baron", "Baron: T1 1 vs 0 GEN · Ván 3")),
				new Sent("T1 억제기 파괴", "T1 억제기 1 vs 0 GEN · 3세트",
						new LocalizedText("T1 destroyed an inhibitor", "T1 Inhibitors 1 vs 0 GEN · Game 3"),
						new LocalizedText("T1 đã phá hủy nhà lính", "Nhà lính: T1 1 vs 0 GEN · Ván 3")));
	}

	@Test
	void 선취점과_킬러를_모르는_킬_문구() throws Exception {
		assertThat(sentTexts(
				"\"blueTeam\":{\"totalKills\":0,\"participants\":[{\"participantId\":1,\"kills\":0,\"deaths\":0}]},"
						+ "\"redTeam\":{\"totalKills\":0,\"participants\":[{\"participantId\":6,\"kills\":0,\"deaths\":0}]}",
				"\"blueTeam\":{\"totalKills\":1,\"participants\":[{\"participantId\":1,\"kills\":1,\"deaths\":0}]},"
						+ "\"redTeam\":{\"totalKills\":0,\"participants\":[{\"participantId\":6,\"kills\":0,\"deaths\":1}]}",
				// 참가자 증가분이 없어 킬러를 모르는 킬.
				"\"blueTeam\":{\"totalKills\":2,\"participants\":[{\"participantId\":1,\"kills\":1,\"deaths\":0}]},"
						+ "\"redTeam\":{\"totalKills\":0,\"participants\":[{\"participantId\":6,\"kills\":0,\"deaths\":1}]}"))
				.containsExactly(
						new Sent("T1 Faker 선취점 달성", "T1 Faker님이 GEN Chovy님을 처치했습니다 · 3세트",
								new LocalizedText("T1 Faker drew First Blood", "T1 Faker slew GEN Chovy · Game 3"),
								new LocalizedText("T1 Faker giành Chiến Công Đầu",
										"T1 Faker đã hạ gục GEN Chovy · Ván 3")),
						new Sent("T1 2킬 달성", "T1 2 Kill vs 0 Kill GEN · 3세트",
								new LocalizedText("T1 2 kills", "Kills T1 2 vs 0 GEN · Game 3"),
								new LocalizedText("T1 đạt 2 mạng", "Mạng hạ gục: T1 2 vs 0 GEN · Ván 3")));
		assertThat(spoilerFree).containsExactly(
				new MobilePushMessage("T1 Faker 선취점 달성", "T1 vs GEN · 3세트", Map.of(), Map.of(
						AppLanguage.EN, new LocalizedText("T1 Faker drew First Blood", "T1 vs GEN · Game 3"),
						AppLanguage.VI, new LocalizedText("T1 Faker giành Chiến Công Đầu", "T1 vs GEN · Ván 3"))),
				new MobilePushMessage("T1 킬 획득", "T1 vs GEN · 3세트", Map.of(), Map.of(
						AppLanguage.EN, new LocalizedText("T1 got a kill", "T1 vs GEN · Game 3"),
						AppLanguage.VI, new LocalizedText("T1 đã hạ gục đối thủ", "T1 vs GEN · Ván 3"))));
	}
}
