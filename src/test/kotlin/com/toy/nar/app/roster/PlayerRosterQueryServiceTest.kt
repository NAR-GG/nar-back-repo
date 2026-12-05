package com.toy.nar.app.roster

import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate

// 마이그레이션이 MySQL 전용이라 H2 에선 flyway 를 끄고 엔티티 기준으로 스키마를 만든다.
@DataJpaTest(properties = ["spring.flyway.enabled=false", "spring.jpa.hibernate.ddl-auto=create-drop"])
@Import(PlayerRosterQueryService::class)
class PlayerRosterQueryServiceTest {

    @Autowired lateinit var finder: PlayerRosterQueryService
    @Autowired lateinit var jdbc: JdbcTemplate

    @BeforeEach
    fun seed() {
        team(1, "T1", "T1")
        team(2, "Dplus Kia", "DK")
        team(3, "T1 Esports Academy", null) // 2군: team_code 없음
        team(4, "Bilibili Gaming", "BLG")   // 해외 1군

        player(10, "Faker", "Mid", teamId = 1)
        player(11, "Doran", "Top", teamId = 2)       // T1 → DK 이적: 소속팀만 바꾸면 끝
        player(12, "Painter", "Jungle", teamId = 3)  // 2군 콜업 선수: 1군 로스터가 아니다
        player(13, "Viper", "ADC", teamId = 4)       // 해외 1군 + 솔랭 계정
        player(14, "Deft", "ADC", teamId = null)     // 무소속 + 솔랭 계정
        player(15, "Retired", "Support", teamId = null)
        player(16, "Ghost", "Support", teamId = null) // 계정이 꺼져 있다
        player(17, "Bin", "Top", teamId = 4)          // 보조 계정만 켜져 있다(월즈 부트캠프 계정)

        account(14, enabled = true)
        account(13, enabled = true)
        account(16, enabled = false)
        account(17, enabled = true, primary = false)
    }

    @Test
    fun `선택 가능 = LCK 1군 소속 ∪ 활성 솔랭 계정, 포지션 → 이름순`() {
        val names = finder.findSelectable(null, null).map { it.playerName }

        assertThat(names).containsExactly("Doran", "Faker", "Deft", "Viper")
    }

    @Test
    fun `팀을 지정하면 그 팀 소속만 - 2군 콜업 선수는 1군에 안 잡힌다`() {
        assertThat(finder.findSelectable(1L, null).map { it.playerName }).containsExactly("Faker")
        assertThat(finder.findSelectable(2L, null).map { it.playerName }).containsExactly("Doran")
    }

    @Test
    fun `이름 검색은 대소문자를 무시한 부분일치`() {
        assertThat(finder.findSelectable(null, " fAK ").map { it.playerName }).containsExactly("Faker")
    }

    @Test
    fun `소속팀은 team_code 있는 팀만 싣는다`() {
        val viper = finder.findSelectablePlayer(13)!!
        val deft = finder.findSelectablePlayer(14)!!

        assertThat(viper.teamCode).isEqualTo("BLG")
        assertThat(deft.teamId).isNull()
    }

    @Test
    fun `보조 계정만 켜진 선수는 목록엔 없지만 구독은 된다`() {
        assertThat(finder.findSelectable(null, null).map { it.playerName }).doesNotContain("Bin")
        assertThat(finder.findSelectablePlayer(17)?.teamCode).isEqualTo("BLG")
    }

    @Test
    fun `선택 불가 선수는 null`() {
        assertThat(finder.findSelectablePlayer(12)).isNull() // 2군, 계정 없음
        assertThat(finder.findSelectablePlayer(15)).isNull() // 무소속, 계정 없음
        assertThat(finder.findSelectablePlayer(16)).isNull() // 계정 꺼짐
    }

    @Test
    fun `findByPlayerIds 는 자격과 무관 - 은퇴한 구독 선수도 사라지지 않는다`() {
        val byId = finder.findByPlayerIds(listOf(12L, 15L)).associateBy { it.playerId }

        assertThat(byId.keys).containsExactlyInAnyOrder(12L, 15L)
        assertThat(byId.getValue(12L).teamId).isNull() // 2군 팀은 싣지 않는다
    }

    @Test
    fun `findByPlayerIds 빈 입력은 쿼리 없이 빈 목록`() {
        assertThat(finder.findByPlayerIds(emptyList())).isEmpty()
    }

    private fun team(id: Long, name: String, code: String?) {
        jdbc.update("INSERT INTO teams (team_id, team_name, team_code) VALUES (?, ?, ?)", id, name, code)
    }

    private fun player(id: Long, name: String, role: String, teamId: Long?) {
        jdbc.update(
            "INSERT INTO players (player_id, player_name, role, current_team_id, image_locked, game_accounts_locked)" +
                " VALUES (?, ?, ?, ?, FALSE, FALSE)",
            id, name, role, teamId,
        )
    }

    private fun account(playerId: Long, enabled: Boolean, primary: Boolean = true) {
        jdbc.update(
            "INSERT INTO player_riot_account (player_id, riot_id, game_name, tag_line, platform, puuid," +
                " primary_account, enabled, live_status, created_at, updated_at)" +
                " VALUES (?, 'n#t', 'n', 't', 'KR', ?, ?, ?, 'OFFLINE', CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)",
            playerId, "puuid-$playerId", primary, enabled,
        )
    }
}
