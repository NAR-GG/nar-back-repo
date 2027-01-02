package com.toy.nar.domain.notice;

import com.toy.nar.app.mobile.notification.MemberNotificationService;
import com.toy.nar.app.mobile.notification.dto.MemberNotificationListResponse;
import com.toy.nar.app.mobile.push.MobilePushGateway;
import com.toy.nar.app.mobile.push.MobilePushMessage;
import com.toy.nar.app.mobile.push.MobilePushResult;
import com.toy.nar.app.mobile.push.QuietAwarePushSender;
import com.toy.nar.app.mobile.push.QuietHoursResolver;
import com.toy.nar.app.notice.service.NoticePushNotifier;
import com.toy.nar.app.notice.service.NoticeService;
import com.toy.nar.common.error.exception.CustomException;
import com.toy.nar.domain.member.entity.MemberNotificationGroup;
import com.toy.nar.domain.member.entity.MemberNotificationType;
import com.toy.nar.domain.member.repository.MemberRepository;
import com.toy.nar.domain.notice.entity.Notice;
import com.toy.nar.domain.notice.repository.NoticeRepository;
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
import org.springframework.context.annotation.Bean;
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

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static com.toy.nar.domain.member.entity.MemberNotificationType.SERVICE_NOTICE;
import static com.toy.nar.domain.member.entity.MemberNotificationType.SET_END;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * 백오피스 공지 게시가 알림함·푸시까지 이어지는지 실제 MySQL 로 확인한다. FCM 만 가짜다.
 * 게시 잠금과 AFTER_COMMIT 발송을 봐야 해서 테스트를 트랜잭션으로 감싸지 않는다.
 */
@Testcontainers(disabledWithoutDocker = true)
@DataJpaTest(properties = "spring.jpa.properties.hibernate.generate_statistics=true")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({NoticeService.class, NoticePushNotifier.class, MemberNotificationService.class,
		QuietAwarePushSender.class, QuietHoursResolver.class})
class ServiceNoticeInboxMySqlIntegrationTest {

	@Container
	static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.0.39")
			.withDatabaseName("nar_service_notice_test")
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
	@EnableJpaRepositories(basePackageClasses = {MemberRepository.class, NoticeRepository.class})
	static class TestJpaConfiguration {

		@Bean
		Clock clock() {
			return Clock.systemUTC();
		}
	}

	private record Sent(List<String> tokens, MobilePushMessage message) {
	}

	@MockitoBean
	private MobilePushGateway gateway;

	@Autowired
	private NoticeService noticeService;
	@Autowired
	private MemberNotificationService inbox;
	@Autowired
	private JdbcTemplate jdbc;
	@Autowired
	private EntityManagerFactory emf;

	private final Queue<Sent> sent = new ConcurrentLinkedQueue<>();

	@BeforeEach
	void setUp() {
		insertMember(1);
		insertMember(2);
		when(gateway.isAvailable()).thenReturn(true);
		when(gateway.send(any(), any())).thenAnswer(call -> send(call.getArgument(0), call.getArgument(1)));
		when(gateway.send(any(), any(), any())).thenAnswer(call -> send(call.getArgument(0), call.getArgument(1)));
	}

	@AfterEach
	void cleanUp() {
		for (String table : List.of("member_notification", "member_device", "notice", "member")) {
			jdbc.update("DELETE FROM " + table);
		}
	}

	@Test
	void 게시한_공지는_알림_탭과_공지_필터에_공지_id_와_함께_보인다() {
		Long id = publish("[업데이트] 로스터 반영");

		for (MemberNotificationListResponse response : List.of(tab(1), noticeFilter(1))) {
			assertThat(response.notifications()).singleElement().satisfies(item -> {
				assertThat(item.type()).isEqualTo(SERVICE_NOTICE);
				assertThat(item.title()).isEqualTo("[업데이트] 로스터 반영");
				assertThat(item.data()).containsEntry("noticeId", String.valueOf(id))
						.containsEntry("type", "SERVICE_NOTICE");
				assertThat(item.read()).isFalse();
				assertThat(item.createdAt()).isEqualTo(noticeService.findById(id).getPublishedAt());
			});
			assertThat(response.unreadCount()).isEqualTo(1);
		}
		assertThat(sent).isEmpty();
	}

