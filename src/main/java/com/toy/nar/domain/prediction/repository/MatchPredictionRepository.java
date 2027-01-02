package com.toy.nar.domain.prediction.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;

/** 승부예측 표. 스키마와 팀 코드 두 개를 저장하는 이유는 V108 주석 참고. */
@Repository
@RequiredArgsConstructor
public class MatchPredictionRepository {

	/** 한 경기에서 같은 (고른 팀, 상대 팀) 표의 수. {@code mine} 은 조회한 회원의 표가 여기 들어 있는지. */
	public record PickCount(String matchId, String teamCode, String opponentTeamCode, int votes, boolean mine) {
	}

	/** 회원 FK 제약 이름(V108). 탈퇴한 회원의 투표를 다른 무결성 오류와 구분하는 데 쓴다. */
	public static final String MEMBER_FK = "fk_match_prediction_member";

	private final NamedParameterJdbcTemplate jdbc;

	/**
	 * 여러 경기의 표를 쿼리 한 번으로 센다. {@code memberId} 가 null 이면 {@code mine} 은 모두 false.
	 *
	 * <p>인덱스를 고정하는 이유: 경기가 50개면 옵티마이저가 PK + 임시 테이블을 골라 두 배 느려진다
	 * (테스트 MySQL 8.0, 경기당 3,000표: 285ms → 141ms. 20경기는 51ms, 5경기는 12ms).</p>
	 *
	 * <p>ponytail: 매번 센다. 비용이 표 수에 비례하므로 목록이 느려지면 마감된 경기의 집계부터 캐시한다.</p>
	 */
	public List<PickCount> countPicks(Collection<String> matchIds, Long memberId) {
		if (matchIds.isEmpty()) {
			return List.of();
		}
		return jdbc.query("""
				SELECT match_id, team_code, opponent_team_code, COUNT(*) AS votes,
				       COALESCE(MAX(member_id = :memberId), 0) AS mine
				FROM match_prediction FORCE INDEX FOR GROUP BY (idx_match_prediction_tally)
				WHERE match_id IN (:matchIds)
				GROUP BY match_id, team_code, opponent_team_code
				""",
				new MapSqlParameterSource("matchIds", matchIds).addValue("memberId", memberId),
				(rs, i) -> new PickCount(rs.getString("match_id"), rs.getString("team_code"),
						rs.getString("opponent_team_code"), rs.getInt("votes"), rs.getBoolean("mine")));
	}

	/** 투표하거나 선택을 바꾼다. 1인 1표는 PK 가 보장한다. 회원이 없으면(탈퇴) FK 위반 예외가 난다. */
	public void upsert(String matchId, long memberId, String teamCode, String opponentTeamCode) {
		jdbc.update("""
				INSERT INTO match_prediction (match_id, member_id, team_code, opponent_team_code)
				VALUES (:matchId, :memberId, :teamCode, :opponentTeamCode)
				ON DUPLICATE KEY UPDATE team_code = VALUES(team_code), opponent_team_code = VALUES(opponent_team_code)
				""",
				new MapSqlParameterSource("matchId", matchId).addValue("memberId", memberId)
						.addValue("teamCode", teamCode).addValue("opponentTeamCode", opponentTeamCode));
	}
}
