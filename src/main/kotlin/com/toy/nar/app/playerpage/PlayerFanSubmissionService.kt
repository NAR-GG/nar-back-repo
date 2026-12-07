package com.toy.nar.app.playerpage

import com.toy.nar.common.error.ErrorCode
import com.toy.nar.common.error.exception.CustomException
import org.springframework.context.ApplicationEventPublisher
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.net.URI
import java.time.Clock
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/**
 * 운영 검수를 거치는 팬 제출물: 기본 정보 수정 신청, 팬 일정 제보.
 * 둘 다 근거·출처 링크가 필수고, 들어오면 디스코드로 알린다.
 */
@Service
class PlayerFanSubmissionService(
    private val jdbc: NamedParameterJdbcTemplate,
    private val guard: PlayerFanGuard,
    private val events: ApplicationEventPublisher,
    private val clock: Clock,
) {

    /** 잠긴 기본 정보. TEAM 은 승인해도 자동 반영하지 않는다(백오피스 선수 수정으로 바꾼다). */
    enum class InfoField(val column: String?, val maxLength: Int) {
        REAL_NAME("real_name", 100), BIRTH_DATE("birth_date", 10), NATIONALITY("nationality", 50),
        BIRTHPLACE("birthplace", 100), TEAM(null, 100),
    }

    /** 일정 제보 종류 화이트리스트. 이동 동선·숙소 같은 항목은 아예 없다. */
    enum class EventCategory { BROADCAST, FANMEET, FAN_SUPPORT, COLLAB, INTERVIEW }

    @Transactional
    fun requestInfoChange(playerId: Long, memberId: Long?, request: InfoChangeRequest) {
        val member = requireLogin(memberId)
        guard.requirePlayer(playerId)
        val field = parse<InfoField>(request.field)
        val proposed = text(request.proposedValue, field.maxLength, required = true)!!
        if (field == InfoField.BIRTH_DATE &&
            (!BIRTH_DATE.matches(proposed) || runCatching { LocalDate.parse(proposed) }.isFailure)
        ) invalid()
        val evidence = url(request.evidenceUrl)
        val memo = text(request.memo, 300, required = false)

        val params = MapSqlParameterSource("playerId", playerId).addValue("field", field.name)
        // 같은 칸에 검토 중인 신청이 있으면 막는다(앱도 "검토 중" 칩으로 막는다). ponytail: 동시 두 건은 둘 다 들어갈 수 있다 — 운영이 하나를 거절하면 된다.
        val pending = jdbc.queryForObject(
            "SELECT EXISTS(SELECT 1 FROM player_info_request WHERE player_id = :playerId AND field = :field AND status = 'PENDING')",
            params, Boolean::class.java,
        )
        if (pending == true) throw CustomException(ErrorCode.PLAYER_INFO_REQUEST_PENDING)

        val current = currentValue(playerId, field)
        jdbc.update(
            """
            INSERT INTO player_info_request (player_id, member_id, field, current_value, proposed_value, evidence_url, memo)
            VALUES (:playerId, :memberId, :field, :current, :proposed, :evidence, :memo)
            """.trimIndent(),
            params.addValue("memberId", member).addValue("current", current)
                .addValue("proposed", proposed).addValue("evidence", evidence).addValue("memo", memo),
        )
        events.publishEvent(
            PlayerFanSubmittedEvent(
                "[선수 페이지] 정보 수정 신청",
                "선수 #$playerId ${field.name}: ${current ?: "-"} → $proposed\n근거: $evidence" + (memo?.let { "\n메모: $it" } ?: ""),
            ),
        )
    }

    @Transactional
    fun reportEvent(playerId: Long, memberId: Long?, request: FanEventReportRequest) {
        val member = requireLogin(memberId)
        guard.requirePlayer(playerId)
        val category = parse<EventCategory>(request.category)
        val title = text(request.title, 60, required = true)!!
        val date = request.date ?: invalid()
        val today = LocalDate.now(clock.withZone(KST))
        if (date.isBefore(today.minusDays(1)) || date.isAfter(today.plusYears(1))) invalid()
        val place = text(request.place, 100, required = false)
        val source = url(request.sourceUrl)

        jdbc.update(
            """
            INSERT INTO player_fan_event (player_id, member_id, category, title, event_date, event_time, place, source_url)
            VALUES (:playerId, :memberId, :category, :title, :date, :time, :place, :source)
            """.trimIndent(),
            MapSqlParameterSource("playerId", playerId).addValue("memberId", member)
                .addValue("category", category.name).addValue("title", title)
                .addValue("date", date).addValue("time", request.time)
                .addValue("place", place).addValue("source", source),
        )
        events.publishEvent(
            PlayerFanSubmittedEvent(
                "[선수 페이지] 일정 제보",
                "선수 #$playerId ${category.name} $date ${request.time ?: ""} $title" +
                    (place?.let { " @ $it" } ?: "") + "\n출처: $source",
            ),
        )
    }

    /**
     * 일정 탭: 소속 팀 공식 경기 + 승인된 팬 일정 + 내가 제보한 검토 중 일정. 날짜순.
     * 기간은 [from, to] (KST 날짜, 최대 62일). 기본은 오늘부터 4주.
     */
    @Transactional(readOnly = true)
    fun schedule(playerId: Long, viewerId: Long?, from: LocalDate?, to: LocalDate?): PlayerScheduleResponse {
        guard.requirePlayer(playerId)
        val start = from ?: LocalDate.now(clock.withZone(KST))
        val end = to ?: start.plusWeeks(DEFAULT_WEEKS)
        if (end.isBefore(start) || end.isAfter(start.plusDays(MAX_DAYS))) invalid()

        val teamCode = jdbc.query(
            """
            SELECT t.team_code FROM players p JOIN teams t ON t.team_id = p.current_team_id
            WHERE p.player_id = :id AND t.team_code IS NOT NULL
            """.trimIndent(),
            MapSqlParameterSource("id", playerId),
        ) { rs, _ -> rs.getString(1) }.firstOrNull()

        val matches = if (teamCode == null) emptyList() else jdbc.query(
            // match_date 는 UTC 로 저장된다. KST 날짜 범위를 UTC 로 바꿔 자른다.
            """
            SELECT id, league_name, match_title, match_date, state,
                   blue_team_code, blue_team_name, blue_team_image_url, red_team_code, red_team_name, red_team_image_url
            FROM league_match
            WHERE (blue_team_code = :code OR red_team_code = :code)
              AND match_date >= :fromUtc AND match_date < :toUtc
            ORDER BY match_date
            """.trimIndent(),
            MapSqlParameterSource("code", teamCode)
                .addValue("fromUtc", utc(start.atStartOfDay()))
                .addValue("toUtc", utc(end.plusDays(1).atStartOfDay())),
        ) { rs, _ ->
            val kst = rs.getTimestamp("match_date").toLocalDateTime()
                .atZone(java.time.ZoneOffset.UTC).withZoneSameInstant(KST).toLocalDateTime()
            ScheduleItem(
                type = "MATCH", id = rs.getString("id"), date = kst.toLocalDate(), time = kst.toLocalTime(),
                title = rs.getString("match_title"), category = rs.getString("league_name"), place = null,
                sourceUrl = null, status = rs.getString("state"),
                match = ScheduleMatch(
                    rs.getString("blue_team_code"), rs.getString("blue_team_name"), rs.getString("blue_team_image_url"),
                    rs.getString("red_team_code"), rs.getString("red_team_name"), rs.getString("red_team_image_url"),
                ),
            )
        }

        val fanEvents = jdbc.query(
            """
            SELECT id, category, title, event_date, event_time, place, source_url, status
            FROM player_fan_event
            WHERE player_id = :playerId AND event_date BETWEEN :from AND :to
              AND (status = 'APPROVED' OR (status = 'PENDING' AND member_id = :viewerId))
            """.trimIndent(),
            MapSqlParameterSource("playerId", playerId).addValue("from", start).addValue("to", end)
                .addValue("viewerId", viewerId ?: -1L),
        ) { rs, _ ->
            ScheduleItem(
                type = "FAN", id = rs.getLong("id").toString(), date = rs.getObject("event_date", LocalDate::class.java),
                time = rs.getObject("event_time", LocalTime::class.java), title = rs.getString("title"),
                category = rs.getString("category"), place = rs.getString("place"),
                sourceUrl = rs.getString("source_url"), status = rs.getString("status"), match = null,
            )
        }

        val items = (matches + fanEvents).sortedWith(compareBy({ it.date }, { it.time ?: LocalTime.MAX }))
        return PlayerScheduleResponse(start, end, items)
    }

    private fun currentValue(playerId: Long, field: InfoField): String? {
        val sql = if (field == InfoField.TEAM) {
            "SELECT t.team_name FROM players p LEFT JOIN teams t ON t.team_id = p.current_team_id WHERE p.player_id = :id"
        } else {
            "SELECT ${field.column} FROM players WHERE player_id = :id" // column 은 enum 상수라 주입 위험 없음
        }
        return jdbc.query(sql, MapSqlParameterSource("id", playerId)) { rs, _ -> rs.getString(1) }.firstOrNull()
    }

    private fun utc(kst: LocalDateTime): LocalDateTime =
        kst.atZone(KST).withZoneSameInstant(java.time.ZoneOffset.UTC).toLocalDateTime()

    companion object {
        private val BIRTH_DATE = Regex("""\d{4}-\d{2}-\d{2}""")
        private const val DEFAULT_WEEKS = 4L
        private const val MAX_DAYS = 62L
    }
}

