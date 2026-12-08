package com.toy.nar.domain.participant.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * 모바일 선수 페이지 읽기 전용 집계. 여러 도메인(구독·응원·팬 평점·CSV 경기 기록·일정)을 가로질러
 * 합계만 뽑아서 엔티티 없이 SQL 로 직접 읽는다.
 *
 * <p>월즈는 테이블마다 이름이 다르다 — 일정·평점(league_match)은 {@code WORLDS},
 * CSV 경기 기록(leagues)은 {@code WLDs}.
 */
@Repository
@RequiredArgsConstructor
public class PlayerPageQueryRepository {

	private static final String SCHEDULE_WORLDS = "WORLDS";
	private static final String CSV_WORLDS = "WLDs";

	private final NamedParameterJdbcTemplate jdbc;

	public long subscriberCount(Long playerId) {
		return jdbc.queryForObject("SELECT COUNT(*) FROM member_favorite_player WHERE player_id = :playerId",
				new MapSqlParameterSource("playerId", playerId), Long.class);
	}

	/** 최근 {@code days}일 받은 솔랭 응원 합. 판 단위 누적이라 updated_at(마지막으로 누른 시각)으로 거른다. */
	public long cheersSince(Long playerId, int days) {
		return jdbc.queryForObject("SELECT COALESCE(SUM(cheer_count), 0) FROM player_solo_rank_cheer"
						+ " WHERE player_id = :playerId AND updated_at >= NOW(3) - INTERVAL :days DAY",
				new MapSqlParameterSource().addValue("playerId", playerId).addValue("days", days), Long.class);
	}

	private static final String WORLDS_RATINGS = " FROM live_player_rating r JOIN league_match m ON m.id = r.match_id"
			+ " WHERE r.internal_player_id = :playerId AND m.league_name = '" + SCHEDULE_WORLDS + "'"
			+ " AND m.season_year = :year";

	/** 리그·시즌 무관 전체. 매치 매핑이 없는 평점(match_id NULL)도 센다. */
	private static final String ALL_RATINGS = " FROM live_player_rating r LEFT JOIN league_match m ON m.id = r.match_id"
			+ " WHERE r.internal_player_id = :playerId";

	/** worldsYear 가 null 이면 전체 평점, 아니면 그 해 월즈만. */
	private static String ratings(Integer worldsYear) {
		return worldsYear == null ? ALL_RATINGS : WORLDS_RATINGS;
	}

	/** 팬 평점 점수별 개수(worldsYear null = 전체). 평점이 없으면 빈 맵. */
	public Map<Integer, Long> ratingDistribution(Long playerId, Integer worldsYear) {
		Map<Integer, Long> result = new HashMap<>();
		jdbc.query("SELECT r.rating, COUNT(*) AS cnt" + ratings(worldsYear) + " GROUP BY r.rating",
				params(playerId, worldsYear), rs -> {
					result.put(rs.getInt("rating"), rs.getLong("cnt"));
				});
		return result;
	}

	public record ReviewRow(long id, String liveGameId, int liveParticipantId, int rating, String comment,
							String teamSide, String playerName, String matchId, String leagueName, String matchTitle,
							String blueTeamCode, String redTeamCode, LocalDateTime createdAt) {
	}

	/** 이번 월즈 한줄평, 최신순. 탭하면 그 세트 평점 상세로 가도록 라이브 게임·참가자 id 를 같이 준다. */
	/** 한줄평 조건. {@code excluded} 는 보는 사람이 차단한 회원 — 빈 IN 을 피하려고 없으면 -1 하나를 넣는다. */
	private static final String WITH_COMMENT = " AND r.comment IS NOT NULL AND r.comment <> ''"
			+ " AND r.member_id NOT IN (:excluded)";

	private static MapSqlParameterSource reviewParams(Long playerId, Integer year, List<Long> excluded) {
		return params(playerId, year).addValue("excluded", excluded.isEmpty() ? List.of(-1L) : excluded);
	}

