package com.toy.nar.app.mobile.push;

import com.toy.nar.common.i18n.AppLanguage;
import com.toy.nar.common.i18n.LocalizedText;

import java.util.Map;
import java.util.function.Function;

/**
 * 푸시 한 건. {@code title}·{@code body} 는 한국어 원문이고, {@code translations} 는 그 언어 기기
 * (member_device.language)에 보낼 문구다. 번역이 없는 언어의 기기에는 한국어 문구가 간다.
 *
 * <p>{@code spoilerFree} 는 스포일러 방지를 켠 회원에게 대신 보낼, 경기 스코어·승패를 뺀 메시지다(data 포함).
 * 가릴 것이 없는 알림이면 null 이다. 솔랭 결과는 가리지 않으므로 항상 null 이다.</p>
 */
public record MobilePushMessage(
		String title,
		String body,
		Map<String, String> data,
		Map<AppLanguage, LocalizedText> translations,
		MobilePushMessage spoilerFree) {

	public MobilePushMessage(
			String title, String body, Map<String, String> data, Map<AppLanguage, LocalizedText> translations) {
		this(title, body, data, translations, null);
	}

	public MobilePushMessage(String title, String body, Map<String, String> data) {
		this(title, body, data, Map.of());
	}

	/** 언어마다 문구를 만드는 함수로 원문과 모든 번역을 한 번에 채운다. */
	public static MobilePushMessage localized(
			Function<AppLanguage, String> title,
			Function<AppLanguage, String> body,
			Map<String, String> data) {
		return new MobilePushMessage(title.apply(AppLanguage.KO), body.apply(AppLanguage.KO), data,
				LocalizedText.translations(title, body));
	}

	public MobilePushMessage withData(Map<String, String> data) {
		return new MobilePushMessage(title, body, data, translations, spoilerFree);
	}

	public MobilePushMessage withSpoilerFree(MobilePushMessage spoilerFree) {
		return new MobilePushMessage(title, body, data, translations, spoilerFree);
	}

	/** 그 언어 기기용 메시지. 번역이 없으면 원문, 본문 번역만 없으면 본문만 원문. */
	public MobilePushMessage in(AppLanguage language) {
		LocalizedText text = translations.get(language);
		if (text == null) {
			return this;
		}
		return new MobilePushMessage(text.title(), text.body() != null ? text.body() : body, data);
	}
}
