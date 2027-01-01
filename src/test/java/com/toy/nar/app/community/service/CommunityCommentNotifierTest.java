package com.toy.nar.app.community.service;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.toy.nar.app.mobile.notification.MemberNotificationService;
import com.toy.nar.app.mobile.push.MobilePushGateway;
import com.toy.nar.app.mobile.push.MobilePushMessage;
import com.toy.nar.app.mobile.push.QuietAwarePushSender;
import com.toy.nar.common.i18n.AppLanguage;
import com.toy.nar.common.i18n.LocalizedText;
import com.toy.nar.domain.community.repository.CommunityInteractionRepository;
import com.toy.nar.domain.member.entity.MemberDevice;
import com.toy.nar.domain.member.entity.MemberNotificationType;
import com.toy.nar.domain.member.repository.MemberDeviceRepository;

/** 댓글 알림 수신자 판정 — 자기 자신·차단·중복(원글 작성자 == 답글 대상)을 거른다. */
class CommunityCommentNotifierTest {

	private final MemberDeviceRepository devices = mock(MemberDeviceRepository.class);
	private final CommunityInteractionRepository interactions = mock(CommunityInteractionRepository.class);
	private final MemberNotificationService notifications = mock(MemberNotificationService.class);
	private final MobilePushGateway gateway = mock(MobilePushGateway.class);
	private final QuietAwarePushSender quietSender = mock(QuietAwarePushSender.class);

	private final CommunityCommentNotifier notifier = new CommunityCommentNotifier(
			devices, interactions, notifications, gateway, quietSender);

	private CommunityCommentCreatedEvent event(Long postAuthorId, Long replyTargetId, long authorId) {
		return new CommunityCommentCreatedEvent(1L, 10L, authorId, "작성자#0001",
				postAuthorId, replyTargetId, "댓글 내용");
	}

	@Test
	void 원글_작성자에게_COMMENT_알림이_기록된다() {
		when(interactions.findBlockedMemberIds(2L)).thenReturn(List.of());
		when(devices.findByMember_IdAndActiveTrue(anyLong())).thenReturn(List.of());

		notifier.onCommentCreated(event(2L, null, 7L));

		verify(notifications).record(eq(2L), eq(MemberNotificationType.COMMUNITY_COMMENT),
				any(), any(), any(), any());
	}

	@Test
	void 알림함과_푸시에_영어_베트남어_제목을_싣고_본문은_원문이다() {
		MemberDevice device = mock(MemberDevice.class);
		when(device.getFcmToken()).thenReturn("token");
		when(devices.findByMember_IdAndActiveTrue(2L)).thenReturn(List.of(device));
		when(gateway.isAvailable()).thenReturn(true);

		notifier.onCommentCreated(event(2L, null, 7L));

		Map<String, String> data = Map.of("type", "COMMUNITY_COMMENT", "postId", "1", "commentId", "10");
		verify(notifications).record(2L, MemberNotificationType.COMMUNITY_COMMENT,
				"작성자#0001님이 내 글에 댓글을 남겼어요", "댓글 내용", data, Map.of(
						AppLanguage.EN, new LocalizedText("작성자#0001 commented on your post", null),
						AppLanguage.VI, new LocalizedText("작성자#0001 đã bình luận về bài viết của bạn", null)));
		verify(quietSender).send(Map.of(2L, List.of("token")), new MobilePushMessage(
				"작성자#0001님이 댓글을 남겼습니다", "댓글 내용", data, Map.of(
						AppLanguage.EN, new LocalizedText("작성자#0001 commented", null),
						AppLanguage.VI, new LocalizedText("작성자#0001 đã bình luận", null))));
	}

	@Test
	void 자기_글에_단_댓글은_알림이_없다() {
		notifier.onCommentCreated(event(7L, null, 7L));
		verify(notifications, never()).record(any(), any(), any(), any(), any(), any());
	}

	@Test
	void 답글_대상이_원글_작성자면_REPLY_하나만_간다() {
		when(interactions.findBlockedMemberIds(2L)).thenReturn(List.of());
		when(devices.findByMember_IdAndActiveTrue(anyLong())).thenReturn(List.of());

		notifier.onCommentCreated(event(2L, 2L, 7L));

		verify(notifications).record(eq(2L), eq(MemberNotificationType.COMMUNITY_REPLY),
				any(), any(), any(), any());
		verify(notifications, never()).record(any(), eq(MemberNotificationType.COMMUNITY_COMMENT),
				any(), any(), any(), any());
	}

	@Test
	void 글_알림을_꺼둔_수신자에게는_알림이_없다() {
		when(interactions.findBlockedMemberIds(2L)).thenReturn(List.of());
		when(interactions.isNotificationMuted(1L, 2L)).thenReturn(true);

		notifier.onCommentCreated(event(2L, null, 7L));

		verify(notifications, never()).record(any(), any(), any(), any(), any(), any());
	}

	@Test
	void 수신자가_작성자를_차단했으면_알림이_없다() {
		when(interactions.findBlockedMemberIds(2L)).thenReturn(List.of(7L));

		notifier.onCommentCreated(event(2L, null, 7L));

		verify(notifications, never()).record(any(), any(), any(), any(), any(), any());
	}
}
