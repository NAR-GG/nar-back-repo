package com.toy.nar.app.playerpage.wiki

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import com.toy.nar.app.playerpage.PlayerFanGuard
import com.toy.nar.app.playerpage.requireLogin
import com.toy.nar.common.error.ErrorCode
import com.toy.nar.common.error.exception.CustomException
import org.springframework.dao.DuplicateKeyException
import org.springframework.dao.PessimisticLockingFailureException
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.jdbc.support.GeneratedKeyHolder
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDateTime

/**
 * 팬 위키 조회·저장·이력.
 *
 * 저장은 낙관적 락이다 — 앱이 받아 간 version 을 baseVersion 으로 돌려보내고, 그 사이 누가 저장했으면 409.
 * 현재본 1행(player_wiki)을 FOR UPDATE 로 잡고 고치므로 운영 조치(삭제 승인·되돌림)와도 줄을 선다.
 */
@Service
class PlayerWikiService(
    private val jdbc: NamedParameterJdbcTemplate,
    private val objectMapper: ObjectMapper,
    private val guard: PlayerFanGuard,
) {

    @Transactional(readOnly = true)
    fun get(playerId: Long, viewerId: Long?): PlayerWikiResponse {
        guard.requirePlayer(playerId)
        val current = load(playerId, forUpdate = false)
        val info = jdbc.queryForObject(
            """
            SELECT p.real_name, p.birth_date, p.nationality, p.birthplace, p.role, t.team_name
            FROM players p LEFT JOIN teams t ON t.team_id = p.current_team_id
            WHERE p.player_id = :id
            """.trimIndent(),
            MapSqlParameterSource("id", playerId),
        ) { rs, _ ->
            PlayerBasicInfo(
                realName = rs.getString("real_name"),
                birthDate = rs.getString("birth_date"),
                nationality = rs.getString("nationality"),
                birthplace = rs.getString("birthplace"),
                teamName = rs.getString("team_name"),
                role = rs.getString("role"),
            )
        }!!
        val pendingFields = jdbc.queryForList(
            "SELECT DISTINCT field FROM player_info_request WHERE player_id = :id AND status = 'PENDING'",
            MapSqlParameterSource("id", playerId), String::class.java,
        )
        val revisionCount = jdbc.queryForObject(
            "SELECT COUNT(*) FROM player_wiki_revision WHERE player_id = :id",
            MapSqlParameterSource("id", playerId), Long::class.java,
        ) ?: 0L
        return PlayerWikiResponse(
            playerId = playerId,
            info = info,
            pendingInfoFields = pendingFields,
            version = current.version,
            sections = current.content.sections,
            revisionCount = revisionCount,
            editBlocked = guard.isEditBlocked(viewerId),
        )
    }

    @Transactional
    fun save(playerId: Long, memberId: Long?, request: PlayerWikiSaveRequest): PlayerWikiResponse {
        val member = requireLogin(memberId)
        guard.requirePlayer(playerId)
        guard.requireNotBlocked(member)
        val summary = request.summary?.trim()?.takeIf { it.isNotEmpty() }
        if (summary != null && summary.length > MAX_SUMMARY_LENGTH) throw CustomException(ErrorCode.INVALID_INPUT_VALUE)

        val current = load(playerId, forUpdate = true)
        if (current.version != request.baseVersion) throw CustomException(ErrorCode.PLAYER_WIKI_CONFLICT)
        val result = PlayerWikiEditor.edit(current.content, request.sections.orEmpty())
        if (result.touchedSections.isEmpty() && result.content == current.content) return get(playerId, member)

        val revisionId = write(
            playerId, current, result.content, member, KIND_EDIT, summary,
            result.touchedSections, result.addedChars, result.removedChars, result.deletions.size,
        )
        result.deletions.forEach { d ->
            jdbc.update(
                """
                INSERT INTO player_wiki_deletion (player_id, revision_id, target, section_id, paragraph_id, preview)
                VALUES (:playerId, :revisionId, :target, :sectionId, :paragraphId, :preview)
                """.trimIndent(),
                MapSqlParameterSource()
                    .addValue("playerId", playerId).addValue("revisionId", revisionId)
                    .addValue("target", if (d.paragraphId == null) "SECTION" else "PARAGRAPH")
                    .addValue("sectionId", d.sectionId).addValue("paragraphId", d.paragraphId)
                    .addValue("preview", d.preview),
            )
        }
        return get(playerId, member)
    }

    @Transactional(readOnly = true)
    fun revisions(playerId: Long, viewerId: Long?, cursor: Long?, size: Int): WikiRevisionPage {
        guard.requirePlayer(playerId)
        val params = MapSqlParameterSource("playerId", playerId)
            .addValue("cursor", cursor ?: Long.MAX_VALUE)
            .addValue("limit", size + 1)
            .addValue("viewerId", viewerId ?: -1L)
        val rows = jdbc.query(
            """
            SELECT r.id, r.member_id, m.name AS member_name, r.kind, r.summary, r.section_titles,
                   r.added_chars, r.removed_chars, r.pending_deletes, r.status, r.created_at,
                   EXISTS(SELECT 1 FROM community_report cr WHERE cr.target_type = 'WIKI_REVISION'
                          AND cr.target_id = r.id AND cr.reporter_id = :viewerId) AS reported_by_me
            FROM player_wiki_revision r LEFT JOIN member m ON m.id = r.member_id
            WHERE r.player_id = :playerId AND r.id < :cursor
            ORDER BY r.id DESC LIMIT :limit
            """.trimIndent(),
            params,
        ) { rs, _ ->
            WikiRevisionItem(
                id = rs.getLong("id"),
                memberId = rs.getObject("member_id")?.let { (it as Number).toLong() },
                memberName = rs.getString("member_name"),
                kind = rs.getString("kind"),
                summary = rs.getString("summary"),
                sectionTitles = rs.getString("section_titles")?.split(TITLE_SEPARATOR).orEmpty(),
                addedChars = rs.getInt("added_chars"),
                removedChars = rs.getInt("removed_chars"),
                pendingDeletes = rs.getInt("pending_deletes"),
                status = rs.getString("status"),
                reportedByMe = rs.getBoolean("reported_by_me"),
                createdAt = rs.getTimestamp("created_at").toLocalDateTime(),
            )
        }
        val hasNext = rows.size > size
        val items = rows.take(size)
        return WikiRevisionPage(items, if (hasNext) items.last().id else null)
    }

    /**
     * 이력 상세: 그 저장 직전(before)과 직후(after) 전체 본문. 차이는 앱이 문단 id 로 맞춰 그린다.
     * 신고 확정으로 되돌린 수정은 원문을 다시 퍼뜨리지 않도록 after 를 before 로 채우고 hidden=true.
     */
    @Transactional(readOnly = true)
    fun revision(playerId: Long, revisionId: Long): WikiRevisionDetail {
        val (after, status) = jdbc.query(
            "SELECT content, status FROM player_wiki_revision WHERE id = :id AND player_id = :playerId",
            MapSqlParameterSource("id", revisionId).addValue("playerId", playerId),
        ) { rs, _ -> parse(rs.getString("content")) to rs.getString("status") }.firstOrNull()
            ?: throw CustomException(ErrorCode.PLAYER_WIKI_REVISION_NOT_FOUND)
        val before = before(playerId, revisionId).sections
        val hidden = status == STATUS_REVERTED
        return WikiRevisionDetail(revisionId, before, if (hidden) before else after.sections, hidden)
    }

    // ---- 운영 조치(백오피스) ----

    /** 운영 조치로 본문을 바꾼다. member_id NULL 리비전이 남는다. 바뀐 게 없으면 리비전도 없다. */
    @Transactional
    fun operatorEdit(playerId: Long, kind: String, summary: String, change: (PlayerWikiContent) -> PlayerWikiContent) {
        val current = load(playerId, forUpdate = true)
        val next = change(current.content)
        if (next == current.content) return
        val (added, removed) = PlayerWikiEditor.diff(current.content, next)
        write(playerId, current, next, null, kind, summary, emptyList(), added, removed, 0)
    }

    /**
     * 신고 확정된 리비전의 원문을 이력에서 영구히 지운다. 그 리비전과 이후 모든 스냅샷에서 그 리비전이 넣은
     * 문단·제목을 가림 문구로 바꾸고, 작성자가 쓴 요약·섹션 제목 줄을 비운다.
     * 되돌림만으로는 이력 상세(before/after)에 원문이 남아 비회원에게도 보인다.
     */
    // FOR UPDATE 가 의미 있으려면 호출자(신고 확정)의 트랜잭션 안이어야 한다.
    @Transactional(propagation = Propagation.MANDATORY)
    fun scrubRevision(playerId: Long, revisionId: Long, target: PlayerWikiEditor.Introduced) {
        val params = MapSqlParameterSource("playerId", playerId).addValue("id", revisionId)
        val maskedTitles = target.titles.map { it.second }.toSet()
        jdbc.query(
            "SELECT id, content, section_titles FROM player_wiki_revision WHERE player_id = :playerId AND id >= :id FOR UPDATE",
            params,
        ) { rs, _ -> Triple(rs.getLong("id"), rs.getString("content"), rs.getString("section_titles")) }
            .forEach { (id, json, titles) ->
                val maskedJson = objectMapper.writeValueAsString(PlayerWikiEditor.mask(parse(json), target))
                // 이후 리비전의 "바뀐 섹션" 줄에도 반달 섹션 제목이 실린다(그 섹션을 고치거나 지운 팬). 제목 텍스트로 맞춰 가린다.
                val maskedTitleLine = titles?.split(TITLE_SEPARATOR)
                    ?.joinToString(TITLE_SEPARATOR) { if (it in maskedTitles) PlayerWikiEditor.MASKED_TEXT else it }
                if (maskedJson != json || maskedTitleLine != titles) {
                    jdbc.update(
                        "UPDATE player_wiki_revision SET content = :content, section_titles = :titles WHERE id = :id",
                        MapSqlParameterSource("id", id).addValue("content", maskedJson).addValue("titles", maskedTitleLine),
                    )
                }
            }
        jdbc.update("UPDATE player_wiki_revision SET summary = NULL, section_titles = NULL WHERE id = :id", params)
        // 다른 팬이 반달 문단·섹션을 지워 달라고 올린 삭제 요청의 미리보기에도 원문이 있다.
        val paragraphIds = target.paragraphs.map { it.first }.ifEmpty { listOf("") }
        val sectionIds = target.titles.map { it.first }.ifEmpty { listOf("") }
        jdbc.update(
            """
            UPDATE player_wiki_deletion SET preview = :masked
            WHERE player_id = :playerId AND revision_id >= :id
              AND (paragraph_id IN (:paragraphIds) OR (paragraph_id IS NULL AND section_id IN (:sectionIds)))
            """.trimIndent(),
            params.addValue("masked", PlayerWikiEditor.MASKED_TEXT)
                .addValue("paragraphIds", paragraphIds).addValue("sectionIds", sectionIds),
        )
    }

    /** 리비전 1건의 직전·직후 본문. 신고 되돌림에 쓴다. */
    fun beforeAndAfter(playerId: Long, revisionId: Long): Pair<PlayerWikiContent, PlayerWikiContent>? =
        snapshot(playerId, revisionId)?.let { before(playerId, revisionId) to it }

    private fun snapshot(playerId: Long, revisionId: Long): PlayerWikiContent? = jdbc.query(
        "SELECT content FROM player_wiki_revision WHERE id = :id AND player_id = :playerId",
        MapSqlParameterSource("id", revisionId).addValue("playerId", playerId),
    ) { rs, _ -> parse(rs.getString("content")) }.firstOrNull()

    private fun before(playerId: Long, revisionId: Long): PlayerWikiContent = jdbc.query(
        "SELECT content FROM player_wiki_revision WHERE player_id = :playerId AND id < :id ORDER BY id DESC LIMIT 1",
        MapSqlParameterSource("id", revisionId).addValue("playerId", playerId),
    ) { rs, _ -> parse(rs.getString("content")) }.firstOrNull() ?: PlayerWikiContent.EMPTY

    private fun write(
        playerId: Long, current: CurrentWiki, next: PlayerWikiContent, memberId: Long?, kind: String,
        summary: String?, touched: List<String>, added: Int, removed: Int, pendingDeletes: Int,
    ): Long {
        val json = objectMapper.writeValueAsString(next)
        val nextVersion = current.version + 1
        val params = MapSqlParameterSource("playerId", playerId).addValue("content", json)
            .addValue("version", nextVersion).addValue("baseVersion", current.version)
        if (current.exists) {
            // 행을 FOR UPDATE 로 잡았으니 version 조건은 방어용이다.
            val updated = jdbc.update(
                "UPDATE player_wiki SET content = :content, version = :version WHERE player_id = :playerId AND version = :baseVersion",
                params,
            )
            if (updated == 0) throw CustomException(ErrorCode.PLAYER_WIKI_CONFLICT)
        } else {
            try {
                jdbc.update("INSERT INTO player_wiki (player_id, content, version) VALUES (:playerId, :content, :version)", params)
            } catch (e: DuplicateKeyException) {
                throw CustomException(ErrorCode.PLAYER_WIKI_CONFLICT) // 첫 저장이 동시에 두 번
            } catch (e: PessimisticLockingFailureException) {
                // 행이 없을 때 FOR UPDATE 는 갭 락이라 동시 첫 저장 두 건이 INSERT 에서 데드락이 날 수 있다.
                throw CustomException(ErrorCode.PLAYER_WIKI_CONFLICT)
            }
        }
        val keyHolder = GeneratedKeyHolder()
        jdbc.update(
            """
            INSERT INTO player_wiki_revision (player_id, member_id, version, kind, summary, section_titles,
                                              added_chars, removed_chars, pending_deletes, content)
            VALUES (:playerId, :memberId, :version, :kind, :summary, :titles, :added, :removed, :pending, :content)
            """.trimIndent(),
            MapSqlParameterSource("playerId", playerId).addValue("memberId", memberId)
                .addValue("version", nextVersion).addValue("kind", kind).addValue("summary", summary)
                .addValue("titles", titleLine(touched))
                .addValue("added", added).addValue("removed", removed).addValue("pending", pendingDeletes)
                .addValue("content", json),
            keyHolder, arrayOf("id"),
        )
        return keyHolder.key!!.toLong()
    }

    /** 300자 칸에 제목 단위로 담는다 — 글자 단위로 자르면 신고 가림(제목 일치)을 피하는 조각이 남는다. */
    private fun titleLine(titles: List<String>): String? {
        val kept = mutableListOf<String>()
        var length = 0
        for (t in titles) {
            val add = t.length + if (kept.isEmpty()) 0 else TITLE_SEPARATOR.length
            if (length + add > 300) break
            kept += t; length += add
        }
        return kept.joinToString(TITLE_SEPARATOR).ifEmpty { null }
    }

    private fun load(playerId: Long, forUpdate: Boolean): CurrentWiki = jdbc.query(
        "SELECT content, version FROM player_wiki WHERE player_id = :id" + if (forUpdate) " FOR UPDATE" else "",
        MapSqlParameterSource("id", playerId),
    ) { rs, _ -> CurrentWiki(parse(rs.getString("content")), rs.getInt("version"), exists = true) }
        .firstOrNull() ?: CurrentWiki(PlayerWikiContent.EMPTY, 0, exists = false)

    private fun parse(json: String): PlayerWikiContent = objectMapper.readValue(json)

    private data class CurrentWiki(val content: PlayerWikiContent, val version: Int, val exists: Boolean)

    companion object {
        const val KIND_EDIT = "EDIT"
        const val KIND_DELETE_APPROVED = "DELETE_APPROVED"
        const val KIND_DELETE_REJECTED = "DELETE_REJECTED"
        const val KIND_REVERT = "REVERT"
        const val STATUS_REVERTED = "REVERTED"
        private const val MAX_SUMMARY_LENGTH = 100
        private const val TITLE_SEPARATOR = "\u001F" // 섹션 제목에 쉼표가 들어갈 수 있다
    }
}

