-- 공지 푸시를 발송한 시각. NULL 이면 보낸 적 없다. 게시를 내려도 지우지 않아 같은 공지의 푸시는 한 번만 나간다.
ALTER TABLE notice ADD COLUMN push_sent_at DATETIME NULL, ALGORITHM=INSTANT;
