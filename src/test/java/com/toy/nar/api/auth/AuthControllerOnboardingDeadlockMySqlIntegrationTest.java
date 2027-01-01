package com.toy.nar.api.auth;

import com.toy.nar.api.auth.dto.MemberResponse;
import com.toy.nar.api.auth.dto.OnboardingRequest;
import com.toy.nar.app.auth.AppleUserClient;
import com.toy.nar.app.auth.GoogleUserClient;
import com.toy.nar.app.auth.JwtTokenProvider;
import com.toy.nar.app.auth.KakaoUserClient;
import com.toy.nar.app.auth.NaverUserClient;
import com.toy.nar.app.auth.SocialLoginService;
import com.toy.nar.app.auth.profile.CloudinarySignatureService;
import com.toy.nar.app.auth.profile.ProfileService;
import com.toy.nar.app.member.service.MemberWithdrawalService;
import com.toy.nar.app.mobile.device.MobileDeviceService;
import com.toy.nar.app.mobile.notification.MobileTeamNotificationService;
import com.toy.nar.app.mobile.push.LiveActivityCatchUpService;
import com.toy.nar.app.roster.PlayerRosterFinder;
import com.toy.nar.app.roster.RosterPlayer;
import com.toy.nar.domain.member.repository.MemberRepository;
import com.toy.nar.domain.member.repository.MemberSocialRepository;
import com.toy.nar.domain.member.repository.MemberTeamNotificationSubscriptionRepository;
import com.toy.nar.domain.member.repository.RefreshTokenRepository;
import com.toy.nar.domain.member.service.FavoriteTeamChangePolicy;
import com.toy.nar.domain.participant.repository.PlayerRepository;
import com.toy.nar.domain.participant.repository.TeamRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 온보딩 연타의 교착(1213)을 실제 MySQL 에서 재현한다. 교착은 InnoDB 의 락 순서에서 나오므로 mock 이나 H2 로는 못 본다.
 *
 * <p>로컬 colima·OrbStack 은 {@code JAVA_TOOL_OPTIONS=-Dapi.version=1.44} 없이 돌리면 조용히 skipped 될 수 있다.</p>
 */
