package com.toy.nar.app.mobile.notification.dto;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

/** 지금부터 [minutes] 분 동안 일시 정지. 종료 시각은 기기 시계가 어긋날 수 있어 서버가 계산한다. */
public record PushPauseRequest(@NotNull @Min(1) @Max(MAX_MINUTES) Integer minutes) {

	/** 7일. 그보다 길게 끄려면 전체 푸시 끄기를 쓴다. */
	static final int MAX_MINUTES = 7 * 24 * 60;
}
