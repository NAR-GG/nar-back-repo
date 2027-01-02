package com.toy.nar.domain.member;

import com.toy.nar.app.lolesports.LeagueMatchService;
import com.toy.nar.app.lolesports.NaverEsportsScoreClient;
import com.toy.nar.app.lolesports.WorldsService;
import com.toy.nar.app.lolesports.repository.LeagueMatch;
import com.toy.nar.app.lolesports.repository.LeagueMatchRepository;
import com.toy.nar.app.mobile.notification.MemberNotificationService;
import com.toy.nar.app.mobile.push.MobilePushGateway;
import com.toy.nar.app.mobile.push.MobilePushMessage;
import com.toy.nar.app.mobile.push.MobilePushResult;
import com.toy.nar.app.mobile.push.PlayerSoloRankPushService;
import com.toy.nar.app.mobile.push.QuietAwarePushSender;
import com.toy.nar.app.mobile.push.QuietHoursResolver;
import com.toy.nar.app.mobile.push.TeamLiveEventPushService;
import com.toy.nar.domain.member.repository.MemberDeviceRepository;
import com.toy.nar.domain.member.repository.MemberNotificationRepository;
import com.toy.nar.domain.member.repository.MemberRepository;
import com.toy.nar.domain.member.repository.MemberTeamEventPushDeliveryRepository;
import com.toy.nar.domain.member.repository.PlayerSoloRankPushDeliveryRepository;
import com.toy.nar.domain.participant.entity.Player;
import com.toy.nar.domain.participant.repository.PlayerSoloRankCheerRepository;
import com.toy.nar.domain.participant.repository.TeamExternalIdentityRepository;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.util.ReflectionTestUtils;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 스포일러 방지가 설정 저장(V107)부터 푸시·알림함까지 이어지는지 실제 MySQL 로 확인한다.
 * FCM 만 가짜다 — 토큰마다 어떤 메시지가 나갔는지 모은다.
 */
