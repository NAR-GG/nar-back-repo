package com.toy.nar.app.mobile.notification.dto;

import java.time.OffsetDateTime;

/** 전체 푸시 설정. [pausedUntil] 은 지금 일시 정지 중일 때만 값이 있다(+09:00). */
public record PushSettingsResponse(
		boolean pushEnabled,
		OffsetDateTime pausedUntil) {
}
