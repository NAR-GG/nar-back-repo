package com.toy.nar.app.mobile.notification.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

@Schema(description = "알림 선택 삭제 요청")
public record MemberNotificationDeleteRequest(
		@Schema(description = "삭제할 알림 ID(1~100개)", example = "[101, 102]")
		@NotEmpty
		@Size(max = 100)
		List<@NotNull Long> ids) {
}
