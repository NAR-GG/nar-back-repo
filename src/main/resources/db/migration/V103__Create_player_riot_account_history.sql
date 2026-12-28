-- 추적 Riot 계정(player_riot_account) 변경 이력. 새 테이블만 추가하므로 후방호환이다.
-- 앱 로그는 Loki 14일·아카이브 90일만 남아, 주 계정이 언제 어떤 경로로 바뀌었는지 나중에 확정할 수 없었다.
--
-- riot_id·platform·puuid 중 하나가 바뀌거나 계정 행이 새로 생길 때만 한 줄 쌓인다(매일 동기화에서 값이 같으면 없음).
-- previous_*: 계정 행이 새로 생긴 경우 NULL.
-- source: PlayerRiotAccountChangeSource 이름(변경을 일으킨 호출 경로).
-- player_id·player_riot_account_id 는 FK 가 아니다 — 원본 행이 지워져도 이력은 남아야 한다.
CREATE TABLE player_riot_account_history (
    id                     BIGINT AUTO_INCREMENT PRIMARY KEY,
    player_id              BIGINT       NOT NULL,
    player_riot_account_id BIGINT       NOT NULL,
    previous_riot_id       VARCHAR(120) NULL,
    new_riot_id            VARCHAR(120) NOT NULL,
    previous_platform      VARCHAR(20)  NULL,
    new_platform           VARCHAR(20)  NOT NULL,
    previous_puuid         VARCHAR(128) NULL,
    new_puuid              VARCHAR(128) NOT NULL,
    primary_account        BOOLEAN      NOT NULL,
    source                 VARCHAR(30)  NOT NULL,
    changed_at             DATETIME(3)  NOT NULL,
    INDEX idx_player_riot_account_history_player (player_id, id)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;
