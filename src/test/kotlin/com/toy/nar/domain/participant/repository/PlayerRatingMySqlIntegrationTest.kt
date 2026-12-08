package com.toy.nar.domain.participant.repository

import org.assertj.core.api.Assertions.assertThat
import org.flywaydb.core.Flyway
import org.flywaydb.core.api.MigrationVersion
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.Test
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.jdbc.datasource.DriverManagerDataSource
import org.testcontainers.containers.MySQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers

/** 선수 전체 평점(리그·시즌 무관)과 월즈 평점이 같은 쿼리를 나눠 쓴다. 로컬은 api.version 주입 없이 돌리면 조용히 skipped. */
@Testcontainers(disabledWithoutDocker = true)
class PlayerRatingMySqlIntegrationTest {

    companion object {
        @Container
        @JvmStatic
        val MYSQL: MySQLContainer<*> = MySQLContainer("mysql:8.0.39")
            .withDatabaseName("nar_player_rating_test").withUsername("test").withPassword("test")
            .withInitScript("db/pre_v31_schema.sql")

        lateinit var repository: PlayerPageQueryRepository

        @BeforeAll
        @JvmStatic
        fun seed() {
            Flyway.configure().dataSource(MYSQL.jdbcUrl, MYSQL.username, MYSQL.password)
                .locations("classpath:db/migration").baselineOnMigrate(true)
                .baselineVersion(MigrationVersion.fromVersion("30")).load().migrate()
            val dataSource = DriverManagerDataSource(MYSQL.jdbcUrl, MYSQL.username, MYSQL.password)
            repository = PlayerPageQueryRepository(NamedParameterJdbcTemplate(dataSource))
            val jdbc = JdbcTemplate(dataSource)
            jdbc.update("INSERT INTO players (player_id, player_name) VALUES (10, 'Faker')")
            (1..4).forEach { jdbc.update("INSERT INTO member (id, name, tag, role) VALUES (?, ?, 'KR', 'USER')", it, "m$it") }
            jdbc.update("INSERT INTO league_match (id, league_name, match_title, season_year, blue_team_code, red_team_code) VALUES ('w1', 'WORLDS', '결승 | T1 vs GEN', 2026, 'T1', 'GEN')")
            jdbc.update("INSERT INTO league_match (id, league_name, match_title, season_year, blue_team_code, red_team_code) VALUES ('l1', 'LCK', 'T1 vs DK', 2026, 'T1', 'DK')")
            rating(jdbc, "w1", "g1", 1, 5, "월즈 최고")
            rating(jdbc, "l1", "g2", 2, 3, "무난")
            rating(jdbc, "l1", "g2", 3, 4, null)
            rating(jdbc, null, "g3", 4, 1, "매핑 없음") // 매치 매핑이 안 된 평점도 전체에는 들어간다
        }

        private fun rating(jdbc: JdbcTemplate, matchId: String?, game: String, member: Long, score: Int, comment: String?) {
            jdbc.update(
                "INSERT INTO live_player_rating (match_id, live_game_id, live_participant_id, member_id, internal_player_id," +
                    " player_name, rating, comment) VALUES (?, ?, 3, ?, 10, 'Faker', ?, ?)",
                matchId, game, member, score, comment,
            )
        }
    }

    @Test
    fun `전체 평점은 리그 무관, 월즈는 그 해 월즈만`() {
        assertThat(repository.ratingDistribution(10, null)).isEqualTo(mapOf(5 to 1L, 3 to 1L, 4 to 1L, 1 to 1L))
        assertThat(repository.ratingDistribution(10, 2026)).isEqualTo(mapOf(5 to 1L))
    }

    @Test
    fun `전체 한줄평은 리그명을 싣고, 차단한 회원은 뺀다`() {
        assertThat(repository.reviewCount(10, null, listOf())).isEqualTo(3)
        assertThat(repository.reviewCount(10, null, listOf(4L))).isEqualTo(2)

        val reviews = repository.reviews(10, null, listOf(), 0, 10)
        assertThat(reviews.map { it.comment to it.leagueName })
            .containsExactlyInAnyOrder("월즈 최고" to "WORLDS", "무난" to "LCK", "매핑 없음" to null)
        assertThat(repository.reviews(10, 2026, listOf(), 0, 10).map { it.comment }).containsExactly("월즈 최고")
    }
}
