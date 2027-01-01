package com.toy.nar.app.mobile.device;

import com.toy.nar.app.mobile.device.dto.MobileDeviceRegistrationRequest;
import com.toy.nar.domain.member.entity.Member;
import com.toy.nar.domain.member.entity.MemberDevice;
import com.toy.nar.domain.member.entity.MobileDevicePlatform;
import com.toy.nar.domain.member.repository.MemberDeviceRepository;
import com.toy.nar.domain.member.repository.MemberRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.server.ResponseStatusException;

import java.util.Locale;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MobileDeviceServiceTest {

	@Mock
	private MemberRepository memberRepository;

	@Mock
	private MemberDeviceRepository deviceRepository;

	private MobileDeviceService service;

	@BeforeEach
	void setUp() {
		service = new MobileDeviceService(memberRepository, deviceRepository);
	}

	@Test
	void registersNewDeviceAndReactivatesExistingToken() {
		Member member = member(7L);
		when(memberRepository.findById(7L)).thenReturn(Optional.of(member));
		when(deviceRepository.findByFcmToken("token"))
				.thenReturn(Optional.empty())
				.thenReturn(Optional.of(MemberDevice.builder()
						.member(member)
						.fcmToken("token")
						.platform(MobileDevicePlatform.ANDROID)
						.build()));
		when(deviceRepository.save(any(MemberDevice.class)))
				.thenAnswer(invocation -> {
					MemberDevice device = invocation.getArgument(0);
					ReflectionTestUtils.setField(device, "id", 3L);
					return device;
				});

		var created = service.register(
				7L,
				new MobileDeviceRegistrationRequest("token", MobileDevicePlatform.ANDROID));
		var updated = service.register(
				7L,
				new MobileDeviceRegistrationRequest("token", MobileDevicePlatform.IOS));

		assertThat(created.deviceId()).isEqualTo(3L);
		assertThat(updated.platform()).isEqualTo(MobileDevicePlatform.IOS);
		assertThat(updated.active()).isTrue();
	}

	@Test
	void 등록_요청의_Accept_Language_로_언어를_남기고_헤더가_없으면_그대로_둔다() {
		Member member = member(7L);
		MemberDevice device = MemberDevice.builder()
				.member(member).fcmToken("token").platform(MobileDevicePlatform.IOS).build();
		when(memberRepository.findById(7L)).thenReturn(Optional.of(member));
		when(deviceRepository.findByFcmToken("token")).thenReturn(Optional.of(device));
		when(deviceRepository.save(any(MemberDevice.class))).thenAnswer(invocation -> invocation.getArgument(0));
		MobileDeviceRegistrationRequest request = new MobileDeviceRegistrationRequest("token", MobileDevicePlatform.IOS);

		try {
			register(request, "en-US", Locale.US);
			assertThat(device.getLanguage()).isEqualTo("en");
			// 헤더 없는 재등록(옛 앱·헤더 없는 경로)은 영어 사용자를 한국어로 되돌리지 않는다.
			register(request, null, Locale.KOREAN);
			assertThat(device.getLanguage()).isEqualTo("en");
			register(request, "ko-KR", Locale.KOREA);
			assertThat(device.getLanguage()).isEqualTo("ko");
			register(request, "vi-VN,vi;q=0.9,en;q=0.8", Locale.forLanguageTag("vi-VN"));
			assertThat(device.getLanguage()).isEqualTo("vi");
			// 지원하지 않는 언어는 한국어.
			register(request, "ja-JP", Locale.JAPAN);
			assertThat(device.getLanguage()).isEqualTo("ko");
		} finally {
			RequestContextHolder.resetRequestAttributes();
			LocaleContextHolder.resetLocaleContext();
		}
	}

	/** DispatcherServlet 이 하는 일(요청·로케일 컨텍스트)을 흉내 내고 등록한다. */
	private void register(MobileDeviceRegistrationRequest request, String acceptLanguage, Locale resolved) {
		MockHttpServletRequest http = new MockHttpServletRequest();
		if (acceptLanguage != null) {
			http.addHeader("Accept-Language", acceptLanguage);
		}
		RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(http));
		LocaleContextHolder.setLocale(resolved);
		service.register(7L, request);
	}

	@Test
	void deactivatesOnlyOwnedDevice() {
		MemberDevice device = MemberDevice.builder()
				.member(member(7L))
				.fcmToken("token")
				.platform(MobileDevicePlatform.ANDROID)
				.build();
		when(deviceRepository.findByIdAndMember_Id(3L, 7L)).thenReturn(Optional.of(device));

		service.deactivate(7L, 3L);

		assertThat(device.isActive()).isFalse();
	}

	@Test
	void rejectsUnauthenticatedRegistration() {
		assertThatThrownBy(() -> service.register(
				null,
				new MobileDeviceRegistrationRequest("token", MobileDevicePlatform.ANDROID)))
				.isInstanceOf(ResponseStatusException.class)
				.hasMessageContaining("로그인");
	}

	private Member member(Long id) {
		Member member = Member.builder().name("용맹한바론").tag("0000").email("test@example.com").build();
		ReflectionTestUtils.setField(member, "id", id);
		return member;
	}
}
