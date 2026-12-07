package com.toy.nar.app.playerpage

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.toy.nar.app.mobile.solorank.SoloRankCheerRateLimiter
import com.toy.nar.app.playerpage.wiki.PlayerWikiSaveRequest
import com.toy.nar.app.playerpage.wiki.PlayerWikiService
import com.toy.nar.app.playerpage.wiki.WikiParagraphInput
import com.toy.nar.app.playerpage.wiki.WikiSection
import com.toy.nar.app.playerpage.wiki.WikiSectionInput
import com.toy.nar.common.error.ErrorCode
import com.toy.nar.common.error.exception.CustomException
import com.toy.nar.domain.community.entity.CommunityReport.TargetType
import com.toy.nar.domain.community.repository.CommunityModerationRepository
import org.assertj.core.api.Assertions.assertThat
import org.assertj.core.api.Assertions.assertThatThrownBy
import org.flywaydb.core.Flyway
import org.flywaydb.core.api.MigrationVersion
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.jdbc.datasource.DriverManagerDataSource
import org.testcontainers.containers.MySQLContainer
import org.testcontainers.junit.jupiter.Container
import org.testcontainers.junit.jupiter.Testcontainers
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime

/**
 * 선수 페이지 팬 기능을 실제 MySQL 에서 검증한다(ON DUPLICATE KEY, FOR UPDATE, 마이그레이션 V100).
 * 로컬 OrbStack 에서는 api.version 주입 없이 돌리면 조용히 skipped 된다.
 */
@Testcontainers(disabledWithoutDocker = true)
class PlayerFanPageMySqlIntegrationTest {

    companion object {
        @Container
        @JvmStatic
        val MYSQL: MySQLContainer<*> = MySQLContainer("mysql:8.0.39")
            .withDatabaseName("nar_player_fan_test")
            .withUsername("test")
            .withPassword("test")
            .withInitScript("db/pre_v31_schema.sql")

        // 2026-12-09(수) 12:00 KST. 이번 주 = 12-07(월) ~ 12-13(일).
        private val CLOCK: Clock = Clock.fixed(Instant.parse("2026-12-09T03:00:00Z"), KST)

        lateinit var jdbc: JdbcTemplate
        lateinit var wiki: PlayerWikiService
        lateinit var submissions: PlayerFanSubmissionService
        lateinit var cheers: PlayerCheerService
        lateinit var admin: PlayerFanAdminService
        lateinit var guard: PlayerFanGuard
        val events = mutableListOf<Any>()

        @BeforeAll
        @JvmStatic
        fun migrate() {
            Flyway.configure()
                .dataSource(MYSQL.jdbcUrl, MYSQL.username, MYSQL.password)
                .locations("classpath:db/migration")
                .baselineOnMigrate(true)
                .baselineVersion(MigrationVersion.fromVersion("30"))
                .load()
                .migrate()
            val dataSource = DriverManagerDataSource(MYSQL.jdbcUrl, MYSQL.username, MYSQL.password)
            jdbc = JdbcTemplate(dataSource)
            val named = NamedParameterJdbcTemplate(dataSource)
            guard = PlayerFanGuard(named)
            wiki = PlayerWikiService(named, jacksonObjectMapper(), guard)
            submissions = PlayerFanSubmissionService(named, guard, { events.add(it) }, CLOCK)
            cheers = PlayerCheerService(named, guard, SoloRankCheerRateLimiter(), CLOCK)
            admin = PlayerFanAdminService(named, wiki)
        }
    }

    @BeforeEach
    fun seed() {
        listOf(
            "community_report", "player_cheer_message_like", "player_cheer_message", "player_cheer_weekly",
            "player_solo_rank_cheer", "player_solo_rank_game", "player_fan_event", "player_info_request",
            "player_wiki_deletion", "player_wiki_revision", "player_wiki", "member_block", "league_match", "players", "member", "teams",
        ).forEach { jdbc.update("DELETE FROM $it") }
        events.clear()
        jdbc.update("INSERT INTO teams (team_id, team_name, team_code) VALUES (1, 'T1', 'T1')")
        jdbc.update("INSERT INTO players (player_id, player_name, role, current_team_id, real_name) VALUES (10, 'Doran', 'TOP', 1, '최현준')")
        (1..4).forEach { jdbc.update("INSERT INTO member (id, name, tag, role) VALUES (?, ?, ?, 'USER')", it, "fan$it", "KR$it") }
    }

