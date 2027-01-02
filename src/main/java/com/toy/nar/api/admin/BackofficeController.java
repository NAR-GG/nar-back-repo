package com.toy.nar.api.admin;

import com.toy.nar.app.admin.dto.StatsNotificationsResponse;
import com.toy.nar.app.admin.dto.StatsOverviewResponse;
import com.toy.nar.app.admin.dto.StatsSeriesResponse;
import com.toy.nar.app.admin.service.AdminStatsService;
import com.toy.nar.app.lolesports.LeagueConfigService;
import com.toy.nar.app.lolesports.repository.LeagueMatch;
import com.toy.nar.app.lolesports.repository.LeagueMatchRepository;
import com.toy.nar.app.lolesports.repository.LeagueConfig;
import com.toy.nar.app.member.service.MemberDeleteService;
import com.toy.nar.app.notice.service.NoticeImageStorageService;
import com.toy.nar.app.notice.service.NoticeService;
import com.toy.nar.app.participant.service.PlayerAdminService;
import com.toy.nar.app.participant.service.PlayerImageStorageService;
import com.toy.nar.app.riot.RiotAccountVerifyService;
import com.toy.nar.app.riot.RiotApiException;
import com.toy.nar.app.riot.dto.RiotAccountVerification;
import com.toy.nar.domain.game.repository.LeagueRepository;
import com.toy.nar.domain.member.repository.MemberDeviceRepository;
import com.toy.nar.domain.member.repository.MemberFavoritePlayerRepository;
import com.toy.nar.domain.member.repository.MemberMatchSubscriptionRepository;
import com.toy.nar.domain.member.repository.MemberRepository;
import com.toy.nar.domain.member.repository.MemberTeamNotificationSubscriptionRepository;
import com.toy.nar.domain.notice.entity.Notice;
import com.toy.nar.domain.participant.LckTeamCatalog;
import com.toy.nar.domain.participant.entity.Player;
import com.toy.nar.domain.participant.entity.PlayerRiotAccount;
import com.toy.nar.domain.participant.repository.PlayerRepository;
import com.toy.nar.domain.participant.repository.PlayerRiotAccountRepository;
import com.toy.nar.domain.participant.repository.PlayerSoloRankCheerRepository;
import com.toy.nar.domain.participant.repository.PlayerSoloRankCheerRepository.CheerPlayerRow;
import com.toy.nar.domain.participant.repository.TeamRepository;
import com.toy.nar.domain.rating.entity.LivePlayerRating;
import com.toy.nar.domain.rating.repository.LivePlayerRatingRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 백오피스 API. {@code /api/admin/**} 는 SecurityConfig 에서 ROLE_ADMIN 으로 보호된다.
 * 조회 응답은 Spring {@link Page} 형식({@code content}, {@code totalElements}) 그대로 — FE 데이터프로바이더가 흡수한다.
 * 쓰기: 리그 설정 토글, 선수 수정(PUT /players/{id}), 회원/선수/팀 삭제(DELETE).
 */
@RestController
@RequestMapping("/api/admin")
@RequiredArgsConstructor
public class BackofficeController {

    private final MemberRepository memberRepository;
    private final PlayerRepository playerRepository;
    private final TeamRepository teamRepository;
    private final LeagueRepository leagueRepository;
    private final LeagueConfigService leagueConfigService;
    private final PlayerAdminService playerAdminService;
    private final PlayerImageStorageService playerImageStorageService;
    private final RiotAccountVerifyService riotAccountVerifyService;
    private final MemberDeleteService memberDeleteService;
    private final LivePlayerRatingRepository livePlayerRatingRepository;
    private final LeagueMatchRepository leagueMatchRepository;
    private final MemberFavoritePlayerRepository memberFavoritePlayerRepository;
    private final MemberDeviceRepository memberDeviceRepository;
    private final MemberTeamNotificationSubscriptionRepository teamSubscriptionRepository;
    private final MemberMatchSubscriptionRepository matchSubscriptionRepository;
    private final AdminStatsService adminStatsService;
    private final NoticeService noticeService;
    private final NoticeImageStorageService noticeImageStorageService;
    private final PlayerSoloRankCheerRepository cheerRepository;
    private final PlayerRiotAccountRepository playerRiotAccountRepository;

    @GetMapping("/members")
    public Page<MemberRow> members(@RequestParam(required = false) String q, Pageable pageable) {
        return memberRepository.searchForBackoffice(blankToNull(q), sanitizeMemberSort(pageable))
                .map(m -> new MemberRow(m.getId(), m.getName() + "#" + m.getTag(), m.getEmail(),
                        m.getFavoriteLeagueName(), m.getCreatedAt(),
                        m.getFavoritePlayerCount(), m.getFavoriteTeamCount()));
    }

    // 회원 목록 native 쿼리는 정렬 프로퍼티를 SELECT 별칭 그대로 ORDER BY 에 붙인다.
    // 목록에 없는 값이 오면 Unknown column 으로 500 이 나므로 화이트리스트 밖은 버린다.
    private static final Set<String> MEMBER_SORT_KEYS =
            Set.of("id", "name", "email", "createdAt", "favoritePlayerCount", "favoriteTeamCount");

    static Pageable sanitizeMemberSort(Pageable pageable) {
        Sort sort = Sort.by(pageable.getSort().stream()
                .filter(order -> MEMBER_SORT_KEYS.contains(order.getProperty()))
                .toList());
        return PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), sort);
    }

    /**
     * 회원 상세 — 구독(선수·팀)·작성 리뷰까지 한 번에. 목록 행 클릭으로 진입한다.
     * 쿼리 6방(회원 + 선수구독 + 팀구독 + 리뷰 + 기기 수 + 선수별 응원) + 리뷰 경기 정보 배치 조회 1방.
     */
    @GetMapping("/members/{id}")
    public MemberDetail member(@PathVariable Long id) {
        var member = memberRepository.findWithFavoriteTeamById(id)
                .orElseThrow(() -> new NoSuchElementException("회원을 찾을 수 없습니다: " + id));

        List<SubscribedPlayerRow> players = memberFavoritePlayerRepository
                .findWithPlayerAndTeamByMember_IdOrderByCreatedAtDesc(id).stream()
                .map(favorite -> {
                    Player player = favorite.getPlayer();
                    var team = player.getCurrentTeam();
                    return new SubscribedPlayerRow(player.getId(), player.getName(), player.getImageUrl(),
                            team != null ? team.getName() : null, player.getRole(), favorite.getCreatedAt());
                })
                .toList();

        List<SubscribedTeamRow> teams = teamSubscriptionRepository.findByMember_IdOrderByCreatedAtDesc(id).stream()
                .map(subscription -> {
                    var team = subscription.getTeam();
                    return new SubscribedTeamRow(team.getId(), team.getName(), team.getCode(),
                            team.getImageUrl(), subscription.getCreatedAt());
                })
                .toList();

        // ponytail: 리뷰 최근 100건 캡(현재 최다 작성자도 두 자릿수). 넘치면 별도 엔드포인트로 분리.
        List<LivePlayerRating> ratings = livePlayerRatingRepository
                .findByMember_IdOrderByCreatedAtDesc(id, PageRequest.of(0, 100)).getContent();
        Map<String, LeagueMatch> matches = findMatchesOf(ratings);
        List<RatingRow> comments = ratings.stream()
                .map(r -> RatingRow.from(r, matches.get(r.getMatchId()), member.getNickname()))
                .toList();

        var favoriteTeam = member.getFavoriteTeam();
        return new MemberDetail(member.getId(), member.getNickname(), member.getEmail(),
                member.getFavoriteLeagueName(), favoriteTeam != null ? favoriteTeam.getName() : null,
                memberDeviceRepository.countByMember_IdAndActiveTrue(id), member.getCreatedAt(),
                players, teams, comments,
                // 응원한 선수는 많아야 십여 명이라 캡이 사실상 안 걸린다.
                cheerRepository.players(null, id, PageRequest.of(0, 100)).getContent());
    }

    @GetMapping("/players")
    public Page<PlayerRow> players(@RequestParam(required = false) String q,
                                   @RequestParam(required = false) String league,
                                   Pageable pageable) {
        // 리그 유무로 쿼리 분리 — "(:league IS NULL OR EXISTS)" 단일 쿼리는 semijoin이 막혀 1.7초/쿼리.
        String leagueParam = blankToNull(league);
        Page<com.toy.nar.domain.participant.entity.Player> page = (leagueParam == null)
                ? playerRepository.searchForBackoffice(blankToNull(q), pageable)
                : playerRepository.searchForBackofficeInLeague(blankToNull(q), leagueParam, pageable);
        Map<Long, List<RiotAccountRow>> accounts = trackedAccounts(page.map(Player::getId).getContent());
        return page.map(p -> PlayerRow.from(p, accounts.getOrDefault(p.getId(), List.of())));
    }

    @GetMapping("/teams")
    public Page<TeamRow> teams(@RequestParam(required = false) String q,
                               @RequestParam(required = false) String league,
                               Pageable pageable) {
        String leagueParam = blankToNull(league);
        Page<com.toy.nar.domain.participant.entity.Team> page = (leagueParam == null)
                ? teamRepository.searchForBackoffice(blankToNull(q), pageable)
                : teamRepository.searchForBackofficeInLeague(blankToNull(q), leagueParam, pageable);
        return page.map(t -> new TeamRow(t.getId(), t.getName(), t.getCode()));
    }

    // 리그 필터 옵션. 실제 데이터에 존재하는 리그명(전 시즌) distinct.
    @GetMapping("/leagues")
    public List<String> leagues() {
        return leagueRepository.findAllDistinctLeagueNames();
    }

    // 구독 탭 — 구독 가능한 선수 목록(구독자 수 desc). q로 선수명 검색.
    // 정렬은 쿼리에 고정(인기순)이라 클라이언트 sort는 무시(page/size만 사용).
    @GetMapping("/subscriptions/players")
    public Page<SubscribablePlayerRow> subscribablePlayers(@RequestParam(required = false) String q,
                                                           Pageable pageable) {
        Pageable pageOnly = PageRequest.of(pageable.getPageNumber(), pageable.getPageSize());
        return playerRepository.findSubscribablePlayers(blankToNull(q), LckTeamCatalog.TEAM_CODES, pageOnly)
                .map(v -> new SubscribablePlayerRow(v.getPlayerId(), v.getPlayerName(), v.getImageUrl(),
                        v.getRole(), v.getTeamId(), v.getTeamName(), v.getRiotId(), v.getPlatform(),
                        v.getSubscriberCount()));
    }

    // 구독 탭 — 특정 선수를 구독한 회원 목록(최근순).
    @GetMapping("/subscriptions/players/{playerId}/subscribers")
    public Page<SubscriberRow> playerSubscribers(@PathVariable Long playerId, Pageable pageable) {
        return memberFavoritePlayerRepository.findSubscribersByPlayerId(playerId, pageable)
                .map(v -> new SubscriberRow(v.getMemberId(), v.getName() + "#" + v.getTag(),
                        v.getEmail(), v.getSubscribedAt()));
    }

    // 구독 탭 — 구독 가능한 팀 목록(LCK 카탈로그, 구독자 수 desc). q로 팀명·코드 검색.
    // 정렬은 쿼리에 고정(인기순)이라 클라이언트 sort는 무시(page/size만 사용).
    @GetMapping("/subscriptions/teams")
    public Page<SubscribableTeamRow> subscribableTeams(@RequestParam(required = false) String q,
                                                       Pageable pageable) {
        Pageable pageOnly = PageRequest.of(pageable.getPageNumber(), pageable.getPageSize());
        return teamRepository.findSubscribableTeams(LckTeamCatalog.TEAM_CODES, blankToNull(q), pageOnly)
                .map(v -> new SubscribableTeamRow(v.getTeamId(), v.getTeamName(), v.getTeamCode(),
                        v.getImageUrl(), v.getSubscriberCount()));
    }

    // 구독 탭 — 특정 팀을 구독한 회원 목록(최근순) + 알림 토글 상태.
    // field(memberId|nickname|email)+q 로 검색. field 없이 q만 오면 닉네임 기준.
    @GetMapping("/subscriptions/teams/{teamId}/subscribers")
    public Page<SubscriberWithTogglesRow> teamSubscribers(@PathVariable Long teamId,
                                                   @RequestParam(required = false) String field,
                                                   @RequestParam(required = false) String q,
                                                   Pageable pageable) {
        String fieldParam = blankToNull(field);
        return teamSubscriptionRepository.findSubscribersByTeamId(
                        teamId, fieldParam == null ? "nickname" : fieldParam, blankToNull(q), pageable)
                .map(v -> new SubscriberWithTogglesRow(v.getMemberId(), v.getName() + "#" + v.getTag(),
                        v.getEmail(), v.getSubscribedAt(), v.getSetStartEnabled(),
                        v.getSetEndEnabled(), v.getLiveEventEnabled()));
    }

    // 구독 탭 — 구독자가 있는 경기 목록(구독자 수 desc). q로 경기명·팀명 검색, state로 진행 상태 필터.
    // 정렬은 쿼리에 고정(인기순)이라 클라이언트 sort는 무시(page/size만 사용).
    @GetMapping("/subscriptions/matches")
    public Page<SubscribedMatchRow> subscribedMatches(@RequestParam(required = false) String q,
                                                      @RequestParam(required = false) String state,
                                                      Pageable pageable) {
        Pageable pageOnly = PageRequest.of(pageable.getPageNumber(), pageable.getPageSize());
        return matchSubscriptionRepository.findSubscribedMatches(blankToNull(q), blankToNull(state), pageOnly)
                .map(v -> new SubscribedMatchRow(v.getMatchId(), v.getLeagueName(), v.getMatchTitle(),
                        v.getBlueTeamName(), v.getRedTeamName(), v.getState(), toKst(v.getMatchDate()),
                        v.getSubscriberCount()));
    }

    // 구독 탭 — 특정 경기를 구독한 회원 목록(최근순) + 알림 토글 상태. 팀 구독과 동일한 검색 규약.
    @GetMapping("/subscriptions/matches/{matchId}/subscribers")
    public Page<SubscriberWithTogglesRow> matchSubscribers(@PathVariable String matchId,
                                                           @RequestParam(required = false) String field,
                                                           @RequestParam(required = false) String q,
                                                           Pageable pageable) {
        String fieldParam = blankToNull(field);
        return matchSubscriptionRepository.findSubscribersByMatchId(
                        matchId, fieldParam == null ? "nickname" : fieldParam, blankToNull(q), pageable)
                .map(v -> new SubscriberWithTogglesRow(v.getMemberId(), v.getName() + "#" + v.getTag(),
                        v.getEmail(), v.getSubscribedAt(), v.getSetStartEnabled(),
                        v.getSetEndEnabled(), v.getLiveEventEnabled()));
    }

    // league_match 는 UTC 로 저장 → 응답은 모바일과 동일하게 KST.
    private static LocalDateTime toKst(LocalDateTime utc) {
        return utc == null ? null
                : utc.atZone(ZoneOffset.UTC).withZoneSameInstant(ZoneId.of("Asia/Seoul")).toLocalDateTime();
    }

    // 빈 문자열/공백은 null 로 정규화 → 검색 쿼리의 ":q IS NULL" 분기가 전체 조회로 동작.
    private static String blankToNull(String q) {
        return (q == null || q.isBlank()) ? null : q.trim();
    }

    // 회원이 모바일에서 작성한 선수 리뷰(별점 + 한줄평). 부적절한 한줄평 삭제용.
    // 경기 정보(리그·팀·일시)는 rating.matchId = league_match.id 로 페이지 단위 배치 조회해 붙인다.
    // field(player|member|comment|all)+q 로 검색. field 없이 q만 오면 전체 대상(all).
    @GetMapping("/ratings")
    public Page<RatingRow> ratings(@RequestParam(required = false) String q,
                                   @RequestParam(required = false) String field,
                                   @RequestParam(required = false) Integer rating,
                                   Pageable pageable) {
        String fieldParam = blankToNull(field);
        Page<LivePlayerRating> page = livePlayerRatingRepository.searchForBackoffice(
                blankToNull(q), fieldParam == null ? "all" : fieldParam, rating, pageable);
        Map<String, LeagueMatch> matches = findMatchesOf(page.getContent());
        return page.map(r -> RatingRow.from(r, matches.get(r.getMatchId())));
    }

    // 리뷰 목록에 붙일 경기 정보를 matchId 로 배치 조회한다(행마다 조회하면 N+1).
    private Map<String, LeagueMatch> findMatchesOf(List<LivePlayerRating> ratings) {
        Set<String> matchIds = ratings.stream()
                .map(LivePlayerRating::getMatchId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        return leagueMatchRepository.findAllById(matchIds).stream()
                .collect(Collectors.toMap(LeagueMatch::getId, m -> m));
    }

    @DeleteMapping("/ratings/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteRating(@PathVariable Long id) {
        if (!livePlayerRatingRepository.existsById(id)) {
            throw new NoSuchElementException("리뷰를 찾을 수 없습니다: " + id);
        }
        livePlayerRatingRepository.deleteById(id);
    }

    /**
     * 대시보드 시계열 — 가입·구독을 1시간 버킷으로. 값 0인 시간대는 행이 없다.
     * 일별 화면은 프론트가 시간 버킷을 합쳐 그리고, 24시간 롤링 뷰는 마지막 이틀 버킷으로 만든다.
     */
    @GetMapping("/stats/series")
    public StatsSeriesResponse statsSeries(@RequestParam(defaultValue = "30") int days) {
        return adminStatsService.series(days);
    }

    /** 알림 발송량만 분리 — 35만 행 집계라 혼자 느리다. 나머지 카드가 먼저 그려지게 한다. */
    @GetMapping("/stats/notifications")
    public StatsNotificationsResponse statsNotifications(@RequestParam(defaultValue = "30") int days) {
        return adminStatsService.notifications(days);
    }

    /** 대시보드 퍼널·분포 — 기간과 무관한 값이라 시계열과 분리. */
    @GetMapping("/stats/overview")
    public StatsOverviewResponse statsOverview() {
        return adminStatsService.overview();
    }

    @GetMapping("/cron-jobs")
    public List<CronJob> cronJobs() {
        return CRON_CATALOG;
    }

    @GetMapping("/league-configs")
    public List<LeagueConfigRow> leagueConfigs() {
        return leagueConfigService.findAll().stream().map(LeagueConfigRow::from).toList();
    }

    @PutMapping("/league-configs/{leagueName}")
    public LeagueConfigRow updateLeagueConfig(@PathVariable String leagueName,
                                              @RequestBody LeagueConfigUpdateRequest request) {
        return LeagueConfigRow.from(leagueConfigService.update(
                leagueName, request.liveEnabled(), request.notificationEnabled(), request.syncEnabled()));
    }

    // ── 공지사항 ─────────────────────────────────────────────────────
    // 앱 노출은 MobileNoticeController(/api/notices) — 여기는 임시저장 포함 관리 전용.

    @GetMapping("/notices")
    public Page<NoticeRow> notices(Pageable pageable) {
        return noticeService.adminPage(pageable).map(NoticeRow::from);
    }

    @GetMapping("/notices/{id}")
    public NoticeRow notice(@PathVariable Long id) {
        return NoticeRow.from(noticeService.findById(id));
    }

    @PostMapping("/notices")
    @ResponseStatus(HttpStatus.CREATED)
    public NoticeRow createNotice(@RequestBody NoticeSaveRequest request) {
        return NoticeRow.from(noticeService.create(
                request.title(), request.content(), request.pinned(),
                request.promoteUntil(), request.published(), request.slug(), request.actionUrl(),
                request.sendPush()));
    }

    @PutMapping("/notices/{id}")
    public NoticeRow updateNotice(@PathVariable Long id, @RequestBody NoticeSaveRequest request) {
        return NoticeRow.from(noticeService.update(
                id, request.title(), request.content(), request.pinned(),
                request.promoteUntil(), request.published(), request.actionUrl(), request.sendPush()));
    }

    @DeleteMapping("/notices/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteNotice(@PathVariable Long id) {
        noticeService.delete(id);
    }

    // 공지 본문 이미지 업로드. 에디터가 붙여넣기/드롭 시 호출하고 반환 URL 을 마크다운에 삽입.
    @PostMapping("/notices/images")
    public Map<String, String> uploadNoticeImage(@RequestParam("file") MultipartFile file) {
        return Map.of("url", noticeImageStorageService.upload(file));
    }

    // 선수 수정(이미지 = 수동 잠금 동반, 소속팀 변경·해제, 솔랭 계정 수동 잠금).
    @PutMapping("/players/{id}")
    public PlayerRow updatePlayer(@PathVariable Long id, @RequestBody PlayerUpdateRequest request) {
        return playerRow(playerAdminService.update(
                id, request.imageUrl(), request.unlockImage(), request.currentTeamId(),
                request.clearCurrentTeam(), request.unlockGameAccounts(), request.gameAccounts()));
    }

    // 선수 이미지 업로드(배포 불필요). 파일은 컨테이너 밖 디렉토리에 저장하고 DB엔 경로만 남긴다.
    @PostMapping("/players/{id}/image")
    public PlayerRow uploadPlayerImage(@PathVariable Long id, @RequestParam("file") MultipartFile file) {
        return playerRow(playerImageStorageService.upload(id, file));
    }

    // 계정 넣기 전 검증(저장 없음). 팀원이 riotId·지역을 확정하기 전에 실제 계정·레벨·티어를 확인한다.
    @GetMapping("/riot-accounts/verify")
    public RiotAccountVerification verifyRiotAccount(@RequestParam String riotId,
                                                     @RequestParam(required = false) String region) {
        return riotAccountVerifyService.verify(riotId, region);
    }

    // 솔랭 전용 선수 등록(은퇴/비현역). LCK 출전 이력 없이 이름+riotId로 생성.
    @PostMapping("/players/solo-rank")
    @ResponseStatus(HttpStatus.CREATED)
    public PlayerRow createSoloRankPlayer(@RequestBody SoloRankPlayerCreateRequest request) {
        return playerRow(playerAdminService.createSoloRankPlayer(
                request.name(), request.imageUrl(), request.riotId(), request.region()));
    }

    // 기존 선수(비-LCK 포함)에 솔랭 계정 부착/교체. 해외 이적 선수 KR→EUW 교체도 이 경로.
    @PostMapping("/players/{id}/solo-rank-account")
    public PlayerRow attachSoloRankAccount(@PathVariable Long id, @RequestBody SoloRankAccountRequest request) {
        return playerRow(playerAdminService.attachSoloRankAccount(
                id, request.riotId(), request.region(), request.imageUrl()));
    }

    // 기간 한정 보조 계정 추가(월즈 부트캠프 NA1 계정 등). 주계정은 그대로 두고 라이브 폴링만 함께 돈다.
    // 같은 계정을 다시 넣으면 다시 켠다. 기간이 끝나면 player_riot_account.enabled = false 로 끈다.
    @PostMapping("/players/{id}/extra-riot-accounts")
    public RiotAccountRow addExtraRiotAccount(@PathVariable Long id, @RequestBody ExtraRiotAccountRequest request) {
        return RiotAccountRow.from(playerAdminService.addExtraRiotAccount(id, request.riotId(), request.region()));
    }

    @DeleteMapping("/members/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteMember(@PathVariable Long id) {
        memberDeleteService.delete(id);
    }

    // 선수/팀은 경기 기록(game_participants) FK가 걸리면 삭제 불가 → DataIntegrityViolation → 409.
    @DeleteMapping("/players/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deletePlayer(@PathVariable Long id) {
        if (!playerRepository.existsById(id)) {
            throw new NoSuchElementException("선수를 찾을 수 없습니다: " + id);
        }
        playerRepository.deleteById(id);
    }

    @DeleteMapping("/teams/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteTeam(@PathVariable Long id) {
        if (!teamRepository.existsById(id)) {
            throw new NoSuchElementException("팀을 찾을 수 없습니다: " + id);
        }
        teamRepository.deleteById(id);
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    @ResponseStatus(HttpStatus.CONFLICT)
    public Map<String, String> onConflict() {
        return Map.of("message", "경기 기록 등 연관 데이터가 있어 삭제할 수 없습니다");
    }

    @ExceptionHandler(NoSuchElementException.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public Map<String, String> onNotFound(NoSuchElementException e) {
        return Map.of("message", e.getMessage());
    }

    @ExceptionHandler(IllegalStateException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Map<String, String> onBadRequest(IllegalStateException e) {
        return Map.of("message", e.getMessage());
    }

    @ExceptionHandler(IllegalArgumentException.class)
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    public Map<String, String> onInvalidArgument(IllegalArgumentException e) {
        return Map.of("message", e.getMessage());
    }

    // Riot 실검증 실패: 계정 없음(404)은 어드민 입력 오류(400), 그 외(키 미설정/장애)는 502.
    @ExceptionHandler(RiotApiException.class)
    public ResponseEntity<Map<String, String>> onRiotApiError(RiotApiException e) {
        if (e.getStatusCode() == 404) {
            return ResponseEntity.badRequest()
                    .body(Map.of("message", "존재하지 않는 Riot ID입니다. 이름#태그를 확인해 주세요"));
        }
        return ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                .body(Map.of("message", "Riot API 오류로 저장하지 못했습니다. 잠시 후 다시 시도해 주세요"));
    }

    public record MemberRow(Long id, String name, String email, String favoriteLeagueName,
                            LocalDateTime createdAt, long favoritePlayerCount, long favoriteTeamCount) {}

    /** 회원 상세. comments 는 목록(/ratings)과 같은 {@link RatingRow} 라 FE 가 표를 재사용한다. */
    public record MemberDetail(Long id, String name, String email, String favoriteLeagueName,
                               String favoriteTeamName, long deviceCount, LocalDateTime createdAt,
                               List<SubscribedPlayerRow> players, List<SubscribedTeamRow> teams,
                               List<RatingRow> comments, List<CheerPlayerRow> cheers) {}

    /** id = 선수 id (FE 가 구독 탭 선수 상세로 이동한다). */
    public record SubscribedPlayerRow(Long id, String playerName, String imageUrl, String teamName,
                                      String role, LocalDateTime subscribedAt) {}

    /** id = 팀 id (FE 가 구독 탭 팀 상세로 이동한다). */
    public record SubscribedTeamRow(Long id, String teamName, String teamCode, String imageUrl,
                                    LocalDateTime subscribedAt) {}

    // 구독 탭 — 구독 가능 선수 행(구독자 수 포함). id 필드는 FE 데이터그리드 rowKey 용.
    public record SubscribablePlayerRow(Long id, String playerName, String imageUrl, String role,
                                        Long teamId, String teamName, String riotId, String platform,
                                        long subscriberCount) {}

    // 구독 탭 — 구독자 행. id 필드는 FE rowKey 용(memberId).
    public record SubscriberRow(Long id, String nickname, String email, LocalDateTime subscribedAt) {}

    public record SubscribableTeamRow(Long id, String teamName, String teamCode, String imageUrl,
                                      long subscriberCount) {}

    // 팀·경기 구독자 공용 행(알림 토글 3종 포함). id 필드는 FE rowKey 용(memberId).
    public record SubscriberWithTogglesRow(Long id, String nickname, String email, LocalDateTime subscribedAt,
                                    boolean setStartEnabled, boolean setEndEnabled,
                                    boolean liveEventEnabled) {}

    /** id = league_match.id (VARCHAR). matchDate 는 KST 변환 후 값. */
    public record SubscribedMatchRow(String id, String leagueName, String matchTitle,
                                     String blueTeamName, String redTeamName, String state,
                                     LocalDateTime matchDate, long subscriberCount) {}

    /**
     * @param gameAccounts 크롤러가 모은 계정 원문(JSON). 알림엔 첫 KR 계정만 쓰여 나머지는 참고용이다.
     * @param riotAccounts 실제로 추적 중인(켜진) 계정, 주계정 먼저. 백오피스 수정 화면은 이것만 보여 준다.
     */
    public record PlayerRow(Long id, String name, String realName, String role, Integer age,
                            String imageUrl, Long currentTeamId, String currentTeamName, boolean imageLocked,
                            String gameAccounts, boolean gameAccountsLocked, List<RiotAccountRow> riotAccounts) {
        static PlayerRow from(Player p, List<RiotAccountRow> riotAccounts) {
            var team = p.getCurrentTeam();
            return new PlayerRow(p.getId(), p.getName(), p.getRealName(), p.getRole(), p.getAge(),
                    p.getImageUrl(), team != null ? team.getId() : null,
                    team != null ? team.getName() : null, p.isImageLocked(),
                    p.getGameAccounts(), p.isGameAccountsLocked(), riotAccounts);
        }
    }

    private PlayerRow playerRow(Player p) {
        return PlayerRow.from(p, trackedAccounts(List.of(p.getId())).getOrDefault(p.getId(), List.of()));
    }

    // 선수별 켜진 추적 계정(주계정 먼저). 목록은 페이지 단위로 한 번에 읽는다(N+1 방지).
    private Map<Long, List<RiotAccountRow>> trackedAccounts(Collection<Long> playerIds) {
        if (playerIds.isEmpty()) {
            return Map.of();
        }
        return groupTracked(playerRiotAccountRepository.findByPlayerIdIn(playerIds));
    }

    static Map<Long, List<RiotAccountRow>> groupTracked(List<PlayerRiotAccount> accounts) {
        return accounts.stream()
                .filter(PlayerRiotAccount::isEnabled)
                .sorted(Comparator.comparing(PlayerRiotAccount::isPrimaryAccount).reversed()
                        .thenComparing(PlayerRiotAccount::getId))
                .map(RiotAccountRow::from)
                .collect(Collectors.groupingBy(RiotAccountRow::playerId, LinkedHashMap::new, Collectors.toList()));
    }

    public record GameAccountEntry(String region, String riotId, String tier) {}

    // clearCurrentTeam=true 면 소속 해제(FA·은퇴·코치 전향). currentTeamId 와 함께 보내면 400.
    public record PlayerUpdateRequest(String imageUrl, Boolean unlockImage, Long currentTeamId,
                                      Boolean clearCurrentTeam, Boolean unlockGameAccounts,
                                      List<GameAccountEntry> gameAccounts) {}

    // region 미지정 시 KR. 해외 선수는 EUW/NA 등 지정(또는 EUW1/NA1 플랫폼 값).
    public record SoloRankPlayerCreateRequest(String name, String imageUrl, String riotId, String region) {}

    // 기존 선수 id에 솔랭 계정 부착. region 미지정 시 KR. imageUrl 있으면 함께 세팅.
    public record SoloRankAccountRequest(String riotId, String region, String imageUrl) {}

    // region 미지정 시 KR. 월즈 부트캠프 계정은 NA(또는 NA1).
    public record ExtraRiotAccountRequest(String riotId, String region) {}

    public record RiotAccountRow(Long id, Long playerId, String riotId, String platform,
                                 boolean primaryAccount, boolean enabled) {
        static RiotAccountRow from(PlayerRiotAccount a) {
            return new RiotAccountRow(a.getId(), a.getPlayer().getId(), a.currentRiotId(), a.getPlatform(),
                    a.isPrimaryAccount(), a.isEnabled());
        }
    }

    public record TeamRow(Long id, String name, String code) {}

    /**
     * @param matchDate 경기 일시. league_match 는 UTC 로 저장하므로 모바일 응답과 동일하게 KST 로 변환해 내린다.
     *                  매치 정보를 못 찾으면(동기화 전/삭제) 경기 관련 필드는 null.
     */
    public record RatingRow(Long id, String matchId, String leagueName, String matchTitle,
                            String blueTeamCode, String redTeamCode, LocalDateTime matchDate,
                            String playerName, String championName, String role,
                            String memberNickname, Integer rating, String comment,
                            LocalDateTime createdAt) {
        static RatingRow from(LivePlayerRating r, LeagueMatch match) {
            return from(r, match, r.getMember().getNickname());
        }

        // 회원 상세처럼 닉네임을 이미 아는 경로용 — r.getMember() 는 지연 로딩이라 건드리지 않는다.
        static RatingRow from(LivePlayerRating r, LeagueMatch match, String memberNickname) {
            return new RatingRow(r.getId(), r.getMatchId(),
                    match != null ? match.getLeagueName() : null,
                    match != null ? match.getMatchTitle() : null,
                    match != null ? match.getBlueTeamCode() : null,
                    match != null ? match.getRedTeamCode() : null,
                    match != null ? toKst(match.getMatchDate()) : null,
                    r.getPlayerName(), r.getChampionName(), r.getRole(),
                    memberNickname, r.getRating(), r.getComment(),
                    r.getCreatedAt());
        }
    }

    public record LeagueConfigRow(String leagueName, boolean liveEnabled,
                                  boolean notificationEnabled, boolean syncEnabled) {
        static LeagueConfigRow from(LeagueConfig config) {
            return new LeagueConfigRow(config.getLeagueName(), config.isLiveEnabled(),
                    config.isNotificationEnabled(), config.isSyncEnabled());
        }
    }

    public record LeagueConfigUpdateRequest(boolean liveEnabled, boolean notificationEnabled,
                                            boolean syncEnabled) {}

    /**
     * @param type        CRON(달력 기준) | INTERVAL(간격 기준)
     * @param schedule    사람이 읽는 주기 (예: "매일 09:00", "60초마다")
     * @param expression  원본 표기 (cron 식 또는 fixedDelay/fixedRate)
     */
    public record CronJob(String name, String type, String schedule, String expression, String description) {}

    // ponytail: @Scheduled 작업 정적 카탈로그. 16개라 잘 안 바뀜.
    /** 공지 행. promoteUntil/publishedAt 은 FE 가 날짜만 잘라 표시한다. */
    public record NoticeRow(Long id, String title, String content, boolean pinned,
                            LocalDateTime promoteUntil, LocalDateTime publishedAt,
                            LocalDateTime createdAt, long viewCount, String slug, String actionUrl,
                            LocalDateTime pushSentAt) {
        static NoticeRow from(Notice n) {
            return new NoticeRow(n.getId(), n.getTitle(), n.getContent(), n.isPinned(),
                    n.getPromoteUntil(), n.getPublishedAt(), n.getCreatedAt(), n.getViewCount(),
                    n.getSlug(), n.getActionUrl(), n.getPushSentAt());
        }
    }

    /**
     * 공지 저장 요청. published=false 는 임시저장, promoteUntil 은 배너 노출 종료일(null = 배너 없음).
     * slug 는 생성 때만 쓴다(앱 전용 페이지 식별자, 수정 요청의 slug 는 무시). actionUrl 은 수정에서
     * null = 유지, 빈 문자열 = 버튼 제거. sendPush 는 임시저장 공지를 게시하는 수정 요청에서만 쓰고,
     * 안 보내면 false(푸시 없음)다.
     */
    public record NoticeSaveRequest(String title, String content, boolean pinned,
                                    LocalDate promoteUntil, boolean published,
                                    String slug, String actionUrl, boolean sendPush) {}

    // 실행 성공/실패 이력까지 필요해지면 SchedulerAlertService 저장소 연결, 존재/스케줄 자동추적이 필요하면 ScheduledTaskHolder 도입.
    private static final List<CronJob> CRON_CATALOG = List.of(
            new CronJob("sendDailySummary", "CRON", "매일 09:00", "0 0 9 * * * (KST)", "전일 스케줄러 작업 통계 일일 요약 전송"),
            new CronJob("pollRankedSoloPlayers", "INTERVAL", "60초마다", "fixedDelay 60s", "Riot API 랭크 솔로 추적 선수 모니터링"),
            new CronJob("syncAllLeagues", "CRON", "6시간마다", "0 0 */6 * * *", "전체 리그 경기 데이터 동기화"),
            new CronJob("syncTeamMetadataDaily", "CRON", "매일 04:15", "0 15 4 * * *", "팀 메타데이터 일일 동기화"),
            new CronJob("reconcile", "INTERVAL", "60초마다", "fixedDelay 60s", "라이브/배치 게임 데이터 재조정"),
            new CronJob("discoverLiveGames", "INTERVAL", "60초마다", "fixedDelay 60s", "진행 중 라이브 게임 발견"),
            new CronJob("pollLiveGames", "INTERVAL", "5초마다", "fixedDelay 5s", "라이브 게임 상태 폴링"),
            new CronJob("scheduleRecentCommentsSync", "CRON", "매시 정각", "0 0 * * * *", "유튜브 최근 24h 영상 댓글 동기화"),
            new CronJob("scheduleRecentThreeHoursVideosStatsSync", "CRON", "10분마다", "0 0/10 * * * *", "유튜브 최근 3h 영상 통계 갱신"),
            new CronJob("scheduleRecentDayVideosStatsSync", "CRON", "매시 정각", "0 0 * * * *", "유튜브 최근 24h 영상 통계 갱신"),
            new CronJob("scheduleLastWeekVideosSync", "CRON", "매일 03:00", "0 0 3 * * * (KST)", "유튜브 주간 영상/통계 동기화"),
            new CronJob("syncCommunityData", "CRON", "10분마다", "0 0/10 * * * *", "커뮤니티/뉴스 데이터 동기화"),
            new CronJob("cleanupOldData", "CRON", "매일 04:00", "0 0 4 * * *", "7일 지난 커뮤니티 게시글 삭제"),
            new CronJob("refreshSubscription", "CRON", "매일 04:00", "0 0 4 * * *", "유튜브 PubSub 구독 갱신"),
            new CronJob("scheduledSyncFromGoogleDrive", "CRON", "매일 04:30/10:30/16:30/22:30", "0 30 4,10,16,22 * * ? (KST)", "Google Drive CSV 경기 데이터 동기화"),
            new CronJob("checkUserCountAndNotify", "INTERVAL", "60초마다", "fixedRate 60s", "실시간 접속자 수 모니터링")
    );
}
