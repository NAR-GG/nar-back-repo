package com.toy.nar.app.mobile.notification;

import com.toy.nar.app.mobile.notification.dto.SpoilerSettingsResponse;
import com.toy.nar.app.mobile.notification.dto.SpoilerSettingsUpdateRequest;
import com.toy.nar.domain.member.entity.Member;
import com.toy.nar.domain.member.repository.MemberRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class MobileSpoilerSettingsServiceTest {

	private final MemberRepository memberRepository = mock(MemberRepository.class);
	private final MobileSpoilerSettingsService service = new MobileSpoilerSettingsService(memberRepository);

	@BeforeEach
	void setUp() {
		when(memberRepository.findById(1L))
				.thenReturn(Optional.of(Member.builder().name("테스터").tag("0001").build()));
	}

	@Test
	void 기본은_모두_꺼짐이다() {
		assertThat(service.get(1L)).isEqualTo(new SpoilerSettingsResponse(false, false, false, false));
	}

	@Test
	void 항목은_따로_저장되고_셋이_다_켜졌을_때만_모두_가리기다() {
		service.update(1L, new SpoilerSettingsUpdateRequest(false, true, false));
		assertThat(service.get(1L)).isEqualTo(new SpoilerSettingsResponse(false, false, true, false));

		service.update(1L, new SpoilerSettingsUpdateRequest(true, true, false));
		assertThat(service.get(1L)).isEqualTo(new SpoilerSettingsResponse(false, true, true, false));

		service.update(1L, new SpoilerSettingsUpdateRequest(true, true, true));
		assertThat(service.get(1L)).isEqualTo(new SpoilerSettingsResponse(true, true, true, true));

		service.update(1L, new SpoilerSettingsUpdateRequest(true, true, false));
		assertThat(service.get(1L).allHidden()).isFalse();
	}

	@Test
	void 없는_회원은_404다() {
		assertThatThrownBy(() -> service.get(2L)).isInstanceOf(ResponseStatusException.class)
				.hasMessageContaining("404");
	}
}