    private fun sections(vararg extra: Pair<String, List<String>>, playstyle: List<String> = emptyList()) =
        listOf(
            WikiSectionInput("career", "커리어", emptyList()),
            WikiSectionInput("playstyle", "플레이스타일", playstyle.map { WikiParagraphInput(null, it) }),
            WikiSectionInput("episode", "에피소드", emptyList()),
        ) + extra.map { (title, ps) -> WikiSectionInput(null, title, ps.map { WikiParagraphInput(null, it) }) }

    private fun input(sections: List<WikiSection>) = sections.map { s ->
        WikiSectionInput(s.id, s.title, s.paragraphs.map { WikiParagraphInput(it.id, it.text) })
    }

    private fun report(type: String, targetId: Long, reporter: Long) {
        jdbc.update(
            "INSERT INTO community_report (target_type, target_id, reporter_id, reason) VALUES (?, ?, ?, 'ABUSE')",
            type, targetId, reporter,
        )
    }

    private fun lastRevisionId() = jdbc.queryForObject("SELECT MAX(id) FROM player_wiki_revision", Long::class.java)!!

    @Test
    fun `위키 - 첫 저장, 낙관적 락 409, 삭제 검토 → 승인`() {
        assertThat(wiki.get(10, null).sections.map { it.id }).containsExactly("career", "playstyle", "episode")

        val v1 = wiki.save(10, 1, PlayerWikiSaveRequest(0, "첫 작성", sections(playstyle = listOf("탱커를 잘 한다.", "한타 이니시"))))
        assertThat(v1.version).isEqualTo(1)
        assertThat(v1.info.realName).isEqualTo("최현준")
        assertThat(v1.info.teamName).isEqualTo("T1")

        assertThatThrownBy { wiki.save(10, 2, PlayerWikiSaveRequest(0, null, sections(playstyle = listOf("덮어쓰기")))) }
            .extracting { (it as CustomException).errorCode }.isEqualTo(ErrorCode.PLAYER_WIKI_CONFLICT)

        // 두 번째 문단을 지운다 → 삭제 검토 중.
        val req = input(v1.sections).map { if (it.id == "playstyle") it.copy(paragraphs = it.paragraphs!!.take(1)) else it }
        val v2 = wiki.save(10, 2, PlayerWikiSaveRequest(1, null, req))
        assertThat(v2.sections[1].paragraphs.map { it.pendingDelete }).containsExactly(false, true)
        assertThat(v2.revisionCount).isEqualTo(2)

        val revisions = wiki.revisions(10, 1, null, 1)
        assertThat(revisions.items.single().pendingDeletes).isEqualTo(1)
        assertThat(revisions.items.single().memberName).isEqualTo("fan2")
        assertThat(wiki.revisions(10, 1, revisions.nextCursor, 10).items.single().summary).isEqualTo("첫 작성")

        val deletionId = admin.queue().wikiDeletions.single().id
        admin.decideWikiDeletion(deletionId, approve = true, adminId = 4)

        val v3 = wiki.get(10, null)
        assertThat(v3.sections[1].paragraphs.map { it.text }).containsExactly("탱커를 잘 한다.")
        assertThat(v3.version).isEqualTo(3)
        assertThat(admin.queue().wikiDeletions).isEmpty()
        assertThatThrownBy { admin.decideWikiDeletion(deletionId, approve = true, adminId = 4) }
            .isInstanceOf(CustomException::class.java) // 두 번 처리되지 않는다
    }