data class PlayerWikiSaveRequest(val baseVersion: Int, val summary: String?, val sections: List<WikiSectionInput>?)

data class PlayerBasicInfo(
    val realName: String?,
    val birthDate: String?,
    val nationality: String?,
    val birthplace: String?,
    val teamName: String?,
    val role: String?,
)

data class PlayerWikiResponse(
    val playerId: Long,
    val info: PlayerBasicInfo,
    /** 검토 중인 정보 수정 신청 항목. 앱은 그 칩을 "검토 중"으로 막는다. */
    val pendingInfoFields: List<String>,
    val version: Int,
    val sections: List<WikiSection>,
    val revisionCount: Long,
    /** 신고 확정 2회로 편집·한마디가 막힌 회원이면 true. 비회원은 false. */
    val editBlocked: Boolean,
)

data class WikiRevisionItem(
    val id: Long,
    /** null = 운영 조치(삭제 승인·신고 되돌림) 또는 탈퇴 회원. */
    val memberId: Long?,
    val memberName: String?,
    /** EDIT / DELETE_APPROVED / DELETE_REJECTED / REVERT */
    val kind: String,
    val summary: String?,
    val sectionTitles: List<String>,
    val addedChars: Int,
    val removedChars: Int,
    /** 이 수정이 올린 삭제 요청 수. 0 보다 크면 "삭제 검토 중" 칩. */
    val pendingDeletes: Int,
    /** VISIBLE / REVERTED */
    val status: String,
    val reportedByMe: Boolean,
    val createdAt: LocalDateTime,
)

data class WikiRevisionPage(val items: List<WikiRevisionItem>, val nextCursor: Long?)

data class WikiRevisionDetail(
    val revisionId: Long,
    val before: List<WikiSection>,
    val after: List<WikiSection>,
    /** 신고 확정으로 되돌린 수정이면 true — after 는 원문 대신 before 와 같다. */
    val hidden: Boolean,
)