	@Test
	void 초안과_전용_페이지와_이후_가입한_회원에게는_쌓이지_않는다() {
		noticeService.create("초안", "본문", false, null, false);
		noticeService.create("광고 안내", "본문", false, null, true, "ad-guide", null, false);
		assertThat(feedRows()).isZero();

		publish("공지");
		insertMember(3);

		assertThat(tab(1).notifications()).hasSize(1);
		assertThat(tab(3).notifications()).isEmpty();
	}

	@Test
	void 배포_전에_게시된_공지는_수정하거나_내려도_알림함에_생기지_않는다() {
		jdbc.update("INSERT INTO notice (id, title, content, pinned, published_at, created_at, updated_at)"
				+ " VALUES (900, '옛 공지', '본문', 0, '2026-12-01 10:00:00', NOW(), NOW())");

		noticeService.update(900L, "옛 공지 수정", "본문", false, null, true);
		assertThat(feedRows()).isZero();
		noticeService.update(900L, "옛 공지 수정", "본문", false, null, false);
		assertThat(feedRows()).isZero();
	}

	@Test
	void 제목_수정과_내리기와_삭제가_그_공지에만_반영되고_읽음은_유지된다() {
		Long id = publish("오타 공지");
		Long other = publish("다른 공지");
		// 같은 초에 게시된 공지도 서로 섞이지 않아야 한다.
		jdbc.update("UPDATE notice SET published_at = '2027-01-03 12:00:00'");
		jdbc.update("UPDATE member_notification SET created_at = '2027-01-03 12:00:00'");
		inbox.markRead(1L, feedId(1, id));

		noticeService.update(id, "고친 공지", "새 본문", false, null, true);
		assertThat(titles(1)).containsExactlyInAnyOrder("고친 공지", "다른 공지");
		assertThat(feedRows()).isEqualTo(4);
		assertThat(tab(1).unreadCount()).isEqualTo(1);

		noticeService.update(id, "고친 공지", "새 본문", false, null, false);
		assertThat(titles(1)).containsExactly("다른 공지");

		noticeService.delete(other);
		assertThat(feedRows()).isZero();
	}

	@Test
	void 종류를_지정하지_않는_기존_앱_요청에는_공지도_공지의_미읽음_수도_없다() {
		Long id = publish("공지");
		insertFeed(1, SET_END);

		for (String cursor : new String[] {null, "first"}) {
			MemberNotificationListResponse legacy = inbox.getNotifications(1L, null, null, null, false, cursor, 0, 20);
			assertThat(legacy.notifications()).extracting(MemberNotificationListResponse.Item::type)
					.containsExactly(SET_END);
			assertThat(legacy.unreadCount()).isEqualTo(1);
		}
		assertThat(inbox.getNotifications(1L, List.of(SET_END), null, null, false, null, 0, 20).unreadCount())
				.isEqualTo(1);

		assertThat(inbox.markAllRead(1L, null)).isEqualTo(1);
		assertThat(inbox.deleteAll(1L, null)).isEqualTo(1);
		assertThat(feedId(1, id)).isNotNull();
		assertThat(tab(1).unreadCount()).isEqualTo(1);
	}

	@Test
	void 읽음_모두읽기_선택삭제_커서가_다른_알림과_똑같이_동작한다() {
		Long first = publish("공지1");
		insertFeed(1, SET_END);
		publish("공지2");

		MemberNotificationListResponse page1 =
				inbox.getNotifications(1L, null, MemberNotificationGroup.SUBSCRIPTION, null, false, "first", 0, 2);
		MemberNotificationListResponse page2 = inbox.getNotifications(
				1L, null, MemberNotificationGroup.SUBSCRIPTION, null, false, page1.nextCursor(), 0, 2);
		assertThat(page1.notifications()).hasSize(2);
		assertThat(page2.notifications()).hasSize(1).doesNotContainAnyElementsOf(page1.notifications());
		assertThat(page2.nextCursor()).isNull();
		// 목록 조회는 읽음 처리를 하지 않는다.
		assertThat(tab(1).unreadCount()).isEqualTo(3);

		inbox.markRead(1L, feedId(1, first));
		assertThat(tab(1).unreadCount()).isEqualTo(2);
		assertThat(inbox.deleteByIds(1L, List.of(feedId(1, first), feedId(2, first)))).isEqualTo(1);
		assertThat(inbox.markAllRead(1L, MemberNotificationGroup.SUBSCRIPTION)).isEqualTo(2);
		assertThat(tab(1).unreadCount()).isZero();
		assertThat(tab(2).unreadCount()).isEqualTo(2);
	}

