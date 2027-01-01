package com.toy.nar.api.mobile.notification;

import com.toy.nar.app.mobile.notification.MobilePushSettingsService;
import com.toy.nar.app.mobile.notification.dto.PushPauseRequest;
import com.toy.nar.app.mobile.notification.dto.PushSettingsResponse;
import com.toy.nar.app.mobile.notification.dto.PushSettingsUpdateRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Mobile. 전체 푸시 설정", description = "전체 푸시 on/off 와 일시 정지. 막힌 동안에도 알림함에는 쌓인다")
@SecurityRequirement(name = "bearerAuth")
@RestController
@RequestMapping("/api/mobile/me/push-settings")
@RequiredArgsConstructor
public class MobilePushSettingsController {

	private final MobilePushSettingsService pushSettingsService;

	@Operation(summary = "내 전체 푸시 설정 조회")
	@GetMapping
	public ResponseEntity<PushSettingsResponse> get(@AuthenticationPrincipal Long memberId) {
		return ResponseEntity.ok(pushSettingsService.get(memberId));
	}

	@Operation(summary = "전체 푸시 켜기/끄기", description = "일시 정지 상태는 건드리지 않는다.")
	@PutMapping
	public ResponseEntity<PushSettingsResponse> update(
			@AuthenticationPrincipal Long memberId,
			@Valid @RequestBody PushSettingsUpdateRequest request) {
		return ResponseEntity.ok(pushSettingsService.updateEnabled(memberId, request.pushEnabled()));
	}

	@Operation(summary = "알림 일시 정지", description = "지금부터 minutes 분(1~10080). 시간이 지나면 저절로 풀린다.")
	@PutMapping("/pause")
	public ResponseEntity<PushSettingsResponse> pause(
			@AuthenticationPrincipal Long memberId,
			@Valid @RequestBody PushPauseRequest request) {
		return ResponseEntity.ok(pushSettingsService.pause(memberId, request.minutes()));
	}

	@Operation(summary = "알림 일시 정지 해제")
	@DeleteMapping("/pause")
	public ResponseEntity<PushSettingsResponse> resume(@AuthenticationPrincipal Long memberId) {
		return ResponseEntity.ok(pushSettingsService.resume(memberId));
	}
}
