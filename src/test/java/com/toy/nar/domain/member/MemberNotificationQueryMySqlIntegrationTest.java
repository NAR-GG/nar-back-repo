package com.toy.nar.domain.member;

import com.toy.nar.domain.member.entity.MemberNotification;
import com.toy.nar.domain.member.entity.MemberNotificationGroup;
import com.toy.nar.domain.member.entity.MemberNotificationType;
import com.toy.nar.domain.member.repository.MemberNotificationCursor;
import com.toy.nar.domain.member.repository.MemberNotificationFilter;
import com.toy.nar.domain.member.repository.MemberNotificationRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.data.domain.Page;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static com.toy.nar.domain.member.entity.MemberNotificationType.COMMUNITY_LIKE;
import static com.toy.nar.domain.member.entity.MemberNotificationType.LIVE_EVENT;
import static com.toy.nar.domain.member.entity.MemberNotificationType.PLAYER_SOLO_RANK_STARTED;
import static com.toy.nar.domain.member.entity.MemberNotificationType.SET_END;
import static com.toy.nar.domain.member.entity.MemberNotificationType.SET_START;
import static org.assertj.core.api.Assertions.assertThat;

/** 알림 목록 필터(JSON playerId 포함)·커서·범위 삭제를 Flyway 로 만든 실제 MySQL 스키마에서 확인한다. */
@Testcontainers(disabledWithoutDocker = true)
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class MemberNotificationQueryMySqlIntegrationTest {

	@Container
	static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.0.39")
			.withDatabaseName("nar_notification_query_test")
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
	@EnableJpaRepositories(basePackageClasses = MemberNotificationRepository.class)
	static class TestJpaConfiguration {
	}

	private static final String SAME_SECOND = "2027-01-01 12:00:00";

	@Autowired
	private MemberNotificationRepository repository;

	@Autowired
	private JdbcTemplate jdbc;

	@BeforeEach
	void seedMembers() {
		jdbc.update("INSERT INTO member (id, name, tag, role, created_at)"
				+ " VALUES (1, 'me', '0001', 'USER', NOW()), (2, 'other', '0002', 'USER', NOW())");
	}

	@Test
	void 같은_시각이_많아도_커서로_빠짐과_중복_없이_끝까지_읽는다() {
		// id 순서와 시각 순서가 어긋난 행도 섞는다.
		insert(1, 1, SET_END, null, "2027-01-01 12:00:01", false);
		for (long id = 2; id <= 8; id++) {
			insert(id, 1, LIVE_EVENT, null, SAME_SECOND, false);
		}
		insert(9, 1, SET_START, null, "2027-01-01 11:59:59", false);
		insert(10, 2, SET_START, null, SAME_SECOND, false);

		List<Long> read = new ArrayList<>();
		MemberNotificationCursor cursor = null;
		List<MemberNotification> page;
		while (!(page = repository.findAfter(1L, filter(Set.of()), cursor, 3)).isEmpty()) {
			read.addAll(ids(page));
			cursor = MemberNotificationCursor.decode(MemberNotificationCursor.of(page.getLast()).encode());
		}

		assertThat(read).containsExactly(1L, 8L, 7L, 6L, 5L, 4L, 3L, 2L, 9L);
	}

	@Test
	void 디코딩이_허용하는_시각의_양_끝도_MySQL_이_받는다() {
		insert(1, 1, LIVE_EVENT, null, SAME_SECOND, false);

		assertThat(ids(repository.findAfter(1L, filter(Set.of()), decoded("9998-12-31T23:59:59.999999999"), 3)))
				.containsExactly(1L);
		assertThat(repository.findAfter(1L, filter(Set.of()), decoded("1000-01-01T00:00"), 3)).isEmpty();
	}

	private static MemberNotificationCursor decoded(String createdAt) {
		return MemberNotificationCursor.decode(
				new MemberNotificationCursor(LocalDateTime.parse(createdAt), Long.MAX_VALUE).encode());
	}

	@Test
	void page_방식은_같은_시각에서도_겹치지_않고_전체_수를_센다() {
		for (long id = 1; id <= 5; id++) {
			insert(id, 1, LIVE_EVENT, null, SAME_SECOND, false);
		}

		Page<MemberNotification> first = repository.findPage(1L, filter(Set.of()), 0, 2);
		Page<MemberNotification> second = repository.findPage(1L, filter(Set.of()), 1, 2);

		assertThat(ids(first.getContent())).containsExactly(5L, 4L);
		assertThat(ids(second.getContent())).containsExactly(3L, 2L);
		assertThat(first.getTotalElements()).isEqualTo(5);
	}

	@Test
	void 타입_선수_미읽음_필터가_조합된다() {
		insert(1, 1, PLAYER_SOLO_RANK_STARTED, "383", SAME_SECOND, false);
		insert(2, 1, PLAYER_SOLO_RANK_STARTED, "383", SAME_SECOND, true);
		insert(3, 1, PLAYER_SOLO_RANK_STARTED, "38", SAME_SECOND, false);
		insert(4, 1, SET_START, null, SAME_SECOND, false);
		insert(5, 1, SET_END, null, SAME_SECOND, true);
		insert(6, 1, COMMUNITY_LIKE, null, SAME_SECOND, false);
		insert(7, 2, PLAYER_SOLO_RANK_STARTED, "383", SAME_SECOND, false);

		assertThat(find(Set.of(), Set.of("383"), false)).containsExactly(2L, 1L);
		assertThat(find(Set.of(), Set.of("383", "38"), true)).containsExactly(3L, 1L);
		assertThat(find(Set.of(SET_START, SET_END), Set.of(), false)).containsExactly(5L, 4L);
		assertThat(find(Set.of(SET_START, SET_END), Set.of(), true)).containsExactly(4L);
		assertThat(find(MemberNotificationGroup.SUBSCRIPTION.types(), Set.of(), true)).containsExactly(4L, 3L, 1L);
		assertThat(find(MemberNotificationGroup.SUBSCRIPTION.types(), Set.of("383"), true)).containsExactly(1L);
		// 경기 알림에는 playerId 가 없다 — 조합하면 빈 목록이다.
		assertThat(find(Set.of(SET_END), Set.of("383"), false)).isEmpty();
	}

	@Test
	void 선택_삭제는_본인_것만_지우고_없는_ID는_무시한다() {
		insert(1, 1, SET_END, null, SAME_SECOND, false);
		insert(2, 1, SET_END, null, SAME_SECOND, false);
		insert(3, 2, SET_END, null, SAME_SECOND, false);

		assertThat(repository.deleteByMemberAndIds(1L, List.of(1L, 1L, 3L, 999L))).isEqualTo(1);
		assertThat(remainingIds()).containsExactly(2L, 3L);
	}

	@Test
	void 묶음_삭제와_읽음은_다른_묶음과_다른_회원을_건드리지_않는다() {
		insert(1, 1, SET_END, null, SAME_SECOND, false);
		insert(2, 1, PLAYER_SOLO_RANK_STARTED, "383", SAME_SECOND, false);
		insert(3, 1, COMMUNITY_LIKE, null, SAME_SECOND, false);
		insert(4, 2, SET_END, null, SAME_SECOND, false);

		assertThat(repository.markAllReadByMemberAndTypes(
				1L, MemberNotificationGroup.SOLO.types(), LocalDateTime.now())).isEqualTo(1);
		assertThat(repository.countByMember_IdAndReadAtIsNull(1L)).isEqualTo(2);

		assertThat(repository.deleteAllByMemberAndTypes(1L, MemberNotificationGroup.SUBSCRIPTION.types())).isEqualTo(2);
		assertThat(remainingIds()).containsExactly(3L, 4L);
	}

	private List<Long> find(Set<MemberNotificationType> types, Set<String> playerIds, boolean unreadOnly) {
		MemberNotificationFilter filter = new MemberNotificationFilter(types, playerIds, unreadOnly);
		List<Long> byCursor = ids(repository.findAfter(1L, filter, null, 20));
		assertThat(ids(repository.findPage(1L, filter, 0, 20).getContent())).isEqualTo(byCursor);
		return byCursor;
	}

	private static MemberNotificationFilter filter(Set<MemberNotificationType> types) {
		return new MemberNotificationFilter(types, Set.of(), false);
	}

	private static List<Long> ids(List<MemberNotification> notifications) {
		return notifications.stream().map(MemberNotification::getId).toList();
	}

	private List<Long> remainingIds() {
		return jdbc.queryForList("SELECT id FROM member_notification ORDER BY id", Long.class);
	}

	private void insert(long id, long memberId, MemberNotificationType type, String playerId,
			String createdAt, boolean read) {
		jdbc.update("INSERT INTO member_notification (id, member_id, type, title, data, read_at, created_at)"
						+ " VALUES (?, ?, ?, 't', ?, ?, ?)",
				id, memberId, type.name(), playerId == null ? null : "{\"playerId\":\"" + playerId + "\"}",
				read ? createdAt : null, createdAt);
	}
}