	@Test
	void 목록_쿼리_수는_공지_수와_상관없이_같다() {
		publish("공지0");
		long one = queryCount(() -> tab(1));
		for (int i = 1; i < 10; i++) {
			publish("공지" + i);
		}

		assertThat(tab(1).notifications()).hasSize(10);
		assertThat(queryCount(() -> tab(1))).isEqualTo(one);
	}

	@Test
	void 푸시는_끄거나_멈추거나_잠자기인_회원을_빼고_언어에_맞춰_나간다() throws Exception {
		for (int id = 3; id <= 5; id++) {
			insertMember(id);
		}
		insertDevice(1, "ko", null);
		insertDevice(2, "vi", "vi");
		insertDevice(3, "off", null);
		insertDevice(4, "paused", null);
		insertDevice(5, "quiet", null);
		jdbc.update("UPDATE member SET push_enabled = 0 WHERE id = 3");
		jdbc.update("UPDATE member SET push_paused_until = '2099-01-01 00:00:00' WHERE id = 4");
		// 시작과 종료가 같으면 하루 종일 잠자기다.
		jdbc.update("UPDATE member SET quiet_hours_enabled = 1, quiet_start_time = '00:00:00',"
				+ " quiet_end_time = '00:00:00' WHERE id = 5");

		Long id = draft("점검 안내");
		publishWithPush(id, "점검 안내");
		awaitSent(2);

		assertThat(sent).flatExtracting(Sent::tokens).containsExactlyInAnyOrder("ko", "vi");
		assertThat(sent).extracting(s -> s.message().title())
				.containsExactlyInAnyOrder("서비스 공지", "Thông báo dịch vụ");
		assertThat(sent).allSatisfy(s -> {
			assertThat(s.message().body()).isEqualTo("점검 안내");
			assertThat(s.message().data()).containsEntry("noticeId", String.valueOf(id));
		});
		// 푸시를 못 받는 회원도 알림함에는 있다.
		assertThat(feedRows()).isEqualTo(5);
		assertThat(noticeService.findById(id).getPushSentAt()).isNotNull();
	}

	@Test
	void 겹친_게시와_재시도와_재게시에도_푸시는_한_번_알림함은_한_줄이다() throws Exception {
		insertDevice(1, "ko", null);
		Long id = draft("공지");

		try (ExecutorService pool = Executors.newFixedThreadPool(8)) {
			Callable<Notice> publish = () -> publishWithPush(id, "공지");
			for (var result : pool.invokeAll(java.util.Collections.nCopies(8, publish))) {
				result.get();
			}
		}
		awaitSent(1);
		assertThat(feedRows()).isEqualTo(2);

		publishWithPush(id, "수정한 공지");
		noticeService.update(id, "수정한 공지", "본문", false, null, false);
		publishWithPush(id, "수정한 공지");

		Thread.sleep(500);
		assertThat(sent).hasSize(1);
		assertThat(feedRows()).isEqualTo(2);
	}

	@Test
	void 만들면서_바로_게시하는_요청은_푸시를_받지_않고_아무것도_남기지_않는다() {
		assertThatThrownBy(() -> noticeService.create("공지", "본문", false, null, true, null, null, true))
				.isInstanceOf(CustomException.class);

		assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM notice", Integer.class)).isZero();
		assertThat(feedRows()).isZero();
	}

