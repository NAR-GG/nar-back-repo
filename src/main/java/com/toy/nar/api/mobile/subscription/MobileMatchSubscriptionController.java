package com.toy.nar.api.mobile.subscription;

import com.toy.nar.api.mobile.subscription.dto.MatchSubscribeRequest;
import com.toy.nar.app.mobile.schedule.MobileScheduleService;
import com.toy.nar.app.mobile.schedule.dto.SubscribedMatchListResponse;
import com.toy.nar.app.mobile.subscription.MobileMatchSubscriptionService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import com.toy.nar.api.mobile.subscription.dto.MatchSubscriptionToggleRequest;
import com.toy.nar.app.mobile.subscription.dto.MatchSubscriptionResponse;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@Tag(name = "Mobile. 경기 예약 알림", description = "특정 경기 예약 알림 구독 API. 팀 구독과 별개로 경기 단위로 세트 시작/종료/라이브 이벤트를 받는다.")
@SecurityRequirement(name = "bearerAuth")
@RestController
@RequestMapping("/api/mobile/me/match-subscriptions")
@RequiredArgsConstructor
public class MobileMatchSubscriptionController {

	private final MobileMatchSubscriptionService subscriptionService;
	private final MobileScheduleService scheduleService;

	@Operation(summary = "내 경기 예약 구독 목록 조회",
			description = "구독 중인 경기 ID 목록. 앱이 경기 리스트에서 벨 상태를 표시하는 데 쓴다.")
	@GetMapping
	public ResponseEntity<List<String>> getSubscriptions(@AuthenticationPrincipal Long memberId) {
		return ResponseEntity.ok(subscriptionService.getSubscribedMatchIds(memberId));
	}

	@Operation(summary = "알림 신청한 경기 목록 조회",
			description = "경기 단위로 신청한 경기 중 아직 끝나지 않은 것을 경기 정보와 함께 이른 순으로 내려준다. "
					+ "팀 구독으로 알림을 받는 경기는 포함하지 않는다.")
	@GetMapping("/matches")
	public ResponseEntity<SubscribedMatchListResponse> getSubscribedMatches(
			@AuthenticationPrincipal Long memberId,
			@Parameter(description = "UTC 기준 오프셋(분, 동쪽 +). date·scheduledTime을 이 기준으로 표시. 생략하면 540(KST). 범위 -720~840", example = "540")
			@RequestParam(required = false) Integer utcOffset) {
		var matches = scheduleService.getSubscribedMatches(memberId, MobileScheduleService.resolveOffset(utcOffset));
		return ResponseEntity.ok(new SubscribedMatchListResponse(matches.size(), matches));
	}

	@Operation(summary = "경기 예약 구독 추가", description = "이미 구독 중이면 멱등하게 통과한다.")
	@PostMapping
	public ResponseEntity<Void> subscribe(
			@AuthenticationPrincipal Long memberId,
			@Valid @RequestBody MatchSubscribeRequest request) {
		subscriptionService.subscribe(memberId, request.matchId(), request.toggles());
		return ResponseEntity.noContent().build();
	}

	@Operation(summary = "경기 예약 구독 알림 상태 조회",
			description = "그 경기의 알림 토글 상태. 구독 중이 아니면 subscribed=false 와 기본값을 돌려준다.")
	@GetMapping("/{matchId}")
	public ResponseEntity<MatchSubscriptionResponse> getSubscription(
			@AuthenticationPrincipal Long memberId,
			@Parameter(description = "조회할 경기 ID") @PathVariable String matchId) {
		return ResponseEntity.ok(subscriptionService.getSubscription(memberId, matchId));
	}

	@Operation(summary = "경기 예약 구독 알림 토글 변경",
			description = "구독은 유지한 채 알림 종류만 켜고 끈다. 보내지 않은 필드는 기존 값을 유지한다.")
	@PutMapping("/{matchId}")
	public ResponseEntity<Void> updateToggles(
			@AuthenticationPrincipal Long memberId,
			@Parameter(description = "구독 중인 경기 ID") @PathVariable String matchId,
			@RequestBody MatchSubscriptionToggleRequest request) {
		subscriptionService.updateToggles(memberId, matchId, request.toggles());
		return ResponseEntity.noContent().build();
	}

	@Operation(summary = "경기 예약 구독 해제")
	@DeleteMapping("/{matchId}")
	public ResponseEntity<Void> unsubscribe(
			@AuthenticationPrincipal Long memberId,
			@Parameter(description = "구독 해제할 경기 ID") @PathVariable String matchId) {
		subscriptionService.unsubscribe(memberId, matchId);
		return ResponseEntity.noContent().build();
	}
}
