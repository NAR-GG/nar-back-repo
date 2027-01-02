package com.toy.nar.domain.member;

import com.toy.nar.app.auth.profile.CloudinarySignatureService;
import com.toy.nar.app.community.service.CommunityBlockValidator;
import com.toy.nar.app.community.service.CommunityPollService;
import com.toy.nar.app.community.service.CommunityPostService;
import com.toy.nar.app.community.service.CommunityTesterRegistry;
import com.toy.nar.app.community.service.CommunityWriteGuard;
import com.toy.nar.app.mobile.notification.MemberNotificationService;
import com.toy.nar.app.mobile.notification.dto.MemberNotificationListResponse;
import com.toy.nar.app.mobile.notification.dto.MemberNotificationListResponse.Item;
import com.toy.nar.common.error.exception.CustomException;
import com.toy.nar.domain.community.repository.CommunityInteractionRepository;
import com.toy.nar.domain.community.repository.CommunityPostRepository;
import com.toy.nar.domain.member.entity.MemberNotificationGroup;
import com.toy.nar.domain.member.entity.MemberNotificationType;
import com.toy.nar.domain.member.repository.MemberRepository;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 스크랩 토글과 소식함 기록이 함께 움직이는지 실제 MySQL 로 확인한다. 동시 요청이 각자 커밋해야
 * 락이 재현되므로 테스트 트랜잭션을 쓰지 않는다.
 */
@Testcontainers(disabledWithoutDocker = true)
@DataJpaTest(properties = {
		"spring.jpa.properties.hibernate.generate_statistics=true",
		"spring.datasource.hikari.maximum-pool-size=12"})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({CommunityPostService.class, CommunityInteractionRepository.class, MemberNotificationService.class})
class CommunityScrapNotificationMySqlIntegrationTest {

	@Container
	static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.0.39")
			.withDatabaseName("nar_scrap_notification_test")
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
	@EnableJpaRepositories(basePackageClasses = {MemberRepository.class, CommunityPostRepository.class})
	static class TestJpaConfiguration {
	}

	private static final long ME = 1;
	private static final long AUTHOR = 2;
	private static final long POST = 10;

	@MockitoBean
	private CommunityWriteGuard writeGuard;
	@MockitoBean
	private CommunityBlockValidator blockValidator;
	@MockitoBean
	private CommunityPollService pollService;
	@MockitoBean
	private CommunityTesterRegistry testerRegistry;
	@MockitoBean
	private CloudinarySignatureService cloudinarySignatureService;

	@Autowired
	private CommunityPostService postService;
	@Autowired
	private MemberNotificationService notificationService;
	@Autowired
	private JdbcTemplate jdbc;
	@Autowired
	private EntityManagerFactory emf;

	@BeforeEach
	void seed() {
		for (long id = 1; id <= 8; id++) {
			jdbc.update("INSERT INTO member (id, name, tag, role, created_at) VALUES (?, ?, '0001', 'USER', NOW())",
					id, "m" + id);
		}
		insertPost(POST, "티원 우승 가자");
	}

	@AfterEach
	void clean() {
		jdbc.update("DELETE FROM community_post");
		jdbc.update("DELETE FROM member");
	}

	@Test
	void 스크랩하면_내_활동에_읽은_기록이_하나_남고_글쓴이에게는_없다() {
		postService.toggleScrap(POST, ME);

		MemberNotificationListResponse activity = byGroup(ME, MemberNotificationGroup.ACTIVITY);
		assertThat(activity.unreadCount()).isZero();
		Item item = activity.notifications().getFirst();
		assertThat(activity.notifications()).hasSize(1);
		assertThat(item.type()).isEqualTo(MemberNotificationType.COMMUNITY_SCRAP);
		assertThat(item.title()).isEqualTo("[티원 우승 가자] 글을 스크랩했습니다.");
		assertThat(item.body()).isNull();
		assertThat(item.data()).isEqualTo(Map.of("type", "COMMUNITY_SCRAP", "postId", "10"));
		assertThat(item.read()).isTrue();
		assertThat(byType(ME, MemberNotificationType.COMMUNITY_SCRAP).notifications()).containsExactly(item);
		assertThat(jdbc.queryForMap("SELECT title_en, title_vi FROM member_notification"))
				.containsEntry("title_en", "You saved the post [티원 우승 가자].")
				.containsEntry("title_vi", "Bạn đã lưu bài viết [티원 우승 가자].");
		assertThat(count("member_notification WHERE member_id = " + AUTHOR)).isZero();
	}

