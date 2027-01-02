package com.toy.nar.api.mobile.match;

import com.toy.nar.api.mobile.match.dto.MatchPredictionRequest;
import com.toy.nar.app.mobile.prediction.MatchPredictionService;
import com.toy.nar.app.mobile.prediction.dto.MatchPredictionResponse;
import com.toy.nar.app.mobile.schedule.MobileScheduleService;
import com.toy.nar.app.mobile.schedule.dto.MobileMatchGamesResponse;
import com.toy.nar.app.mobile.schedule.dto.MobileMatchPageResponse;
import com.toy.nar.app.mobile.schedule.dto.MobileScheduleListResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.time.LocalDate;

@Tag(name = "Mobile. 경기 리스트", description = "모바일 경기 리스트 무한 스크롤 및 세트(게임) 조회 전용 API")
@RestController
@RequestMapping("/api/mobile/matches")
@RequiredArgsConstructor
public class MobileMatchController {

	private final MobileScheduleService mobileScheduleService;
	private final MatchPredictionService matchPredictionService;

	@Operation(
			summary = "모바일 경기 리스트 커서 페이지 조회",
			description = "최신 경기부터 과거 방향으로 커서 기반 페이지네이션 조회합니다. "
					+ "첫 페이지는 cursor 없이 호출하고, 이후 응답의 nextCursor를 cursor로 전달하면 이어서 조회됩니다. "
					+ "from을 주면 그 날짜(utcOffset 기준, 기본 KST 00:00) 이후 경기를 과거→미래 오름차순으로 내려줍니다 "
					+ "('오늘 이후' 필터용). 정렬 방향은 from/around 유무로 결정되며 sort 파라미터는 없습니다 "
					+ "(최신순/오래된 순은 같은 데이터를 앱이 표시 방향만 뒤집어 그리므로 서버 정렬이 필요 없습니다). "
					+ "around를 주면 그 날짜를 기준으로 과거 절반+미래 절반을 한 번에 내려줍니다 "
					+ "('오늘로 진입' 용도). before를 주면 그 커서보다 과거를 내려줍니다(위로 스크롤). "
					+ "around/before/cursor는 서로 배타적이며 함께 주면 400입니다. "
					+ "각 경기에는 세트(games) 식별자 목록이 포함됩니다. "
					+ "utcOffset(분)을 주면 from/around 날짜 해석과 응답의 date·scheduledTime이 그 오프셋 기준이 됩니다. "
					+ "커서를 이어받을 때도 같은 utcOffset을 보내세요. "
					+ "시즌 필터 옵션은 /api/mobile/schedules/filters 응답의 seasons에서 가져옵니다.")
	@GetMapping
	public ResponseEntity<MobileMatchPageResponse> getMatches(
			@Parameter(description = "리그 (전체는 ALL)", example = "LCK")
			@RequestParam(defaultValue = "LCK") String league,
			@Parameter(description = "팀 ID", example = "1")
			@RequestParam(required = false) Long teamId,
			@Parameter(description = "시즌 연도", example = "2026")
			@RequestParam(required = false) Integer seasonYear,
			@Parameter(description = "스플릿 (filters의 seasons.split 값)", example = "Spring")
			@RequestParam(required = false) String split,
			@Parameter(description = "이전 응답의 nextCursor. 첫 페이지는 생략")
			@RequestParam(required = false) String cursor,
			@Parameter(description = "페이지 크기(1~50)", example = "20")
			@RequestParam(defaultValue = "20") Integer size,
			@Parameter(description = "이 날짜(utcOffset 기준, 기본 KST) 00:00 이후 경기만. 지정하면 오름차순(과거→미래)", example = "2026-08-09")
			@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
			@Parameter(description = "이 날짜(utcOffset 기준, 기본 KST) 00:00 기준 과거 절반+미래 절반을 한 번에. "
					+ "응답은 과거→미래 순이고 prevCursor/hasPrev가 함께 내려갑니다", example = "2026-08-14")
			@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate around,
			@Parameter(description = "이전 응답의 prevCursor. 이 커서보다 과거 경기를 과거→미래 순으로 받습니다")
			@RequestParam(required = false) String before,
			@Parameter(description = "UTC 기준 오프셋(분, 동쪽 +). 날짜·시각을 이 기준으로 해석·표시. 생략하면 540(KST). 범위 -720~840", example = "540")
			@RequestParam(required = false) Integer utcOffset,
			@AuthenticationPrincipal Long memberId) {
		return ResponseEntity.ok(mobileScheduleService.getMatchPage(
				league, teamId, seasonYear, split, cursor, size, from, around, before,
				MobileScheduleService.resolveOffset(utcOffset), memberId));
	}

	@Operation(
			summary = "매치 단건 조회",
			description = "matchId로 경기 한 건을 조회합니다. 응답은 /api/mobile/schedules 의 "
					+ "matches 배열 항목과 동일한 형태입니다. 푸시 알림 딥링크 진입 시 경기 정보를 채우는 용도입니다.")
	@GetMapping("/{matchId}")
	public ResponseEntity<MobileScheduleListResponse.MobileMatchSummary> getMatch(
			@Parameter(description = "매치 ID", example = "113990000000000001")
			@PathVariable String matchId,
			@Parameter(description = "UTC 기준 오프셋(분, 동쪽 +). date·scheduledTime을 이 기준으로 표시. 생략하면 540(KST). 범위 -720~840", example = "540")
			@RequestParam(required = false) Integer utcOffset,
			@AuthenticationPrincipal Long memberId) {
		return ResponseEntity.ok(mobileScheduleService.getMatch(
				matchId, MobileScheduleService.resolveOffset(utcOffset), memberId));
	}

	@Operation(
			summary = "승부예측 투표·변경",
			description = "이길 팀을 고릅니다. 경기마다 한 표이고, 마감 전에 다시 보내면 선택이 바뀝니다. "
					+ "응답은 경기 항목의 prediction 과 같고 투표했으므로 비율이 채워집니다. "
					+ "마감·대진 미정·이 경기에 없는 팀이면 409, 없는 경기면 404입니다.")
	@SecurityRequirement(name = "bearerAuth")
	@PutMapping("/{matchId}/prediction")
	public ResponseEntity<MatchPredictionResponse> vote(
			@AuthenticationPrincipal Long memberId,
			@Parameter(description = "매치 ID", example = "113990000000000001")
			@PathVariable String matchId,
			@Valid @RequestBody MatchPredictionRequest request) {
		return ResponseEntity.ok(matchPredictionService.vote(memberId, matchId, request.teamCode()));
	}

	@Operation(
			summary = "매치 세트(게임) 목록 조회",
			description = "matchId로 해당 매치의 세트 목록을 조회합니다. "
					+ "gameId는 라이브/선수 평점 API용, recordGameId는 기록(record) API용 식별자입니다.")
	@GetMapping("/{matchId}/games")
	public ResponseEntity<MobileMatchGamesResponse> getMatchGames(
			@Parameter(description = "매치 ID", example = "113990000000000001")
			@PathVariable String matchId) {
		// 종료 경기는 불변이지만 진행 중 경기도 같은 엔드포인트를 쓴다. 5분을 주면 다음 세트가
		// 시작돼도 앱에 5분 늦게 보이므로 30초로 제한한다.
		return ResponseEntity.ok()
				.cacheControl(CacheControl.maxAge(Duration.ofSeconds(30)))
				.varyBy(HttpHeaders.ACCEPT_LANGUAGE) // 응답이 언어마다 다르다(DisplayText)
				.body(mobileScheduleService.getMatchGames(matchId));
	}
}
