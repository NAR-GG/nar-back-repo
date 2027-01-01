package com.toy.nar.app.mobile.notification.dto;

import com.toy.nar.common.i18n.AppLanguage;
import com.toy.nar.common.i18n.LocalizedText;
import com.toy.nar.domain.member.entity.MemberNotification;
import com.toy.nar.domain.member.entity.MemberNotificationType;
import io.swagger.v3.oas.annotations.media.Schema;
import org.springframework.data.domain.Page;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

@Schema(description = "마이구독 알림 리스트 전체 페이지 응답")
public record MemberNotificationListResponse(
		List<Item> notifications,
		@Schema(description = "미읽음 알림 수. type 없이 group 만 보내면 그 묶음 기준, 그 외에는 전체 기준", example = "3")
		long unreadCount,
		@Schema(description = "페이지 번호. 커서 방식이면 null", nullable = true)
		Integer page,
		int size,
		@Schema(description = "전체 건수. 커서 방식이면 세지 않으므로 null", nullable = true)
		Long totalElements,
		@Schema(description = "전체 페이지 수. 커서 방식이면 null", nullable = true)
		Integer totalPages,
		@Schema(description = "커서 방식의 다음 커서. 마지막 페이지이거나 page 방식이면 null", nullable = true)
		String nextCursor) {

	public static MemberNotificationListResponse ofPage(Page<MemberNotification> page, long unreadCount) {
		return new MemberNotificationListResponse(
				toItems(page.getContent()),
				unreadCount,
				page.getNumber(),
				page.getSize(),
				page.getTotalElements(),
				page.getTotalPages(),
				null);
	}

	public static MemberNotificationListResponse ofCursor(
			List<MemberNotification> notifications, long unreadCount, int size, String nextCursor) {
		return new MemberNotificationListResponse(
				toItems(notifications), unreadCount, null, size, null, null, nextCursor);
	}

	private static List<Item> toItems(List<MemberNotification> notifications) {
		return notifications.stream().map(Item::from).toList();
	}

	public record Item(
			Long id,
			@Schema(description = "알림 종류", example = "SET_END")
			MemberNotificationType type,
			String title,
			String body,
			@Schema(description = "딥링크·참조 식별자(playerId/matchId/gameId/setNumber 등)")
			Map<String, String> data,
			@Schema(description = "읽음 여부", example = "false")
			boolean read,
			LocalDateTime createdAt) {

		/** 요청 언어(Accept-Language)의 문구가 있는 알림은 그 언어로, 없으면 한국어로. */
		public static Item from(MemberNotification n) {
			LocalizedText text = n.textIn(AppLanguage.current());
			return new Item(
					n.getId(),
					n.getType(),
					text.title(),
					text.body(),
					n.getData(),
					n.isRead(),
					n.getCreatedAt());
		}
	}
}
