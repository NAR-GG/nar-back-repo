package com.toy.nar.common.i18n;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;
import java.util.function.Function;

/**
 * 알림 한 건의 번역 문구(제목·본문). {@code body} 가 null 이면 원문 본문을 쓴다(사용자 글 미리보기 등).
 */
public record LocalizedText(String title, String body) {

	/** 한국어를 뺀 모든 언어의 문구를 만든다. */
	public static Map<AppLanguage, LocalizedText> translations(
			Function<AppLanguage, String> title, Function<AppLanguage, String> body) {
		Map<AppLanguage, LocalizedText> all = new EnumMap<>(AppLanguage.class);
		for (AppLanguage language : AppLanguage.TRANSLATED) {
			all.put(language, new LocalizedText(title.apply(language), body.apply(language)));
		}
		return Collections.unmodifiableMap(all);
	}

	/** 제목만 번역하고 본문은 원문을 쓴다. */
	public static Map<AppLanguage, LocalizedText> titles(Function<AppLanguage, String> title) {
		return translations(title, language -> null);
	}
}
