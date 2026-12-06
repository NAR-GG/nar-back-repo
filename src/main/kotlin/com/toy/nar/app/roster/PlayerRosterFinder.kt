package com.toy.nar.app.roster

/**
 * 선수 로스터 조회 경계.
 *
 * 로스터의 기준은 `players.current_team_id` 하나다(백오피스에서 관리). 경기 기록(`game_participants`)에서
 * "마지막으로 뛴 팀"을 추론하지 않는다 — 그 방식은 시즌 연도에 묶이고, 신규 영입·이탈·2군 콜업을 표현하지 못했다.
 */
interface PlayerRosterFinder {

    /**
     * 온보딩·구독에서 고를 수 있는 선수: LCK 1군 소속(`LckTeamCatalog`) ∪ 활성 주계정이 있는 솔랭 선수.
     * [teamId] 를 주면 그 팀 소속만, [query] 는 선수명 부분일치(대소문자 무시). 포지션 → 이름순.
     */
    fun findSelectable(teamId: Long?, query: String?): List<RosterPlayer>

    /**
     * [playerId] 를 구독할 수 있으면 돌려주고, 아니면 null.
     * [findSelectable] 보다 넓다 — 주계정이 아니라 보조 계정만 켜진 선수도 통과한다(월즈 솔랭판·선수 페이지에서 구독).
     */
    fun findSelectablePlayer(playerId: Long): RosterPlayer?

    /** 자격과 무관하게 주어진 선수들. 이미 구독한 선수를 보여줄 때 쓴다 — 은퇴·이탈해도 목록에서 사라지지 않는다. */
    fun findByPlayerIds(playerIds: Collection<Long>): List<RosterPlayer>
}

/**
 * 선수 + 현재 소속팀. 소속팀은 `team_code` 가 있는 팀(1군·해외 1군)만 싣는다 — 2군·아카데미·무소속이면 team 필드가 모두 null.
 */
data class RosterPlayer(
    val playerId: Long,
    val playerName: String,
    val playerImageUrl: String?,
    val role: String?,
    val teamId: Long?,
    val teamCode: String?,
    val teamName: String?,
    val teamImageUrl: String?,
)
