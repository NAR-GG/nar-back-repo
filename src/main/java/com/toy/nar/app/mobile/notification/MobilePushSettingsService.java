package com.toy.nar.app.mobile.notification;

import com.toy.nar.app.mobile.notification.dto.PushSettingsResponse;
import com.toy.nar.domain.member.entity.Member;
import com.toy.nar.domain.member.repository.MemberRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;

/** 전체 푸시 on/off 와 일시 정지. 발송 판정은 {@code QuietHoursResolver} 가 한다. */
@Service
@RequiredArgsConstructor
public class MobilePushSettingsService {

	private static final ZoneId KOREA = ZoneId.of("Asia/Seoul");

	private final MemberRepository memberRepository;
	private final Clock clock;

	@Transactional(readOnly = true)
	public PushSettingsResponse get(Long memberId) {
		return toResponse(findMember(memberId));
	}

	@Transactional
	public PushSettingsResponse updateEnabled(Long memberId, boolean enabled) {
		Member member = findMember(memberId);
		member.updatePushEnabled(enabled);
		return toResponse(member);
	}

	/** 이미 정지 중이면 지금부터 다시 센다. */
	@Transactional
	public PushSettingsResponse pause(Long memberId, int minutes) {
		Member member = findMember(memberId);
		// DATETIME 은 초 단위라, 응답과 저장값이 어긋나지 않게 여기서 자른다.
		member.pausePushUntil(now().plusMinutes(minutes).truncatedTo(ChronoUnit.SECONDS));
		return toResponse(member);
	}

	@Transactional
	public PushSettingsResponse resume(Long memberId) {
		Member member = findMember(memberId);
		member.pausePushUntil(null);
		return toResponse(member);
	}

	private LocalDateTime now() {
		return LocalDateTime.now(clock.withZone(KOREA));
	}

	private Member findMember(Long memberId) {
		if (memberId == null) {
			throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "로그인이 필요합니다.");
		}
		return memberRepository.findById(memberId)
				.orElseThrow(() -> new ResponseStatusException(
						HttpStatus.NOT_FOUND, "회원을 찾을 수 없습니다."));
	}

	private PushSettingsResponse toResponse(Member member) {
		LocalDateTime until = member.getPushPausedUntil();
		boolean paused = until != null && now().isBefore(until);
		return new PushSettingsResponse(
				member.isPushEnabled(),
				paused ? until.atZone(KOREA).toOffsetDateTime() : null);
	}
}
