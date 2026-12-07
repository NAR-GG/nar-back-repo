package com.toy.nar.app.playerpage

import com.toy.nar.app.mobile.solorank.SoloRankCheerRateLimiter
import com.toy.nar.common.error.ErrorCode
import com.toy.nar.common.error.exception.CustomException
import org.springframework.dao.DuplicateKeyException
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.temporal.TemporalAdjusters

/**
 * 선수 응원 탭: "이번 주 응원"과 응원 한마디.
 *
 * 이번 주 응원 = 상시 응원(player_cheer_weekly) + 이번 주에 **끝난** 솔랭 판의 응원(player_solo_rank_cheer).
 * 솔랭 판 응원은 판이 끝나는 순간 적립된다(2026-11-28 결정) — 별도 적립 배치 없이 조회 때 game_ended_at 으로 합친다.
 * 주는 월요일 00:00 KST 에 시작한다. 솔랭 game_ended_at 은 KST 로 저장된다.
 */
@Service
class PlayerCheerService(
    private val jdbc: NamedParameterJdbcTemplate,
    private val guard: PlayerFanGuard,
    private val rateLimiter: SoloRankCheerRateLimiter,
    private val clock: Clock,
) {

    @Transactional
    fun cheer(playerId: Long, memberId: Long?, count: Int): PlayerCheerSummary {
        val member = requireLogin(memberId)
        if (count !in 1..MAX_COUNT_PER_REQUEST) invalid()
        guard.requirePlayer(playerId)
        // 솔랭 판 응원과 같은 회원별 버킷을 쓴다 — 연타 상한은 응원 종류와 무관하다.
        if (!rateLimiter.tryConsume(member, count)) throw CustomException(ErrorCode.SOLO_RANK_CHEER_RATE_LIMIT)
        jdbc.update(
            """
            INSERT INTO player_cheer_weekly (player_id, week_start, member_id, cheer_count)
            VALUES (:playerId, :week, :memberId, :count)
            ON DUPLICATE KEY UPDATE cheer_count = cheer_count + VALUES(cheer_count)
            """.trimIndent(),
            MapSqlParameterSource("playerId", playerId).addValue("week", weekStart())
                .addValue("memberId", member).addValue("count", count),
        )
        return summary(playerId, member)
    }

    /** 이번 주 응원 합계, 응원 랭킹 상위 3명, 내 순위. */
    @Transactional(readOnly = true)
    fun summary(playerId: Long, viewerId: Long?): PlayerCheerSummary {
        guard.requirePlayer(playerId)
        val week = weekStart()
        // ponytail: 회원별 합계를 전부 올려 메모리에서 정렬한다. 선수당 주간 응원 회원이 수만을 넘기면 SQL 순위로 내린다.
        val totals = jdbc.query(
            """
            SELECT member_id, SUM(cnt) AS total FROM (
                SELECT member_id, cheer_count AS cnt FROM player_cheer_weekly
                WHERE player_id = :playerId AND week_start = :week
                UNION ALL
                SELECT c.member_id, c.cheer_count FROM player_solo_rank_cheer c
                JOIN player_solo_rank_game g ON g.player_id = c.player_id AND g.game_id = c.game_id
                WHERE c.player_id = :playerId AND g.game_ended_at >= :weekStart AND g.game_ended_at < :weekEnd
            ) cheers GROUP BY member_id
            """.trimIndent(),
            MapSqlParameterSource("playerId", playerId).addValue("week", week)
                .addValue("weekStart", week.atStartOfDay()).addValue("weekEnd", week.plusWeeks(1).atStartOfDay()),
        ) { rs, _ -> rs.getLong("member_id") to rs.getLong("total") }
            .sortedWith(compareByDescending<Pair<Long, Long>> { it.second }.thenBy { it.first })

        val top = totals.take(RANKING_SIZE)
        val myIndex = viewerId?.let { id -> totals.indexOfFirst { it.first == id } } ?: -1
        val names = names((top.map { it.first } + listOfNotNull(viewerId)).distinct())
        // 같은 수면 같은 순위(1, 2, 2, 4).
        fun rank(index: Int) = totals.indexOfFirst { it.second == totals[index].second } + 1

        return PlayerCheerSummary(
            weekStart = week,
            weekTotal = totals.sumOf { it.second },
            ranking = top.mapIndexed { i, (id, total) -> CheerRank(rank(i), id, names[id], total) },
            me = if (myIndex < 0) null else CheerRank(rank(myIndex), viewerId!!, names[viewerId], totals[myIndex].second),
        )
    }

    // ---- 응원 한마디 ----

    /**
     * 최신순. 숨김·삭제된 글, 내가 신고한 글, 내가 차단한 회원의 글은 뺀다.
     * total 은 공개 글 전체 수(내 필터와 무관) — "응원 한마디 214개".
     */
    @Transactional(readOnly = true)
    fun messages(playerId: Long, viewerId: Long?, cursor: Long?, size: Int): CheerMessagePage {
        guard.requirePlayer(playerId)
        val params = MapSqlParameterSource("playerId", playerId).addValue("viewerId", viewerId ?: -1L)
            .addValue("cursor", cursor ?: Long.MAX_VALUE).addValue("limit", size + 1)
        val rows = jdbc.query(
            """
            SELECT cm.id, cm.member_id, m.name AS member_name, m.profile_image_url, cm.body, cm.like_count, cm.created_at,
                   EXISTS(SELECT 1 FROM player_cheer_message_like l WHERE l.message_id = cm.id AND l.member_id = :viewerId) AS liked
            FROM player_cheer_message cm JOIN member m ON m.id = cm.member_id
            WHERE cm.player_id = :playerId AND cm.status = 'VISIBLE' AND cm.id < :cursor
              AND NOT EXISTS (SELECT 1 FROM community_report r WHERE r.target_type = 'CHEER_MESSAGE'
                              AND r.target_id = cm.id AND r.reporter_id = :viewerId)
              AND NOT EXISTS (SELECT 1 FROM member_block b WHERE b.member_id = :viewerId AND b.blocked_member_id = cm.member_id)
            ORDER BY cm.id DESC LIMIT :limit
            """.trimIndent(),
            params,
        ) { rs, _ ->
            CheerMessage(
                id = rs.getLong("id"),
                memberId = rs.getLong("member_id"),
                memberName = rs.getString("member_name"),
                memberProfileImageUrl = rs.getString("profile_image_url"),
                body = rs.getString("body"),
                likeCount = rs.getInt("like_count"),
                likedByMe = rs.getBoolean("liked"),
                mine = rs.getLong("member_id") == viewerId,
                createdAt = rs.getTimestamp("created_at").toLocalDateTime(),
            )
        }
        val total = jdbc.queryForObject(
            "SELECT COUNT(*) FROM player_cheer_message WHERE player_id = :playerId AND status = 'VISIBLE'",
            params, Long::class.java,
        ) ?: 0L
        val items = rows.take(size)
        return CheerMessagePage(total, items, if (rows.size > size) items.last().id else null)
    }

    @Transactional
    fun write(playerId: Long, memberId: Long?, body: String?): Long {
        val member = requireLogin(memberId)
        guard.requirePlayer(playerId)
        guard.requireNotBlocked(member)
        val text = text(body, MAX_MESSAGE_LENGTH, required = true)!!
        val keyHolder = org.springframework.jdbc.support.GeneratedKeyHolder()
        jdbc.update(
            "INSERT INTO player_cheer_message (player_id, member_id, body) VALUES (:playerId, :memberId, :body)",
            MapSqlParameterSource("playerId", playerId).addValue("memberId", member).addValue("body", text),
            keyHolder, arrayOf("id"),
        )
        return keyHolder.key!!.toLong()
    }

    @Transactional
    fun delete(playerId: Long, messageId: Long, memberId: Long?) {
        val member = requireLogin(memberId)
        val owner = visibleOwner(playerId, messageId)
        if (owner != member) throw CustomException(ErrorCode.COMMUNITY_NOT_AUTHOR)
        jdbc.update("UPDATE player_cheer_message SET status = 'DELETED' WHERE id = :id", MapSqlParameterSource("id", messageId))
    }

    /** 좋아요는 멱등이다 — 두 번 눌러도 한 번. like_count 는 실제로 행이 생기거나 지워질 때만 움직인다. */
    @Transactional
    fun like(playerId: Long, messageId: Long, memberId: Long?, liked: Boolean): Int {
        val member = requireLogin(memberId)
        visibleOwner(playerId, messageId)
        val params = MapSqlParameterSource("id", messageId).addValue("memberId", member)
        val changed = if (liked) {
            try {
                jdbc.update("INSERT INTO player_cheer_message_like (message_id, member_id) VALUES (:id, :memberId)", params)
            } catch (e: DuplicateKeyException) {
                0
            }
        } else {
            jdbc.update("DELETE FROM player_cheer_message_like WHERE message_id = :id AND member_id = :memberId", params)
        }
        if (changed > 0) {
            jdbc.update(
                "UPDATE player_cheer_message SET like_count = GREATEST(like_count + :delta, 0) WHERE id = :id",
                params.addValue("delta", if (liked) 1 else -1),
            )
        }
        return jdbc.queryForObject("SELECT like_count FROM player_cheer_message WHERE id = :id", params, Int::class.java) ?: 0
    }

    private fun visibleOwner(playerId: Long, messageId: Long): Long = jdbc.query(
        "SELECT member_id FROM player_cheer_message WHERE id = :id AND player_id = :playerId AND status = 'VISIBLE'",
        MapSqlParameterSource("id", messageId).addValue("playerId", playerId),
    ) { rs, _ -> rs.getLong(1) }.firstOrNull() ?: throw CustomException(ErrorCode.PLAYER_CHEER_MESSAGE_NOT_FOUND)

    private fun names(memberIds: List<Long>): Map<Long, String> = if (memberIds.isEmpty()) emptyMap() else
        jdbc.query(
            "SELECT id, name FROM member WHERE id IN (:ids)", MapSqlParameterSource("ids", memberIds),
        ) { rs, _ -> rs.getLong("id") to rs.getString("name") }.toMap()

    private fun weekStart(): LocalDate =
        LocalDateTime.now(clock.withZone(KST)).toLocalDate().with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

    companion object {
        const val MAX_COUNT_PER_REQUEST = 30
        const val MAX_MESSAGE_LENGTH = 40 // 목업 입력창 40자
        private const val RANKING_SIZE = 3
    }
}

data class CheerRequest(val count: Int?)

data class CheerMessageRequest(val body: String?)

data class PlayerCheerSummary(
    val weekStart: LocalDate,
    val weekTotal: Long,
    val ranking: List<CheerRank>,
    /** 내 순위. 비회원이거나 이번 주 응원이 없으면 null. */
    val me: CheerRank?,
)

data class CheerRank(val rank: Int, val memberId: Long, val memberName: String?, val count: Long)

data class CheerMessage(
    val id: Long,
    val memberId: Long,
    val memberName: String,
    val memberProfileImageUrl: String?,
    val body: String,
    val likeCount: Int,
    val likedByMe: Boolean,
    val mine: Boolean,
    val createdAt: LocalDateTime,
)

data class CheerMessagePage(val total: Long, val items: List<CheerMessage>, val nextCursor: Long?)
