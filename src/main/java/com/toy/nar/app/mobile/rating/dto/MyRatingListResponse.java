package com.toy.nar.app.mobile.rating.dto;

import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.toy.nar.common.i18n.EnglishText;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDateTime;
import java.util.List;

@Schema(description = "내가 작성한 선수 평가 전체 목록 응답")
public record MyRatingListResponse(
		List<MyRatingItem> ratings,
		int page,
		int size,
		long totalElements,
		int totalPages) {

	public record MyRatingItem(
			Long ratingId,
			@Schema(description = "평가 대상 세트의 esports gameId", example = "113990000000000001")
			String gameId,
			Integer participantId,
			Long playerId,
			String playerName,
			String playerImageUrl,
			String teamSide,
			String role,
			@JsonSerialize(using = EnglishText.class) String championName,
			int rating,
			String comment,
			LocalDateTime createdAt,
			LocalDateTime updatedAt,
			@Schema(description = "작성자(나) 프로필 이미지 URL. 없으면 null", nullable = true)
			String profileImageUrl,
			@Schema(description = "작성자(나) 응원팀 로고 URL. 없으면 null", nullable = true)
			String teamImageUrl,
			@Schema(description = "세트가 속한 매치 정보. 매핑이 없으면 null", nullable = true)
			MatchInfo match,
			@Schema(description = "작성자 닉네임(이름#태그)", example = "젠지가족#4821")
			String nickname,
			@Schema(description = "평가 대상 선수의 그 경기 팀 코드. 매치 진영으로 정하고, 매치를 모르면 라이브 피드 이름 접두사(\"HLE Zeus\")로 정한다. 둘 다 없으면 null",
					example = "HLE", nullable = true)
			String playerTeamCode) {
	}

	public record MatchInfo(
			String matchId,
			@Schema(description = "세트 순서(1부터 시작). 세트를 특정할 수 없으면 null", example = "2", nullable = true)
			Integer gameOrder,
			String leagueName,
			@JsonSerialize(using = EnglishText.class) String matchTitle,
			String blueTeamCode,
			String redTeamCode,
			@Schema(description = "경기 일시(KST)", example = "2026-04-01T18:00:00")
			LocalDateTime matchDate) {
	}
}