    @Test
    fun `신고 확정 - 수정을 되돌리고, 확정 2회면 편집·한마디가 막힌다`() {
        val v1 = wiki.save(10, 1, PlayerWikiSaveRequest(0, null, sections(playstyle = listOf("탱커를 잘 한다."))))
        // 회원 3 의 악성 수정: 문단을 바꾸고 자유 섹션을 추가.
        val vandal = input(v1.sections).map {
            if (it.id == "playstyle") it.copy(paragraphs = it.paragraphs!!.map { p -> p.copy(text = "낙서") }) else it
        } + WikiSectionInput(null, "광고", listOf(WikiParagraphInput(null, "사세요")))
        val afterVandal = wiki.save(10, 3, PlayerWikiSaveRequest(1, "광고 넣음", vandal))
        val vandalRevision = lastRevisionId()
        // 확정 전에 다른 팬이 에피소드를 쓰면서 광고 섹션은 지워 달라고 했다 — 이 리비전의 스냅샷·"바뀐 섹션" 줄·
        // 삭제 요청 미리보기에도 원문이 실린다.
        wiki.save(10, 2, PlayerWikiSaveRequest(2, null, input(afterVandal.sections).filterNot { it.title == "광고" }.map {
            if (it.id == "episode") it.copy(paragraphs = listOf(WikiParagraphInput(null, "정상 에피소드"))) else it
        }))
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM player_wiki_revision WHERE section_titles LIKE '%광고%'", Int::class.java)).isEqualTo(2) // 반달 리비전 + 삭제 요청한 팬의 리비전

        val moderation = CommunityModerationRepository(jdbc)
        assertThat(moderation.findVisibleTargetPreview(TargetType.WIKI_REVISION, vandalRevision)).isPresent()

        report("WIKI_REVISION", vandalRevision, 1)
        report("WIKI_REVISION", vandalRevision, 2)
        assertThat(admin.queue().reports.single().reportCount).isEqualTo(2)
        admin.decideReport("WIKI_REVISION", vandalRevision, accept = true, adminId = 4)

        val reverted = wiki.get(10, 3)
        assertThat(reverted.sections.map { it.title }).containsExactly("커리어", "플레이스타일", "에피소드")
        assertThat(reverted.sections[1].paragraphs.single().text).isEqualTo("탱커를 잘 한다.")
        assertThat(reverted.sections[2].paragraphs.single().text).isEqualTo("정상 에피소드") // 이후 편집은 남는다
        // 이력 어디에도 원문이 남지 않는다(되돌림 리비전의 before 포함).
        assertThat(jdbc.queryForObject(
            "SELECT COUNT(*) FROM player_wiki_revision WHERE content LIKE '%낙서%' OR content LIKE '%사세요%' OR content LIKE '%\"광고\"%'",
            Int::class.java,
        )).isZero()
        assertThat(jdbc.queryForObject(
            "SELECT COUNT(*) FROM player_wiki_revision WHERE section_titles LIKE '%광고%' OR summary LIKE '%광고%'", Int::class.java,
        )).isZero()
        assertThat(jdbc.queryForList("SELECT preview FROM player_wiki_deletion", String::class.java))
            .containsOnly(com.toy.nar.app.playerpage.wiki.PlayerWikiEditor.MASKED_TEXT)
        val listed = wiki.revisions(10, null, null, 10).items.single { it.id == vandalRevision }
        assertThat(listed.summary).isNull()
        assertThat(listed.sectionTitles).isEmpty()
        assertThat(wiki.revisions(10, null, null, 10).items.first().kind).isEqualTo("REVERT")
        assertThat(moderation.findVisibleTargetPreview(TargetType.WIKI_REVISION, vandalRevision)).isEmpty()
        val detail = wiki.revision(10, vandalRevision)
        assertThat(detail.hidden).isTrue()
        assertThat(detail.after).isEqualTo(detail.before) // 되돌린 원문은 다시 내보내지 않는다
        assertThat(guard.strikes(3)).isEqualTo(1) // 신고자 2명이어도 대상 1건 = 1회
        assertThat(reverted.editBlocked).isFalse()

        // 두 번째 확정: 응원 한마디.
        val messageId = cheers.write(10, 3, "욕설")
        report("CHEER_MESSAGE", messageId, 1)
        admin.decideReport("CHEER_MESSAGE", messageId, accept = true, adminId = 4)

        assertThat(cheers.messages(10, 1, null, 10).items).isEmpty() // 숨김
        assertThat(wiki.get(10, 3).editBlocked).isTrue()
        assertThatThrownBy { wiki.save(10, 3, PlayerWikiSaveRequest(reverted.version, null, input(reverted.sections))) }
            .extracting { (it as CustomException).errorCode }.isEqualTo(ErrorCode.PLAYER_FAN_EDIT_BLOCKED)
        assertThatThrownBy { cheers.write(10, 3, "다시") }
            .extracting { (it as CustomException).errorCode }.isEqualTo(ErrorCode.PLAYER_FAN_EDIT_BLOCKED)
    }

