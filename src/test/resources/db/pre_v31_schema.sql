CREATE TABLE teams (
    team_id BIGINT AUTO_INCREMENT PRIMARY KEY,
    team_origin_id VARCHAR(255),
    team_name VARCHAR(100) NOT NULL UNIQUE,
    team_code VARCHAR(10),
    team_image_url VARCHAR(255)
);

-- role: 프로덕션에는 V12(베이스라인 이전)부터 존재. V66 포지션 백필이 참조한다.
CREATE TABLE players (
    player_id BIGINT AUTO_INCREMENT PRIMARY KEY,
    player_origin_id VARCHAR(255),
    player_name VARCHAR(100) NOT NULL UNIQUE,
    image_url VARCHAR(255),
    role VARCHAR(20),
    -- V12(베이스라인 이전) 프로필 칸. 선수 페이지 위키의 기본 정보가 읽는다.
    real_name VARCHAR(100),
    birth_date VARCHAR(10),
    age INT,
    game_accounts JSON
);

-- 프로덕션에는 V26·V27(베이스라인 이전)부터 존재. V95 가 선수당 1계정 유니크를 푼다.
-- FK(player_id)가 유니크 인덱스에 기대는 모양까지 프로덕션과 같아야 V95 의 순서(인덱스 먼저)가 검증된다.
CREATE TABLE player_riot_account (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    player_id BIGINT NOT NULL,
    puuid VARCHAR(128) NOT NULL,
    primary_account BOOLEAN NOT NULL DEFAULT TRUE,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    CONSTRAINT fk_player_riot_account_player FOREIGN KEY (player_id) REFERENCES players(player_id),
    CONSTRAINT uk_player_riot_account_player UNIQUE (player_id),
    CONSTRAINT uk_player_riot_account_puuid UNIQUE (puuid)
);

CREATE TABLE champions (
    champion_id BIGINT AUTO_INCREMENT PRIMARY KEY
);

-- actual_game_start_time: 프로드에는 엔티티 시절부터 존재. V54 소속팀 백필이 참조한다.
CREATE TABLE games (
    game_id BIGINT AUTO_INCREMENT PRIMARY KEY,
    actual_game_start_time DATETIME
);

-- state/blue_score/red_score: 프로드에는 V6(베이스라인 이전)부터 존재.
-- V57 best_of 역산 백필과 V58 set_winners 완봉 백필이 참조한다.
CREATE TABLE league_match (
    id VARCHAR(50) PRIMARY KEY,
    league_name VARCHAR(20) NOT NULL,
    match_date DATETIME,
    state VARCHAR(50),
    blue_score INT DEFAULT 0,
    red_score INT DEFAULT 0,
    -- V6·V13(베이스라인 이전) 팀 칸. 선수 페이지 일정 탭이 읽는다.
    match_title VARCHAR(255),
    blue_team_code VARCHAR(255),
    blue_team_name VARCHAR(255),
    blue_team_image_url VARCHAR(255),
    red_team_code VARCHAR(255),
    red_team_name VARCHAR(255),
    red_team_image_url VARCHAR(255),
    -- V6·V24(베이스라인 이전) 나머지 칸. LeagueMatch 엔티티 전체를 읽는 쿼리가 참조한다.
    has_vod BOOLEAN DEFAULT FALSE,
    match_details_json TEXT,
    last_updated DATETIME DEFAULT CURRENT_TIMESTAMP,
    blue_external_team_id VARCHAR(128),
    red_external_team_id VARCHAR(128)
);

-- V25(베이스라인 이전). 경기 목록의 세트 매핑 조회가 조인한다.
CREATE TABLE game_external_identity (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    game_id BIGINT NOT NULL,
    source VARCHAR(30) NOT NULL,
    external_game_id VARCHAR(128) NOT NULL,
    CONSTRAINT uk_game_external_identity_source_external_game UNIQUE (source, external_game_id)
);

CREATE INDEX idx_league_match_name_date ON league_match (league_name, match_date DESC);

CREATE TABLE game_team_stat (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    team_id BIGINT
);

-- player_id/game_id: 프로드에는 엔티티 시절부터 존재. V54 소속팀 백필이 참조한다.
CREATE TABLE game_participants (
    participant_game_id BIGINT AUTO_INCREMENT PRIMARY KEY,
    team_id BIGINT,
    player_id BIGINT,
    game_id BIGINT
);

CREATE TABLE league_teams (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    team_id BIGINT
);

CREATE TABLE team_external_identity (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    team_id BIGINT,
    source VARCHAR(30),
    external_team_id VARCHAR(100)
);

CREATE TABLE video (
    video_id BIGINT AUTO_INCREMENT PRIMARY KEY,
    published_at DATETIME
);

-- V91 이 channel 에 컬럼을 추가한다. baseline(30) 이전(V2)에 만들어진 테이블이라 여기 있어야 한다.
CREATE TABLE channel (
    channel_id BIGINT AUTO_INCREMENT PRIMARY KEY,
    youtube_channel_id VARCHAR(255) NOT NULL UNIQUE,
    channel_name VARCHAR(255) NOT NULL,
    profile_image_url VARCHAR(255),
    upload_playlist_id VARCHAR(255),
    channel_type VARCHAR(50)
);

-- 외부 커뮤니티 크롤링 게시글. pre-V31 시절 ddl-auto 로 생긴 테이블이라 마이그레이션엔 없는데,
-- V79 가 이 테이블을 crawled_community_post 로 RENAME 하므로 baseline 에 있어야 한다.
CREATE TABLE community_post (
    comment_count INT NOT NULL,
    view_count INT NOT NULL,
    vote_count INT NOT NULL,
    created_at DATETIME(6) DEFAULT NULL,
    id BIGINT NOT NULL AUTO_INCREMENT,
    last_updated DATETIME(6) DEFAULT NULL,
    author VARCHAR(255) NOT NULL,
    post_url VARCHAR(255) NOT NULL,
    title VARCHAR(255) NOT NULL,
    community_type ENUM('INVEN','NAVER','OPGG') NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY idx_post_url (post_url),
    KEY idx_community_type_date (community_type, created_at DESC)
);
