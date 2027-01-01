package com.toy.nar.domain.member.repository;

import com.toy.nar.app.mobile.push.QuietHoursResolver;
import com.toy.nar.domain.member.entity.Member;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.domain.EntityScan;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.test.context.ContextConfiguration;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;

/** 발송 판정 조회를 실제 JPQL 로 돌린다. resolver 단위 테스트는 리포지토리를 mock 해 where 절을 못 본다. */
@DataJpaTest(properties = {
		"spring.flyway.enabled=false",
		"spring.jpa.hibernate.ddl-auto=create-drop",
		"spring.jpa.properties.hibernate.generate_statistics=true"
})
@ContextConfiguration(classes = MemberPushMuteQueryTest.TestJpaConfiguration.class)
class MemberPushMuteQueryTest {

	@SpringBootConfiguration
	@EnableAutoConfiguration
	@EntityScan(basePackages = "com.toy.nar.domain")
	@EnableJpaRepositories(basePackageClasses = MemberRepository.class)
	static class TestJpaConfiguration {
	}

	/** KST 2027-01-01 12:00. */
	private static final Clock NOON = Clock.fixed(Instant.parse("2027-01-01T03:00:00Z"), ZoneOffset.UTC);

	@Autowired
	private MemberRepository memberRepository;

	@Autowired
	private EntityManager em;

	@Autowired
	private EntityManagerFactory emf;

	@Test
	void 푸시를_끄거나_정지했거나_잠자기인_회원만_한_번의_쿼리로_가려낸다() {
		List<Long> ids = new ArrayList<>();
		for (int i = 0; i < 1_000; i++) {
			ids.add(save(member -> { }));
		}
		Long off = save(member -> member.updatePushEnabled(false));
		Long paused = save(member -> member.pausePushUntil(LocalDateTime.of(2027, 1, 1, 12, 1)));
		Long expired = save(member -> member.pausePushUntil(LocalDateTime.of(2027, 1, 1, 12, 0)));
		Long quiet = save(member -> member.updateQuietHours(true, LocalTime.of(11, 0), LocalTime.of(13, 0)));
		ids.addAll(List.of(off, paused, expired, quiet));
		em.flush();
		em.clear();
		Statistics statistics = emf.unwrap(SessionFactory.class).getStatistics();
		statistics.clear();

		assertThat(new QuietHoursResolver(memberRepository, NOON).quietMemberIds(ids))
				.containsExactlyInAnyOrder(off, paused, quiet);

		assertThat(statistics.getPrepareStatementCount()).isEqualTo(1);
	}

	private Long save(Consumer<Member> settings) {
		Member member = Member.builder().name("테스터").tag("0001").build();
		settings.accept(member);
		em.persist(member);
		return member.getId();
	}
}
