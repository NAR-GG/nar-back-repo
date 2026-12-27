package com.toy.nar.domain.participant.repository;

import com.toy.nar.domain.participant.entity.Player;
import com.toy.nar.domain.participant.entity.PlayerRiotAccount;
import com.toy.nar.domain.participant.entity.PlayerRiotAccountChangeSource;
import com.toy.nar.domain.participant.entity.PlayerRiotAccountHistory;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.orm.jpa.TestEntityManager;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.util.ReflectionTestUtils;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

/** V103 이 실제 MySQL 에서 돌고 엔티티 매핑과 맞는지 검증한다. */
@Testcontainers(disabledWithoutDocker = true)
@DataJpaTest(properties = {
		"spring.flyway.enabled=true",
		"spring.flyway.baseline-on-migrate=true",
		"spring.flyway.baseline-version=30",
		"spring.jpa.hibernate.ddl-auto=none"})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class PlayerRiotAccountHistoryMigrationMySqlIntegrationTest {

	@Container
	static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.0.39")
			.withInitScript("db/pre_v31_schema.sql");

	@DynamicPropertySource
	static void datasource(DynamicPropertyRegistry registry) {
		registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
		registry.add("spring.datasource.username", MYSQL::getUsername);
		registry.add("spring.datasource.password", MYSQL::getPassword);
		registry.add("spring.datasource.driver-class-name", MYSQL::getDriverClassName);
	}

	@Autowired
	private TestEntityManager em;
	@Autowired
	private PlayerRiotAccountHistoryRepository repository;
	@Autowired
	private JdbcTemplate jdbc;

	@Test
	void 마이그레이션한_테이블에_엔티티가_저장된다() {
		// 이력 테이블은 FK 가 없고 테스트용 기본 스키마의 player_riot_account 는 축약본이라, 원본 행은 저장하지 않는다.
		Player player = Player.builder().name("Zeka").build();
		ReflectionTestUtils.setField(player, "id", 207L);
		PlayerRiotAccount account = PlayerRiotAccount.builder()
				.player(player).riotId("95190213del#KR1").gameName("95190213del").tagLine("KR1")
				.platform("KR").puuid("puuid-dead").primaryAccount(true).enabled(true).build();
		ReflectionTestUtils.setField(account, "id", 11L);

		Long id = repository.saveAndFlush(new PlayerRiotAccountHistory(
				account,
				new PlayerRiotAccountHistory.Identity("suis#kr7", "KR", "puuid-suis"),
				PlayerRiotAccountChangeSource.ADMIN_ADD_SECONDARY,
				LocalDateTime.of(2026, 12, 28, 6, 0))).getId();
		em.clear();

		assertThat(repository.findById(id)).get().satisfies(h -> {
			assertThat(h.getPlayerId()).isEqualTo(207L);
			assertThat(h.getPlayerRiotAccountId()).isEqualTo(11L);
			assertThat(h.getPreviousRiotId()).isEqualTo("suis#kr7");
			assertThat(h.getSource()).isEqualTo(PlayerRiotAccountChangeSource.ADMIN_ADD_SECONDARY);
			assertThat(h.getChangedAt()).isEqualTo(LocalDateTime.of(2026, 12, 28, 6, 0));
		});
		assertThat(jdbc.queryForObject("SELECT table_collation FROM information_schema.tables "
				+ "WHERE table_schema = DATABASE() AND table_name = 'player_riot_account_history'", String.class))
				.isEqualTo("utf8mb4_unicode_ci");
	}
}
