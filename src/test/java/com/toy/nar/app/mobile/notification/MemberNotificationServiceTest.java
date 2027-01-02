package com.toy.nar.app.mobile.notification;

import com.toy.nar.app.mobile.notification.dto.MemberNotificationListResponse;
import com.toy.nar.common.error.ErrorCode;
import com.toy.nar.common.error.exception.CustomException;
import com.toy.nar.domain.member.entity.Member;
import com.toy.nar.domain.member.entity.MemberNotification;
import com.toy.nar.domain.member.entity.MemberNotificationGroup;
import com.toy.nar.domain.member.entity.MemberNotificationType;
import com.toy.nar.domain.member.repository.MemberNotificationCursor;
import com.toy.nar.domain.member.repository.MemberNotificationFilter;
import com.toy.nar.domain.member.repository.MemberNotificationRepository;
import com.toy.nar.domain.member.repository.MemberRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.lenient;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MemberNotificationServiceTest {

	@Mock
	private MemberNotificationRepository notificationRepository;

	@Mock
	private MemberRepository memberRepository;

	@BeforeEach
	void memberExists() {
		// requireLogin 이 탈퇴 회원을 401 로 걸러내므로 정상 회원 전제를 깔아둔다.
		lenient().when(memberRepository.existsById(anyLong())).thenReturn(true);
	}

	private MemberNotificationService service() {
		return new MemberNotificationService(notificationRepository, memberRepository);
	}

	@Test
	void recordSavesFeedRowWithMemberReference() {
		Member member = member(7L);
		when(memberRepository.getReferenceById(7L)).thenReturn(member);

		service().record(7L, MemberNotificationType.SET_END, "T1 세트 종료",
				"T1 vs GEN · 1세트 종료", Map.of("matchId", "m1"));

		ArgumentCaptor<MemberNotification> captor = ArgumentCaptor.forClass(MemberNotification.class);
		verify(notificationRepository).save(captor.capture());
		MemberNotification saved = captor.getValue();
		assertThat(saved.getType()).isEqualTo(MemberNotificationType.SET_END);
		assertThat(saved.getTitle()).isEqualTo("T1 세트 종료");
		assertThat(saved.getData()).containsEntry("matchId", "m1");
		assertThat(saved.getMember()).isSameAs(member);
	}

	@Test
	void recordIgnoresMissingMemberOrType() {
		service().record(null, MemberNotificationType.SET_END, "t", "b", Map.of());
		service().record(7L, null, "t", "b", Map.of());
		verify(notificationRepository, never()).save(any());
	}

	@Test
	void getNotificationsWithoutTypeReturnsAllWithUnreadCount() {
		MemberNotification read = notification(1L, MemberNotificationType.SET_START, true);
		MemberNotification unread = notification(2L, MemberNotificationType.LIVE_EVENT, false);
		when(notificationRepository.findPage(7L, filter(Set.of()), 0, 20))
				.thenReturn(new PageImpl<>(List.of(unread, read), PageRequest.of(0, 20), 2));
		when(notificationRepository.countByMember_IdAndReadAtIsNull(7L)).thenReturn(1L);

		MemberNotificationListResponse response = list(null, null, null);

		assertThat(response.notifications()).hasSize(2);
		assertThat(response.unreadCount()).isEqualTo(1L);
		assertThat(response.page()).isZero();
		assertThat(response.totalElements()).isEqualTo(2L);
		assertThat(response.totalPages()).isEqualTo(1);
		assertThat(response.nextCursor()).isNull();
		assertThat(response.notifications().get(0).read()).isFalse();
	}

	@Test
	void getNotificationsWithTypesFiltersByTypesAndCountsAllUnread() {
		Set<MemberNotificationType> types = Set.of(MemberNotificationType.SET_END, MemberNotificationType.SET_START);
		when(notificationRepository.findPage(7L, filter(types), 0, 20)).thenReturn(emptyPage());
		when(notificationRepository.countByMember_IdAndReadAtIsNull(7L)).thenReturn(9L);

		assertThat(list(List.copyOf(types), null, null).unreadCount()).isEqualTo(9L);
	}

	@Test
	void getNotificationsWithGroupFiltersListAndUnreadCount() {
		when(notificationRepository.findPage(7L, filter(MemberNotificationGroup.COMMUNITY.types()), 0, 20))
				.thenReturn(emptyPage());
		when(notificationRepository.countByMember_IdAndTypeInAndReadAtIsNull(
				7L, MemberNotificationGroup.COMMUNITY.types())).thenReturn(4L);

		// 미읽음도 그룹 기준 — 경기 알림 미읽음이 커뮤니티 벨 배지에 새면 안 된다.
		assertThat(list(null, MemberNotificationGroup.COMMUNITY, null).unreadCount()).isEqualTo(4L);
		verify(notificationRepository, never()).countByMember_IdAndReadAtIsNull(any());
	}

	@Test
	void getNotificationsPrefersTypeOverGroup() {
		when(notificationRepository.findPage(
				7L, filter(Set.of(MemberNotificationType.COMMUNITY_COMMENT)), 0, 20)).thenReturn(emptyPage());
		when(notificationRepository.countByMember_IdAndReadAtIsNull(7L)).thenReturn(3L);

		assertThat(list(List.of(MemberNotificationType.COMMUNITY_COMMENT),
				MemberNotificationGroup.COMMUNITY, null).unreadCount()).isEqualTo(3L);
	}

	@Test
	void subscriptionGroupIsSoloPlusMatchPlusNoticeWithoutCommunity() {
		Set<MemberNotificationType> expected = new HashSet<>(MemberNotificationGroup.SOLO.types());
		expected.addAll(MemberNotificationGroup.MATCH.types());
		expected.add(MemberNotificationType.SERVICE_NOTICE);

		assertThat(MemberNotificationGroup.SUBSCRIPTION.types()).isEqualTo(expected)
				.doesNotContainAnyElementsOf(MemberNotificationGroup.COMMUNITY.types());
	}

	@Test
	void cursorReadsOneExtraRowAndNeverCountsTotal() {
		MemberNotification third = notification(3L, MemberNotificationType.SET_END, false);
		MemberNotification second = notification(2L, MemberNotificationType.SET_END, false);
		MemberNotification first = notification(1L, MemberNotificationType.SET_END, false);
		MemberNotificationFilter filter = new MemberNotificationFilter(
				MemberNotificationGroup.SUBSCRIPTION.types(), Set.of("383"), true);
		when(notificationRepository.findAfter(7L, filter, null, 3)).thenReturn(List.of(third, second, first));
		when(notificationRepository.findAfter(7L, filter, MemberNotificationCursor.of(second), 3))
				.thenReturn(List.of(first));

		MemberNotificationListResponse page1 = service().getNotifications(
				7L, null, MemberNotificationGroup.SUBSCRIPTION, List.of(383L), true, "first", 5, 2);
		MemberNotificationListResponse page2 = service().getNotifications(
				7L, null, MemberNotificationGroup.SUBSCRIPTION, List.of(383L), true, page1.nextCursor(), 0, 2);

		assertThat(page1.notifications()).extracting(MemberNotificationListResponse.Item::id).containsExactly(3L, 2L);
		assertThat(page1.page()).isNull();
		assertThat(page1.totalElements()).isNull();
		assertThat(page1.totalPages()).isNull();
		assertThat(page2.notifications()).extracting(MemberNotificationListResponse.Item::id).containsExactly(1L);
		assertThat(page2.nextCursor()).isNull();
		verify(notificationRepository, never()).findPage(any(), any(), anyInt(), anyInt());
	}

	@ParameterizedTest
	@ValueSource(strings = {"", "not-a-cursor", "MjAyNy0wMS0wMVQwMDowMA", "fDE"})
	void malformedCursorIsBadRequest(String cursor) {
		assertThatThrownBy(() -> list(null, null, cursor))
				.isInstanceOfSatisfying(CustomException.class,
						e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT_VALUE));
	}

	@ParameterizedTest
	@ValueSource(strings = {"+10000-01-01T00:00", "-9999-01-01T00:00", "0999-12-31T23:59:59",
			"9999-12-31T23:59:59.999999999"})
	void cursorOutsideDatetimeRangeIsBadRequest(String createdAt) {
		String cursor = new MemberNotificationCursor(LocalDateTime.parse(createdAt), 1L).encode();

		assertThatThrownBy(() -> list(null, null, cursor))
				.isInstanceOfSatisfying(CustomException.class,
						e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.INVALID_INPUT_VALUE));
	}

	@Test
	void markAllReadWithGroupOnlyTouchesGroupTypes() {
		when(notificationRepository.markAllReadByMemberAndTypes(
				eq(7L), eq(MemberNotificationGroup.COMMUNITY.types()), any())).thenReturn(2);

		assertThat(service().markAllRead(7L, MemberNotificationGroup.COMMUNITY)).isEqualTo(2);
		verify(notificationRepository, never()).markAllReadByMember(any(), any());
	}

	@Test
	void markAllReadWithoutGroupTouchesEverything() {
		when(notificationRepository.markAllReadByMember(eq(7L), any())).thenReturn(5);

		assertThat(service().markAllRead(7L, null)).isEqualTo(5);
		verify(notificationRepository, never()).markAllReadByMemberAndTypes(any(), any(), any());
	}

	@Test
	void markReadLoadsScopedToMemberAndMarks() {
		MemberNotification notification = notification(9L, MemberNotificationType.SET_START, false);
		when(notificationRepository.findByIdAndMember_Id(9L, 7L)).thenReturn(java.util.Optional.of(notification));

		service().markRead(7L, 9L);

		assertThat(notification.isRead()).isTrue();
	}

	@Test
	void getNotificationsRequiresLogin() {
		assertThatThrownBy(() -> service().getNotifications(null, null, null, null, false, null, 0, 20))
				.isInstanceOf(ResponseStatusException.class);
	}

	@Test
	void deleteRemovesWhenOwnedByMember() {
		when(notificationRepository.deleteByIdAndMember_Id(9L, 7L)).thenReturn(1);

		service().delete(7L, 9L);

		verify(notificationRepository).deleteByIdAndMember_Id(9L, 7L);
	}

	@Test
	void deleteThrowsNotFoundWhenNotOwnedOrMissing() {
		when(notificationRepository.deleteByIdAndMember_Id(9L, 7L)).thenReturn(0);

		assertThatThrownBy(() -> service().delete(7L, 9L))
				.isInstanceOf(ResponseStatusException.class);
	}

	@Test
	void deleteAllReturnsDeletedCount() {
		when(notificationRepository.deleteAllByMember(7L)).thenReturn(3);

		assertThat(service().deleteAll(7L, null)).isEqualTo(3);
	}

	@Test
	void deleteAllWithGroupOnlyTouchesGroupTypes() {
		when(notificationRepository.deleteAllByMemberAndTypes(7L, MemberNotificationGroup.SUBSCRIPTION.types()))
				.thenReturn(2);

		assertThat(service().deleteAll(7L, MemberNotificationGroup.SUBSCRIPTION)).isEqualTo(2);
		verify(notificationRepository, never()).deleteAllByMember(any());
	}

	@Test
	void deleteRequiresLogin() {
		assertThatThrownBy(() -> service().deleteByIds(null, List.of(9L)))
				.isInstanceOf(ResponseStatusException.class);
		assertThatThrownBy(() -> service().delete(null, 9L))
				.isInstanceOf(ResponseStatusException.class);
		assertThatThrownBy(() -> service().deleteAll(null, null))
				.isInstanceOf(ResponseStatusException.class);
		verify(notificationRepository, never()).deleteByIdAndMember_Id(any(), any());
		verify(notificationRepository, never()).deleteAllByMember(any());
	}

	private MemberNotificationListResponse list(
			List<MemberNotificationType> types, MemberNotificationGroup group, String cursor) {
		return service().getNotifications(7L, types, group, null, false, cursor, 0, 20);
	}

	private static MemberNotificationFilter filter(Set<MemberNotificationType> types) {
		return new MemberNotificationFilter(types, Set.of(), false);
	}

	private static PageImpl<MemberNotification> emptyPage() {
		return new PageImpl<>(List.of(), PageRequest.of(0, 20), 0);
	}

	private Member member(Long id) {
		Member member = Member.builder().name("nick").tag("0000").email("a@b.c").build();
		ReflectionTestUtils.setField(member, "id", id);
		return member;
	}

	private MemberNotification notification(Long id, MemberNotificationType type, boolean read) {
		MemberNotification n = new MemberNotification(member(7L), type, "title", "body", Map.of());
		ReflectionTestUtils.setField(n, "id", id);
		if (read) {
			ReflectionTestUtils.setField(n, "readAt", LocalDateTime.now());
		}
		return n;
	}
}
