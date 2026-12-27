package com.toy.nar.app.lolesports.repository;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;

/** V102 가 CBLOL-BRAZIL 행만 CBLOL 로 합치고, 비어 있는 시즌만 채우는지 실제 MySQL 에서 검증한다. */
@Testcontainers(disabledWithoutDocker = true)
class CblolBrazilMergeMigrationMySqlIntegrationTest {

	@Container
	static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.0.39")
			.withDatabaseName("nar_cblol_merge_test")
			.withUsername("test")
			.withPassword("test")
			.withInitScript("db/pre_v31_schema.sql");

	@Test
	void mergesCblolBrazilRowsAndFillsMissingSeason() {
		migrateTo("101");
		JdbcTemplate jdbc = new JdbcTemplate(
				new DriverManagerDataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword()));
		insert(jdbc, "br-2024", "CBLOL-BRAZIL", "2024-09-07 16:00:00", null, null);
		insert(jdbc, "br-2026-s1", "CBLOL-BRAZIL", "2026-01-17 16:00:00", null, null);
		insert(jdbc, "br-2026-s2", "CBLOL-BRAZIL", "2026-06-07 23:00:00", null, null);
		insert(jdbc, "br-2026-s3", "CBLOL-BRAZIL", "2026-10-11 20:00:00", null, null);
		insert(jdbc, "br-2027", "CBLOL-BRAZIL", "2027-02-14 16:00:00", null, null);
		insert(jdbc, "br-outside", "CBLOL-BRAZIL", "2026-10-12 16:00:00", null, null);
		insert(jdbc, "br-filled", "CBLOL-BRAZIL", "2026-02-01 16:00:00", 2025, "Cup");
		insert(jdbc, "lck", "LCK", "2026-02-01 08:00:00", null, null);

		migrateTo("102");

		assertThat(jdbc.queryForList(
				"SELECT CONCAT_WS('|', id, league_name, season_year, season_split) FROM league_match", String.class))
				.containsExactlyInAnyOrder(
						"br-2024|CBLOL|2024|Split 2",
						"br-2026-s1|CBLOL|2026|Split 1",
						"br-2026-s2|CBLOL|2026|Split 2",
						"br-2026-s3|CBLOL|2026|Split 3",
						"br-2027|CBLOL|2027|Split 1",
						"br-outside|CBLOL",
						"br-filled|CBLOL|2025|Cup",
						"lck|LCK");
	}

	private static void migrateTo(String version) {
		Flyway.configure()
				.dataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword())
				.locations("classpath:db/migration")
				.baselineOnMigrate(true)
				.baselineVersion(MigrationVersion.fromVersion("30"))
				.target(version)
				.load()
				.migrate();
	}

	private static void insert(JdbcTemplate jdbc, String id, String league, String date, Integer year, String split) {
		jdbc.update("INSERT INTO league_match (id, league_name, match_date, state, season_year, season_split) "
				+ "VALUES (?, ?, ?, 'completed', ?, ?)", id, league, date, year, split);
	}
}
