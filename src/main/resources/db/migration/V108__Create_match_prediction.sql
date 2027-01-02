-- 승부예측. 회원이 경기마다 한 팀을 고른다(경기당 1인 1표, 마감 전 변경 가능).
--
-- 진영(blue/red)이 아니라 팀 코드 두 개를 저장한다. 표는 "이 대진에서 이 팀이 이긴다"는 뜻이라
-- 투표 뒤 상대가 바뀌면 세지 않는다. 좌우만 바뀐 경기에서는 그대로 유효하다.
-- 유효 여부는 읽을 때 현재 대진과 비교해 정하므로 동기화 코드가 이 테이블을 건드릴 일이 없다.
--
-- idx_match_prediction_tally 는 경기 목록의 집계(경기·고른 팀·상대 팀별 COUNT)용이다. GROUP BY 순서와 같아
-- 임시 테이블 없이 인덱스만 읽는다. PK 의 member_id 가 딸려 있어 내 표 확인까지 이 인덱스로 끝난다.
-- match_id 에 FK 를 걸지 않는 것은 live_activity_card_dispatch(V75) 와 같다.
CREATE TABLE match_prediction (
    match_id           VARCHAR(64) NOT NULL,
    member_id          BIGINT      NOT NULL,
    team_code          VARCHAR(50) NOT NULL,
    opponent_team_code VARCHAR(50) NOT NULL,
    created_at         DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    -- 마지막으로 선택이 바뀐 시각. 같은 팀을 다시 보내면 그대로다.
    updated_at         DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (match_id, member_id),
    KEY idx_match_prediction_tally (match_id, team_code, opponent_team_code),
    CONSTRAINT fk_match_prediction_member
        FOREIGN KEY (member_id) REFERENCES member (id) ON DELETE CASCADE
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COLLATE = utf8mb4_unicode_ci;
