package com.toy.nar.domain.member.repository;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.orm.jpa.TestEntityManager;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.test.context.ContextConfiguration;

import com.toy.nar.domain.member.entity.Member;
import com.toy.nar.domain.member.entity.MemberTeamNotificationSubscription;
import com.toy.nar.domain.participant.entity.Team;

/** 팀 구독 해제가 멱등인지 — 두 번째 삭제는 예외 없이 0건이고 다른 구독은 남는다. */
@DataJpaTest(properties = {
		"spring.flyway.enabled=false",
		"spring.jpa.hibernate.ddl-auto=create-drop"})
@ContextConfiguration(classes = MemberTeamNotificationSubscriptionDeleteTest.TestJpaConfiguration.class)
class MemberTeamNotificationSubscriptionDeleteTest {

	@SpringBootConfiguration
	@EnableAutoConfiguration
	@EntityScan(basePackages = "com.toy.nar.domain")
	@EnableJpaRepositories(basePackageClasses = MemberTeamNotificationSubscriptionRepository.class)
	static class TestJpaConfiguration {
	}

	@Autowired
	private TestEntityManager em;

	@Autowired
	private MemberTeamNotificationSubscriptionRepository repository;

	@Test
	void 같은_구독을_두_번_지워도_예외_없이_0건() {
		Member member = em.persist(Member.builder().name("앨리스").tag("0001").email("a@test").build());
		Team t1 = em.persist(Team.builder().name("T1").code("T1").imageUrl("t1.png").build());
		Team gen = em.persist(Team.builder().name("GEN").code("GEN").imageUrl("gen.png").build());
		em.persist(new MemberTeamNotificationSubscription(member, t1));
		em.persist(new MemberTeamNotificationSubscription(member, gen));
		em.flush();

		assertThat(repository.deleteByMemberIdAndTeamId(member.getId(), t1.getId())).isEqualTo(1);
		assertThat(repository.deleteByMemberIdAndTeamId(member.getId(), t1.getId())).isZero();
		assertThat(repository.findByMember_Id(member.getId()))
				.extracting(s -> s.getTeam().getCode()).containsExactly("GEN");
	}
}
