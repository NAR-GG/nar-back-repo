package com.toy.nar.api.mobile.notification;

import com.toy.nar.app.mobile.notification.MobileSpoilerSettingsService;
import com.toy.nar.app.mobile.notification.dto.SpoilerSettingsResponse;
import com.toy.nar.app.mobile.notification.dto.SpoilerSettingsUpdateRequest;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Mobile. 스포일러 방지 설정", description = "경기 스코어·승패 가리기(솔랭은 가리지 않는다). 푸시와 알림함 문구는 서버가, 앱 화면과 위젯은 앱이 가린다")
@SecurityRequirement(name = "bearerAuth")
@RestController
@RequestMapping("/api/mobile/me/spoiler-settings")
@RequiredArgsConstructor
public class MobileSpoilerSettingsController {

	private final MobileSpoilerSettingsService spoilerSettingsService;

	@Operation(summary = "내 스포일러 방지 설정 조회")
	@GetMapping
	public ResponseEntity<SpoilerSettingsResponse> get(@AuthenticationPrincipal Long memberId) {
		return ResponseEntity.ok(spoilerSettingsService.get(memberId));
	}

	@Operation(summary = "스포일러 방지 설정 변경", description = "세 항목을 모두 보낸다. 모두 가리기는 셋 다 true.")
	@PutMapping
	public ResponseEntity<SpoilerSettingsResponse> update(
			@AuthenticationPrincipal Long memberId,
			@Valid @RequestBody SpoilerSettingsUpdateRequest request) {
		return ResponseEntity.ok(spoilerSettingsService.update(memberId, request));
	}
}
