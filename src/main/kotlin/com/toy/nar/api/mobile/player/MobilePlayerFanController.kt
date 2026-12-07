package com.toy.nar.api.mobile.player

import com.toy.nar.app.playerpage.CheerMessagePage
import com.toy.nar.app.playerpage.CheerMessageRequest
import com.toy.nar.app.playerpage.CheerRequest
import com.toy.nar.app.playerpage.FanEventReportRequest
import com.toy.nar.app.playerpage.InfoChangeRequest
import com.toy.nar.app.playerpage.PlayerCheerService
import com.toy.nar.app.playerpage.PlayerCheerSummary
import com.toy.nar.app.playerpage.PlayerFanSubmissionService
import com.toy.nar.app.playerpage.PlayerScheduleResponse
import com.toy.nar.app.playerpage.wiki.PlayerWikiResponse
import com.toy.nar.app.playerpage.wiki.PlayerWikiSaveRequest
import com.toy.nar.app.playerpage.wiki.PlayerWikiService
import com.toy.nar.app.playerpage.wiki.WikiRevisionDetail
import com.toy.nar.app.playerpage.wiki.WikiRevisionPage
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.tags.Tag
import org.springframework.format.annotation.DateTimeFormat
import org.springframework.http.HttpStatus
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.time.LocalDate

/**
 * 내 선수 · 선수 페이지의 팬 참여 API (warding-docs features/player-page/spec.md).
 * 읽기는 비회원도 된다. 쓰기는 서비스가 로그인을 확인한다(비회원 401 COMMUNITY_LOGIN_REQUIRED).
 * 위키·한마디 신고는 기존 `POST /api/mobile/community/reports` 에 targetType WIKI_REVISION / CHEER_MESSAGE 로 보낸다.
 */
