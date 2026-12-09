package com.toy.nar.app.mobile.push;

import java.util.Map;

/**
 * 푸시 한 건. {@code titleEn}·{@code bodyEn} 은 영어 기기(member_device.language='en')에 보낼 문구이고,
 * null 이면 영어 기기에도 한국어 문구가 간다.
 */
public record MobilePushMessage(
		String title,
		String body,
		Map<String, String> data,
		String titleEn,
		String bodyEn) {

	public MobilePushMessage(String title, String body, Map<String, String> data) {
		this(title, body, data, null, null);
	}

	public boolean hasEnglish() {
		return titleEn != null;
	}

	/** 영어 기기용 메시지. 영어 문구가 없는 칸은 한국어 그대로. */
	public MobilePushMessage english() {
		return new MobilePushMessage(titleEn != null ? titleEn : title, bodyEn != null ? bodyEn : body, data);
	}
}
