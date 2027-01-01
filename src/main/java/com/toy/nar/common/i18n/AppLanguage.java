package com.toy.nar.common.i18n;

import org.springframework.context.i18n.LocaleContext;
import org.springframework.context.i18n.LocaleContextHolder;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * 서버가 문구를 만드는 언어. 원문은 한국어이고 나머지는 번역이다.
 *
 * <p>여기 없는 언어(ja 등)와 언어를 모르는 경우는 한국어다. 언어를 더할 때는 상수를 추가하면
 * 문구를 만드는 {@code switch} 들이 컴파일 오류로 빠진 곳을 알려 준다. 알림함은
 * {@code member_notification} 에 칸(title_xx·body_xx)을 더해야 한다.
 */
public enum AppLanguage {
	KO("ko", "ko_KR"),
	EN("en", "en_US"),
	VI("vi", "vi_VN");

	/** 한국어 원문에서 옮겨야 하는 언어들. */
	public static final List<AppLanguage> TRANSLATED =
			Arrays.stream(values()).filter(language -> language != KO).toList();

	private final String code;
	private final String ddragonLocale;

	AppLanguage(String code, String ddragonLocale) {
		this.code = code;
		this.ddragonLocale = ddragonLocale;
	}

	/** {@code member_device.language} 에 저장하는 값. */
	public String code() {
		return code;
	}

	public String ddragonLocale() {
		return ddragonLocale;
	}

	/** 모르는 코드·null 은 한국어. */
	public static AppLanguage fromCode(String code) {
		for (AppLanguage language : values()) {
			if (language.code.equals(code)) {
				return language;
			}
		}
		return KO;
	}

	/**
	 * 지금 요청의 언어. DispatcherServlet 이 {@code spring.web.locale-resolver=accept-header} 로 채운 값을 본다.
	 * 요청 밖(스케줄러·푸시)은 언제나 한국어다 — JVM 기본 로케일을 따라가지 않게 컨텍스트가 없으면 KO.
	 */
	public static AppLanguage current() {
		LocaleContext context = LocaleContextHolder.getLocaleContext();
		Locale locale = context == null ? null : context.getLocale();
		return locale == null ? KO : fromCode(locale.getLanguage());
	}
}
