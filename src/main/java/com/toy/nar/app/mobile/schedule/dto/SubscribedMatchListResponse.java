package com.toy.nar.app.mobile.schedule.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;

@Schema(description = "알림 신청한 경기 목록")
public record SubscribedMatchListResponse(
		@Schema(description = "알림 신청한 경기 수. matches 의 길이와 같다", example = "2")
		int count,
		@Schema(description = "아직 끝나지 않은 신청 경기. 시작이 이른 순이고 항목은 /api/mobile/schedules 의 matches 와 같다")
		List<MobileScheduleListResponse.MobileMatchSummary> matches) {
}
