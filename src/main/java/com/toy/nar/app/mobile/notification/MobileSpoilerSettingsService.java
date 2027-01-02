package com.toy.nar.app.mobile.notification;

import com.toy.nar.app.mobile.notification.dto.SpoilerSettingsResponse;
import com.toy.nar.app.mobile.notification.dto.SpoilerSettingsUpdateRequest;
import com.toy.nar.domain.member.entity.Member;
import com.toy.nar.domain.member.repository.MemberRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/** 스포일러 방지 설정. 푸시·알림함 반영은 {@code QuietAwarePushSender} 와 각 푸시 서비스가 한다. */
@Service
@RequiredArgsConstructor
public class MobileSpoilerSettingsService {

	private final MemberRepository memberRepository;

	@Transactional(readOnly = true)
	public SpoilerSettingsResponse get(Long memberId) {
		return toResponse(findMember(memberId));
	}

	@Transactional
	public SpoilerSettingsResponse update(Long memberId, SpoilerSettingsUpdateRequest request) {
		Member member = findMember(memberId);
		member.updateSpoilerSettings(
				request.inAppResultHidden(), request.pushScoreHidden(), request.widgetScoreHidden());
		return toResponse(member);
	}

	private Member findMember(Long memberId) {
		if (memberId == null) {
			throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "로그인이 필요합니다.");
		}
		return memberRepository.findById(memberId)
				.orElseThrow(() -> new ResponseStatusException(
						HttpStatus.NOT_FOUND, "회원을 찾을 수 없습니다."));
	}

	private static SpoilerSettingsResponse toResponse(Member member) {
		return new SpoilerSettingsResponse(
				member.isInAppResultHidden() && member.isPushScoreHidden() && member.isWidgetScoreHidden(),
				member.isInAppResultHidden(),
				member.isPushScoreHidden(),
				member.isWidgetScoreHidden());
	}
}