internal inline fun <reified E : Enum<E>> parse(value: String?): E =
    enumValues<E>().firstOrNull { it.name == value } ?: invalid()

internal fun text(value: String?, max: Int, required: Boolean): String? {
    val t = value?.trim()?.takeIf { it.isNotEmpty() }
    if (t == null && required) invalid()
    if (t != null && t.length > max) invalid()
    return t
}

/** http(s) 절대 URL 만 받는다. 앱이 링크로 열기 때문에 javascript: 같은 스킴을 막는다. */
internal fun url(value: String?): String {
    val t = text(value, 500, required = true)!!
    val uri = runCatching { URI(t) }.getOrNull() ?: invalid()
    if (uri.scheme?.lowercase() !in setOf("http", "https") || uri.host.isNullOrBlank()) invalid()
    return t
}

internal fun invalid(): Nothing = throw CustomException(ErrorCode.INVALID_INPUT_VALUE)

data class InfoChangeRequest(val field: String?, val proposedValue: String?, val evidenceUrl: String?, val memo: String?)

data class FanEventReportRequest(
    val category: String?,
    val title: String?,
    val date: LocalDate?,
    val time: LocalTime?,
    val place: String?,
    val sourceUrl: String?,
)

data class PlayerScheduleResponse(val from: LocalDate, val to: LocalDate, val items: List<ScheduleItem>)

data class ScheduleItem(
    /** MATCH(공식 경기) / FAN(팬 제보) */
    val type: String,
    /** MATCH 면 league_match.id, FAN 이면 제보 id. */
    val id: String,
    val date: LocalDate,
    val time: LocalTime?,
    val title: String?,
    /** MATCH 면 리그명, FAN 이면 BROADCAST / FANMEET / FAN_SUPPORT / COLLAB / INTERVIEW */
    val category: String?,
    val place: String?,
    val sourceUrl: String?,
    /** MATCH 면 경기 state, FAN 이면 APPROVED / PENDING(내 제보, 나에게만 보임) */
    val status: String?,
    val match: ScheduleMatch?,
)

data class ScheduleMatch(
    val blueTeamCode: String?,
    val blueTeamName: String?,
    val blueTeamImageUrl: String?,
    val redTeamCode: String?,
    val redTeamName: String?,
    val redTeamImageUrl: String?,
)