    @Test
    fun `신고 기각은 아무것도 되돌리지 않는다`() {
        wiki.save(10, 1, PlayerWikiSaveRequest(0, null, sections(playstyle = listOf("정상 서술"))))
        val revisionId = lastRevisionId()
        report("WIKI_REVISION", revisionId, 2)

        admin.decideReport("WIKI_REVISION", revisionId, accept = false, adminId = 4)

        assertThat(wiki.get(10, null).sections[1].paragraphs.single().text).isEqualTo("정상 서술")
        assertThat(guard.strikes(1)).isZero()
    }

    @Test
    fun `정보 수정 신청 - 검토 중 중복 409, 승인하면 바로 반영`() {
        submissions.requestInfoChange(10, 1, InfoChangeRequest("BIRTH_DATE", "2000-07-22", "https://lolesports.com/x", null))
        assertThat(wiki.get(10, null).pendingInfoFields).containsExactly("BIRTH_DATE")
        assertThat(events).hasSize(1)

        assertThatThrownBy {
            submissions.requestInfoChange(10, 2, InfoChangeRequest("BIRTH_DATE", "2000-07-23", "https://a.com", null))
        }.extracting { (it as CustomException).errorCode }.isEqualTo(ErrorCode.PLAYER_INFO_REQUEST_PENDING)
        assertThatThrownBy { // http(s) 아닌 근거 링크
            submissions.requestInfoChange(10, 2, InfoChangeRequest("REAL_NAME", "x", "javascript:alert(1)", null))
        }.isInstanceOf(CustomException::class.java)

        admin.decideInfoRequest(admin.queue().infoRequests.single().id, approve = true, adminId = 4)

        val info = wiki.get(10, null)
        assertThat(info.info.birthDate).isEqualTo("2000-07-22")
        assertThat(info.pendingInfoFields).isEmpty()
        // 매일 프로필 크롤러가 덮어쓰지 못하게 잠기고, 나이도 맞춰진다.
        val player = jdbc.queryForMap("SELECT profile_locked, age FROM players WHERE player_id = 10")
        assertThat(player["profile_locked"]).isEqualTo(true)
        // age 는 DB 의 실제 오늘 기준이다(고정 시계가 아님).
        assertThat(player["age"]).isEqualTo(java.time.Period.between(LocalDate.of(2000, 7, 22), LocalDate.now()).years)
        admin.unlockProfile(10)
        assertThat(jdbc.queryForObject("SELECT profile_locked FROM players WHERE player_id = 10", Boolean::class.java)).isFalse()

        assertThatThrownBy { // 형식이 맞아도 칸 길이를 넘으면 거부(국적 50자)
            submissions.requestInfoChange(10, 2, InfoChangeRequest("NATIONALITY", "가".repeat(51), "https://a.com", null))
        }.isInstanceOf(CustomException::class.java)
        assertThatThrownBy {
            submissions.requestInfoChange(10, 2, InfoChangeRequest("BIRTH_DATE", "+12345-01-01", "https://a.com", null))
        }.isInstanceOf(CustomException::class.java)
    }

    @Test
    fun `일정 - 공식 경기 + 승인된 팬 일정, 검토 중은 제보자에게만`() {
        // 12-10 19:00 KST = 10:00 UTC
        jdbc.update(
            "INSERT INTO league_match (id, league_name, match_title, match_date, state, blue_team_code, red_team_code)" +
                " VALUES ('m1', 'LCK', 'T1 vs GEN', '2026-12-10 10:00:00', 'unstarted', 'T1', 'GEN')",
        )
        jdbc.update(
            "INSERT INTO league_match (id, league_name, match_date, state, blue_team_code, red_team_code)" +
                " VALUES ('m2', 'LCK', '2026-12-10 10:00:00', 'unstarted', 'HLE', 'GEN')",
        )
        submissions.reportEvent(10, 1, FanEventReportRequest("FANMEET", "팬사인회", LocalDate.of(2026, 12, 12), LocalTime.of(13, 0), "코엑스", "https://x.com/a"))

        assertThat(submissions.schedule(10, 2, null, null).items.map { it.type }).containsExactly("MATCH")
        val mine = submissions.schedule(10, 1, null, null).items
        assertThat(mine.map { it.type to it.status }).containsExactly("MATCH" to "unstarted", "FAN" to "PENDING")
        assertThat(mine[0].date).isEqualTo(LocalDate.of(2026, 12, 10))
        assertThat(mine[0].time).isEqualTo(LocalTime.of(19, 0))

        admin.decideFanEvent(admin.queue().fanEvents.single().id, approve = true, adminId = 4)
        assertThat(submissions.schedule(10, null, null, null).items.last().status).isEqualTo("APPROVED")

        assertThatThrownBy { // 화이트리스트 밖 종류
            submissions.reportEvent(10, 1, FanEventReportRequest("HOTEL", "숙소", LocalDate.of(2026, 12, 12), null, null, "https://x.com"))
        }.isInstanceOf(CustomException::class.java)
    }