	@Test
	void 회원_1만_명에게도_게시와_내리기가_빠르게_끝난다() {
		jdbc.update("SET SESSION cte_max_recursion_depth = 20000");
		jdbc.update("INSERT INTO member (id, name, tag, role, created_at)"
				+ " WITH RECURSIVE seq AS (SELECT 1 AS n UNION ALL SELECT n + 1 FROM seq WHERE n < 1000)"
				+ " SELECT 1000 * (k.d + 1) + seq.n, CONCAT('m', k.d, '-', seq.n), '0001', 'USER', NOW() FROM seq"
				+ " CROSS JOIN (SELECT 0 d UNION SELECT 1 UNION SELECT 2 UNION SELECT 3 UNION SELECT 4"
				+ " UNION SELECT 5 UNION SELECT 6 UNION SELECT 7 UNION SELECT 8 UNION SELECT 9) k");

		long started = System.nanoTime();
		Long id = publish("공지");
		long published = System.nanoTime();
		assertThat(feedRows()).isEqualTo(10_002);
		long beforeUnpublish = System.nanoTime();
		noticeService.update(id, "공지", "본문", false, null, false);
		long finished = System.nanoTime();

		assertThat(feedRows()).isZero();
		System.out.printf("[service-notice] 1만 명 게시 %dms, 내리기 %dms%n",
				Duration.ofNanos(published - started).toMillis(),
				Duration.ofNanos(finished - beforeUnpublish).toMillis());
	}

	private Long publish(String title) {
		return noticeService.create(title, "본문", false, null, true).getId();
	}

	private Long draft(String title) {
		return noticeService.create(title, "본문", false, null, false).getId();
	}

	private Notice publishWithPush(Long id, String title) {
		return noticeService.update(id, title, "본문", false, null, true, null, true);
	}

	/** '알림' 탭 전체. */
	private MemberNotificationListResponse tab(long memberId) {
		return inbox.getNotifications(
				memberId, null, MemberNotificationGroup.SUBSCRIPTION, null, false, "first", 0, 20);
	}

	private MemberNotificationListResponse noticeFilter(long memberId) {
		return inbox.getNotifications(memberId, List.of(SERVICE_NOTICE), null, null, false, "first", 0, 20);
	}

	private List<String> titles(long memberId) {
		return tab(memberId).notifications().stream().map(MemberNotificationListResponse.Item::title).toList();
	}

	private Long feedId(long memberId, Long noticeId) {
		return jdbc.queryForObject("SELECT id FROM member_notification"
				+ " WHERE member_id = ? AND JSON_UNQUOTE(JSON_EXTRACT(data, '$.noticeId')) = ?",
				Long.class, memberId, String.valueOf(noticeId));
	}

	private int feedRows() {
		return jdbc.queryForObject("SELECT COUNT(*) FROM member_notification", Integer.class);
	}

	private long queryCount(Runnable action) {
		Statistics statistics = emf.unwrap(SessionFactory.class).getStatistics();
		statistics.clear();
		action.run();
		return statistics.getPrepareStatementCount();
	}

	private MobilePushResult send(List<String> tokens, MobilePushMessage message) {
		sent.add(new Sent(List.copyOf(tokens), message));
		return new MobilePushResult(tokens.size(), 0, List.of(), List.copyOf(tokens));
	}

	/** 발송은 다른 스레드에서 한다. */
	private void awaitSent(int count) throws InterruptedException {
		for (int i = 0; i < 100 && sent.size() < count; i++) {
			Thread.sleep(50);
		}
		assertThat(sent).hasSize(count);
	}

	private void insertMember(long id) {
		jdbc.update("INSERT INTO member (id, name, tag, role, created_at) VALUES (?, ?, '0001', 'USER', NOW())",
				id, "m" + id);
	}

	private void insertDevice(long memberId, String token, String language) {
		jdbc.update("INSERT INTO member_device"
				+ " (member_id, fcm_token, platform, active, language, last_registered_at, created_at, updated_at)"
				+ " VALUES (?, ?, 'IOS', 1, ?, NOW(), NOW(), NOW())", memberId, token, language);
	}

	private void insertFeed(long memberId, MemberNotificationType type) {
		jdbc.update("INSERT INTO member_notification (member_id, type, title, created_at) VALUES (?, ?, 't', NOW())",
				memberId, type.name());
	}
}
