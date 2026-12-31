package com.toy.nar.domain.member;

import com.toy.nar.common.i18n.AppLanguage;
import com.toy.nar.common.i18n.LocalizedText;
import com.toy.nar.domain.member.entity.MemberNotificationType;
import com.toy.nar.domain.member.repository.MemberNotificationRepositoryImpl;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** V104 를 V103 상태의 기존 알림 위에 적용해도 옛 행이 그대로이고, 새 적재는 언어별 칸을 채우는지 확인한다. */
@Testcontainers(disabledWithoutDocker = true)
class MemberNotificationVietnameseMigrationMySqlIntegrationTest {

	@Container
	static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.0.39")
			.withDatabaseName("nar_notification_vi_test")
			.withUsername("test")
			.withPassword("test")
			.withInitScript("db/pre_v31_schema.sql");

	@Test
	void 기존_알림은_그대로이고_새_알림은_언어별_칸에_남는다() {
		JdbcTemplate jdbc = new JdbcTemplate(
				new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword()));
		migrate("103");
		jdbc.update("INSERT INTO member (id, name, tag, role, created_at) VALUES (1, 'tester', '0001', 'USER', NOW())");
		jdbc.update("INSERT INTO member_notification (member_id, type, title, body, created_at, title_en, body_en)"
				+ " VALUES (1, 'SET_END', '옛 알림', '본문', NOW(), 'Old', 'Body')");

		migrate("104");
		new MemberNotificationRepositoryImpl(jdbc).insertAll(
				List.of(1L), MemberNotificationType.SET_END, "T1 2세트 종료", "본문", Map.of(), Map.of(
						AppLanguage.EN, new LocalizedText("T1 Game 2 ended", "en"),
						AppLanguage.VI, new LocalizedText("T1: Ván 2 đã kết thúc", "Trận đấu đã kết thúc")));

		List<Map<String, Object>> rows = jdbc.queryForList(
				"SELECT title, title_en, body_en, title_vi, body_vi FROM member_notification ORDER BY id");
		assertThat(rows.get(0)).containsEntry("title", "옛 알림").containsEntry("title_en", "Old")
				.containsEntry("body_en", "Body").containsEntry("title_vi", null).containsEntry("body_vi", null);
		assertThat(rows.get(1)).containsEntry("title", "T1 2세트 종료").containsEntry("title_en", "T1 Game 2 ended")
				.containsEntry("title_vi", "T1: Ván 2 đã kết thúc").containsEntry("body_vi", "Trận đấu đã kết thúc");
	}

	private static void migrate(String target) {
		Flyway.configure()
				.dataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword())
				.locations("classpath:db/migration")
				.baselineOnMigrate(true)
				.baselineVersion(MigrationVersion.fromVersion("30"))
				.target(target)
				.load()
				.migrate();
	}
}