	@Test
	void 기존_앱이_보내는_요청에는_스크랩이_보이지도_세어지지도_않는다() {
		postService.toggleScrap(POST, ME);
		jdbc.update("INSERT INTO member_notification (member_id, type, title, created_at)"
				+ " VALUES (1, 'SET_END', 't', NOW()), (1, 'COMMUNITY_LIKE', 't', NOW())");

		MemberNotificationListResponse all = byGroup(ME, null);
		assertThat(types(all)).containsExactlyInAnyOrder(
				MemberNotificationType.SET_END, MemberNotificationType.COMMUNITY_LIKE);
		assertThat(all.totalElements()).isEqualTo(2);
		assertThat(all.unreadCount()).isEqualTo(2);
		MemberNotificationListResponse community = byGroup(ME, MemberNotificationGroup.COMMUNITY);
		assertThat(types(community)).containsExactly(MemberNotificationType.COMMUNITY_LIKE);
		assertThat(community.unreadCount()).isEqualTo(1);
		assertThat(types(notificationService.getNotifications(ME, null, null, null, false, "first", 0, 20)))
				.doesNotContain(MemberNotificationType.COMMUNITY_SCRAP);
		assertThat(types(byGroup(ME, MemberNotificationGroup.ACTIVITY))).containsExactlyInAnyOrder(
				MemberNotificationType.COMMUNITY_LIKE, MemberNotificationType.COMMUNITY_SCRAP);
	}

	@Test
	void 해제하면_그_글의_기록만_사라지고_다시_스크랩하면_하나다() {
		insertPost(100, "다른 글");
		postService.toggleScrap(POST, ME);
		postService.toggleScrap(100, ME);
		postService.toggleScrap(POST, 3L);

		postService.toggleScrap(POST, ME);
		assertThat(scrapPostIds(ME)).containsExactly("100");
		assertThat(scrapPostIds(3)).containsExactly("10");

		postService.toggleScrap(POST, ME);
		assertThat(scrapPostIds(ME)).containsExactlyInAnyOrder("10", "100");
	}

	@Test
	void 기록을_지워도_스크랩은_남고_그_뒤_해제도_된다() {
		postService.toggleScrap(POST, ME);
		notificationService.delete(ME, byGroup(ME, MemberNotificationGroup.ACTIVITY).notifications().getFirst().id());

		assertThat(count("community_scrap WHERE member_id = 1")).isEqualTo(1);
		assertThat(postService.toggleScrap(POST, ME).scrapped()).isFalse();
	}

	@Test
	void 배포_전에_스크랩한_글은_해제해도_기록이_생기지_않는다() {
		jdbc.update("INSERT INTO community_scrap (post_id, member_id) VALUES (10, 1)");

		assertThat(scrapPostIds(ME)).isEmpty();
		assertThat(postService.toggleScrap(POST, ME).scrapped()).isFalse();
		assertThat(scrapPostIds(ME)).isEmpty();
	}

	@Test
	void 차단한_작성자의_글은_스크랩돼도_기록은_없고_삭제된_글의_기록은_남는다() {
		insertPost(11, "지워질 글");
		postService.toggleScrap(11, ME);
		jdbc.update("UPDATE community_post SET status = 'DELETED' WHERE id = 11");
		jdbc.update("INSERT INTO member_block (member_id, blocked_member_id) VALUES (1, 2)");

		assertThat(postService.toggleScrap(POST, ME).scrapped()).isTrue();

		assertThat(scrapPostIds(ME)).containsExactly("11");
		assertThatThrownBy(() -> postService.toggleScrap(11, ME)).isInstanceOf(CustomException.class);
	}

