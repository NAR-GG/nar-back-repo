package com.toy.nar.api.mobile.notification;

import com.toy.nar.app.mobile.notification.MemberNotificationService;
import com.toy.nar.app.mobile.notification.dto.MemberNotificationDeleteRequest;
import com.toy.nar.app.mobile.notification.dto.MemberNotificationListResponse;
import com.toy.nar.domain.member.entity.MemberNotificationGroup;
import com.toy.nar.domain.member.entity.MemberNotificationType;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

@Tag(name = "Mobile. 마이구독 알림", description = "마이구독 알림 리스트 전체 페이지 API")
@RestController
@RequestMapping("/api/mobile/me/notifications")
@RequiredArgsConstructor
public class MobileMemberNotificationController {

	private final MemberNotificationService notificationService;

	@Operation(summary = "알림 리스트 조회",
			description = "로그인한 회원이 받은 알림을 최신순으로 조회한다. type(여러 개 가능) 또는 "
					+ "group(COMMUNITY·SOLO·MATCH·SUBSCRIPTION) 으로 필터 — 미지정 시 서비스 공지를 뺀 전체, 둘 다 오면 type 만 적용. "
					+ "playerId(여러 개 가능)·unreadOnly 와 AND 로 조합된다. type 없이 group 만 있으면 "
					+ "unreadCount 도 그 묶음 기준이다. cursor=first 로 시작해 nextCursor 를 이어 보내면 "
					+ "커서 방식이고, 이때 page 는 무시하며 page·totalElements·totalPages 는 null 이다.")
	@SecurityRequirement(name = "bearerAuth")
	@GetMapping
	public ResponseEntity<MemberNotificationListResponse> getNotifications(
			@AuthenticationPrincipal Long memberId,
			@RequestParam(required = false) List<MemberNotificationType> type,
			@RequestParam(required = false) MemberNotificationGroup group,
			@RequestParam(required = false) List<Long> playerId,
			@RequestParam(defaultValue = "false") boolean unreadOnly,
			@RequestParam(required = false) String cursor,
			@RequestParam(defaultValue = "0") int page,
			@RequestParam(defaultValue = "20") int size) {
		return ResponseEntity.ok(notificationService.getNotifications(
				memberId, type, group, playerId, unreadOnly, cursor, page, size));
	}

	@Operation(summary = "알림 전체 읽음 처리",
			description = "미읽음 알림을 모두 읽음으로 표시하고 처리한 건수를 반환한다. group 이 있으면 그 묶음만, 없으면 서비스 공지를 뺀 전체. "
					+ "group 을 빈 값으로 보내면 400.")
	@SecurityRequirement(name = "bearerAuth")
	@PostMapping("/read")
	public ResponseEntity<Integer> markAllRead(
			@AuthenticationPrincipal Long memberId,
			@RequestParam(required = false) MemberNotificationGroup group,
			HttpServletRequest request) {
		rejectEmptyGroup(group, request);
		return ResponseEntity.ok(notificationService.markAllRead(memberId, group));
	}

	@Operation(summary = "알림 단건 읽음 처리")
	@SecurityRequirement(name = "bearerAuth")
	@PostMapping("/{notificationId}/read")
	public ResponseEntity<Void> markRead(
			@AuthenticationPrincipal Long memberId,
			@PathVariable Long notificationId) {
		notificationService.markRead(memberId, notificationId);
		return ResponseEntity.noContent().build();
	}

	@Operation(summary = "알림 전체 삭제",
			description = "회원의 알림을 모두 삭제하고 삭제 건수를 반환한다. group 이 있으면 그 묶음만, 없으면 서비스 공지를 뺀 전체. "
					+ "group 을 빈 값으로 보내면 400.")
	@SecurityRequirement(name = "bearerAuth")
	@DeleteMapping
	public ResponseEntity<Integer> deleteAll(
			@AuthenticationPrincipal Long memberId,
			@RequestParam(required = false) MemberNotificationGroup group,
			HttpServletRequest request) {
		rejectEmptyGroup(group, request);
		return ResponseEntity.ok(notificationService.deleteAll(memberId, group));
	}

	/**
	 * {@code ?group=} 은 null 로 변환돼 '묶음 없음 = 전체'와 구분되지 않는다. 클라이언트가 값을 못 채운
	 * 요청이 커뮤니티 알림까지 모두 지우지 않도록, 파라미터가 있는데 값이 비었으면 막는다.
	 */
	private static void rejectEmptyGroup(MemberNotificationGroup group, HttpServletRequest request) {
		if (group == null && request.getParameterMap().containsKey("group")) {
			throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "group 값이 비어 있습니다.");
		}
	}

	@Operation(summary = "알림 선택 삭제",
			description = "ID 목록(1~100개)으로 삭제하고 실제 삭제 건수를 반환한다. 이미 없거나 본인 것이 아닌 ID 는 무시한다.")
	@SecurityRequirement(name = "bearerAuth")
	@PostMapping("/delete")
	public ResponseEntity<Integer> deleteByIds(
			@AuthenticationPrincipal Long memberId,
			@Valid @RequestBody MemberNotificationDeleteRequest request) {
		return ResponseEntity.ok(notificationService.deleteByIds(memberId, request.ids()));
	}

	@Operation(summary = "알림 단건 삭제")
	@SecurityRequirement(name = "bearerAuth")
	@DeleteMapping("/{notificationId}")
	public ResponseEntity<Void> delete(
			@AuthenticationPrincipal Long memberId,
			@PathVariable Long notificationId) {
		notificationService.delete(memberId, notificationId);
		return ResponseEntity.noContent().build();
	}
}
