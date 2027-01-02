package com.toy.nar.app.mobile.notification.dto;

/** 스포일러 방지 설정. [allHidden] 은 세 항목이 모두 켜졌는지를 계산한 값이다(저장하지 않는다). */
public record SpoilerSettingsResponse(
		boolean allHidden,
		boolean inAppResultHidden,
		boolean pushScoreHidden,
		boolean widgetScoreHidden) {
}
