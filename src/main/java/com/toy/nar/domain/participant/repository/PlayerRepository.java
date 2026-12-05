package com.toy.nar.domain.participant.repository;

import com.toy.nar.domain.participant.LckTeamCatalog;
import com.toy.nar.domain.participant.entity.Player;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;

import java.util.List;
import java.util.Optional;
import java.util.Set;

public interface PlayerRepository extends JpaRepository<Player, Long> {
	Optional<Player> findByName(String name);

	// 백오피스 수정 응답이 트랜잭션 밖(OSIV off)에서 currentTeam을 직렬화하므로 함께 로딩한다.
	@EntityGraph(attributePaths = {"currentTeam"})
	Optional<Player> findWithCurrentTeamById(Long id);

	// 로스터 diff 알림 대상: 소속팀이 LCK 1군인 선수. 팀명 비교를 위해 currentTeam을 함께 로딩한다.
	@EntityGraph(attributePaths = {"currentTeam"})
	@Query("SELECT p FROM Player p WHERE UPPER(p.currentTeam.code) IN :codes")
	List<Player> findByCurrentTeamCodeIn(@Param("codes") List<String> codes);

	// 백오피스 검색(리그 필터 없음): 선수명·실명 부분일치. q 가 null 이면 전체.
	// currentTeam은 목록 응답에 팀명을 실어야 해서 EntityGraph로 함께 로딩(N+1/LAZY 예외 방지).
	@EntityGraph(attributePaths = {"currentTeam"})
	@Query("""
			SELECT p FROM Player p
			WHERE (:q IS NULL
			       OR LOWER(p.name) LIKE LOWER(CONCAT('%', :q, '%'))
			       OR LOWER(p.realName) LIKE LOWER(CONCAT('%', :q, '%')))
			""")
	Page<Player> searchForBackoffice(@Param("q") String q, Pageable pageable);

	// 백오피스 검색(리그 필터): 출전 기록(GameParticipant→Game→League) 기준 EXISTS(전 시즌 통합).
	// ⚠️ 리그 없는 검색과 합쳐서 "(:league IS NULL OR EXISTS …)" 한 방 쿼리로 만들지 말 것:
	//    EXISTS가 OR 안에 들어가면 MySQL이 semijoin 변환을 못 해 선수마다 상관 서브쿼리가 돌아
	//    쿼리당 1.7초(참가기록 14.7만행 순회)가 걸렸다. 순수 AND 조건이면 93ms.
	// ⚠️ league_teams 기준으로 바꾸지 말 것: 오염돼 있음(LCK에 462팀 등록 → 필터 전체 통과).
	@EntityGraph(attributePaths = {"currentTeam"})
	@Query("""
			SELECT p FROM Player p
			WHERE (:q IS NULL
			       OR LOWER(p.name) LIKE LOWER(CONCAT('%', :q, '%'))
			       OR LOWER(p.realName) LIKE LOWER(CONCAT('%', :q, '%')))
			  AND EXISTS (SELECT 1 FROM GameParticipant gp
			              WHERE gp.player = p AND gp.game.league.leagueName = :league)
			""")
	Page<Player> searchForBackofficeInLeague(@Param("q") String q, @Param("league") String league, Pageable pageable);

	// 해당 리그 출전 이력 여부. 백오피스 선수 수정의 "LCK만 허용" 서버 검증에 사용.
	@Query("""
			SELECT COUNT(gp) > 0 FROM GameParticipant gp
			WHERE gp.player.id = :playerId AND gp.game.league.leagueName = :leagueName
			""")
	boolean hasLeagueParticipation(@Param("playerId") Long playerId, @Param("leagueName") String leagueName);

	Optional<Player> findByPlayerOriginId(String playerOriginId);

	List<Player> findAllByNameInIgnoreCase(Set<String> names);

	@Query("SELECT DISTINCT p FROM Player p " +
		"JOIN GameParticipant gp ON gp.player = p " +
		"JOIN gp.game g " +
		"JOIN g.league l " +
		"WHERE l.leagueName = :leagueName")
	List<Player> findPlayersByLeagueName(@Param("leagueName") String leagueName);

