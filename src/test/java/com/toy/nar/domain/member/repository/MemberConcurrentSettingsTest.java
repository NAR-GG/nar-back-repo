package com.toy.nar.domain.member.repository;

import com.toy.nar.domain.member.entity.Member;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;

/** 같은 회원을 읽어 둔 트랜잭션들이 차례로 커밋해도 서로의 설정을 옛 값으로 되돌리지 않는지 확인한다. */
@DataJpaTest(properties = {
		"spring.flyway.enabled=false",
		"spring.jpa.hibernate.ddl-auto=create-drop"
})
@ContextConfiguration(classes = MemberPushMuteQueryTest.TestJpaConfiguration.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class MemberConcurrentSettingsTest {

	@Autowired
	private EntityManagerFactory emf;

	@Test
	void 겹친_설정_저장은_서로_다른_칸이면_모두_남는다() {
		Member saved = Member.builder().name("테스터").tag("0001").build();
		try (EntityManager em = emf.createEntityManager()) {
			em.getTransaction().begin();
			em.persist(saved);
			em.getTransaction().commit();
		}
		LocalDateTime until = LocalDateTime.of(2027, 1, 1, 13, 0);

		try {
			commitOverlapped(saved.getId(), List.of(
					member -> member.updatePushEnabled(false),
					member -> member.pausePushUntil(until),
					member -> member.updateQuietHours(true, LocalTime.of(2, 0), LocalTime.of(9, 0)),
					member -> member.updateProfile("새이름", "0002", null, null)));

			try (EntityManager em = emf.createEntityManager()) {
				Member member = em.find(Member.class, saved.getId());
				assertThat(member.isPushEnabled()).isFalse();
				assertThat(member.getPushPausedUntil()).isEqualTo(until);
				assertThat(member.isQuietHoursEnabled()).isTrue();
				assertThat(member.getQuietStartTime()).isEqualTo(LocalTime.of(2, 0));
				assertThat(member.getNickname()).isEqualTo("새이름#0002");
			}
		} finally {
			try (EntityManager em = emf.createEntityManager()) {
				em.getTransaction().begin();
				em.remove(em.find(Member.class, saved.getId()));
				em.getTransaction().commit();
			}
		}
	}

	/** 전원이 먼저 읽고, 그 뒤 하나씩 바꿔 커밋한다. */
	private void commitOverlapped(Long memberId, List<Consumer<Member>> changes) {
		List<EntityManager> sessions = changes.stream().map(change -> emf.createEntityManager()).toList();
		try {
			List<Member> loaded = sessions.stream().map(em -> {
				em.getTransaction().begin();
				return em.find(Member.class, memberId);
			}).toList();
			for (int i = 0; i < changes.size(); i++) {
				changes.get(i).accept(loaded.get(i));
				sessions.get(i).getTransaction().commit();
			}
		} finally {
			sessions.forEach(em -> {
				if (em.getTransaction().isActive()) {
					em.getTransaction().rollback();
				}
				em.close();
			});
		}
	}
}
