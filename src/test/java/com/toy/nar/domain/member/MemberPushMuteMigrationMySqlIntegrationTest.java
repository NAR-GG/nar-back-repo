package com.toy.nar.domain.member;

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

/** V105 뒤에도 기존 회원과, 새 컬럼을 모르는 옛 파드가 넣는 회원이 모두 "푸시 켜짐·정지 없음" 인지 확인한다. */
@Testcontainers(disabledWithoutDocker = true)
class MemberPushMuteMigrationMySqlIntegrationTest {

	@Container
	static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.0.39")
			.withDatabaseName("nar_push_mute_test")
			.withUsername("test")
			.withPassword("test")
			.withInitScript("db/pre_v31_schema.sql");

	@Test
	void 기존_회원과_옛_파드가_넣은_회원은_푸시가_켜져_있다() {
		JdbcTemplate jdbc = new JdbcTemplate(
				new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword()));
		migrate("104");
		insertMember(jdbc, 1);

		migrate("105");
		insertMember(jdbc, 2);

		List<Map<String, Object>> rows = jdbc.queryForList(
				"SELECT push_enabled, push_paused_until FROM member ORDER BY id");
		assertThat(rows).hasSize(2).allSatisfy(row ->
				assertThat(row).containsEntry("push_enabled", true).containsEntry("push_paused_until", null));
	}

	private static void insertMember(JdbcTemplate jdbc, long id) {
		jdbc.update("INSERT INTO member (id, name, tag, role, created_at) VALUES (?, 'tester', ?, 'USER', NOW())",
				id, "000" + id);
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
