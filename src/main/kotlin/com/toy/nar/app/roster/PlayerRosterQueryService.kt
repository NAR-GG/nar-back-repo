package com.toy.nar.app.roster

import com.toy.nar.domain.participant.LckTeamCatalog
import com.toy.nar.domain.participant.PlayerRoleOrder
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.stereotype.Service
import java.sql.ResultSet

@Service
class PlayerRosterQueryService(
    private val jdbc: NamedParameterJdbcTemplate,
) : PlayerRosterFinder {

    // ponytail: 선택 가능 선수는 수백 명 규모라 정렬·페이징을 메모리에서 한다. 수천 명을 넘기면 SQL ORDER BY/LIMIT 로 내린다.
    override fun findSelectable(teamId: Long?, query: String?): List<RosterPlayer> {
        val params = MapSqlParameterSource("codes", LckTeamCatalog.TEAM_CODES)
        val sql = buildString {
            append(SELECT_PLAYER_WITH_TEAM)
            append(" WHERE ($LISTED)")
            if (teamId != null) {
                append(" AND t.team_id = :teamId")
                params.addValue("teamId", teamId)
            }
            if (!query.isNullOrBlank()) {
                append(" AND LOWER(p.player_name) LIKE :query")
                params.addValue("query", "%${query.trim().lowercase()}%")
            }
        }
        return jdbc.query(sql, params, ::toRosterPlayer).sortedWith(ROLE_THEN_NAME)
    }

    override fun findSelectablePlayer(playerId: Long): RosterPlayer? {
        val params = MapSqlParameterSource("codes", LckTeamCatalog.TEAM_CODES).addValue("playerId", playerId)
        return jdbc.query("$SELECT_PLAYER_WITH_TEAM WHERE p.player_id = :playerId AND ($SUBSCRIBABLE)", params, ::toRosterPlayer)
            .firstOrNull()
    }

    override fun findByPlayerIds(playerIds: Collection<Long>): List<RosterPlayer> {
        if (playerIds.isEmpty()) return emptyList()
        return jdbc.query(
            "$SELECT_PLAYER_WITH_TEAM WHERE p.player_id IN (:playerIds)",
            MapSqlParameterSource("playerIds", playerIds),
            ::toRosterPlayer,
        )
    }

    private fun toRosterPlayer(rs: ResultSet, rowNum: Int) = RosterPlayer(
        playerId = rs.getLong("player_id"),
        playerName = rs.getString("player_name"),
        playerImageUrl = rs.getString("image_url"),
        role = rs.getString("role"),
        teamId = rs.getObject("team_id")?.let { (it as Number).toLong() },
        teamCode = rs.getString("team_code"),
        teamName = rs.getString("team_name"),
        teamImageUrl = rs.getString("team_image_url"),
    )

    private companion object {
        // 소속팀은 team_code 가 있는 팀만 싣는다. 2군·아카데미(team_code NULL)는 앱에서 "소속 없음"으로 보인다.
        const val SELECT_PLAYER_WITH_TEAM = """
            SELECT p.player_id, p.player_name, p.image_url, p.role,
                   t.team_id, t.team_code, t.team_name, t.team_image_url
            FROM players p
            LEFT JOIN teams t ON t.team_id = p.current_team_id AND t.team_code IS NOT NULL
        """

        // 목록 노출: LCK 1군 소속이거나 활성 주계정이 있는 선수.
        const val LISTED = """
            UPPER(t.team_code) IN (:codes)
            OR EXISTS (SELECT 1 FROM player_riot_account a
                       WHERE a.player_id = p.player_id AND a.enabled = TRUE AND a.primary_account = TRUE)
        """

        // 구독 판정은 보조 계정만 켜진 선수(월즈 부트캠프 계정만 받은 해외 선수 등)도 통과시킨다 — 목록엔 없어도
        // 월즈 솔랭판·선수 페이지에서 구독 토글이 달린다(#580). 2026-12 prod 37명.
        const val SUBSCRIBABLE = """
            UPPER(t.team_code) IN (:codes)
            OR EXISTS (SELECT 1 FROM player_riot_account a
                       WHERE a.player_id = p.player_id AND a.enabled = TRUE)
        """

        val ROLE_THEN_NAME: Comparator<RosterPlayer> = compareBy<RosterPlayer> { PlayerRoleOrder.of(it.role) }
            .thenBy(String.CASE_INSENSITIVE_ORDER) { it.playerName }
    }
}
