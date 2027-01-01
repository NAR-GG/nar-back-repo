-- 앱 베트남어 알림함. V101 의 title_en/body_en 과 같은 구조다 — 알림을 만들 때 베트남어 문구도 함께 남긴다.
-- NULL(옛 알림 포함)이면 한국어 문구를 쓴다. member_device.language 는 VARCHAR(8) 이라 'vi' 를 그대로 담는다.
--
-- 끝에 붙는 NULL 허용 칸이라 INSTANT 로 끝난다(테이블 재작성 없음, 옛 코드와 호환). ALGORITHM 을 명시해
-- 조건이 안 맞으면 조용히 재작성하지 않고 바로 실패하게 한다. LOCK=NONE 은 INSTANT 와 함께 쓸 수 없다(ERROR 1221).
-- 메타데이터 락(MDL)은 잠깐 잡는다 — 이 테이블을 읽는 긴 트랜잭션(04:25 mysqldump 등)이 열려 있으면 그게 끝날
-- 때까지 기다리고, 그동안 뒤에 온 조회·적재도 줄을 선다. 그 시간대 배포는 피한다.
ALTER TABLE member_notification
	ADD COLUMN title_vi VARCHAR(255) NULL,
	ADD COLUMN body_vi VARCHAR(500) NULL,
	ALGORITHM=INSTANT;