	/** 한줄평 최신순(worldsYear null = 전체). */
	public List<ReviewRow> reviews(Long playerId, Integer worldsYear, List<Long> excluded, long offset, int limit) {
		return jdbc.query("SELECT r.id, r.live_game_id, r.live_participant_id, r.rating, r.comment, r.team_side,"
						+ " r.player_name, m.id AS match_id, m.league_name, m.match_title, m.blue_team_code, m.red_team_code, r.created_at"
						+ ratings(worldsYear) + WITH_COMMENT
						+ " ORDER BY r.created_at DESC, r.id DESC LIMIT :limit OFFSET :offset",
				reviewParams(playerId, worldsYear, excluded).addValue("limit", limit).addValue("offset", offset),
				(rs, i) -> new ReviewRow(rs.getLong("id"), rs.getString("live_game_id"),
						rs.getInt("live_participant_id"), rs.getInt("rating"), rs.getString("comment"),
						rs.getString("team_side"), rs.getString("player_name"), rs.getString("match_id"),
						rs.getString("league_name"),
						rs.getString("match_title"),
						rs.getString("blue_team_code"), rs.getString("red_team_code"),
						rs.getTimestamp("created_at").toLocalDateTime()));
	}

	public record SwissMatch(String id, String blueTeamCode, String redTeamCode) {
	}

	/** 이번 월즈 스위스 경기, 날짜순. 팀별로 몇 번째 경기인지 세어 "N라운드"를 만든다. */
	public List<SwissMatch> worldsSwissMatches(int year) {
		return jdbc.query("SELECT id, blue_team_code, red_team_code FROM league_match"
						+ " WHERE league_name = '" + SCHEDULE_WORLDS + "' AND season_year = :year"
						+ " AND match_title LIKE '스위스 |%' ORDER BY match_date, id",
				new MapSqlParameterSource("year", year),
				(rs, i) -> new SwissMatch(rs.getString("id"), rs.getString("blue_team_code"),
						rs.getString("red_team_code")));
	}

	public long reviewCount(Long playerId, Integer worldsYear, List<Long> excluded) {
		return jdbc.queryForObject("SELECT COUNT(*)" + ratings(worldsYear) + WITH_COMMENT,
				reviewParams(playerId, worldsYear, excluded), Long.class);
	}

	public record GameRating(double average, long count, String matchId, String matchTitle) {
	}

	/** CSV 게임 id → 그 세트의 팬 평점. 라이브 매핑(live_game_mapping)이 풀린 세트만. */
	public Map<Long, GameRating> worldsRatingsByGame(Long playerId, int year) {
		Map<Long, GameRating> result = new HashMap<>();
		jdbc.query("SELECT gm.internal_game_id, AVG(r.rating) AS avg_rating, COUNT(*) AS cnt, MAX(m.match_title) AS title,"
						+ " MAX(m.id) AS match_id"
						+ " FROM live_player_rating r JOIN league_match m ON m.id = r.match_id"
						+ " JOIN live_game_mapping gm ON gm.live_game_id = r.live_game_id"
						+ " WHERE r.internal_player_id = :playerId AND m.league_name = '" + SCHEDULE_WORLDS + "'"
						+ " AND m.season_year = :year AND gm.internal_game_id IS NOT NULL GROUP BY gm.internal_game_id",
				params(playerId, year), rs -> {
					result.put(rs.getLong("internal_game_id"),
							new GameRating(rs.getDouble("avg_rating"), rs.getLong("cnt"), rs.getString("match_id"),
									rs.getString("title")));
				});
		return result;
	}

	public record WorldsGameRow(long gameId, LocalDateTime playedAt, boolean win, String position, long championId,
								String championName, String championImageUrl, int kills, int deaths, int assists,
								Integer cs, Integer damage, String opponentTeamCode, String opponentTeamName,
								String opponentTeamImageUrl) {
	}

