package com.toy.nar.domain.member.repository.dto;

/**
 * 결과를 뺀 문구가 필요한 회원. 이 목록에 있으면 알림함은 항상 결과를 빼고,
 * 푸시는 {@code pushScoreHidden} 일 때만 뺀다(앱 내 경기결과만 가린 회원은 푸시를 그대로 받는다).
 */
public record MemberSpoilerShield(Long memberId, boolean pushScoreHidden) {
}