@Tag(name = "Mobile. 선수 페이지 · 팬 위키", description = "위키·정보 수정 신청·일정 제보·이번 주 응원·응원 한마디")
@RestController
@RequestMapping("/api/mobile/players/{playerId}")
class MobilePlayerFanController(
    private val wikiService: PlayerWikiService,
    private val submissionService: PlayerFanSubmissionService,
    private val cheerService: PlayerCheerService,
) {

    @Operation(summary = "위키 탭", description = "잠긴 기본 정보, 검토 중인 정보 수정 항목, 팬 위키 본문(version 포함), 이력 수, 편집 차단 여부.")
    @GetMapping("/wiki")
    fun wiki(@PathVariable playerId: Long, @AuthenticationPrincipal memberId: Long?): PlayerWikiResponse =
        wikiService.get(playerId, memberId)

    @Operation(
        summary = "팬 위키 저장",
        description = "편집 화면의 섹션 전체를 보낸다. baseVersion 은 조회 때 받은 version — 그 사이 누가 저장했으면 409 PLAYER_WIKI_CONFLICT. " +
            "새 섹션·문단은 id 를 null 로. 추가·수정·순서는 바로 반영, 빠진 문단·자유 섹션은 삭제 검토 중으로 남는다. " +
            "기본 섹션(career·playstyle·episode)이 빠지면 400. 편집 차단 회원은 403 PLAYER_FAN_EDIT_BLOCKED.",
    )
    @PutMapping("/wiki")
    fun saveWiki(
        @PathVariable playerId: Long,
        @RequestBody request: PlayerWikiSaveRequest,
        @AuthenticationPrincipal memberId: Long?,
    ): PlayerWikiResponse = wikiService.save(playerId, memberId, request)

    @Operation(summary = "위키 수정 이력", description = "최신순. 다음 페이지는 nextCursor 를 cursor 로. size 1~50.")
    @GetMapping("/wiki/revisions")
    fun revisions(
        @PathVariable playerId: Long,
        @RequestParam(required = false) cursor: Long?,
        @RequestParam(defaultValue = "20") size: Int,
        @AuthenticationPrincipal memberId: Long?,
    ): WikiRevisionPage = wikiService.revisions(playerId, memberId, cursor, size.coerceIn(1, 50))

    @Operation(summary = "위키 수정 이력 상세", description = "그 수정 직전(before)과 직후(after)의 전체 본문.")
    @GetMapping("/wiki/revisions/{revisionId}")
    fun revision(@PathVariable playerId: Long, @PathVariable revisionId: Long): WikiRevisionDetail =
        wikiService.revision(playerId, revisionId)

    @Operation(
        summary = "기본 정보 수정 신청",
        description = "field: REAL_NAME / BIRTH_DATE(YYYY-MM-DD) / NATIONALITY / BIRTHPLACE / TEAM. 근거 링크(http/https) 필수. " +
            "같은 항목이 검토 중이면 409 PLAYER_INFO_REQUEST_PENDING.",
    )
    @PostMapping("/info-requests")
    @ResponseStatus(HttpStatus.CREATED)
    fun requestInfoChange(
        @PathVariable playerId: Long,
        @RequestBody request: InfoChangeRequest,
        @AuthenticationPrincipal memberId: Long?,
    ) = submissionService.requestInfoChange(playerId, memberId, request)

    @Operation(
        summary = "일정 탭",
        description = "소속 팀 공식 경기(type=MATCH) + 승인된 팬 일정 + 내가 제보한 검토 중 일정(type=FAN). " +
            "from·to 는 KST 날짜(기본 오늘부터 4주, 최대 62일).",
    )
    @GetMapping("/schedule")
    fun schedule(
        @PathVariable playerId: Long,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate?,
        @AuthenticationPrincipal memberId: Long?,
    ): PlayerScheduleResponse = submissionService.schedule(playerId, memberId, from, to)

    @Operation(
        summary = "일정 제보",
        description = "category: BROADCAST / FANMEET / FAN_SUPPORT / COLLAB / INTERVIEW. date(YYYY-MM-DD)·제목·출처 링크 필수, " +
            "time(HH:mm)·place 선택. 운영 승인 전에는 제보한 본인에게만 보인다.",
    )
    @PostMapping("/schedule-reports")
    @ResponseStatus(HttpStatus.CREATED)
    fun reportEvent(
        @PathVariable playerId: Long,
        @RequestBody request: FanEventReportRequest,
        @AuthenticationPrincipal memberId: Long?,
    ) = submissionService.reportEvent(playerId, memberId, request)

    @Operation(summary = "이번 주 응원", description = "상시 응원 + 이번 주에 끝난 솔랭 판 응원 합계, 응원 랭킹 상위 3명, 내 순위.")
    @GetMapping("/cheers")
    fun cheers(@PathVariable playerId: Long, @AuthenticationPrincipal memberId: Long?): PlayerCheerSummary =
        cheerService.summary(playerId, memberId)

    @Operation(summary = "상시 응원", description = "count 1~30. 연타는 모아서 보낸다. 솔랭 판 응원과 같은 속도 제한(429).")
    @PostMapping("/cheers")
    fun cheer(
        @PathVariable playerId: Long,
        @RequestBody request: CheerRequest,
        @AuthenticationPrincipal memberId: Long?,
    ): PlayerCheerSummary = cheerService.cheer(playerId, memberId, request.count ?: 1)

    @Operation(
        summary = "응원 한마디 목록",
        description = "최신순. 내가 신고한 글·차단한 회원의 글은 빠진다. total 은 공개 글 전체 수. size 1~50.",
    )
    @GetMapping("/cheer-messages")
    fun messages(
        @PathVariable playerId: Long,
        @RequestParam(required = false) cursor: Long?,
        @RequestParam(defaultValue = "20") size: Int,
        @AuthenticationPrincipal memberId: Long?,
    ): CheerMessagePage = cheerService.messages(playerId, memberId, cursor, size.coerceIn(1, 50))

    @Operation(summary = "응원 한마디 쓰기", description = "1~100자. 편집 차단 회원은 403 PLAYER_FAN_EDIT_BLOCKED.")
    @PostMapping("/cheer-messages")
    @ResponseStatus(HttpStatus.CREATED)
    fun writeMessage(
        @PathVariable playerId: Long,
        @RequestBody request: CheerMessageRequest,
        @AuthenticationPrincipal memberId: Long?,
    ): Map<String, Long> = mapOf("id" to cheerService.write(playerId, memberId, request.body))

    @Operation(summary = "내 응원 한마디 삭제")
    @DeleteMapping("/cheer-messages/{messageId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun deleteMessage(@PathVariable playerId: Long, @PathVariable messageId: Long, @AuthenticationPrincipal memberId: Long?) =
        cheerService.delete(playerId, messageId, memberId)

    @Operation(summary = "응원 한마디 좋아요", description = "멱등. 응답은 바뀐 좋아요 수.")
    @PutMapping("/cheer-messages/{messageId}/like")
    fun like(@PathVariable playerId: Long, @PathVariable messageId: Long, @AuthenticationPrincipal memberId: Long?): Map<String, Int> =
        mapOf("likeCount" to cheerService.like(playerId, messageId, memberId, liked = true))

    @Operation(summary = "응원 한마디 좋아요 취소", description = "멱등. 응답은 바뀐 좋아요 수.")
    @DeleteMapping("/cheer-messages/{messageId}/like")
    fun unlike(@PathVariable playerId: Long, @PathVariable messageId: Long, @AuthenticationPrincipal memberId: Long?): Map<String, Int> =
        mapOf("likeCount" to cheerService.like(playerId, messageId, memberId, liked = false))
}
