-- 선수 페이지 · 팬 위키 (warding-docs features/player-page/spec.md, 2026-11-28 결정).
-- 전부 새 테이블 + players 컬럼 추가라 후방호환이다.

-- 기본 정보 중 지금 없는 두 칸. 정보 수정 신청을 승인하면 채워진다.
-- profile_locked: 본명·생년월일 신청을 승인하면 켠다. 켜지면 매일 프로필 크롤러가 real_name·birth_date·age 를 덮어쓰지 않는다.
ALTER TABLE players
    ADD COLUMN nationality    VARCHAR(50)  NULL,
    ADD COLUMN birthplace     VARCHAR(100) NULL,
    ADD COLUMN profile_locked BOOLEAN      NOT NULL DEFAULT FALSE;

-- 선수당 위키 현재본 1행. content 는 섹션·문단 JSON(PlayerWikiContent).
-- version 은 낙관적 락 — 저장은 baseVersion 이 같을 때만 성공한다(동시 편집 409).
CREATE TABLE player_wiki (
    player_id  BIGINT      NOT NULL PRIMARY KEY,
    content    MEDIUMTEXT  NOT NULL,
    version    INT         NOT NULL,
    updated_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    CONSTRAINT fk_player_wiki_player FOREIGN KEY (player_id) REFERENCES players (player_id) ON DELETE CASCADE
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

-- 저장 1번 = 1행. content 는 저장 직후 전체 스냅샷(이력 상세의 before 는 직전 행 content).
-- member_id NULL = 운영 조치(삭제 승인·신고 되돌림). 탈퇴해도 이력은 남긴다(SET NULL).
-- kind: EDIT / DELETE_APPROVED / DELETE_REJECTED / REVERT
-- status: VISIBLE / REVERTED(신고 확정으로 되돌려짐)
CREATE TABLE player_wiki_revision (
    id              BIGINT AUTO_INCREMENT PRIMARY KEY,
    player_id       BIGINT       NOT NULL,
    member_id       BIGINT       NULL,
    version         INT          NOT NULL,
    kind            VARCHAR(20)  NOT NULL,
    summary         VARCHAR(100) NULL,
    section_titles  VARCHAR(300) NULL,
    added_chars     INT          NOT NULL DEFAULT 0,
    removed_chars   INT          NOT NULL DEFAULT 0,
    pending_deletes INT          NOT NULL DEFAULT 0,
    status          VARCHAR(20)  NOT NULL DEFAULT 'VISIBLE',
    content         MEDIUMTEXT   NOT NULL,
    created_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    INDEX idx_player_wiki_revision_player (player_id, id),
    INDEX idx_player_wiki_revision_member (member_id),
    CONSTRAINT fk_player_wiki_revision_player FOREIGN KEY (player_id) REFERENCES players (player_id) ON DELETE CASCADE,
    CONSTRAINT fk_player_wiki_revision_member FOREIGN KEY (member_id) REFERENCES member (id) ON DELETE SET NULL
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

-- 삭제 검수 큐. 위키 저장에서 빠진 문단·자유 섹션은 지우지 않고 pendingDelete 로 남기고 여기 1행.
-- target: SECTION / PARAGRAPH. status: PENDING / APPROVED / REJECTED
CREATE TABLE player_wiki_deletion (
    id           BIGINT AUTO_INCREMENT PRIMARY KEY,
    player_id    BIGINT       NOT NULL,
    revision_id  BIGINT       NOT NULL,
    target       VARCHAR(20)  NOT NULL,
    section_id   VARCHAR(40)  NOT NULL,
    paragraph_id VARCHAR(40)  NULL,
    preview      VARCHAR(200) NOT NULL,
    status       VARCHAR(20)  NOT NULL DEFAULT 'PENDING',
    handled_by   BIGINT       NULL,
    handled_at   DATETIME(3)  NULL,
    created_at   DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    INDEX idx_player_wiki_deletion_status (status, id),
    INDEX idx_player_wiki_deletion_revision (revision_id),
    CONSTRAINT fk_player_wiki_deletion_player FOREIGN KEY (player_id) REFERENCES players (player_id) ON DELETE CASCADE
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

-- 기본 정보 수정 신청. field: REAL_NAME / BIRTH_DATE / NATIONALITY / BIRTHPLACE / TEAM
-- status: PENDING / APPROVED / REJECTED. 승인하면 TEAM 외에는 players 에 바로 반영한다.
CREATE TABLE player_info_request (
    id             BIGINT AUTO_INCREMENT PRIMARY KEY,
    player_id      BIGINT       NOT NULL,
    member_id      BIGINT       NOT NULL,
    field          VARCHAR(20)  NOT NULL,
    current_value  VARCHAR(100) NULL,
    proposed_value VARCHAR(100) NOT NULL,
    evidence_url   VARCHAR(500) NOT NULL,
    memo           VARCHAR(300) NULL,
    status         VARCHAR(20)  NOT NULL DEFAULT 'PENDING',
    handled_by     BIGINT       NULL,
    handled_at     DATETIME(3)  NULL,
    created_at     DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    INDEX idx_player_info_request_player (player_id, status),
    INDEX idx_player_info_request_status (status, id),
    CONSTRAINT fk_player_info_request_player FOREIGN KEY (player_id) REFERENCES players (player_id) ON DELETE CASCADE,
    CONSTRAINT fk_player_info_request_member FOREIGN KEY (member_id) REFERENCES member (id) ON DELETE CASCADE
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

-- 팬 일정 제보. 승인 전엔 제보한 본인에게만 보인다.
-- category: BROADCAST / FANMEET / FAN_SUPPORT / COLLAB / INTERVIEW (화이트리스트 — 동선·숙소 항목은 없다)
CREATE TABLE player_fan_event (
    id          BIGINT AUTO_INCREMENT PRIMARY KEY,
    player_id   BIGINT       NOT NULL,
    member_id   BIGINT       NOT NULL,
    category    VARCHAR(20)  NOT NULL,
    title       VARCHAR(60)  NOT NULL,
    event_date  DATE         NOT NULL,
    event_time  TIME         NULL,
    place       VARCHAR(100) NULL,
    source_url  VARCHAR(500) NOT NULL,
    status      VARCHAR(20)  NOT NULL DEFAULT 'PENDING',
    handled_by  BIGINT       NULL,
    handled_at  DATETIME(3)  NULL,
    created_at  DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    INDEX idx_player_fan_event_player_date (player_id, event_date),
    INDEX idx_player_fan_event_status (status, id),
    CONSTRAINT fk_player_fan_event_player FOREIGN KEY (player_id) REFERENCES players (player_id) ON DELETE CASCADE,
    CONSTRAINT fk_player_fan_event_member FOREIGN KEY (member_id) REFERENCES member (id) ON DELETE CASCADE
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

-- 상시 응원. 주(월요일 00:00 KST 시작) 단위로 쌓는다. 솔랭 판 응원(player_solo_rank_cheer)은
-- 그 판이 이번 주에 끝났으면 조회 때 합산한다 — 별도 적립 배치가 없다.
CREATE TABLE player_cheer_weekly (
    player_id   BIGINT      NOT NULL,
    week_start  DATE        NOT NULL,
    member_id   BIGINT      NOT NULL,
    cheer_count BIGINT      NOT NULL DEFAULT 0,
    updated_at  DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (player_id, week_start, member_id),
    INDEX idx_player_cheer_weekly_member (member_id),
    CONSTRAINT fk_player_cheer_weekly_player FOREIGN KEY (player_id) REFERENCES players (player_id) ON DELETE CASCADE,
    CONSTRAINT fk_player_cheer_weekly_member FOREIGN KEY (member_id) REFERENCES member (id) ON DELETE CASCADE
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

-- 응원 한마디. status: VISIBLE / DELETED(본인 삭제) / HIDDEN(신고 확정)
CREATE TABLE player_cheer_message (
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    player_id  BIGINT       NOT NULL,
    member_id  BIGINT       NOT NULL,
    body       VARCHAR(200) NOT NULL,
    like_count INT          NOT NULL DEFAULT 0,
    status     VARCHAR(20)  NOT NULL DEFAULT 'VISIBLE',
    created_at DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    INDEX idx_player_cheer_message_player (player_id, status, id),
    INDEX idx_player_cheer_message_member (member_id),
    CONSTRAINT fk_player_cheer_message_player FOREIGN KEY (player_id) REFERENCES players (player_id) ON DELETE CASCADE,
    CONSTRAINT fk_player_cheer_message_member FOREIGN KEY (member_id) REFERENCES member (id) ON DELETE CASCADE
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;

CREATE TABLE player_cheer_message_like (
    message_id BIGINT      NOT NULL,
    member_id  BIGINT      NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (message_id, member_id),
    INDEX idx_player_cheer_message_like_member (member_id),
    CONSTRAINT fk_player_cheer_message_like_message FOREIGN KEY (message_id) REFERENCES player_cheer_message (id) ON DELETE CASCADE,
    CONSTRAINT fk_player_cheer_message_like_member FOREIGN KEY (member_id) REFERENCES member (id) ON DELETE CASCADE
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;