	@Test
	void 같은_회원이_동시에_연타해도_오류_없이_스크랩과_기록이_일치한다() throws Exception {
		for (int round = 0; round < 15; round++) {
			concurrently(List.of(POST), List.of(ME, ME, ME, ME, ME));
			assertThat(count("member_notification WHERE type = 'COMMUNITY_SCRAP'"))
					.isEqualTo(count("community_scrap")).isLessThanOrEqualTo(1);
		}
	}

	@Test
	void 여러_회원이_같은_글과_이웃한_글을_동시에_스크랩해도_오류가_없다() throws Exception {
		insertPost(POST + 1, "이웃한 글");
		for (int round = 1; round <= 40; round++) {
			concurrently(List.of(POST, POST + 1), List.of(1L, 2L, 3L, 4L, 5L, 6L));
			int expected = round % 2 == 1 ? 12 : 0;
			assertThat(count("community_scrap")).isEqualTo(expected);
			assertThat(count("member_notification WHERE type = 'COMMUNITY_SCRAP'")).isEqualTo(expected);
		}
	}

	@Test
	void 목록_쿼리_수는_행_수와_무관하다() {
		postService.toggleScrap(POST, ME);
		long one = statementsForActivity(1);
		for (long id = 20; id < 50; id++) {
			insertPost(id, "글" + id);
			postService.toggleScrap(id, ME);
		}
		assertThat(statementsForActivity(31)).isEqualTo(one);
	}

	private long statementsForActivity(int expectedRows) {
		Statistics statistics = emf.unwrap(SessionFactory.class).getStatistics();
		statistics.clear();
		assertThat(notificationService.getNotifications(
				ME, null, MemberNotificationGroup.ACTIVITY, null, false, "first", 0, 50).notifications())
				.hasSize(expectedRows);
		return statistics.getPrepareStatementCount();
	}

	private void concurrently(List<Long> postIds, List<Long> memberIds) throws Exception {
		int size = postIds.size() * memberIds.size();
		CyclicBarrier start = new CyclicBarrier(size);
		ExecutorService pool = Executors.newFixedThreadPool(size);
		try {
			List<Future<?>> taps = new ArrayList<>();
			for (Long memberId : memberIds) {
				for (Long postId : postIds) {
					taps.add(pool.submit(() -> {
						start.await(5, TimeUnit.SECONDS);
						return postService.toggleScrap(postId, memberId);
					}));
				}
			}
			for (Future<?> tap : taps) {
				tap.get(20, TimeUnit.SECONDS);
			}
		} finally {
			pool.shutdownNow();
		}
	}

	private MemberNotificationListResponse byGroup(long memberId, MemberNotificationGroup group) {
		return notificationService.getNotifications(memberId, null, group, null, false, null, 0, 20);
	}

	private MemberNotificationListResponse byType(long memberId, MemberNotificationType type) {
		return notificationService.getNotifications(memberId, List.of(type), null, null, false, null, 0, 20);
	}

	private static List<MemberNotificationType> types(MemberNotificationListResponse response) {
		return response.notifications().stream().map(Item::type).toList();
	}

	private List<String> scrapPostIds(long memberId) {
		return byType(memberId, MemberNotificationType.COMMUNITY_SCRAP).notifications().stream()
				.map(item -> item.data().get("postId")).toList();
	}

	private int count(String from) {
		return jdbc.queryForObject("SELECT COUNT(*) FROM " + from, Integer.class);
	}

	private void insertPost(long id, String title) {
		jdbc.update("INSERT INTO community_post (id, member_id, title, body) VALUES (?, ?, ?, 'body')",
				id, AUTHOR, title);
	}
}
