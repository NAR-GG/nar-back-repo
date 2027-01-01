package com.toy.nar.domain.member.repository;

/** 푸시를 언어별로 나눌 때 쓰는 (토큰, 언어 코드) 한 쌍. */
public record DeviceTokenLanguage(String token, String language) {
}
