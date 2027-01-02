package com.toy.nar.app.mobile.prediction;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.toy.nar.app.lolesports.live.LiveStateStore;
import com.toy.nar.app.lolesports.live.repository.LiveGameMinuteSnapshotRepository;
import com.toy.nar.app.lolesports.repository.LeagueMatch;
import com.toy.nar.app.lolesports.repository.LeagueMatchGameRepository;
import com.toy.nar.app.lolesports.repository.LeagueMatchRepository;
import com.toy.nar.app.mobile.prediction.dto.MatchPredictionResponse;
import com.toy.nar.app.mobile.prediction.dto.MatchPredictionResponse.Status;
import com.toy.nar.app.mobile.schedule.MobileScheduleService;
import com.toy.nar.common.error.ErrorCode;
import com.toy.nar.common.error.exception.CustomException;
import com.toy.nar.domain.member.repository.MemberMatchSubscriptionRepository;
import com.toy.nar.domain.participant.repository.TeamRepository;
import com.toy.nar.domain.prediction.repository.MatchPredictionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

/** 승부예측의 마감·공개 규칙과 동시성을 Flyway 로 만든 실제 MySQL 스키마에서 확인한다. 동시성 때문에 테스트 트랜잭션을 쓰지 않는다. */
@Testcontainers(disabledWithoutDocker = true)
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class MatchPredictionMySqlIntegrationTest {

	@Container
	static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.0.39")
			.withDatabaseName("nar_match_prediction_test")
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
	@EntityScan(basePackages = { "com.toy.nar.domain", "com.toy.nar.app.lolesports" })
	@EnableJpaRepositories(basePackageClasses = {
			LeagueMatchRepository.class, LiveGameMinuteSnapshotRepository.class, MemberMatchSubscriptionRepository.class })
	static class TestJpaConfiguration {
	}

	private static final long ME = 1L;
	private static final ZoneOffset KST = MobileScheduleService.DEFAULT_OFFSET;

	@Autowired
	private LeagueMatchRepository matchRepository;
	@Autowired
	private LeagueMatchGameRepository gameRepository;
	@Autowired
	private LiveGameMinuteSnapshotRepository snapshotRepository;
	@Autowired
	private MemberMatchSubscriptionRepository subscriptionRepository;
	@Autowired
	private PlatformTransactionManager transactionManager;
	@Autowired
	private JdbcTemplate jdbc;

	private final LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS);
	private MatchPredictionService predictions;
	private MobileScheduleService schedules;

	@BeforeEach
	void setUp() {
		jdbc.update("DELETE FROM match_prediction");
		jdbc.update("DELETE FROM member_match_subscription");
		jdbc.update("DELETE FROM league_match");
		jdbc.update("DELETE FROM member");
		for (long id = 1; id <= 9; id++) {
			jdbc.update("INSERT INTO member (id, name, tag, role, created_at) VALUES (?, ?, '0001', 'USER', NOW())",
					id, "m" + id);
		}
		predictions = new MatchPredictionService(
				new MatchPredictionRepository(new NamedParameterJdbcTemplate(jdbc)), matchRepository,
				new TransactionTemplate(transactionManager));
		schedules = new MobileScheduleService(matchRepository, gameRepository, mock(TeamRepository.class),
				new LiveStateStore(), snapshotRepository, subscriptionRepository, predictions);
	}

	@Test
	void 투표하면_비율이_보이고_다시_보내면_선택이_바뀐다() {
		match("m", now.plusHours(1), "unstarted", 0, 0);
		predictions.vote(2L, "m", "GEN");
		predictions.vote(3L, "m", "GEN");

		assertThat(prediction("m", ME)).isEqualTo(response(Status.OPEN, null, 2, null, null));
		assertThat(predictions.vote(ME, "m", "hle")).isEqualTo(response(Status.OPEN, "HLE", 3, 66.7, 33.3));
		assertThat(predictions.vote(ME, "m", "GEN")).isEqualTo(response(Status.OPEN, "GEN", 3, 100.0, 0.0));
		assertThat(prediction("m", ME)).isEqualTo(response(Status.OPEN, "GEN", 3, 100.0, 0.0));
	}

	@Test
	void 같은_팀을_다시_보내면_마지막_변경_시각은_그대로다() {
		match("m", now.plusHours(1), "unstarted", 0, 0);
		predictions.vote(ME, "m", "GEN");
		jdbc.update("UPDATE match_prediction SET updated_at = '2026-01-01 00:00:00'");

		predictions.vote(ME, "m", "GEN");
		assertThat(updatedAt()).isEqualTo(LocalDateTime.of(2026, 1, 1, 0, 0));
		predictions.vote(ME, "m", "HLE");
		assertThat(updatedAt()).isAfter(LocalDateTime.of(2026, 1, 1, 0, 0));
	}

	/** 표가 갈린 방향만 다른 두 상태의 응답 JSON 이 글자까지 같으면, 어느 필드로도 비율이 새지 않은 것이다. */
	@Test
	void 마감_전_미투표_회원과_비로그인_응답은_표가_어떻게_갈려도_똑같다() throws Exception {
		match("m", now.plusHours(1), "unstarted", 0, 0);
		subscribe(ME, "m");

		votes("GEN", "GEN", "GEN", "HLE");
		Map<String, String> mostlyBlue = everyMatchResponse();
		votes("GEN", "HLE", "HLE", "HLE");
		Map<String, String> mostlyRed = everyMatchResponse();

		assertThat(mostlyBlue).isEqualTo(mostlyRed);
		assertThat(mostlyBlue).hasSize(13).allSatisfy((entry, json) -> assertThat(json)
				.contains("\"prediction\":{\"status\":\"OPEN\",\"myTeamCode\":null,"
						+ "\"participantCount\":4,\"bluePercent\":null,\"redPercent\":null}"));
	}

	@Test
	void 마감되면_비로그인과_미투표_회원에게도_비율이_보인다() {
		match("m", now.plusHours(1), "unstarted", 0, 0);
		predictions.vote(2L, "m", "GEN");
		predictions.vote(3L, "m", "HLE");
		jdbc.update("UPDATE league_match SET state = 'inProgress' WHERE id = 'm'");

		assertThat(prediction("m", null)).isEqualTo(response(Status.CLOSED, null, 2, 50.0, 50.0));
		assertThat(prediction("m", ME)).isEqualTo(response(Status.CLOSED, null, 2, 50.0, 50.0));
		assertThat(prediction("m", 2L)).isEqualTo(response(Status.CLOSED, "GEN", 2, 50.0, 50.0));
		assertRejected("m", "GEN", ErrorCode.MATCH_PREDICTION_CLOSED);
		assertThat(prediction("m", 2L).myTeamCode()).isEqualTo("GEN");
	}

	@Test
	void 참여자가_없이_마감되면_비율은_null_이다() {
		match("m", now.minusHours(3), "completed", 2, 0);

		assertThat(prediction("m", null)).isEqualTo(response(Status.CLOSED, null, 0, null, null));
	}

	@Test
	void 마감은_예정_시각이_아니라_실제_시작으로_판정한다() {
		match("delayed", now.minusHours(2), "unstarted", 0, 0);
		match("early", now.plusMinutes(30), "inProgress", 0, 0);
		match("scoredOnly", now.minusHours(1), "unstarted", 1, 0);
		match("abandoned", now.minusHours(6), "unstarted", 0, 0);
		match("undated", null, "unstarted", 0, 0);

		assertThat(prediction("delayed", null).status()).isEqualTo(Status.OPEN);
		assertThat(prediction("early", null).status()).isEqualTo(Status.CLOSED);
		assertThat(prediction("scoredOnly", null).status()).isEqualTo(Status.CLOSED);
		assertThat(prediction("abandoned", null).status()).isEqualTo(Status.CLOSED);
		assertThat(prediction("undated", null).status()).isEqualTo(Status.OPEN);
	}

	@Test
	void 일정이_뒤로_미뤄지면_표를_유지한_채_다시_열린다() {
		match("m", now.minusHours(7), "unstarted", 0, 0);
		jdbc.update("INSERT INTO match_prediction (match_id, member_id, team_code, opponent_team_code)"
				+ " VALUES ('m', 1, 'GEN', 'HLE')");
		assertRejected("m", "HLE", ErrorCode.MATCH_PREDICTION_CLOSED);

		jdbc.update("UPDATE league_match SET match_date = ? WHERE id = 'm'", now.plusDays(1));

		assertThat(prediction("m", ME)).isEqualTo(response(Status.OPEN, "GEN", 1, 100.0, 0.0));
		assertThat(prediction("m", 2L)).isEqualTo(response(Status.OPEN, null, 1, null, null));
		assertThat(predictions.vote(ME, "m", "HLE").myTeamCode()).isEqualTo("HLE");
	}

	@Test
	void 대진이_정해지지_않은_경기와_없는_경기와_다른_팀에는_투표할_수_없다() {
		match("half", now.plusDays(1), "unstarted", 0, 0);
		jdbc.update("UPDATE league_match SET red_team_code = 'TBD', red_team_name = 'TBD' WHERE id = 'half'");
		match("blank", now.plusDays(1), "unstarted", 0, 0);
		jdbc.update("UPDATE league_match SET blue_team_code = NULL, red_team_code = '' WHERE id = 'blank'");
		match("m", now.plusDays(1), "unstarted", 0, 0);

		assertThat(prediction("half", ME)).isEqualTo(response(Status.UNDECIDED, null, 0, null, null));
		assertThat(prediction("blank", ME)).isEqualTo(response(Status.UNDECIDED, null, 0, null, null));
		assertRejected("half", "GEN", ErrorCode.MATCH_PREDICTION_UNDECIDED);
		assertRejected("half", "TBD", ErrorCode.MATCH_PREDICTION_UNDECIDED);
		assertRejected("blank", "GEN", ErrorCode.MATCH_PREDICTION_UNDECIDED);
		assertRejected("m", "T1", ErrorCode.MATCH_PREDICTION_TEAM_MISMATCH);
		assertRejected("none", "GEN", ErrorCode.DATA_NOT_FOUND);
		assertThat(rows()).isZero();
	}

	@Test
	void 투표_뒤_상대가_바뀌면_표를_세지_않고_다시_투표하게_한다() {
		match("m", now.plusDays(1), "unstarted", 0, 0);
		predictions.vote(ME, "m", "GEN");
		predictions.vote(2L, "m", "HLE");
		jdbc.update("UPDATE league_match SET red_team_code = 'T1', red_team_name = 'T1' WHERE id = 'm'");

		// 내가 고른 GEN 은 남아 있지만 GEN 대 T1 에 대한 예측이 아니다. 비율도 다시 가려진다.
		assertThat(prediction("m", ME)).isEqualTo(response(Status.OPEN, null, 0, null, null));
		predictions.vote(3L, "m", "T1");
		assertThat(prediction("m", ME)).isEqualTo(response(Status.OPEN, null, 1, null, null));
		assertThat(predictions.vote(ME, "m", "GEN")).isEqualTo(response(Status.OPEN, "GEN", 2, 50.0, 50.0));
	}

	@Test
	void 좌우만_바뀐_경기의_표는_고른_팀을_따라간다() {
		match("m", now.plusDays(1), "unstarted", 0, 0);
		predictions.vote(ME, "m", "GEN");
		jdbc.update("UPDATE league_match SET blue_team_code = 'HLE', red_team_code = 'GEN' WHERE id = 'm'");

		assertThat(prediction("m", ME)).isEqualTo(response(Status.OPEN, "GEN", 1, 0.0, 100.0));
	}

	@Test
	void 탈퇴하면_표가_사라지고_남은_토큰으로는_투표할_수_없다() {
		match("m", now.plusDays(1), "unstarted", 0, 0);
		predictions.vote(ME, "m", "GEN");
		predictions.vote(2L, "m", "HLE");

		jdbc.update("DELETE FROM member WHERE id = ?", ME);

		assertThat(prediction("m", 2L)).isEqualTo(response(Status.OPEN, "HLE", 1, 0.0, 100.0));
		assertRejected("m", "GEN", ErrorCode.DATA_NOT_FOUND);
	}

	@Test
	void 마감을_확인하는_사이에_경기가_시작되면_표를_저장하지_않는다() throws Exception {
		match("m", now.plusMinutes(1), "unstarted", 0, 0);
		ExecutorService pool = Executors.newSingleThreadExecutor();
		try {
			// 폴러가 시작을 쓰고 아직 커밋하지 않은 순간에 투표가 들어온다.
			Future<?> vote = new TransactionTemplate(transactionManager).execute(status -> {
				jdbc.update("UPDATE league_match SET state = 'inProgress' WHERE id = 'm'");
				Future<?> started = pool.submit(() -> assertRejected("m", "GEN", ErrorCode.MATCH_PREDICTION_CLOSED));
				assertThatThrownBy(() -> started.get(1, TimeUnit.SECONDS)).isInstanceOf(TimeoutException.class);
				return started;
			});
			vote.get(20, TimeUnit.SECONDS);
		} finally {
			pool.shutdownNow();
		}
		assertThat(rows()).isZero();
	}

	@Test
	void 회원_번호가_없는_인증은_401_이다() {
		match("m", now.plusDays(1), "unstarted", 0, 0);

		assertThatThrownBy(() -> predictions.vote(null, "m", "GEN"))
				.isInstanceOfSatisfying(ResponseStatusException.class,
						e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED));
	}

	@Test
	void 회원_외래_키가_아닌_무결성_오류는_404_로_바꾸지_않는다() {
		match("m", now.plusDays(1), "unstarted", 0, 0);
		String tooLong = "G".repeat(60);
		jdbc.update("UPDATE league_match SET blue_team_code = ? WHERE id = 'm'", tooLong);

		assertThatThrownBy(() -> predictions.vote(ME, "m", tooLong))
				.isInstanceOf(DataIntegrityViolationException.class);
	}

	@Test
	void 같은_회원이_동시에_보내도_한_표만_남는다() throws Exception {
		for (int round = 0; round < 20; round++) {
			String id = "m" + round;
			match(id, now.plusDays(1), "unstarted", 0, 0);
			List<Runnable> taps = new ArrayList<>();
			for (int i = 0; i < 8; i++) {
				String team = i % 2 == 0 ? "GEN" : "HLE";
				taps.add(() -> predictions.vote(ME, id, team));
			}
			runTogether(taps);
			assertThat(prediction(id, ME).participantCount()).isEqualTo(1);
		}
	}

	@Test
	void 투표와_탈퇴가_겹쳐도_탈퇴는_성공하고_표가_남지_않는다() throws Exception {
		match("m", now.plusDays(1), "unstarted", 0, 0);
		TransactionTemplate tx = new TransactionTemplate(transactionManager);
		for (long id = 100; id < 120; id++) {
			long member = id;
			jdbc.update("INSERT INTO member (id, name, tag, role, created_at) VALUES (?, ?, '0001', 'USER', NOW())",
					member, "w" + member);
			Runnable vote = () -> {
				try {
					predictions.vote(member, "m", "GEN");
				} catch (CustomException e) {
					assertThat(e.getErrorCode()).isEqualTo(ErrorCode.DATA_NOT_FOUND);
				}
			};
			Runnable withdraw = () -> tx.executeWithoutResult(status -> {
				// MemberWithdrawalService.record 가 잡는 회원 행 락과 같은 순서.
				jdbc.queryForList("SELECT id FROM member WHERE id = ? FOR UPDATE", member);
				jdbc.update("DELETE FROM member WHERE id = ?", member);
			});
			runTogether(List.of(vote, vote, withdraw));
		}
		assertThat(rows()).isZero();
	}

	@Test
	void 경기가_늘어도_쿼리_수는_그대로다() {
		match("m0", now.plusHours(1), "unstarted", 0, 0);
		long one = selectsForAllMatches(1);
		for (int i = 1; i < 10; i++) {
			match("m" + i, now.plusHours(1), "unstarted", 0, 0);
			predictions.vote(2L, "m" + i, "GEN");
		}

		// 경기·알림 신청·세트 매핑·승부예측 한 번씩.
		assertThat(selectsForAllMatches(10)).isEqualTo(one).isEqualTo(4);
	}

	/** JdbcTemplate 쿼리는 Hibernate 통계에 안 잡혀서 커넥션의 SELECT 횟수를 센다. */
	private long selectsForAllMatches(int expected) {
		return new TransactionTemplate(transactionManager).execute(status -> {
			long before = selectCount();
			assertThat(schedules.getMatchPage("ALL", null, null, null, null, 50, null, null, null, KST, ME).matches())
					.hasSize(expected);
			return selectCount() - before;
		});
	}

	private long selectCount() {
		return jdbc.queryForObject("SHOW SESSION STATUS LIKE 'Com_select'", (rs, i) -> rs.getLong("Value"));
	}

	/** 경기 항목을 내보내는 모든 조회를 미투표 회원과 비로그인으로 부른 응답 JSON. */
	private Map<String, String> everyMatchResponse() throws Exception {
		LocalDate day = now.plusHours(1).atOffset(ZoneOffset.UTC).withOffsetSameInstant(KST).toLocalDate();
		String later = schedules.getMatchPage("ALL", null, null, null, null, 1, day.plusDays(1), null, null, KST, null)
				.nextCursor();
		assertThat(later).isNull();
		String before = java.util.Base64.getUrlEncoder().withoutPadding()
				.encodeToString((now.plusDays(2) + "|9").getBytes(java.nio.charset.StandardCharsets.UTF_8));
		ObjectMapper mapper = new ObjectMapper();
		Map<String, String> responses = new LinkedHashMap<>();
		for (Long viewer : new Long[] { null, ME }) {
			Map<String, Object> bodies = new LinkedHashMap<>();
			bodies.put("single", schedules.getMatch("m", KST, viewer));
			bodies.put("daily", schedules.getDailySchedules(day, List.of("ALL"), null, KST, viewer));
			bodies.put("latest", page(null, null, null, null, viewer));
			bodies.put("from", page(null, day, null, null, viewer));
			bodies.put("around", page(null, null, day, null, viewer));
			bodies.put("before", page(null, null, null, before, viewer));
			for (Map.Entry<String, Object> body : bodies.entrySet()) {
				responses.put(body.getKey() + ":" + viewer, mapper.writeValueAsString(body.getValue()));
			}
		}
		responses.put("subscribed:" + ME, mapper.writeValueAsString(schedules.getSubscribedMatches(ME, KST)));
		return responses;
	}

	private Object page(String cursor, LocalDate from, LocalDate around, String before, Long viewer) {
		return schedules.getMatchPage("ALL", null, null, null, cursor, 20, from, around, before, KST, viewer);
	}

	private MatchPredictionResponse prediction(String matchId, Long viewer) {
		return schedules.getMatch(matchId, KST, viewer).prediction();
	}

	private static MatchPredictionResponse response(Status status, String mine, int count, Double blue, Double red) {
		return new MatchPredictionResponse(status, mine, count, blue, red);
	}

	private void assertRejected(String matchId, String teamCode, ErrorCode expected) {
		assertThatThrownBy(() -> predictions.vote(ME, matchId, teamCode))
				.isInstanceOfSatisfying(CustomException.class,
						e -> assertThat(e.getErrorCode()).isEqualTo(expected));
	}

	/** 회원 2번부터 차례로 투표한다(있던 표는 바뀐다). */
	private void votes(String... teamCodes) {
		for (int i = 0; i < teamCodes.length; i++) {
			predictions.vote(i + 2L, "m", teamCodes[i]);
		}
	}

	private static void runTogether(List<Runnable> tasks) throws Exception {
		ExecutorService pool = Executors.newFixedThreadPool(tasks.size());
		try {
			CountDownLatch start = new CountDownLatch(1);
			List<Future<?>> futures = new ArrayList<>();
			for (Runnable task : tasks) {
				futures.add(pool.submit(() -> {
					start.await();
					task.run();
					return null;
				}));
			}
			start.countDown();
			for (Future<?> future : futures) {
				future.get(20, TimeUnit.SECONDS);
			}
		} finally {
			pool.shutdownNow();
		}
	}

	private LocalDateTime updatedAt() {
		return jdbc.queryForObject("SELECT updated_at FROM match_prediction", LocalDateTime.class);
	}

	private int rows() {
		return jdbc.queryForObject("SELECT COUNT(*) FROM match_prediction", Integer.class);
	}

	private void match(String id, LocalDateTime date, String state, int blue, int red) {
		matchRepository.saveAndFlush(LeagueMatch.builder()
				.id(id).leagueName("LCK").matchTitle("플레이-인 | GEN vs HLE").matchDate(date).state(state)
				.blueTeamName("Gen.G").blueTeamCode("GEN").blueScore(blue)
				.redTeamName("Hanwha Life Esports").redTeamCode("HLE").redScore(red)
				.bestOf(5).build());
	}

	private void subscribe(long memberId, String matchId) {
		jdbc.update("INSERT INTO member_match_subscription (member_id, match_id) VALUES (?, ?)", memberId, matchId);
	}
}
