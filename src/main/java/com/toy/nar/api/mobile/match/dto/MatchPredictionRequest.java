package com.toy.nar.api.mobile.match.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;

public record MatchPredictionRequest(
		@Schema(description = "이길 것으로 고른 팀 코드. 경기 응답의 blueTeam.teamCode 또는 redTeam.teamCode", example = "GEN")
		@NotBlank String teamCode) {
}