@Testcontainers(disabledWithoutDocker = true)
@DataJpaTest(properties = "spring.jpa.properties.hibernate.generate_statistics=true")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class SpoilerFreePushMySqlIntegrationTest {

	@Container
	static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.0.39")
			.withDatabaseName("nar_spoiler_test")
			.withUsername("test")
			.withPassword("test")
			.withInitScript("db/pre_v31_schema.sql");

	@DynamicPropertySource
	static void datasource(DynamicPropertyRegistry registry) {
		registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
		registry.add("spring.datasource.username", MYSQL::getUsername);
		registry.add("spring.datasource.password", MYSQL::getPassword);
		registry.add("spring.datasource.driver-class-name", MYSQL::getDriverClassName);
		registry.add("spring.jpa.hibernate.ddl-auto", () -> "none");
		registry.add("spring.flyway.enabled", () -> "true");
		registry.add("spring.flyway.baseline-on-migrate", () -> "true");
		registry.add("spring.flyway.baseline-version", () -> "30");
	}

	@SpringBootConfiguration
	@EnableAutoConfiguration
	@EntityScan(basePackages = "com.toy.nar.domain")
	@EnableJpaRepositories(basePackageClasses = MemberRepository.class)
	static class TestJpaConfiguration {
	}

	private static final String MATCH_ID = "m1";

	@Autowired
	private MemberRepository memberRepository;
	@Autowired
	private MemberDeviceRepository deviceRepository;
	@Autowired
	private MemberNotificationRepository notificationRepository;
	@Autowired
	private MemberTeamEventPushDeliveryRepository deliveryRepository;
	@Autowired
	private PlayerSoloRankPushDeliveryRepository soloRankDeliveryRepository;
	@Autowired
	private JdbcTemplate jdbc;
	@Autowired
	private EntityManagerFactory emf;

	private final Map<String, MobilePushMessage> sentByToken = new HashMap<>();
	private TeamLiveEventPushService service;
	private PlayerSoloRankPushService soloRankService;

	@BeforeEach
	void setUp() {
		jdbc.update("INSERT INTO league_match (id, league_name, match_date, state) VALUES (?, 'LCK', NOW(), 'inProgress')",
				MATCH_ID);
		MobilePushGateway gateway = mock(MobilePushGateway.class);
		when(gateway.isAvailable()).thenReturn(true);
		when(gateway.send(any(), any())).thenAnswer(call -> record(call.getArgument(0), call.getArgument(1)));
		when(gateway.send(any(), any(), any())).thenAnswer(call -> record(call.getArgument(0), call.getArgument(1)));
		LeagueMatchRepository matches = mock(LeagueMatchRepository.class);
		when(matches.findById(MATCH_ID)).thenReturn(Optional.of(LeagueMatch.builder()
				.id(MATCH_ID).blueTeamName("T1").redTeamName("GEN").blueScore(1).redScore(1).bestOf(5)
				.matchDate(LocalDateTime.of(2027, 1, 1, 17, 0)).build()));
		MemberNotificationService notificationService =
				new MemberNotificationService(notificationRepository, memberRepository);
		QuietAwarePushSender sender = new QuietAwarePushSender(gateway,
				new QuietHoursResolver(memberRepository, Clock.systemUTC()), deviceRepository, memberRepository);
		soloRankService = new PlayerSoloRankPushService(
				deviceRepository, soloRankDeliveryRepository, gateway, notificationService, sender,
				mock(PlayerSoloRankCheerRepository.class), null);
		service = new TeamLiveEventPushService(
				deviceRepository, deliveryRepository, mock(TeamExternalIdentityRepository.class), matches, gateway,
				notificationService,
				mock(WorldsService.class), mock(NaverEsportsScoreClient.class),
				sender,
				mock(LeagueMatchService.class));
		ReflectionTestUtils.setField(service, "fcmNotificationEnabled", true);
	}

	private MobilePushResult record(List<String> tokens, MobilePushMessage message) {
		tokens.forEach(token -> assertThat(sentByToken.put(token, message)).as("중복 발송 " + token).isNull());
		return new MobilePushResult(tokens.size(), 0, List.of(), tokens);
	}

	@Test
	void 설정별로_푸시와_알림함_문구가_갈린다() {
		subscribe(1, "", "ko");                                                        // 옛 파드가 넣은 회원과 같다(새 칸 없음)
		subscribe(2, "push_score_hidden", "ko");
		subscribe(3, "push_score_hidden", "en");
		subscribe(4, "push_score_hidden", "vi");
		subscribe(5, "in_app_result_hidden", "ko");
		subscribe(6, "widget_score_hidden", "ko");
		subscribe(7, "push_score_hidden", "ko");
		jdbc.update("UPDATE member SET push_enabled = 0 WHERE id = 7");

		service.notifyMatchEvent("SET_END", MATCH_ID, 2, null, null, "T1", "GEN");

		String full = "T1 1 vs 1 GEN · 2세트 종료";
		String hidden = "T1 vs GEN · 2세트 종료";
		assertThat(sentByToken).containsOnlyKeys("t1", "t2", "t3", "t4", "t5", "t6");
		assertThat(sentByToken.get("t1").body()).isEqualTo(full);
		assertThat(sentByToken.get("t1").data()).containsEntry("blueScore", "1").containsEntry("redScore", "1");
		assertThat(sentByToken.get("t2").body()).isEqualTo(hidden);
		assertThat(sentByToken.get("t3").body()).isEqualTo("T1 vs GEN · Game 2 ended");
		assertThat(sentByToken.get("t4").body()).isEqualTo("T1 vs GEN · Ván 2 đã kết thúc");
		assertThat(List.of("t2", "t3", "t4")).allSatisfy(token ->
				assertThat(sentByToken.get(token).data()).doesNotContainKeys("blueScore", "redScore"));
		// 앱 내 경기결과만 켜면 푸시는 그대로, 알림함(앱 화면)은 가린다. 위젯만 켜면 둘 다 그대로다.
		assertThat(sentByToken.get("t5").body()).isEqualTo(full);
		assertThat(sentByToken.get("t6").body()).isEqualTo(full);

		assertThat(feed(1)).containsEntry("body", full).containsEntry("scored", 1L);
		assertThat(feed(6)).containsEntry("body", full).containsEntry("scored", 1L);
		// 푸시를 꺼 둔 7번도 알림함에는 결과 없이 쌓인다.
		assertThat(List.of(2, 3, 4, 5, 7)).allSatisfy(id -> assertThat(feed(id))
				.containsEntry("body", hidden)
				.containsEntry("body_en", "T1 vs GEN · Game 2 ended")
				.containsEntry("body_vi", "T1 vs GEN · Ván 2 đã kết thúc")
				.containsEntry("scored", 0L));
	}

	@Test
	void 솔랭_종료는_스포일러_방지를_켜도_승패와_KDA_가_그대로다() {
		jdbc.update("INSERT INTO players (player_id, player_name) VALUES (10, 'Faker')");
		subscribe(1, "", "ko");
		subscribe(2, "push_score_hidden", "ko");
		subscribe(3, "in_app_result_hidden", "ko");
		jdbc.update("UPDATE member SET in_app_result_hidden = 1, widget_score_hidden = 1 WHERE id = 2");
		jdbc.update("INSERT INTO member_favorite_player (member_id, player_id, end_enabled)"
				+ " VALUES (1, 10, 1), (2, 10, 1), (3, 10, 1)");
		Player player = mock(Player.class);
		when(player.getId()).thenReturn(10L);
		when(player.getName()).thenReturn("Faker");

		soloRankService.notifySubscribersPostGame(
				player, "game-1", "아리", "ahri.png", "아리로 승리 · 18/1/11 · 28분", true, "18/1/11", 1694, null);

		assertThat(sentByToken).containsOnlyKeys("t1", "t2", "t3");
		assertThat(sentByToken.get("t1").body()).isEqualTo("아리로 승리 · 18/1/11 · 28분");
		assertThat(sentByToken.get("t1").data()).containsEntry("win", "true").containsEntry("kda", "18/1/11");
		assertThat(sentByToken.get("t2")).isEqualTo(sentByToken.get("t1"));
		assertThat(sentByToken.get("t3")).isEqualTo(sentByToken.get("t1"));
		List<Map<String, Object>> feeds = jdbc.queryForList("SELECT title, body, body_en, body_vi,"
				+ " JSON_UNQUOTE(data->'$.win') AS win, JSON_UNQUOTE(data->'$.kda') AS kda FROM member_notification");
		assertThat(feeds).hasSize(3).allSatisfy(feed -> assertThat(feed).isEqualTo(feeds.getFirst()));
		assertThat(feeds.getFirst()).containsEntry("body", "아리로 승리 · 18/1/11 · 28분")
				.containsEntry("win", "true").containsEntry("kda", "18/1/11");
	}

	@Test
	void 구독자가_늘어도_쿼리_수는_그대로다() {
		LongStream.rangeClosed(1, 4).forEach(id -> subscribe(id, id % 2 == 0 ? "push_score_hidden" : "", "ko"));
		long few = statementsOf(2);

		LongStream.rangeClosed(5, 400).forEach(id -> subscribe(id, id % 2 == 0 ? "push_score_hidden" : "", "ko"));
		long many = statementsOf(3);

		assertThat(many).isEqualTo(few);
		assertThat(sentByToken).hasSize(400);
	}

	/** 세트 종료 한 번에 나간 Hibernate 쿼리 수. 예약·적재·마감은 JdbcTemplate 다중 VALUES 라 여기 안 잡힌다. */
	private long statementsOf(int setNumber) {
		sentByToken.clear();
		Statistics statistics = emf.unwrap(SessionFactory.class).getStatistics();
		statistics.clear();
		service.notifyMatchEvent("SET_START", MATCH_ID, setNumber, null, null, "T1", "GEN");
		return statistics.getPrepareStatementCount();
	}

	private void subscribe(long id, String settingColumn, String language) {
		jdbc.update("INSERT INTO member (id, name, tag, role, created_at) VALUES (?, 'tester', ?, 'USER', NOW())",
				id, String.valueOf(id));
		if (!settingColumn.isEmpty()) {
			jdbc.update("UPDATE member SET " + settingColumn + " = 1 WHERE id = ?", id);
		}
		jdbc.update("INSERT INTO member_device (member_id, fcm_token, platform, language) VALUES (?, ?, 'IOS', ?)",
				id, "t" + id, language);
		jdbc.update("INSERT INTO member_match_subscription (member_id, match_id) VALUES (?, ?)", id, MATCH_ID);
	}

	private Map<String, Object> feed(long memberId) {
		return jdbc.queryForMap("SELECT body, body_en, body_vi,"
				+ " CAST(JSON_CONTAINS_PATH(data, 'one', '$.blueScore', '$.redScore') AS SIGNED) AS scored"
				+ " FROM member_notification WHERE member_id = ?", memberId);
	}
}