	/** 이번 월즈 세트별 기록, 최신순. */
	public List<WorldsGameRow> worldsGames(Long playerId, int year) {
		return jdbc.query("SELECT g.game_id, g.actual_game_start_time, gp.is_win, gp.position, c.champion_id,"
						+ " c.champion_name_kr, c.image_url, s.kills, s.deaths, s.assists, s.total_cs,"
						+ " s.damage_to_champions, ot.team_code AS opp_code, ot.team_name AS opp_name,"
						+ " ot.team_image_url AS opp_image"
						+ " FROM game_participants gp"
						+ " JOIN games g ON g.game_id = gp.game_id"
						+ " JOIN leagues l ON l.league_id = g.league_id"
						+ " JOIN game_player_stat s ON s.game_participant_id = gp.participant_game_id"
						+ " JOIN champions c ON c.champion_id = gp.champion_id"
						+ " LEFT JOIN game_team_stat ots ON ots.game_id = gp.game_id AND ots.team_id <> gp.team_id"
						+ " LEFT JOIN teams ot ON ot.team_id = ots.team_id"
						+ " WHERE gp.player_id = :playerId AND l.league_name = '" + CSV_WORLDS + "'"
						+ " AND l.season_year = :year"
						+ " ORDER BY g.actual_game_start_time DESC",
				params(playerId, year),
				(rs, i) -> new WorldsGameRow(rs.getLong("game_id"),
						rs.getTimestamp("actual_game_start_time").toLocalDateTime(), rs.getBoolean("is_win"),
						rs.getString("position"), rs.getLong("champion_id"), rs.getString("champion_name_kr"),
						rs.getString("image_url"), rs.getInt("kills"), rs.getInt("deaths"), rs.getInt("assists"),
						(Integer) rs.getObject("total_cs"), (Integer) rs.getObject("damage_to_champions"),
						rs.getString("opp_code"), rs.getString("opp_name"), rs.getString("opp_image")));
	}

	/** 포지션 지표 비교용 — 이번 월즈 그 포지션 선수 전원의 합산 지표. */
	public record PositionRow(long playerId, int games, double kda, double killParticipation, double dpm,
							  double cspm, double goldDiffAt15, double vspm) {
	}

	public List<PositionRow> worldsPositionStats(String position, int year) {
		return jdbc.query("SELECT gp.player_id, COUNT(*) AS games,"
						+ " (SUM(s.kills) + SUM(s.assists)) / GREATEST(SUM(s.deaths), 1) AS kda,"
						+ " 100 * (SUM(s.kills) + SUM(s.assists)) / GREATEST(SUM(ts.team_kills), 1) AS kp,"
						+ " AVG(s.dpm) AS dpm, AVG(s.cspm) AS cspm, AVG(s.gold_diff_at15) AS gd15, AVG(s.vspm) AS vspm"
						+ " FROM game_participants gp"
						+ " JOIN games g ON g.game_id = gp.game_id"
						+ " JOIN leagues l ON l.league_id = g.league_id"
						+ " JOIN game_player_stat s ON s.game_participant_id = gp.participant_game_id"
						+ " JOIN game_team_stat ts ON ts.game_id = gp.game_id AND ts.team_id = gp.team_id"
						+ " WHERE gp.position = :position AND l.league_name = '" + CSV_WORLDS + "'"
						+ " AND l.season_year = :year"
						+ " GROUP BY gp.player_id",
				new MapSqlParameterSource().addValue("position", position).addValue("year", year),
				(rs, i) -> new PositionRow(rs.getLong("player_id"), rs.getInt("games"), rs.getDouble("kda"),
						rs.getDouble("kp"), rs.getDouble("dpm"), rs.getDouble("cspm"), rs.getDouble("gd15"),
						rs.getDouble("vspm")));
	}

	public record MatchRow(String id, String leagueName, String matchTitle, LocalDateTime matchDateUtc, Integer bestOf,
						   String blueTeamCode, String blueTeamName, String blueTeamImageUrl,
						   String redTeamCode, String redTeamName, String redTeamImageUrl) {
	}

