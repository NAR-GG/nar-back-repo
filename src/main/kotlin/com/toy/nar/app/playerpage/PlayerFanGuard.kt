package com.toy.nar.app.playerpage

import com.toy.nar.app.data.source.NotificationService
import com.toy.nar.common.error.ErrorCode
import com.toy.nar.common.error.exception.CustomException
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.stereotype.Component
import org.springframework.transaction.event.TransactionalEventListener
import java.time.ZoneId

val KST: ZoneId = ZoneId.of("Asia/Seoul")

/** 비회원 쓰기 차단. SecurityConfig 가 아니라 여기서 막는다 — 같은 경로의 GET 은 비회원도 부른다. */
fun requireLogin(memberId: Long?): Long = memberId ?: throw CustomException(ErrorCode.COMMUNITY_LOGIN_REQUIRED)

/**
 * 선수 페이지 쓰기 공통 판정.
 *
 * 편집 차단: 회원이 쓴 위키 수정·응원 한마디에 대한 신고가 **운영 확정(ACCEPTED)** 으로 2건 쌓이면
 * 위키 편집과 한마디 작성을 막는다. 신고 접수 수가 아니라 확정 수로 센다 — 악성 신고만으로 남을 막지 못하게.
 * 위키와 한마디를 합쳐 센다(spec 미결 항목의 기본값).
 */
@Component
class PlayerFanGuard(private val jdbc: NamedParameterJdbcTemplate) {

    fun requirePlayer(playerId: Long) {
        val exists = jdbc.queryForObject(
            "SELECT EXISTS(SELECT 1 FROM players WHERE player_id = :id)",
            MapSqlParameterSource("id", playerId), Boolean::class.java,
        )
        if (exists != true) throw CustomException(ErrorCode.PLAYER_NOT_FOUND)
    }

    fun isEditBlocked(memberId: Long?): Boolean = memberId != null && strikes(memberId) >= EDIT_BLOCK_STRIKES

    fun requireNotBlocked(memberId: Long) {
        if (isEditBlocked(memberId)) throw CustomException(ErrorCode.PLAYER_FAN_EDIT_BLOCKED)
    }

    // 신고자가 여럿이어도 대상 1건 = 1회. UNION 이 중복을 걷고, 한마디 id 는 음수로 바꿔 위키 id 와 섞이지 않게 한다.
    fun strikes(memberId: Long): Int = jdbc.queryForObject(
        """
        SELECT COUNT(*) FROM (
            SELECT r.target_id FROM player_wiki_revision w
            JOIN community_report r ON r.target_type = 'WIKI_REVISION' AND r.target_id = w.id
            WHERE w.member_id = :memberId AND r.status = 'ACCEPTED'
            UNION
            SELECT -r.target_id FROM player_cheer_message m
            JOIN community_report r ON r.target_type = 'CHEER_MESSAGE' AND r.target_id = m.id
            WHERE m.member_id = :memberId AND r.status = 'ACCEPTED'
        ) accepted
        """.trimIndent(),
        MapSqlParameterSource("memberId", memberId), Int::class.java,
    ) ?: 0

    companion object {
        const val EDIT_BLOCK_STRIKES = 2
    }
}

/** 운영 검수가 필요한 제보·신청이 들어왔다. 커밋 뒤 디스코드로 알린다. */
data class PlayerFanSubmittedEvent(val title: String, val message: String)

@Component
class PlayerFanSubmittedListener(private val notificationService: NotificationService) {

    // AFTER_COMMIT(기본값): 트랜잭션 안에서 외부 HTTP 를 기다리지 않고, 롤백된 제보는 알리지 않는다.
    @TransactionalEventListener
    fun on(event: PlayerFanSubmittedEvent) {
        notificationService.sendCommunityReportNotification(event.title, event.message, false)
    }
}
