package com.toy.nar.domain.member.repository;

/** 전 회원 발송용 (회원, 토큰) 한 쌍. */
public record MemberDeviceToken(Long memberId, String token) {
}
