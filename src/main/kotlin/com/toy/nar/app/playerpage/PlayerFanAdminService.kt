package com.toy.nar.app.playerpage

import com.toy.nar.app.playerpage.wiki.PlayerWikiEditor
import com.toy.nar.app.playerpage.wiki.PlayerWikiService
import com.toy.nar.common.error.ErrorCode
import com.toy.nar.common.error.exception.CustomException
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDateTime

/**
 * 선수 페이지 운영 검수(백오피스). 대기 4종: 위키 삭제, 신고(위키 수정·응원 한마디), 정보 수정 신청, 팬 일정 제보.
 * 처리는 전부 PENDING 인 것만 바꾼다 — 두 운영자가 같은 건을 동시에 눌러도 한 번만 반영된다.
 */
@Service
class PlayerFanAdminService(
    private val jdbc: NamedParameterJdbcTemplate,
    private val wikiService: PlayerWikiService,
) {

    @Transactional(readOnly = true)
    fun queue(): PlayerFanQueue = PlayerFanQueue(
        wikiDeletions = jdbc.query(
            """
            SELECT d.id, d.player_id, p.player_name, d.revision_id, d.target, d.preview, d.created_at
            FROM player_wiki_deletion d JOIN players p ON p.player_id = d.player_id
            WHERE d.status = 'PENDING' ORDER BY d.id LIMIT $QUEUE_LIMIT
            """.trimIndent(),
        ) { rs, _ ->
            QueueItem(
                rs.getLong("id"), rs.getLong("player_id"), rs.getString("player_name"),
                "${rs.getString("target")} · 리비전 #${rs.getLong("revision_id")}", rs.getString("preview"), null,
                rs.getTimestamp("created_at").toLocalDateTime(),
            )
        },
        reports = jdbc.query(
            """
            SELECT r.target_type, r.target_id, COUNT(*) AS cnt, GROUP_CONCAT(DISTINCT r.reason) AS reasons, MIN(r.created_at) AS first_at,
                   COALESCE(w.player_id, m.player_id) AS player_id,
                   CASE WHEN r.target_type = 'WIKI_REVISION'
                        THEN CONCAT(COALESCE(REPLACE(w.section_titles, CHAR(31), ' · '), ''), ' — ', COALESCE(w.summary, '')) ELSE m.body END AS preview
            FROM community_report r
            LEFT JOIN player_wiki_revision w ON r.target_type = 'WIKI_REVISION' AND w.id = r.target_id
            LEFT JOIN player_cheer_message m ON r.target_type = 'CHEER_MESSAGE' AND m.id = r.target_id
            WHERE r.status = 'PENDING' AND r.target_type IN ('WIKI_REVISION', 'CHEER_MESSAGE')
            GROUP BY r.target_type, r.target_id ORDER BY first_at LIMIT $QUEUE_LIMIT
            """.trimIndent(),
        ) { rs, _ ->
            ReportQueueItem(
                rs.getString("target_type"), rs.getLong("target_id"), rs.getObject("player_id")?.let { (it as Number).toLong() },
                rs.getInt("cnt"), rs.getString("reasons"), rs.getString("preview"),
                rs.getTimestamp("first_at").toLocalDateTime(),
            )
        },
        infoRequests = jdbc.query(
            """
            SELECT r.id, r.player_id, p.player_name, r.field, r.current_value, r.proposed_value, r.evidence_url, r.memo, r.created_at
            FROM player_info_request r JOIN players p ON p.player_id = r.player_id
            WHERE r.status = 'PENDING' ORDER BY r.id LIMIT $QUEUE_LIMIT
            """.trimIndent(),
        ) { rs, _ ->
            QueueItem(
                rs.getLong("id"), rs.getLong("player_id"), rs.getString("player_name"),
                "${rs.getString("field")}: ${rs.getString("current_value") ?: "-"} → ${rs.getString("proposed_value")}",
                rs.getString("memo"), rs.getString("evidence_url"), rs.getTimestamp("created_at").toLocalDateTime(),
            )
        },
        fanEvents = jdbc.query(
            """
            SELECT e.id, e.player_id, p.player_name, e.category, e.title, e.event_date, e.event_time, e.place, e.source_url, e.created_at
            FROM player_fan_event e JOIN players p ON p.player_id = e.player_id
            WHERE e.status = 'PENDING' ORDER BY e.id LIMIT $QUEUE_LIMIT
            """.trimIndent(),
        ) { rs, _ ->
            QueueItem(
                rs.getLong("id"), rs.getLong("player_id"), rs.getString("player_name"),
                "${rs.getString("category")} · ${rs.getString("event_date")} ${rs.getString("event_time") ?: ""}".trim(),
                rs.getString("title") + (rs.getString("place")?.let { " @ $it" } ?: ""),
                rs.getString("source_url"), rs.getTimestamp("created_at").toLocalDateTime(),
            )
        },
    )

    @Transactional
    fun decideWikiDeletion(id: Long, approve: Boolean, adminId: Long?) {
        val row = jdbc.query(
            "SELECT player_id, section_id, paragraph_id FROM player_wiki_deletion WHERE id = :id AND status = 'PENDING' FOR UPDATE",
            MapSqlParameterSource("id", id),
        ) { rs, _ -> Triple(rs.getLong(1), rs.getString(2), rs.getString(3)) }.firstOrNull() ?: notFound()
        val (playerId, sectionId, paragraphId) = row
        mark("player_wiki_deletion", id, if (approve) "APPROVED" else "REJECTED", adminId)
        if (approve) {
            wikiService.operatorEdit(playerId, PlayerWikiService.KIND_DELETE_APPROVED, "삭제 승인") {
                PlayerWikiEditor.approveDeletion(it, sectionId, paragraphId)
            }
        } else {
            wikiService.operatorEdit(playerId, PlayerWikiService.KIND_DELETE_REJECTED, "삭제 거절") {
                PlayerWikiEditor.rejectDeletion(it, sectionId, paragraphId)
            }
        }
    }

    /**
     * 신고 확정/기각. 확정하면
     * - 위키 수정: 그 수정만 거꾸로 적용하고(이후 다른 사람이 고친 문단은 둔다) 그 수정이 올린 삭제 요청을 거절한다.
     * - 응원 한마디: 숨긴다.
     * 그리고 그 대상의 PENDING 신고를 모두 ACCEPTED 로 바꾼다 — 작성자의 편집 차단 누적(PlayerFanGuard)이 이 상태로 센다.
     */
    @Transactional
    fun decideReport(targetType: String, targetId: Long, accept: Boolean, adminId: Long?) {
        if (targetType !in setOf("WIKI_REVISION", "CHEER_MESSAGE")) invalid()
        val params = MapSqlParameterSource("type", targetType).addValue("id", targetId)
            .addValue("status", if (accept) "ACCEPTED" else "REJECTED")
            .addValue("adminId", adminId)
        val updated = jdbc.update(
            """
            UPDATE community_report SET status = :status, handled_by = :adminId, handled_at = NOW(3)
            WHERE target_type = :type AND target_id = :id AND status = 'PENDING'
            """.trimIndent(),
            params,
        )
        if (updated == 0) notFound()
        if (!accept) return

        if (targetType == "CHEER_MESSAGE") {
            jdbc.update("UPDATE player_cheer_message SET status = 'HIDDEN' WHERE id = :id", params)
            return
        }
        val playerId = jdbc.query(
            "SELECT player_id FROM player_wiki_revision WHERE id = :id AND status = 'VISIBLE' FOR UPDATE", params,
        ) { rs, _ -> rs.getLong(1) }.firstOrNull() ?: return // 이미 되돌렸다
        val (before, after) = wikiService.beforeAndAfter(playerId, targetId) ?: return
        jdbc.update("UPDATE player_wiki_revision SET status = 'REVERTED' WHERE id = :id", params)
        val deletions = jdbc.query(
            "SELECT id, section_id, paragraph_id FROM player_wiki_deletion WHERE revision_id = :id AND status = 'PENDING'", params,
        ) { rs, _ -> Triple(rs.getLong(1), rs.getString(2), rs.getString(3)) }
            .filter { mark("player_wiki_deletion", it.first, "REJECTED", adminId) } // 동시에 다른 운영자가 처리한 건 빼고
        wikiService.operatorEdit(playerId, PlayerWikiService.KIND_REVERT, "신고 확정으로 되돌림") { current ->
            val restored = deletions.fold(current) { c, d -> PlayerWikiEditor.rejectDeletion(c, d.second, d.third) }
            PlayerWikiEditor.revert(restored, before, after)
        }
        wikiService.scrubRevision(playerId, targetId, PlayerWikiEditor.introduced(before, after))
    }

    /** 정보 수정 승인으로 잠긴 본명·생년월일을 풀어 프로필 크롤러가 다시 채우게 한다. */
    @Transactional
    fun unlockProfile(playerId: Long) {
        val updated = jdbc.update(
            "UPDATE players SET profile_locked = FALSE WHERE player_id = :id", MapSqlParameterSource("id", playerId),
        )
        if (updated == 0) throw CustomException(ErrorCode.PLAYER_NOT_FOUND)
    }

    /** 정보 수정 신청 승인: TEAM 외에는 players 에 바로 반영. TEAM 은 상태만 바꾸고 선수 수정 화면에서 팀을 바꾼다. */
    @Transactional
    fun decideInfoRequest(id: Long, approve: Boolean, adminId: Long?) {
        val row = jdbc.query(
            "SELECT player_id, field, proposed_value FROM player_info_request WHERE id = :id AND status = 'PENDING' FOR UPDATE",
            MapSqlParameterSource("id", id),
        ) { rs, _ -> Triple(rs.getLong(1), rs.getString(2), rs.getString(3)) }.firstOrNull() ?: notFound()
        mark("player_info_request", id, if (approve) "APPROVED" else "REJECTED", adminId)
        if (!approve) return
        val field = PlayerFanSubmissionService.InfoField.valueOf(row.second)
        val column = field.column ?: return
        // 본명·생년월일은 매일 프로필 크롤러가 덮어쓰는 칸이라 잠근다(Player.updateProfile). 생년월일이면 나이도 맞춘다.
        val extra = when (field) {
            PlayerFanSubmissionService.InfoField.REAL_NAME -> ", profile_locked = TRUE"
            PlayerFanSubmissionService.InfoField.BIRTH_DATE ->
                ", profile_locked = TRUE, age = TIMESTAMPDIFF(YEAR, :value, CURRENT_DATE)"
            else -> ""
        }
        jdbc.update(
            "UPDATE players SET $column = :value$extra WHERE player_id = :playerId", // column·extra 는 상수
            MapSqlParameterSource("value", row.third).addValue("playerId", row.first),
        )
    }

    @Transactional
    fun decideFanEvent(id: Long, approve: Boolean, adminId: Long?) {
        val exists = jdbc.query(
            "SELECT id FROM player_fan_event WHERE id = :id AND status = 'PENDING' FOR UPDATE", MapSqlParameterSource("id", id),
        ) { rs, _ -> rs.getLong(1) }.isNotEmpty()
        if (!exists) notFound()
        mark("player_fan_event", id, if (approve) "APPROVED" else "REJECTED", adminId)
    }

    /** PENDING 일 때만 바꾼다. 바꿨으면 true. */
    private fun mark(table: String, id: Long, status: String, adminId: Long?): Boolean =
        jdbc.update(
            "UPDATE $table SET status = :status, handled_by = :adminId, handled_at = NOW(3) WHERE id = :id AND status = 'PENDING'",
            MapSqlParameterSource("id", id).addValue("status", status).addValue("adminId", adminId),
        ) > 0

    private fun notFound(): Nothing = throw CustomException(ErrorCode.PLAYER_FAN_ITEM_NOT_FOUND)

    companion object {
        private const val QUEUE_LIMIT = 200
    }
}

data class PlayerFanQueue(
    val wikiDeletions: List<QueueItem>,
    val reports: List<ReportQueueItem>,
    val infoRequests: List<QueueItem>,
    val fanEvents: List<QueueItem>,
)

data class QueueItem(
    val id: Long,
    val playerId: Long,
    val playerName: String,
    val title: String,
    val detail: String?,
    val link: String?,
    val createdAt: LocalDateTime,
)

data class ReportQueueItem(
    val targetType: String,
    val targetId: Long,
    val playerId: Long?,
    val reportCount: Int,
    val reasons: String?,
    val preview: String?,
    val firstReportedAt: LocalDateTime,
)