	// 솔랭 계정 sync 대상: 해당 리그 출전자 ∪ 유효 계정(enabled·primaryAccount·KR) 보유자(비출전 은퇴 선수 포함).
	// OR-EXISTS라 semijoin이 안 되지만, 하루 1회 배치이고 대상 수가 적어 성능 영향 없다.
	// ⚠️ 계정 서브쿼리에 자격 조건(enabled=true, primaryAccount=true, platform='KR') 필수.
	//    조건 없으면 비활성(enabled=false) 계정 보유자도 포함되어
	//    sync가 extractPrimaryKrAccount로 재해석 후 enabled=true 로 되돌리는 버그 발생.
	@Query("""
			SELECT DISTINCT p FROM Player p
			WHERE EXISTS (SELECT 1 FROM GameParticipant gp
			              WHERE gp.player = p AND gp.game.league.leagueName = :leagueName)
			   OR EXISTS (SELECT 1 FROM PlayerRiotAccount pra
			              WHERE pra.player = p
			                AND pra.enabled = true
			                AND pra.primaryAccount = true
			                AND pra.platform = 'KR')
			""")
	List<Player> findSoloRankSyncTargets(@Param("leagueName") String leagueName);

	// 백오피스 구독 탭: 구독 가능한 선수(LCK 1군 현재 소속 ∪ 솔랭 주계정 보유) ∪ 구독자가 있는 선수 + 구독자 수.
	// 인기순(구독자 수 desc) 정렬. 앞 둘은 앱 목록(PlayerRosterFinder.findSelectable)과 같은 집합이고, 구독자가 있는 선수를
	// 더하는 건 자격을 잃은 선수(이탈·2군)의 구독자 수도 탭에서 보이게 하려는 것이다. platform 무관(KR/EUW1/NA1 모두).
	// 구독 가능 집합을 UNION 서브셋으로 1회 구체화 후 JOIN.
	// 4초+ 실측(#296)은 idx_player_riot_account_player(V95) 이전이라 지금은 상관 EXISTS 도 ~20ms 다(PlayerRosterQueryService).
	// 여기선 구독자 수 집계 JOIN 이 붙어 서브셋 조인 형태를 유지한다.
	@Query(value = """
			SELECT p.player_id AS playerId,
			       p.player_name AS playerName,
			       p.image_url AS imageUrl,
			       p.role AS role,
			       t.team_id AS teamId,
			       t.team_name AS teamName,
			       pra.riot_id AS riotId,
			       pra.platform AS platform,
			       COUNT(mfp.id) AS subscriberCount
			FROM players p
			JOIN (
			        SELECT p2.player_id FROM players p2
			          JOIN teams t2 ON t2.team_id = p2.current_team_id
			          WHERE UPPER(t2.team_code) IN (:codes)
			        UNION
			        SELECT pra2.player_id FROM player_riot_account pra2
			          WHERE pra2.enabled = true AND pra2.primary_account = true
			        UNION
			        SELECT mfp2.player_id FROM member_favorite_player mfp2
			     ) sub ON sub.player_id = p.player_id
			LEFT JOIN teams t ON t.team_id = p.current_team_id
			LEFT JOIN player_riot_account pra
			       ON pra.player_id = p.player_id AND pra.enabled = true AND pra.primary_account = true
			LEFT JOIN member_favorite_player mfp ON mfp.player_id = p.player_id
			WHERE (:q IS NULL OR LOWER(p.player_name) LIKE LOWER(CONCAT('%', :q, '%')))
			GROUP BY p.player_id, p.player_name, p.image_url, p.role, t.team_id, t.team_name, pra.riot_id, pra.platform
			ORDER BY subscriberCount DESC, p.player_name ASC
			""",
			countQuery = """
			SELECT COUNT(*) FROM players p
			JOIN (
			        SELECT p2.player_id FROM players p2
			          JOIN teams t2 ON t2.team_id = p2.current_team_id
			          WHERE UPPER(t2.team_code) IN (:codes)
			        UNION
			        SELECT pra2.player_id FROM player_riot_account pra2
			          WHERE pra2.enabled = true AND pra2.primary_account = true
			        UNION
			        SELECT mfp2.player_id FROM member_favorite_player mfp2
			     ) sub ON sub.player_id = p.player_id
			WHERE (:q IS NULL OR LOWER(p.player_name) LIKE LOWER(CONCAT('%', :q, '%')))
			""",
			nativeQuery = true)
	Page<SubscribablePlayerView> findSubscribablePlayers(
			@Param("q") String q, @Param("codes") List<String> codes, Pageable pageable);

	interface SubscribablePlayerView {
		Long getPlayerId();

		String getPlayerName();

		String getImageUrl();

		String getRole();

		Long getTeamId();

		String getTeamName();

		String getRiotId();

		String getPlatform();

		long getSubscriberCount();
	}
}
