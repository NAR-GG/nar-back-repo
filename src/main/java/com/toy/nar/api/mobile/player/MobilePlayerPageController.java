package com.toy.nar.api.mobile.player;

import com.toy.nar.app.mobile.player.MobilePlayerPageService;
import com.toy.nar.app.mobile.player.dto.PlayerPageResponse;
import com.toy.nar.app.mobile.player.dto.PlayerSoloRankResponse;
import com.toy.nar.app.mobile.player.dto.PlayerWorldsResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Mobile. 선수 페이지", description = "홈 솔랭 카드에서 들어가는 선수 페이지 API. 비회원도 부를 수 있다")
@RestController
@RequestMapping("/api/mobile/players/{playerId}")
@RequiredArgsConstructor
public class MobilePlayerPageController {

	private final MobilePlayerPageService playerPageService;

	@Operation(summary = "선수 페이지 상단",
			description = "프로필, 지금 솔랭 중인 판(응원 포함), 마지막 솔랭, 소속 팀 다음 경기, 구독자·7일 응원·월즈 팬 평점. "
					+ "로그인하면 구독 여부와 내 응원 수가 실린다.")
	@SecurityRequirement(name = "bearerAuth")
	@GetMapping
	public ResponseEntity<PlayerPageResponse> getPage(@PathVariable Long playerId,
			@AuthenticationPrincipal Long memberId) {
		return ResponseEntity.ok(playerPageService.page(playerId, memberId));
	}

	@Operation(summary = "선수 페이지 월즈 탭", description = "이번 월즈 지표(포지션 비교)·세트별 기록·챔피언·팬 평점.")
	@GetMapping("/worlds")
	public ResponseEntity<PlayerWorldsResponse> getWorlds(@PathVariable Long playerId,
			@AuthenticationPrincipal Long memberId) {
		return ResponseEntity.ok(playerPageService.worlds(playerId, memberId));
	}

	@Operation(summary = "선수 페이지 한줄평 전체", description = "이번 월즈 한줄평 최신순 페이지. size 는 1~50.")
	@GetMapping("/worlds/reviews")
	public ResponseEntity<PlayerWorldsResponse.ReviewPage> getReviews(@PathVariable Long playerId,
			@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size,
			@AuthenticationPrincipal Long memberId) {
		return ResponseEntity.ok(playerPageService.reviews(playerId, memberId, Math.min(Math.max(page, 0), 10_000),
				Math.min(Math.max(size, 1), 50)));
	}

	@Operation(summary = "선수 전체 팬 평점",
			description = "리그·시즌 무관 전체 팬 평점: 평균·분포(5→1)·최신 한줄평 3개·한줄평 수. 평점이 없으면 count 0. "
					+ "count·분포는 모든 평점, reviewCount·한줄평은 차단한 회원을 뺀 수(월즈와 같은 기준). "
					+ "월즈만 보려면 /worlds 의 rating.")
	@GetMapping("/ratings")
	public ResponseEntity<PlayerWorldsResponse.Rating> getRatings(@PathVariable Long playerId,
			@AuthenticationPrincipal Long memberId) {
		return ResponseEntity.ok(playerPageService.allRating(playerId, memberId));
	}

	@Operation(summary = "선수 전체 한줄평", description = "리그·시즌 무관 최신순 페이지. size 는 1~50. 차단한 회원의 한줄평은 빠진다.")
	@GetMapping("/ratings/reviews")
	public ResponseEntity<PlayerWorldsResponse.ReviewPage> getAllReviews(@PathVariable Long playerId,
			@RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size,
			@AuthenticationPrincipal Long memberId) {
		return ResponseEntity.ok(playerPageService.allReviews(playerId, memberId, Math.min(Math.max(page, 0), 10_000),
				Math.min(Math.max(size, 1), 50)));
	}

	@Operation(summary = "선수 페이지 솔랭 탭", description = "추적 계정, 최근 20판 요약·모스트·판별 기록(응원 수 포함).")
	@GetMapping("/solo-rank")
	public ResponseEntity<PlayerSoloRankResponse> getSoloRank(@PathVariable Long playerId) {
		return ResponseEntity.ok(playerPageService.soloRank(playerId));
	}
}