	/**
	 * 팀의 다음 경기(진행 중 포함). {@code match_date} 는 오프셋 없는 UTC 벽시계라 UTC_TIMESTAMP 와 비교한다.
	 * 진행 중인 경기도 잡히게 6시간 앞까지 본다.
	 */
	public Optional<MatchRow> nextMatch(String teamCode) {
		return jdbc.query("SELECT id, league_name, match_title, match_date, best_of,"
						+ " blue_team_code, blue_team_name, blue_team_image_url,"
						+ " red_team_code, red_team_name, red_team_image_url"
						+ " FROM league_match"
						+ " WHERE (blue_team_code = :code OR red_team_code = :code)"
						+ " AND state <> 'completed' AND match_date >= UTC_TIMESTAMP() - INTERVAL 6 HOUR"
						+ " ORDER BY match_date LIMIT 1",
				new MapSqlParameterSource("code", teamCode),
				(rs, i) -> new MatchRow(rs.getString("id"), rs.getString("league_name"), rs.getString("match_title"),
						rs.getTimestamp("match_date").toLocalDateTime(), (Integer) rs.getObject("best_of"),
						rs.getString("blue_team_code"), rs.getString("blue_team_name"),
						rs.getString("blue_team_image_url"), rs.getString("red_team_code"),
						rs.getString("red_team_name"), rs.getString("red_team_image_url")))
				.stream().findFirst();
	}

	public record MetRow(long playerId, int sameTeamGames, int sameTeamWins, int opponentGames, int opponentWins,
						 LocalDateTime lastMetAt) {
	}

	/**
	 * 최근 {@code days}일 솔랭에서 같은 판에 들어온 다른 추적 선수. 승패는 이 선수 기준.
	 * 팀이 기록된 판만 센다(V96 이전 판은 백필 전까지 빠진다). 판 id 는 플랫폼마다 따로라 플랫폼도 맞춘다.
	 */
	public List<MetRow> metPlayers(Long playerId, int days, int limit) {
		return jdbc.query("SELECT b.player_id,"
						+ " SUM(a.team_id = b.team_id) AS same_games,"
						+ " SUM(a.team_id = b.team_id AND a.win = 1) AS same_wins,"
						+ " SUM(a.team_id <> b.team_id) AS opp_games,"
						+ " SUM(a.team_id <> b.team_id AND a.win = 1) AS opp_wins,"
						+ " MAX(COALESCE(a.game_ended_at, a.detected_at)) AS last_met"
						+ " FROM player_solo_rank_game a"
						+ " JOIN player_solo_rank_game b ON b.game_id = a.game_id AND b.platform = a.platform"
						+ " AND b.player_id <> a.player_id"
						+ " WHERE a.player_id = :playerId AND a.detected_at >= NOW() - INTERVAL :days DAY"
						+ " AND a.win IS NOT NULL AND a.team_id IS NOT NULL AND b.team_id IS NOT NULL"
						+ " GROUP BY b.player_id"
						+ " ORDER BY COUNT(*) DESC, last_met DESC LIMIT :limit",
				new MapSqlParameterSource().addValue("playerId", playerId).addValue("days", days)
						.addValue("limit", limit),
				(rs, i) -> new MetRow(rs.getLong("player_id"), rs.getInt("same_games"), rs.getInt("same_wins"),
						rs.getInt("opp_games"), rs.getInt("opp_wins"), rs.getTimestamp("last_met").toLocalDateTime()));
	}

	/** game_accounts 는 NULL 일 수 있다 — queryForList 가 [null] 을 주므로 findFirst 전에 걸러야 NPE 가 안 난다. */
	public Optional<String> gameAccountsJson(Long playerId) {
		return jdbc.queryForList("SELECT game_accounts FROM players WHERE player_id = :playerId",
				new MapSqlParameterSource("playerId", playerId), String.class).stream().filter(Objects::nonNull).findFirst();
	}

	private static MapSqlParameterSource params(Long playerId, Integer year) {
		return new MapSqlParameterSource().addValue("playerId", playerId).addValue("year", year);
	}
}
