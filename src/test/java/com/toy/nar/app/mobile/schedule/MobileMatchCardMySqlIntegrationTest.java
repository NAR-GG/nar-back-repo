package com.toy.nar.app.mobile.schedule;

import com.toy.nar.app.lolesports.live.LiveStateStore;
import com.toy.nar.app.lolesports.live.entity.LiveGameMinuteSnapshot;
import com.toy.nar.app.lolesports.live.repository.LiveGameMinuteSnapshotRepository;
import com.toy.nar.app.lolesports.repository.LeagueMatch;
import com.toy.nar.app.lolesports.repository.LeagueMatchGameRepository;
import com.toy.nar.app.lolesports.repository.LeagueMatchRepository;
import com.toy.nar.app.mobile.prediction.MatchPredictionService;
import com.toy.nar.app.mobile.schedule.dto.MobileScheduleListResponse.MobileLiveSet;
import com.toy.nar.app.mobile.schedule.dto.MobileScheduleListResponse.MobileMatchSummary;
import com.toy.nar.domain.member.repository.MemberMatchSubscriptionRepository;
import com.toy.nar.domain.participant.entity.Team;
import com.toy.nar.domain.participant.repository.TeamRepository;
import com.toy.nar.domain.prediction.repository.MatchPredictionRepository;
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
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 경기 카드의 세트 승자·진행 세트·알림 신청 여부와 알림 신청 목록을 Flyway 로 만든 실제 MySQL 스키마에서 확인한다. */
@Testcontainers(disabledWithoutDocker = true)
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class MobileMatchCardMySqlIntegrationTest {

	@Container
	static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.0.39")
			.withDatabaseName("nar_match_card_test")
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
		registry.add("spring.jpa.properties.hibernate.generate_statistics", () -> "true");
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
	private static final long OTHER = 2L;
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
	private EntityManagerFactory entityManagerFactory;
	@Autowired
	private PlatformTransactionManager transactionManager;
	@Autowired
	private JdbcTemplate jdbc;

	private final LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS);
	private MobileScheduleService service;

	@BeforeEach
	void setUp() {
		TeamRepository teamRepository = mock(TeamRepository.class);
		when(teamRepository.findById(3L)).thenReturn(Optional.of(Team.builder().name("Gen.G").code("GEN").build()));
		service = new MobileScheduleService(matchRepository, gameRepository, teamRepository,
				new LiveStateStore(), snapshotRepository, subscriptionRepository,
				new MatchPredictionService(
						new MatchPredictionRepository(new NamedParameterJdbcTemplate(jdbc)), matchRepository,
						new TransactionTemplate(transactionManager)));
		jdbc.update("INSERT INTO member (id, name, tag, role, created_at)"
				+ " VALUES (1, 'me', '0001', 'USER', NOW()), (2, 'other', '0002', 'USER', NOW())");
	}

	@Test
	void 진행_중인_경기는_끝난_세트의_승자와_현재_세트의_경과_시간을_준다() {
		match("live", now.minusHours(2), "inProgress", 2, 1, "B,R,B");
		for (int set = 1; set <= 5; set++) {
			mapGame("live", set);
		}
		frames("live", "live-g1", now.minusMinutes(110), now.minusMinutes(80));
		// 3세트는 방금 끝나 프레임이 아직 신선하지만 스코어에 이미 반영됐다.
		frames("live", "live-g3", now.minusMinutes(40), now.minusSeconds(150));
		frames("live", "live-g4", now.minusSeconds(100), now.minusSeconds(5));

		MobileMatchSummary card = service.getMatch("live", KST, null);

		assertThat(card.setWinnerTeamCodes()).containsExactly("GEN", "HLE", "GEN");
		assertThat(card.liveSet()).isEqualTo(new MobileLiveSet(4, "live-g4", 95));
		assertThat(card.subscribed()).isNull();
	}

	@Test
	void 세트_사이에는_현재_세트가_없고_순서를_모르는_승자는_null_로_자리를_지킨다() {
		match("break", now.minusHours(2), "inProgress", 1, 1, "?,?");
		mapGame("break", 1);
		mapGame("break", 2);
		frames("break", "break-g2", now.minusMinutes(35), now.minusSeconds(30));

		MobileMatchSummary card = service.getMatch("break", KST, null);

		assertThat(card.setWinnerTeamCodes()).containsExactly(null, null);
		assertThat(card.liveSet()).isNull();
	}

	@Test
	void 세트_매핑이_아직_없으면_수집을_시작한_순서로_번호를_매긴다() {
		match("unmapped", now.minusHours(1), "inProgress", 0, 1, "R");
		frames("unmapped", "u-g1", now.minusMinutes(50), now.minusMinutes(20));
		frames("unmapped", "u-g2", now.minusMinutes(10), now);

		assertThat(service.getMatch("unmapped", KST, null).liveSet())
				.isEqualTo(new MobileLiveSet(2, "u-g2", 600));
	}

	@Test
	void 프레임이_끊긴_세트와_진행_중이_아닌_경기에는_현재_세트가_없다() {
		match("stalled", now.minusHours(1), "inProgress", 0, 0, null);
		mapGame("stalled", 1);
		frames("stalled", "stalled-g1", now.minusMinutes(30), now.minusMinutes(4));
		match("ended", now.minusHours(1), "completed", 1, 0, "B");
		frames("ended", "ended-g1", now.minusMinutes(30), now);

		assertThat(service.getMatch("stalled", KST, null).liveSet()).isNull();
		assertThat(service.getMatch("stalled", KST, null).setWinnerTeamCodes()).isEmpty();
		assertThat(service.getMatch("ended", KST, null).liveSet()).isNull();
	}

	@Test
	void 일정_목록은_로그인_회원에게만_본인의_알림_신청_여부를_준다() {
		LocalDate today = now.atOffset(ZoneOffset.UTC).withOffsetSameInstant(KST).toLocalDate();
		LocalDateTime noonUtc = today.atTime(3, 0);
		match("mine", noonUtc, "unstarted", 0, 0, null);
		match("others", noonUtc.plusHours(1), "unstarted", 0, 0, null);
		subscribe(ME, "mine");
		subscribe(OTHER, "others");

		assertThat(service.getDailySchedules(today, List.of("ALL"), List.of(3L), KST, ME).matches())
				.extracting(MobileMatchSummary::matchId, MobileMatchSummary::subscribed)
				.containsExactly(tuple("mine", true),
						tuple("others", false));
		assertThat(service.getDailySchedules(today, List.of("ALL"), List.of(3L), KST, null).matches())
				.extracting(MobileMatchSummary::subscribed).containsOnlyNulls();
	}

	@Test
	void 알림_신청_목록은_본인이_신청한_끝나지_않은_경기만_이른_순으로_준다() {
		match("later", now.plusDays(3), "unstarted", 0, 0, null);
		match("live", now.minusHours(1), "inProgress", 0, 0, null);
		match("undated", null, "unstarted", 0, 0, null);
		match("done", now.minusHours(5), "completed", 2, 0, "B,B");
		match("abandoned", now.minusDays(2), "unstarted", 0, 0, null);
		match("others", now.plusDays(1), "unstarted", 0, 0, null);
		List.of("later", "live", "undated", "done", "abandoned").forEach(id -> subscribe(ME, id));
		subscribe(OTHER, "others");

		List<MobileMatchSummary> matches = service.getSubscribedMatches(ME, KST);

		assertThat(matches).extracting(MobileMatchSummary::matchId).containsExactly("live", "later", "undated");
		assertThat(matches).allMatch(MobileMatchSummary::subscribed);

		subscriptionRepository.deleteByMemberIdAndMatchId(ME, "live");
		assertThat(service.getSubscribedMatches(ME, KST)).extracting(MobileMatchSummary::matchId)
				.containsExactly("later", "undated");
	}

	@Test
	void 오늘_경기가_없으면_기존_from_조회로_응원_팀의_다음_경기를_얻는다() {
		LocalDate today = now.atOffset(ZoneOffset.UTC).withOffsetSameInstant(KST).toLocalDate();
		match("past", now.minusDays(3), "completed", 2, 0, "B,B");
		match("next", now.plusDays(4), "unstarted", 0, 0, null);
		match("after", now.plusDays(6), "unstarted", 0, 0, null);

		assertThat(service.getMatchPage("ALL", 3L, null, null, null, 1, today, null, null, KST, null).matches())
				.extracting(MobileMatchSummary::matchId).containsExactly("next");
	}

	@Test
	void 경기가_늘어도_쿼리_수는_그대로다() {
		liveSubscribedMatch("a");
		long one = queriesForSubscribedMatches(1);
		for (String id : List.of("b", "c", "d", "e")) {
			liveSubscribedMatch(id);
		}

		assertThat(queriesForSubscribedMatches(5)).isEqualTo(one).isEqualTo(3);

		LocalDate day = now.minusHours(1).atOffset(ZoneOffset.UTC).withOffsetSameInstant(KST).toLocalDate();
		Statistics statistics = clearedStatistics();
		assertThat(service.getDailySchedules(day, List.of("ALL"), null, KST, ME).matches()).hasSize(5);
		assertThat(statistics.getPrepareStatementCount()).isEqualTo(4);
	}

	private long queriesForSubscribedMatches(int expected) {
		Statistics statistics = clearedStatistics();
		assertThat(service.getSubscribedMatches(ME, KST)).hasSize(expected);
		return statistics.getPrepareStatementCount();
	}

	private Statistics clearedStatistics() {
		matchRepository.flush();
		Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
		statistics.clear();
		return statistics;
	}

	private void liveSubscribedMatch(String id) {
		match(id, now.minusHours(1), "inProgress", 0, 0, null);
		mapGame(id, 1);
		frames(id, id + "-g1", now.minusMinutes(10), now);
		subscribe(ME, id);
	}

	private void match(String id, LocalDateTime date, String state, int blue, int red, String setWinners) {
		matchRepository.saveAndFlush(LeagueMatch.builder()
				.id(id).leagueName("LCK").matchTitle("플레이-인 | GEN vs HLE").matchDate(date).state(state)
				.blueTeamName("Gen.G").blueTeamCode("GEN").blueScore(blue)
				.redTeamName("Hanwha Life Esports").redTeamCode("HLE").redScore(red)
				.bestOf(5).setWinners(setWinners).build());
	}

	private void mapGame(String matchId, int order) {
		jdbc.update("INSERT INTO league_match_game (match_id, game_id, game_order, created_at, updated_at)"
				+ " VALUES (?, ?, ?, NOW(), NOW())", matchId, matchId + "-g" + order, order);
	}

	private void frames(String matchId, String gameId, LocalDateTime first, LocalDateTime last) {
		for (LocalDateTime frame : List.of(first, last)) {
			LiveGameMinuteSnapshot snapshot = new LiveGameMinuteSnapshot(gameId, frame);
			snapshot.updateSnapshot(matchId, "LCK", "Gen.G", "Hanwha Life Esports", frame);
			snapshotRepository.saveAndFlush(snapshot);
		}
	}

	private void subscribe(long memberId, String matchId) {
		jdbc.update("INSERT INTO member_match_subscription (member_id, match_id) VALUES (?, ?)", memberId, matchId);
	}
}
