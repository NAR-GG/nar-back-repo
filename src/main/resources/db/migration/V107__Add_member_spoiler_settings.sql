-- 회원별 스포일러 방지 3종(앱 내 경기결과·푸시 스코어·위젯/실시간 현황). 기본은 모두 꺼짐.
-- "모든 스포일러 가리기"는 세 칸에서 계산하므로 따로 저장하지 않는다.
ALTER TABLE member
  ADD COLUMN in_app_result_hidden TINYINT(1) NOT NULL DEFAULT 0,
  ADD COLUMN push_score_hidden TINYINT(1) NOT NULL DEFAULT 0,
  ADD COLUMN widget_score_hidden TINYINT(1) NOT NULL DEFAULT 0,
  ALGORITHM=INSTANT;