    @Test
    fun `이번 주 응원 = 상시 + 이번 주에 끝난 솔랭 판, 랭킹과 내 순위`() {
        cheers.cheer(10, 1, 5)
        cheers.cheer(10, 1, 3)
        cheers.cheer(10, 2, 4)
        jdbc.update("INSERT INTO player_solo_rank_game (player_id, game_id, detected_at, game_ended_at) VALUES (10, 'g-this', NOW(), '2026-12-08 22:00:00')")
        jdbc.update("INSERT INTO player_solo_rank_game (player_id, game_id, detected_at, game_ended_at) VALUES (10, 'g-last', NOW(), '2026-12-06 22:00:00')")
        jdbc.update("INSERT INTO player_solo_rank_game (player_id, game_id, detected_at) VALUES (10, 'g-live', NOW())")
        jdbc.update("INSERT INTO player_solo_rank_cheer (player_id, game_id, member_id, cheer_count) VALUES (10, 'g-this', 3, 20), (10, 'g-last', 2, 100), (10, 'g-live', 2, 100)")

        val summary = cheers.summary(10, 2)

        assertThat(summary.weekStart).isEqualTo(LocalDate.of(2026, 12, 7))
        assertThat(summary.weekTotal).isEqualTo(5 + 3 + 4 + 20)
        assertThat(summary.ranking.map { it.memberName to it.count }).containsExactly("fan3" to 20L, "fan1" to 8L, "fan2" to 4L)
        assertThat(summary.me!!.rank).isEqualTo(3)
        assertThat(cheers.summary(10, 4).me).isNull()
    }

    @Test
    fun `응원 한마디 - 좋아요 멱등, 신고하면 나에게서 숨김, 차단한 회원 글 숨김, 본인만 삭제`() {
        val a = cheers.write(10, 1, "선봉 가자!!")
        val b = cheers.write(10, 2, "스위스 3승 가즈아")

        assertThat(cheers.like(10, a, 2, liked = true)).isEqualTo(1)
        assertThat(cheers.like(10, a, 2, liked = true)).isEqualTo(1)
        assertThat(cheers.like(10, a, 2, liked = false)).isZero()
        assertThat(cheers.like(10, a, 2, liked = false)).isZero()

        report("CHEER_MESSAGE", b, 3)
        assertThat(cheers.messages(10, 3, null, 10).items.map { it.id }).containsExactly(a)
        jdbc.update("INSERT INTO member_block (member_id, blocked_member_id) VALUES (4, 1)")
        assertThat(cheers.messages(10, 4, null, 10).items.map { it.id }).containsExactly(b)
        val page = cheers.messages(10, 1, null, 1)
        assertThat(page.total).isEqualTo(2)
        assertThat(page.items.single().mine).isFalse()
        assertThat(cheers.messages(10, 1, page.nextCursor, 1).items.single().mine).isTrue()

        assertThatThrownBy { cheers.delete(10, a, 2) }
            .extracting { (it as CustomException).errorCode }.isEqualTo(ErrorCode.COMMUNITY_NOT_AUTHOR)
        cheers.delete(10, a, 1)
        assertThat(cheers.messages(10, null, null, 10).total).isEqualTo(1)
    }

    @Test
    fun `비회원 쓰기는 401, 없는 선수는 404`() {
        assertThatThrownBy { cheers.cheer(10, null, 1) }
            .extracting { (it as CustomException).errorCode }.isEqualTo(ErrorCode.COMMUNITY_LOGIN_REQUIRED)
        assertThatThrownBy { wiki.get(999, null) }
            .extracting { (it as CustomException).errorCode }.isEqualTo(ErrorCode.PLAYER_NOT_FOUND)
    }
}
