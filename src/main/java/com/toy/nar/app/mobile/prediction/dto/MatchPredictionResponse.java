package com.toy.nar.app.mobile.prediction.dto;

import io.swagger.v3.oas.annotations.media.Schema;

@Schema(description = "경기 승부예측. 비율은 투표한 회원이거나 마감된 뒤에만 채워진다")
public record MatchPredictionResponse(
		@Schema(description = "OPEN(투표·변경 가능) / CLOSED(마감) / UNDECIDED(대진 미정이라 아직 투표 불가)")
		Status status,
		@Schema(description = "내가 고른 팀 코드. blueTeam.teamCode/redTeam.teamCode 와 같은 문자열이다. "
				+ "미투표·비로그인이거나 투표 뒤 대진이 바뀌었으면 null", example = "GEN", nullable = true)
		String myTeamCode,
		@Schema(description = "참여자 수. 투표 여부와 무관하게 항상 준다", example = "2841")
		int participantCount,
		@Schema(description = "blueTeam 득표율(%, 소수 첫째 자리). 볼 수 없거나 참여자가 없으면 null",
				example = "34.1", nullable = true)
		Double bluePercent,
		@Schema(description = "redTeam 득표율(%). bluePercent 와 더하면 항상 100 이다", example = "65.9", nullable = true)
		Double redPercent) {

	public enum Status {
		OPEN, CLOSED, UNDECIDED
	}
}
