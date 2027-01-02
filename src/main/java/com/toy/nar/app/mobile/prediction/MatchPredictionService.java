package com.toy.nar.app.mobile.prediction;

import com.toy.nar.app.lolesports.repository.LeagueMatch;
import com.toy.nar.app.lolesports.repository.LeagueMatchRepository;
import com.toy.nar.app.mobile.prediction.dto.MatchPredictionResponse;
import com.toy.nar.app.mobile.prediction.dto.MatchPredictionResponse.Status;
import com.toy.nar.common.error.ErrorCode;
import com.toy.nar.common.error.exception.CustomException;
import com.toy.nar.domain.prediction.repository.MatchPredictionRepository;
import com.toy.nar.domain.prediction.repository.MatchPredictionRepository.PickCount;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * 승부예측. 경기마다 한 표이고 경기가 시작되면 마감된다.
 *
 * <p>비율은 투표한 회원에게만, 마감 뒤에는 모두에게 보인다. 그 판정은 {@link #toResponse} 한 곳에서만 한다.</p>
 */
@Service
@RequiredArgsConstructor
public class MatchPredictionService {

	/**
	 * 예정 시각이 이만큼 지나면 상태가 미시작이어도 마감한다.
	 *
	 * <p>라이브 디스커버리가 시작을 직접 확인하는 구간(예정 시각 +6시간, {@code LivePollingScheduler}
	 * 의 FEED_PROBE_TRAIL_HOURS)과 같다. 그 뒤로는 실제 시작을 알아낼 수단이 없고, 취소되거나
	 * 새 matchId 로 다시 만들어진 경기는 미시작 상태로 영원히 남는다.</p>
	 */
	static final Duration START_DETECTION_WINDOW = Duration.ofHours(6);

	private final MatchPredictionRepository predictionRepository;
	private final LeagueMatchRepository matchRepository;
	private final TransactionTemplate transactionTemplate;

	/** 여러 경기의 승부예측. 경기 수와 무관하게 쿼리는 한 번이다. {@code memberId} 가 null 이면 비로그인. */
	public Map<String, MatchPredictionResponse> findByMatches(Collection<LeagueMatch> matches, Long memberId) {
		LocalDateTime nowUtc = LocalDateTime.now(ZoneOffset.UTC);
		Map<String, List<PickCount>> picks = predictionRepository
				.countPicks(matches.stream().map(LeagueMatch::getId).toList(), memberId).stream()
				.collect(Collectors.groupingBy(PickCount::matchId));
		return matches.stream().collect(Collectors.toMap(
				LeagueMatch::getId,
				match -> toResponse(match, picks.getOrDefault(match.getId(), List.of()), nowUtc),
				(first, ignored) -> first));
	}

	/**
	 * 투표하거나 선택을 바꾼다. 같은 요청을 여러 번 보내도 결과가 같다.
	 *
	 * <p>이 메서드를 트랜잭션으로 감싸지 않는다. 데드락 재시도는 실패한 트랜잭션이 닫힌 뒤라야 한다
	 * ({@code MobilePlayerSubscriptionService#subscribe} 와 같은 이유).</p>
	 */
	public MatchPredictionResponse vote(Long memberId, String matchId, String teamCode) {
		if (memberId == null) {
			throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "로그인이 필요합니다.");
		}
		LeagueMatch match;
		try {
			match = saveWithDeadlockRetry(memberId, matchId, teamCode);
		} catch (DataIntegrityViolationException e) {
			// 탈퇴한 회원의 토큰은 만료(최대 30분)까지 유효하다. 회원 FK 가 막는다.
			if (String.valueOf(e.getMostSpecificCause().getMessage()).contains(MatchPredictionRepository.MEMBER_FK)) {
				throw new CustomException(ErrorCode.DATA_NOT_FOUND);
			}
			throw e;
		}
		return findByMatches(List.of(match), memberId).get(matchId);
	}

	private LeagueMatch saveWithDeadlockRetry(Long memberId, String matchId, String teamCode) {
		try {
			return transactionTemplate.execute(status -> save(memberId, matchId, teamCode));
		} catch (CannotAcquireLockException e) {
			return transactionTemplate.execute(status -> save(memberId, matchId, teamCode));
		}
	}

	/** 경기 행을 공유 락으로 읽어, 마감 확인과 저장 사이에 경기가 시작되지 못하게 한다. */
	private LeagueMatch save(Long memberId, String matchId, String teamCode) {
		LeagueMatch match = matchRepository.findByIdForShare(matchId)
				.orElseThrow(() -> new CustomException(ErrorCode.DATA_NOT_FOUND));
		switch (statusOf(match, LocalDateTime.now(ZoneOffset.UTC))) {
			case CLOSED -> throw new CustomException(ErrorCode.MATCH_PREDICTION_CLOSED);
			case UNDECIDED -> throw new CustomException(ErrorCode.MATCH_PREDICTION_UNDECIDED);
			case OPEN -> {
			}
		}
		boolean blue = match.getBlueTeamCode().equalsIgnoreCase(teamCode);
		if (!blue && !match.getRedTeamCode().equalsIgnoreCase(teamCode)) {
			throw new CustomException(ErrorCode.MATCH_PREDICTION_TEAM_MISMATCH);
		}
		predictionRepository.upsert(matchId, memberId,
				blue ? match.getBlueTeamCode() : match.getRedTeamCode(),
				blue ? match.getRedTeamCode() : match.getBlueTeamCode());
		return match;
	}

	/**
	 * 투표 상태. 저장하지 않고 매번 현재 경기 데이터로 정하므로 일정이 미뤄지면 마감도 따라 미뤄진다.
	 *
	 * <p>기준은 예정 시각이 아니라 실제 시작(상태·스코어)이다. 앞 경기가 길어져 예정 시각을 넘기는 일이
	 * 흔해서, 예정 시각으로 자르면 시작하지 않은 경기가 마감된다. 스코어도 보는 것은 업스트림이 진행 중인
	 * 경기를 unstarted 로 방치하는 대회(KESPA·EWC)에서 네이버 스코어만 먼저 들어오기 때문이다.</p>
	 */
	static Status statusOf(LeagueMatch match, LocalDateTime nowUtc) {
		boolean unstarted = match.getState() == null || match.getState().isBlank()
				|| "unstarted".equalsIgnoreCase(match.getState());
		boolean scored = positive(match.getBlueScore()) || positive(match.getRedScore());
		boolean undetectable = match.getMatchDate() != null
				&& !nowUtc.isBefore(match.getMatchDate().plus(START_DETECTION_WINDOW));
		if (!unstarted || scored || undetectable) {
			return Status.CLOSED;
		}
		return isDecided(match.getBlueTeamCode()) && isDecided(match.getRedTeamCode())
				? Status.OPEN : Status.UNDECIDED;
	}

	static MatchPredictionResponse toResponse(LeagueMatch match, List<PickCount> picks, LocalDateTime nowUtc) {
		Status status = statusOf(match, nowUtc);
		int blue = 0;
		int red = 0;
		String myTeamCode = null;
		for (PickCount pick : picks) {
			// 지금 대진과 다른 표(투표 뒤 팀이 바뀐 경기)는 세지 않는다. 내 표였으면 미투표로 돌아간다.
			if (isPick(pick, match.getBlueTeamCode(), match.getRedTeamCode())) {
				blue += pick.votes();
				myTeamCode = pick.mine() ? match.getBlueTeamCode() : myTeamCode;
			} else if (isPick(pick, match.getRedTeamCode(), match.getBlueTeamCode())) {
				red += pick.votes();
				myTeamCode = pick.mine() ? match.getRedTeamCode() : myTeamCode;
			}
		}
		int total = blue + red;
		boolean ratioVisible = total > 0 && (status == Status.CLOSED || myTeamCode != null);
		// 0.1% 단위 정수로 반올림해 나눈다. 양쪽을 따로 반올림하면 합이 100 이 안 될 수 있다.
		long bluePermille = ratioVisible ? Math.round(blue * 1000.0 / total) : 0;
		return new MatchPredictionResponse(status, myTeamCode, total,
				ratioVisible ? bluePermille / 10.0 : null,
				ratioVisible ? (1000 - bluePermille) / 10.0 : null);
	}

	private static boolean isPick(PickCount pick, String teamCode, String opponentTeamCode) {
		return pick.teamCode().equalsIgnoreCase(teamCode) && pick.opponentTeamCode().equalsIgnoreCase(opponentTeamCode);
	}

	private static boolean isDecided(String teamCode) {
		return teamCode != null && !teamCode.isBlank()
				&& !"TBD".equalsIgnoreCase(teamCode) && !"TBA".equalsIgnoreCase(teamCode);
	}

	private static boolean positive(Integer score) {
		return score != null && score > 0;
	}
}
