package com.toy.nar.domain.member.entity;

import com.toy.nar.domain.participant.entity.Team;
import com.toy.nar.domain.participant.entity.Player;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.ColumnDefault;
import org.hibernate.annotations.DynamicUpdate;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.time.LocalDateTime;
import java.time.LocalTime;

// 바뀐 칸만 UPDATE 한다. 전 칸을 쓰면 겹친 설정 저장(전체 끄기·일시 정지·잠자기)이 서로를 옛 값으로 되돌린다.
@DynamicUpdate
@Entity
@Table(name = "member")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Member {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 50)
    private String name;

    @Column(nullable = false, length = 10)
    private String tag;

    @Column
    private String email;

    @Column(name = "favorite_league_name", length = 50)
    private String favoriteLeagueName;

    @Column(name = "profile_image_url", length = 500)
    private String profileImageUrl;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "favorite_team_id")
    private Team favoriteTeam;

    @OneToMany(mappedBy = "member", cascade = CascadeType.ALL, orphanRemoval = true)
    private List<MemberFavoritePlayer> favoritePlayers = new ArrayList<>();

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private MemberRole role = MemberRole.USER;

    @Column(name = "onboarded_at")
    private LocalDateTime onboardedAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "quiet_hours_enabled", nullable = false)
    private boolean quietHoursEnabled;

    // 응원팀을 "바꾼" 시각. 최초 선택은 변경이 아니라 안 찍는다(NULL = 쿨다운 없음).
    // 팀 게시판 쓰기 30일 쿨다운(D-1) 판정에만 쓴다.
    @Column(name = "favorite_team_changed_at")
    private LocalDateTime favoriteTeamChangedAt;

    @Column(name = "quiet_start_time", nullable = false)
    private LocalTime quietStartTime = LocalTime.of(1, 0);

    @Column(name = "quiet_end_time", nullable = false)
    private LocalTime quietEndTime = LocalTime.of(8, 0);

    /** 전체 푸시 on/off. 꺼도 알림함에는 쌓인다. */
    @ColumnDefault("true")
    @Column(name = "push_enabled", nullable = false)
    private boolean pushEnabled = true;

    /** 알림 일시 정지 종료 시각(KST). NULL 이거나 지난 시각이면 정지 중이 아니다. */
    @Column(name = "push_paused_until")
    private LocalDateTime pushPausedUntil;

    /** 스포일러 방지: 앱 화면의 스코어·승패. 가리는 건 앱이고, 서버는 알림함 문구만 바꾼다. */
    @ColumnDefault("false")
    @Column(name = "in_app_result_hidden", nullable = false)
    private boolean inAppResultHidden;

    /** 스포일러 방지: 스코어·승패를 뺀 경기 푸시를 받는다(솔랭은 그대로). 알림 자체는 그대로 온다. */
    @ColumnDefault("false")
    @Column(name = "push_score_hidden", nullable = false)
    private boolean pushScoreHidden;

    /** 스포일러 방지: 위젯·실시간 현황. 가리는 건 앱이다. */
    @ColumnDefault("false")
    @Column(name = "widget_score_hidden", nullable = false)
    private boolean widgetScoreHidden;

    @Builder
    public Member(String name, String tag, String email) {
        this.name = name;
        this.tag = tag;
        this.email = email;
        this.createdAt = LocalDateTime.now();
    }

    /** 표시용 닉네임. 이름과 태그를 {@code 이름#태그} 형태로 합성한다. */
    public String getNickname() {
        return name + "#" + tag;
    }

    public void completeOnboarding(String favoriteLeagueName, Team favoriteTeam, Collection<Player> favoritePlayers) {
        this.favoriteLeagueName = favoriteLeagueName;
        stampFavoriteTeamChange(favoriteTeam);
        this.favoriteTeam = favoriteTeam;
        replaceFavoritePlayers(favoritePlayers);
        this.onboardedAt = LocalDateTime.now();
    }

    /** 응원팀이 실제로 바뀔 때만 변경 시각을 찍는다. 최초 선택·같은 팀 재선택은 변경이 아니다. */
    private void stampFavoriteTeamChange(Team newTeam) {
        Long currentId = this.favoriteTeam == null ? null : this.favoriteTeam.getId();
        Long newId = newTeam == null ? null : newTeam.getId();
        if (currentId != null && !currentId.equals(newId)) {
            this.favoriteTeamChangedAt = LocalDateTime.now();
        }
    }

    /**
     * 즐겨찾기 선수를 목표 집합으로 맞춘다. 이미 있는 항목은 남기고 빠진 것만 지우고 새것만 넣는다.
     *
     * <p>예전엔 전부 clear 한 뒤 다시 add 했다. 그러면 같은 선수를 유지하는 재온보딩에서
     * Hibernate 가 컬렉션 삭제보다 INSERT 를 먼저 flush 해
     * {@code Duplicate entry '<member>-<player>' for key 'uq_member_favorite_player'} 로 500 이 났다
     * (실측 2026-07-29 23:27:55, POST /api/auth/onboarding). 유니크 제약이 있는 컬렉션에서
     * clear-then-add 는 쓸 수 없다.</p>
     */
    private void replaceFavoritePlayers(Collection<Player> players) {
        List<Player> desired = players == null
                ? List.of()
                : players.stream().filter(player -> player != null && player.getId() != null).distinct().toList();

        Set<Long> desiredIds = desired.stream().map(Player::getId).collect(Collectors.toSet());
        this.favoritePlayers.removeIf(favorite -> !desiredIds.contains(favorite.getPlayer().getId()));

        Set<Long> keptIds = this.favoritePlayers.stream()
                .map(favorite -> favorite.getPlayer().getId())
                .collect(Collectors.toSet());
        desired.stream()
                .filter(player -> !keptIds.contains(player.getId()))
                .map(player -> MemberFavoritePlayer.builder()
                        .member(this)
                        .player(player)
                        .build())
                .forEach(this.favoritePlayers::add);
    }

    public void updateProfile(String name, String tag, Team favoriteTeam, String profileImageUrl) {
        this.name = name;
        this.tag = tag;
        stampFavoriteTeamChange(favoriteTeam);
        this.favoriteTeam = favoriteTeam;
        this.profileImageUrl = profileImageUrl;
    }

    public boolean isOnboarded() {
        return this.onboardedAt != null;
    }

    /** 알림 잠자기 설정을 갱신한다. 값 검증은 서비스에서 끝낸 뒤 호출한다. */
    public void updateQuietHours(boolean enabled, LocalTime startTime, LocalTime endTime) {
        this.quietHoursEnabled = enabled;
        this.quietStartTime = startTime;
        this.quietEndTime = endTime;
    }

    public void updatePushEnabled(boolean enabled) {
        this.pushEnabled = enabled;
    }

    /** 알림을 [until](KST)까지 멈춘다. null 이면 해제다. */
    public void pausePushUntil(LocalDateTime until) {
        this.pushPausedUntil = until;
    }

    public void updateSpoilerSettings(boolean inAppResultHidden, boolean pushScoreHidden, boolean widgetScoreHidden) {
        this.inAppResultHidden = inAppResultHidden;
        this.pushScoreHidden = pushScoreHidden;
        this.widgetScoreHidden = widgetScoreHidden;
    }
}
