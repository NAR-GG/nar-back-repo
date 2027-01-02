package com.toy.nar.app.lolesports.repository;

import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface LeagueMatchRepository extends JpaRepository<LeagueMatch, String> {

	/** 트랜잭션이 끝날 때까지 상태가 바뀌지 않게 공유 락으로 읽는다. 공유 락끼리는 서로 기다리지 않는다. */
	@Lock(LockModeType.PESSIMISTIC_READ)
	@Query("SELECT m FROM LeagueMatch m WHERE m.id = :id")
	Optional<LeagueMatch> findByIdForShare(@Param("id") String id);

	interface MonthlyMatchCountRow {
		LocalDate getMatchDay();

		long getMatchCount();
	}

	interface MonthlyMatchLeagueRow {
		LocalDate getMatchDay();

		String getLeagueName();

		long getMatchCount();
	}

	@Query("SELECT m FROM LeagueMatch m WHERE m.leagueName = :leagueName ORDER BY m.matchDate DESC")
	List<LeagueMatch> findByLeagueNameOrderByMatchDateDesc(@Param("leagueName") String leagueName, Pageable pageable);

	@Query("SELECT m FROM LeagueMatch m WHERE m.leagueName = :leagueName AND m.matchDate < :olderThan ORDER BY m.matchDate DESC")
	List<LeagueMatch> findByLeagueNameAndDateBefore(@Param("leagueName") String leagueName, @Param("olderThan") LocalDateTime olderThan, Pageable pageable);

	/**
	 * 주어진 매치 중 우리 DB 가 이미 completed 로 확정한 것들.
	 *
	 * <p>라이브 디스커버리가 "네이버로 종료를 확정한 매치는 업스트림 flip 이 올 때까지 건드리지 않는다"
	 * 는 판단에 쓴다. 예전에는 이 상태를 프로세스 메모리(Set)에 들고 있어서, 재기동하면 비어 있는 바람에
	 * 이미 completed 인 매치를 flip 까지 최대 17분 동안 10초 주기로 다시 찔렀다.
	 */
	@Query("SELECT m.id FROM LeagueMatch m WHERE m.id IN :ids AND LOWER(m.state) = 'completed'")
	List<String> findCompletedIdsIn(@Param("ids") java.util.Collection<String> ids);

	List<LeagueMatch> findTop3ByOrderByMatchDateDesc(); // 전체 리그 기준 최신 3개 (기본값용)

	List<LeagueMatch> findTop3ByLeagueNameOrderByMatchDateDesc(String leagueName);

	@Query("SELECT m FROM LeagueMatch m WHERE m.leagueName = :leagueName AND m.matchDate >= :start AND m.matchDate <= :end ORDER BY m.matchDate DESC")
	List<LeagueMatch> findByLeagueNameAndDateRange(@Param("leagueName") String leagueName, @Param("start") LocalDateTime start, @Param("end") LocalDateTime end);

	@Query("SELECT m FROM LeagueMatch m WHERE m.matchDate >= :start AND m.matchDate <= :end ORDER BY m.matchDate DESC")
	List<LeagueMatch> findByDateRange(@Param("start") LocalDateTime start, @Param("end") LocalDateTime end);

	/** 주어진 기간에 경기가 있는 리그명(중복 제거). 라이브 디스커버리 대상 리그를 좁히는 데 쓴다. */
	@Query("SELECT DISTINCT m.leagueName FROM LeagueMatch m WHERE m.matchDate >= :start AND m.matchDate <= :end")
	List<String> findDistinctLeagueNamesByDateRange(@Param("start") LocalDateTime start, @Param("end") LocalDateTime end);

	/**
	 * 해당 시즌 경기에 출전한 팀의 blue/red 코드 쌍. 팀 필터의 '현재 시즌 출전팀' 판정에 쓴다.
	 * leagueName 이 null 이면 전체 리그. 코드 평탄화·중복 제거는 호출부에서 처리한다.
	 */
	@Query("""
			SELECT m.blueTeamCode, m.redTeamCode
			FROM LeagueMatch m
			WHERE m.seasonYear = :year
			  AND (:leagueName IS NULL OR m.leagueName = :leagueName)
			""")
	List<Object[]> findTeamCodePairsBySeason(@Param("leagueName") String leagueName, @Param("year") int year);

	@Query("""
			SELECT m
			FROM LeagueMatch m
			WHERE (:leagueNames IS NULL OR m.leagueName IN :leagueNames)
			  AND m.matchDate >= :start
			  AND m.matchDate < :end
			ORDER BY m.matchDate ASC
			""")
	List<LeagueMatch> findMobileMatchesInRange(
			@Param("leagueNames") List<String> leagueNames,
			@Param("start") LocalDateTime start,
			@Param("end") LocalDateTime end);

	@Query("""
			SELECT m
			FROM LeagueMatch m
			WHERE (:leagueNames IS NULL OR m.leagueName IN :leagueNames)
			  AND m.matchDate >= :start
			  AND m.matchDate < :end
			  AND (
					LOWER(m.blueTeamName) IN :teamNames
					OR LOWER(m.redTeamName) IN :teamNames
					OR (:teamCodes IS NOT NULL AND m.blueTeamCode IS NOT NULL AND LOWER(m.blueTeamCode) IN :teamCodes)
					OR (:teamCodes IS NOT NULL AND m.redTeamCode IS NOT NULL AND LOWER(m.redTeamCode) IN :teamCodes)
			  )
			ORDER BY m.matchDate ASC
			""")
	List<LeagueMatch> findMobileTeamMatchesInRange(
			@Param("leagueNames") List<String> leagueNames,
			@Param("teamNames") List<String> teamNames,
			@Param("teamCodes") List<String> teamCodes,
			@Param("start") LocalDateTime start,
			@Param("end") LocalDateTime end);

	@Query("""
			SELECT m
			FROM LeagueMatch m
			WHERE (:leagueName IS NULL OR m.leagueName = :leagueName)
			  AND (:seasonYear IS NULL OR m.seasonYear = :seasonYear)
			  AND (:seasonSplit IS NULL OR m.seasonSplit = :seasonSplit)
			  AND (:cursorId IS NULL
					OR m.matchDate < :cursorDate
					OR (m.matchDate = :cursorDate AND m.id < :cursorId))
			ORDER BY m.matchDate DESC, m.id DESC
			""")
	List<LeagueMatch> findMobileMatchPage(
			@Param("leagueName") String leagueName,
			@Param("seasonYear") Integer seasonYear,
			@Param("seasonSplit") String seasonSplit,
			@Param("cursorDate") LocalDateTime cursorDate,
			@Param("cursorId") String cursorId,
			Pageable pageable);

	/**
	 * 오름차순(과거→미래) 커서 페이지. {@code from} 이 지정된 호출에서만 쓴다.
	 * JPQL 이 ORDER BY 방향을 파라미터로 못 받아 DESC 쿼리와 분리했다.
	 */
	@Query("""
			SELECT m
			FROM LeagueMatch m
			WHERE (:leagueName IS NULL OR m.leagueName = :leagueName)
			  AND (:seasonYear IS NULL OR m.seasonYear = :seasonYear)
			  AND (:seasonSplit IS NULL OR m.seasonSplit = :seasonSplit)
			  AND m.matchDate >= :from
			  AND (:cursorId IS NULL
					OR m.matchDate > :cursorDate
					OR (m.matchDate = :cursorDate AND m.id > :cursorId))
			ORDER BY m.matchDate ASC, m.id ASC
			""")
	List<LeagueMatch> findMobileMatchPageAsc(
			@Param("leagueName") String leagueName,
			@Param("seasonYear") Integer seasonYear,
			@Param("seasonSplit") String seasonSplit,
			@Param("from") LocalDateTime from,
			@Param("cursorDate") LocalDateTime cursorDate,
			@Param("cursorId") String cursorId,
			Pageable pageable);

	@Query("""
			SELECT m
			FROM LeagueMatch m
			WHERE (:leagueName IS NULL OR m.leagueName = :leagueName)
			  AND (:seasonYear IS NULL OR m.seasonYear = :seasonYear)
			  AND (:seasonSplit IS NULL OR m.seasonSplit = :seasonSplit)
			  AND (
					LOWER(m.blueTeamName) = LOWER(:teamName)
					OR LOWER(m.redTeamName) = LOWER(:teamName)
					OR (:teamCode IS NOT NULL AND m.blueTeamCode IS NOT NULL AND LOWER(m.blueTeamCode) = LOWER(:teamCode))
					OR (:teamCode IS NOT NULL AND m.redTeamCode IS NOT NULL AND LOWER(m.redTeamCode) = LOWER(:teamCode))
			  )
			  AND (:cursorId IS NULL
					OR m.matchDate < :cursorDate
					OR (m.matchDate = :cursorDate AND m.id < :cursorId))
			ORDER BY m.matchDate DESC, m.id DESC
			""")
	List<LeagueMatch> findMobileTeamMatchPage(
			@Param("leagueName") String leagueName,
			@Param("teamName") String teamName,
			@Param("teamCode") String teamCode,
			@Param("seasonYear") Integer seasonYear,
			@Param("seasonSplit") String seasonSplit,
			@Param("cursorDate") LocalDateTime cursorDate,
			@Param("cursorId") String cursorId,
			Pageable pageable);

	/** {@link #findMobileMatchPageAsc} 의 팀 필터 버전. */
	@Query("""
			SELECT m
			FROM LeagueMatch m
			WHERE (:leagueName IS NULL OR m.leagueName = :leagueName)
			  AND (:seasonYear IS NULL OR m.seasonYear = :seasonYear)
			  AND (:seasonSplit IS NULL OR m.seasonSplit = :seasonSplit)
			  AND (
					LOWER(m.blueTeamName) = LOWER(:teamName)
					OR LOWER(m.redTeamName) = LOWER(:teamName)
					OR (:teamCode IS NOT NULL AND m.blueTeamCode IS NOT NULL AND LOWER(m.blueTeamCode) = LOWER(:teamCode))
					OR (:teamCode IS NOT NULL AND m.redTeamCode IS NOT NULL AND LOWER(m.redTeamCode) = LOWER(:teamCode))
			  )
			  AND m.matchDate >= :from
			  AND (:cursorId IS NULL
					OR m.matchDate > :cursorDate
					OR (m.matchDate = :cursorDate AND m.id > :cursorId))
			ORDER BY m.matchDate ASC, m.id ASC
			""")
	List<LeagueMatch> findMobileTeamMatchPageAsc(
			@Param("leagueName") String leagueName,
			@Param("teamName") String teamName,
			@Param("teamCode") String teamCode,
			@Param("seasonYear") Integer seasonYear,
			@Param("seasonSplit") String seasonSplit,
			@Param("from") LocalDateTime from,
			@Param("cursorDate") LocalDateTime cursorDate,
			@Param("cursorId") String cursorId,
			Pageable pageable);

	interface SeasonOptionRow {
		Integer getSeasonYear();

		String getSeasonSplit();
	}

	@Query("""
			SELECT DISTINCT m.seasonYear AS seasonYear, m.seasonSplit AS seasonSplit
			FROM LeagueMatch m
			WHERE (:leagueName IS NULL OR m.leagueName = :leagueName)
			  AND m.seasonYear IS NOT NULL
			  AND m.seasonSplit IS NOT NULL
			ORDER BY m.seasonYear DESC, m.seasonSplit ASC
			""")
	List<SeasonOptionRow> findSeasonOptions(@Param("leagueName") String leagueName);

	@Query("SELECT DISTINCT m.leagueName FROM LeagueMatch m")
	List<String> findDistinctLeagueNames();

	@Modifying(clearAutomatically = true, flushAutomatically = true)
	@Query("""
			UPDATE LeagueMatch m
			SET m.seasonYear = :seasonYear, m.seasonSplit = :seasonSplit
			WHERE m.leagueName = :leagueName
			  AND m.matchDate >= :start
			  AND m.matchDate < :end
			  AND m.seasonYear IS NULL
			""")
	int fillSeasonForRange(
			@Param("leagueName") String leagueName,
			@Param("start") LocalDateTime start,
			@Param("end") LocalDateTime end,
			@Param("seasonYear") Integer seasonYear,
			@Param("seasonSplit") String seasonSplit);

	@Query("""
			SELECT COUNT(m)
			FROM LeagueMatch m
			WHERE m.leagueName = :leagueName
			  AND m.matchDate >= :start
			  AND m.matchDate < :end
			  AND m.seasonYear IS NULL
			""")
	long countSeasonFillTargets(
			@Param("leagueName") String leagueName,
			@Param("start") LocalDateTime start,
			@Param("end") LocalDateTime end);

	@Modifying(clearAutomatically = true, flushAutomatically = true)
	@Query("UPDATE LeagueMatch m SET m.seasonYear = NULL, m.seasonSplit = NULL WHERE m.leagueName = :leagueName")
	int clearSeasonForLeague(@Param("leagueName") String leagueName);

	long countByLeagueNameAndSeasonYearIsNull(String leagueName);

	@Query(value = """
			SELECT DATE(m.match_date) AS matchDay,
			       COUNT(*) AS matchCount
			FROM league_match m
			WHERE m.match_date >= :start
			  AND m.match_date < :end
			  AND UPPER(m.league_name) IN :leagueNames
			GROUP BY DATE(m.match_date)
			ORDER BY DATE(m.match_date)
			""", nativeQuery = true)
	List<MonthlyMatchCountRow> findMonthlyMatchCounts(
			@Param("start") LocalDateTime start,
			@Param("end") LocalDateTime end,
			@Param("leagueNames") List<String> leagueNames);

	@Query(value = """
			SELECT DATE(m.match_date) AS matchDay,
			       UPPER(m.league_name) AS leagueName,
			       COUNT(*) AS matchCount
			FROM league_match m
			WHERE m.match_date >= :start
			  AND m.match_date < :end
			  AND UPPER(m.league_name) IN :leagueNames
			GROUP BY DATE(m.match_date), UPPER(m.league_name)
			ORDER BY DATE(m.match_date)
			""", nativeQuery = true)
	List<MonthlyMatchLeagueRow> findMonthlyMatchCountsWithLeagues(
			@Param("start") LocalDateTime start,
			@Param("end") LocalDateTime end,
			@Param("leagueNames") List<String> leagueNames);

	@Query("""
			SELECT m
			FROM LeagueMatch m
			WHERE m.leagueName = :leagueName
			  AND m.matchDate >= :start
			  AND m.matchDate <= :end
			  AND (
					LOWER(m.blueTeamName) = LOWER(:teamName)
					OR LOWER(m.redTeamName) = LOWER(:teamName)
					OR (:teamCode IS NOT NULL AND m.blueTeamCode IS NOT NULL AND LOWER(m.blueTeamCode) = LOWER(:teamCode))
					OR (:teamCode IS NOT NULL AND m.redTeamCode IS NOT NULL AND LOWER(m.redTeamCode) = LOWER(:teamCode))
			  )
			ORDER BY m.matchDate DESC
			""")
	List<LeagueMatch> findTeamMatchesInDateRange(
			@Param("leagueName") String leagueName,
			@Param("teamName") String teamName,
			@Param("teamCode") String teamCode,
			@Param("start") LocalDateTime start,
			@Param("end") LocalDateTime end,
			Pageable pageable);

	/**
	 * 회원이 경기 단위로 구독한 경기 중 아직 끝나지 않은 것(이른 순, 일정 미정은 맨 뒤).
	 * {@code startedAfter} 이전에 시작한 경기는 상태가 미완료로 남아 있어도 뺀다.
	 */
	@Query(value = """
			SELECT lm.*
			FROM member_match_subscription mms
			JOIN league_match lm ON lm.id = mms.match_id
			WHERE mms.member_id = :memberId
			  AND (lm.state IS NULL OR lm.state <> 'completed')
			  AND (lm.match_date IS NULL OR lm.match_date >= :startedAfter)
			ORDER BY lm.match_date IS NULL, lm.match_date, lm.id
			""", nativeQuery = true)
	List<LeagueMatch> findOpenSubscribedMatches(
			@Param("memberId") Long memberId, @Param("startedAfter") LocalDateTime startedAfter);

	/** 순위 집계용 — 리그의 특정 시즌·스플릿 경기 전체(완료·미완료 모두). */
	@Query("SELECT m FROM LeagueMatch m "
			+ "WHERE m.leagueName = :leagueName AND m.seasonYear = :seasonYear "
			+ "AND m.seasonSplit IN :splits ORDER BY m.matchDate")
	List<LeagueMatch> findForStandings(@Param("leagueName") String leagueName,
			@Param("seasonYear") Integer seasonYear,
			@Param("splits") java.util.Collection<String> splits);

	/** 리그의 최신 경기 한 건. 현재 시즌(연도)을 알아내는 데 쓴다. */
	LeagueMatch findTopByLeagueNameOrderByMatchDateDesc(String leagueName);
}
