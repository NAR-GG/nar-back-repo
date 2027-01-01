package com.toy.nar.app.mobile.notification;

import com.toy.nar.app.mobile.notification.dto.PushSettingsResponse;
import com.toy.nar.domain.member.entity.Member;
import com.toy.nar.domain.member.repository.MemberRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class MobilePushSettingsServiceTest {

	private final MemberRepository memberRepository = mock(MemberRepository.class);
	private final Member member = Member.builder().name("테스터").tag("0001").build();

	@BeforeEach
	void setUp() {
		when(memberRepository.findById(1L)).thenReturn(Optional.of(member));
	}

	/** 시계 존이 UTC 여도 저장·응답은 KST 여야 한다. */
	private MobilePushSettingsService at(String instant) {
		return new MobilePushSettingsService(memberRepository, Clock.fixed(Instant.parse(instant), ZoneOffset.UTC));
	}

	@Test
	void 기본은_켜짐이고_정지_없음이다() {
		assertThat(at("2027-01-01T03:00:00Z").get(1L)).isEqualTo(new PushSettingsResponse(true, null));
	}

	@Test
	void 일시_정지는_KST_종료_시각을_저장하고_지나면_조회에서_사라진다() {
		PushSettingsResponse paused = at("2027-01-01T03:00:00.700Z").pause(1L, 60);

		assertThat(member.getPushPausedUntil()).isEqualTo(LocalDateTime.of(2027, 1, 1, 13, 0));
		assertThat(paused.pausedUntil()).isEqualTo(OffsetDateTime.parse("2027-01-01T13:00:00+09:00"));
		assertThat(at("2027-01-01T03:59:59Z").get(1L).pausedUntil()).isNotNull();
		assertThat(at("2027-01-01T04:00:00Z").get(1L).pausedUntil()).isNull();
	}

	@Test
	void 해제와_전체_끄기는_서로를_건드리지_않는다() {
		MobilePushSettingsService service = at("2027-01-01T03:00:00Z");
		service.pause(1L, 60);

		PushSettingsResponse off = service.updateEnabled(1L, false);
		assertThat(off.pushEnabled()).isFalse();
		assertThat(off.pausedUntil()).isNotNull();

		assertThat(service.resume(1L)).isEqualTo(new PushSettingsResponse(false, null));
	}
}
