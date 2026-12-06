package com.toy.nar.domain.participant.repository;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;

import org.hibernate.Hibernate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;

import com.toy.nar.domain.participant.entity.Player;

/**
 * 백오피스 선수 수정 응답이 트랜잭션 밖(OSIV off)에서 currentTeam 을 직렬화하므로 함께 로딩되는지 검증한다.
 *
 * <p>마이그레이션은 MySQL 전용 문법이라 H2에서는 엔티티 기반 스키마(create-drop)를 사용한다.
 */
@DataJpaTest(properties = {
		"spring.flyway.enabled=false",
		"spring.jpa.hibernate.ddl-auto=create-drop"
})
class PlayerRepositoryCurrentTeamTest {

	@Autowired
	private PlayerRepository playerRepository;

	@PersistenceContext
	private EntityManager em;

	@Test
	@DisplayName("findWithCurrentTeamById는 currentTeam을 즉시 로딩한다(OSIV off 직렬화 대비)")
	void findWithCurrentTeamById_initializesCurrentTeam() {
		exec("INSERT INTO teams (team_id, team_name, team_code) VALUES (10, 'T1', 'T1')");
		exec("INSERT INTO players (player_id, player_name, role, current_team_id) VALUES (1, 'faker', 'Mid', 10)");
		em.flush();
		em.clear();

		Player found = playerRepository.findWithCurrentTeamById(1L).orElseThrow();

		assertThat(Hibernate.isInitialized(found.getCurrentTeam())).isTrue();
		assertThat(found.getCurrentTeam().getName()).isEqualTo("T1");
	}

	private void exec(String sql) {
		em.createNativeQuery(sql).executeUpdate();
	}
}
