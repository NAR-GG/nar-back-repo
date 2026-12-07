package com.toy.nar.api.admin

import com.toy.nar.app.playerpage.PlayerFanAdminService
import com.toy.nar.app.playerpage.PlayerFanQueue
import com.toy.nar.common.error.ErrorCode
import com.toy.nar.common.error.exception.CustomException
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.http.HttpStatus
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController

/** 선수 페이지 운영 검수. admin 경로라 SecurityConfig 가 ADMIN 만 통과시킨다. decision 은 approve / reject. */
@Tag(name = "Admin. 선수 페이지 검수")
@RestController
@RequestMapping("/api/admin/player-page")
class PlayerFanAdminController(private val adminService: PlayerFanAdminService) {

    @Operation(summary = "검수 대기 목록", description = "위키 삭제·신고(위키 수정·응원 한마디)·정보 수정 신청·팬 일정 제보. 종류별 오래된 순 200건.")
    @GetMapping("/queue")
    fun queue(): PlayerFanQueue = adminService.queue()

    @Operation(summary = "위키 삭제 승인/거절")
    @PostMapping("/wiki-deletions/{id}/{decision}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun wikiDeletion(@PathVariable id: Long, @PathVariable decision: String, @AuthenticationPrincipal adminId: Long?) =
        adminService.decideWikiDeletion(id, approve(decision), adminId)

    @Operation(
        summary = "신고 확정/기각",
        description = "targetType: WIKI_REVISION / CHEER_MESSAGE. decision: accept / reject. " +
            "확정하면 위키 수정은 되돌리고 한마디는 숨긴다. 작성자는 확정 2회면 편집·한마디가 막힌다.",
    )
    @PostMapping("/reports/{targetType}/{targetId}/{decision}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun report(
        @PathVariable targetType: String,
        @PathVariable targetId: Long,
        @PathVariable decision: String,
        @AuthenticationPrincipal adminId: Long?,
    ) = adminService.decideReport(
        targetType, targetId,
        when (decision) { "accept" -> true; "reject" -> false; else -> throw CustomException(ErrorCode.INVALID_INPUT_VALUE) },
        adminId,
    )

    @Operation(summary = "정보 수정 신청 승인/거절", description = "승인하면 TEAM 외 항목은 선수 정보에 바로 반영된다. TEAM 은 선수 수정에서 직접 바꾼다.")
    @PostMapping("/info-requests/{id}/{decision}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun infoRequest(@PathVariable id: Long, @PathVariable decision: String, @AuthenticationPrincipal adminId: Long?) =
        adminService.decideInfoRequest(id, approve(decision), adminId)

    @Operation(summary = "선수 프로필 잠금 해제", description = "정보 수정 승인으로 잠긴 본명·생년월일·나이를 풀어 매일 프로필 크롤러가 다시 갱신하게 한다.")
    @PostMapping("/players/{playerId}/profile-unlock")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun unlockProfile(@PathVariable playerId: Long) = adminService.unlockProfile(playerId)

    @Operation(summary = "팬 일정 제보 승인/거절")
    @PostMapping("/fan-events/{id}/{decision}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun fanEvent(@PathVariable id: Long, @PathVariable decision: String, @AuthenticationPrincipal adminId: Long?) =
        adminService.decideFanEvent(id, approve(decision), adminId)

    private fun approve(decision: String) = when (decision) {
        "approve" -> true
        "reject" -> false
        else -> throw CustomException(ErrorCode.INVALID_INPUT_VALUE)
    }
}
