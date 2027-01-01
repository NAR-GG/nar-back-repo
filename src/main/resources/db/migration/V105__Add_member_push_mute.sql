-- 전체 푸시 on/off 와 알림 일시 정지 종료 시각. 둘 다 푸시만 막고 알림함 기록은 남긴다.
-- push_paused_until 은 KST 벽시계다. 지난 값은 지우지 않아도 판정에서 "정지 아님"으로 본다.
ALTER TABLE member
  ADD COLUMN push_enabled TINYINT(1) NOT NULL DEFAULT 1,
  ADD COLUMN push_paused_until DATETIME NULL,
  ALGORITHM=INSTANT;
