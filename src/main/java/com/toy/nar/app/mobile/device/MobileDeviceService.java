package com.toy.nar.app.mobile.device;

import com.toy.nar.common.i18n.AppLanguage;
import com.toy.nar.app.mobile.device.dto.MobileDeviceRegistrationRequest;
import com.toy.nar.app.mobile.device.dto.MobileDeviceResponse;
import com.toy.nar.domain.member.entity.Member;
import com.toy.nar.domain.member.entity.MemberDevice;
import com.toy.nar.domain.member.repository.MemberDeviceRepository;
import com.toy.nar.domain.member.repository.MemberRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class MobileDeviceService {

	private final MemberRepository memberRepository;
	private final MemberDeviceRepository deviceRepository;

	@Transactional
	public MobileDeviceResponse register(
			Long memberId,
			MobileDeviceRegistrationRequest request) {
		Member member = requireMember(memberId);
		MemberDevice device = deviceRepository.findByFcmToken(request.fcmToken())
				.orElseGet(() -> MemberDevice.builder()
						.member(member)
						.fcmToken(request.fcmToken())
						.platform(request.platform())
						.build());
		// 앱은 콜드 스타트마다 기기를 다시 등록한다 — 앱 언어를 바꾸면 다음 등록부터 푸시 문구가 따라간다.
		// 지원하지 않는 언어(ja 등)는 한국어로 남긴다.
		// 헤더 없는 등록(옛 앱·헤더를 안 싣는 경로)은 언어를 건드리지 않는다 — 영어 사용자가 조용히 한국어로 돌아가지 않게.
		String language = hasAcceptLanguage() ? AppLanguage.current().code() : null;
		device.register(member, request.platform(), language);
		return MobileDeviceResponse.from(deviceRepository.save(device));
	}

	@Transactional
	public void deactivate(Long memberId, Long deviceId) {
		requireMemberId(memberId);
		MemberDevice device = deviceRepository.findByIdAndMember_Id(deviceId, memberId)
				.orElseThrow(() -> new ResponseStatusException(
						HttpStatus.NOT_FOUND,
						"등록된 기기를 찾을 수 없습니다."));
		device.deactivate();
	}

	private Member requireMember(Long memberId) {
		requireMemberId(memberId);
		return memberRepository.findById(memberId)
				.orElseThrow(() -> new ResponseStatusException(
						HttpStatus.NOT_FOUND,
						"회원을 찾을 수 없습니다."));
	}

	private void requireMemberId(Long memberId) {
		if (memberId == null) {
			throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "로그인이 필요합니다.");
		}
	}

	private static boolean hasAcceptLanguage() {
		return RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes
				&& attributes.getRequest().getHeader(HttpHeaders.ACCEPT_LANGUAGE) != null;
	}
}
