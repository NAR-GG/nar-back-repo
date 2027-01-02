package com.toy.nar.app.mobile.notification.dto;

import jakarta.validation.constraints.NotNull;

/** 세 항목을 함께 보낸다. "모든 스포일러 가리기"는 셋을 같은 값으로 보내면 된다. */
public record SpoilerSettingsUpdateRequest(
		@NotNull Boolean inAppResultHidden,
		@NotNull Boolean pushScoreHidden,
		@NotNull Boolean widgetScoreHidden) {
}
