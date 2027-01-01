package com.toy.nar.app.mobile.notification.dto;

import com.toy.nar.common.i18n.AppLanguage;
import com.toy.nar.common.i18n.LocalizedText;
import com.toy.nar.domain.member.entity.MemberNotification;
import com.toy.nar.domain.member.entity.MemberNotificationType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.i18n.LocaleContextHolder;

import java.util.Locale;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class MemberNotificationItemLanguageTest {

	@AfterEach
	void reset() {
		LocaleContextHolder.resetLocaleContext();
	}

	@Test
	void 영어_요청은_영어_문구를_없으면_한국어를() {
		MemberNotification both = new MemberNotification(null, MemberNotificationType.SET_END,
				"T1 2세트 종료", "T1 1 vs 1 GEN · 2세트 종료", Map.of(), Map.of(
						AppLanguage.EN, new LocalizedText("T1 Game 2 ended", "T1 1 vs 1 GEN · Game 2 ended"),
						AppLanguage.VI, new LocalizedText("T1: Ván 2 đã kết thúc", "T1 1 vs 1 GEN · Ván 2 đã kết thúc")));
		MemberNotification titleOnly = new MemberNotification(null, MemberNotificationType.COMMUNITY_LIKE,
				"A님이 내 글을 좋아해요", "글 제목", Map.of(), Map.of(
						AppLanguage.EN, new LocalizedText("A liked your post", null),
						AppLanguage.VI, new LocalizedText("A đã thích bài viết của bạn", null)));
		// V104 이전에 영어 칸만 채워 저장된 알림.
		MemberNotification englishOnly = new MemberNotification(null, MemberNotificationType.SET_END,
				"T1 1세트 종료", "본문", Map.of(), Map.of(AppLanguage.EN, new LocalizedText("T1 Game 1 ended", "Body")));
		MemberNotification old = new MemberNotification(null, MemberNotificationType.SET_END, "옛 알림", "본문", Map.of());

		assertThat(MemberNotificationListResponse.Item.from(both).title()).isEqualTo("T1 2세트 종료");

		LocaleContextHolder.setLocale(Locale.ENGLISH);
		assertThat(MemberNotificationListResponse.Item.from(both).title()).isEqualTo("T1 Game 2 ended");
		assertThat(MemberNotificationListResponse.Item.from(both).body()).isEqualTo("T1 1 vs 1 GEN · Game 2 ended");
		// 본문이 사용자 글 미리보기라 영어 칸이 비면 원문 본문.
		assertThat(MemberNotificationListResponse.Item.from(titleOnly).title()).isEqualTo("A liked your post");
		assertThat(MemberNotificationListResponse.Item.from(titleOnly).body()).isEqualTo("글 제목");
		assertThat(MemberNotificationListResponse.Item.from(old).title()).isEqualTo("옛 알림");

		LocaleContextHolder.setLocale(Locale.forLanguageTag("vi-VN"));
		assertThat(MemberNotificationListResponse.Item.from(both).title()).isEqualTo("T1: Ván 2 đã kết thúc");
		assertThat(MemberNotificationListResponse.Item.from(both).body()).isEqualTo("T1 1 vs 1 GEN · Ván 2 đã kết thúc");
		assertThat(MemberNotificationListResponse.Item.from(titleOnly).title()).isEqualTo("A đã thích bài viết của bạn");
		assertThat(MemberNotificationListResponse.Item.from(titleOnly).body()).isEqualTo("글 제목");
		assertThat(MemberNotificationListResponse.Item.from(englishOnly).title()).isEqualTo("T1 1세트 종료");
		assertThat(MemberNotificationListResponse.Item.from(old).title()).isEqualTo("옛 알림");
	}
}