@Testcontainers(disabledWithoutDocker = true)
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
// 요청마다 자기 트랜잭션을 열어야 하므로 테스트 트랜잭션으로 감싸지 않는다.
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class AuthControllerOnboardingDeadlockMySqlIntegrationTest {

	private static final int REQUESTS = 2;

	/** 교착은 타이밍에 달려 있어 드물게 안 날 수 있다. 날 때까지 이만큼만 되풀이한다(보통 첫 판에 난다). */
	private static final int MAX_ROUNDS = 10;

	@Container
	static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.0.39")
			.withDatabaseName("nar_onboarding_test")
			.withUsername("test")
			.withPassword("test")
			.withInitScript("db/pre_v31_schema.sql");

	@DynamicPropertySource
	static void datasource(DynamicPropertyRegistry registry) {
		registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
		registry.add("spring.datasource.username", MYSQL::getUsername);
		registry.add("spring.datasource.password", MYSQL::getPassword);
		registry.add("spring.datasource.driver-class-name", () -> "com.mysql.cj.jdbc.Driver");
		registry.add("spring.jpa.hibernate.ddl-auto", () -> "none");
		registry.add("spring.flyway.enabled", () -> "true");
		registry.add("spring.flyway.baseline-on-migrate", () -> "true");
		registry.add("spring.flyway.baseline-version", () -> "30");
	}

	@Autowired
	private MemberRepository memberRepository;
	@Autowired
	private TeamRepository teamRepository;
	@Autowired
	private PlayerRepository playerRepository;
	@Autowired
	private MemberTeamNotificationSubscriptionRepository subscriptionRepository;
	@Autowired
	private PlatformTransactionManager transactionManager;
	@Autowired
	private JdbcTemplate jdbc;

	private void seed() {
		jdbc.update("DELETE FROM member");
		jdbc.update("DELETE FROM players");
		jdbc.update("DELETE FROM teams");
		jdbc.update("INSERT INTO teams (team_id, team_name, team_code) VALUES (1, 'T1', 'T1')");
		jdbc.update("INSERT INTO players (player_id, player_name) VALUES (10, 'Faker'), (11, 'Oner')");
		jdbc.update("INSERT INTO member (id, name, tag, role, created_at) VALUES (7, 'tester', '0001', 'USER', NOW())");
	}

	@Test
	void concurrentOnboardingSurvivesDeadlock() throws Exception {
		DeadlockCountingTemplate template = new DeadlockCountingTemplate(transactionManager);
		for (int round = 0; round < MAX_ROUNDS && template.deadlocks.get() == 0; round++) {
			seed();
			onboardConcurrently(controller(template));

			assertThat(count("member_favorite_player")).isEqualTo(2);
			assertThat(count("member_team_notification_subscription")).isEqualTo(1);
			assertThat(jdbc.queryForObject("SELECT onboarded_at IS NOT NULL FROM member WHERE id = 7", Boolean.class))
					.isTrue();
		}
		// 교착이 실제로 났어야 이 테스트가 재시도를 검증한 것이다.
		assertThat(template.deadlocks.get()).isPositive();
	}

	private void onboardConcurrently(AuthController controller) throws Exception {
		OnboardingRequest request = new OnboardingRequest("LCK", 1L, List.of(10L, 11L));
		ExecutorService pool = Executors.newFixedThreadPool(REQUESTS);
		try {
			List<Future<ResponseEntity<MemberResponse>>> futures = new ArrayList<>();
			for (int i = 0; i < REQUESTS; i++) {
				futures.add(pool.submit(() -> controller.onboarding(7L, request)));
			}
			for (Future<ResponseEntity<MemberResponse>> future : futures) {
				ResponseEntity<MemberResponse> response = future.get(30, TimeUnit.SECONDS);
				assertThat(response.getStatusCode().value()).isEqualTo(200);
				assertThat(response.getBody().favoritePlayerIds()).containsExactlyInAnyOrder(10L, 11L);
			}
		} finally {
			pool.shutdownNow();
		}
	}

	private int count(String table) {
		return jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE member_id = 7", Integer.class);
	}

	private AuthController controller(TransactionTemplate template) {
		// 모든 요청이 "즐겨찾기 없음" 을 읽은 뒤에야 쓰기로 넘어가게 첫 시도만 맞춰 세운다. 재시도는 기다리지 않는다.
		CyclicBarrier allRead = new CyclicBarrier(REQUESTS);
		AtomicInteger calls = new AtomicInteger();
		PlayerRosterFinder rosterFinder = mock(PlayerRosterFinder.class);
		when(rosterFinder.findSelectable(any(), any())).thenAnswer(invocation -> {
			if (calls.incrementAndGet() <= REQUESTS) {
				allRead.await(10, TimeUnit.SECONDS);
			}
			return List.of(roster(10L, "Faker"), roster(11L, "Oner"));
		});

		return new AuthController(
				mock(JwtTokenProvider.class),
				mock(KakaoUserClient.class),
				mock(GoogleUserClient.class),
				mock(NaverUserClient.class),
				mock(AppleUserClient.class),
				mock(SocialLoginService.class),
				memberRepository,
				mock(MemberSocialRepository.class),
				mock(RefreshTokenRepository.class),
				teamRepository,
				playerRepository,
				rosterFinder,
				mock(MobileDeviceService.class),
				new MobileTeamNotificationService(
						memberRepository, teamRepository, subscriptionRepository, mock(LiveActivityCatchUpService.class)),
				mock(ProfileService.class),
				new FavoriteTeamChangePolicy(),
				mock(CloudinarySignatureService.class),
				template,
				mock(MemberWithdrawalService.class));
	}

	private static RosterPlayer roster(Long id, String name) {
		return new RosterPlayer(id, name, null, null, 1L, "T1", "T1", null);
	}

	/** 컨트롤러가 받는 예외 그대로 교착 횟수를 센다. */
	private static class DeadlockCountingTemplate extends TransactionTemplate {

		private final AtomicInteger deadlocks = new AtomicInteger();

		DeadlockCountingTemplate(PlatformTransactionManager transactionManager) {
			super(transactionManager);
		}

		@Override
		public <T> T execute(TransactionCallback<T> action) {
			try {
				return super.execute(action);
			} catch (CannotAcquireLockException e) {
				deadlocks.incrementAndGet();
				throw e;
			}
		}
	}

	@SpringBootConfiguration
	@EnableAutoConfiguration
	@EntityScan(basePackages = "com.toy.nar")
	@EnableJpaRepositories(basePackageClasses = {MemberRepository.class, TeamRepository.class})
	static class TestJpaConfiguration {
	}
}
