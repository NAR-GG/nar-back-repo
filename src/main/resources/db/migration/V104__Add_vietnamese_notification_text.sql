-- 앱 베트남어 알림함. V101 의 title_en/body_en 과 같은 구조다 — 알림을 만들 때 베트남어 문구도 함께 남긴다.
-- NULL(옛 알림 포함)이면 한국어 문구를 쓴다. member_device.language 는 VARCHAR(8) 이라 'vi' 를 그대로 담는다.
-- 끝에 붙는 NULL 허용 칸이라 MySQL 8 INSTANT ADD COLUMN — 테이블 재작성·잠금 없이 끝나고 옛 코드와도 호환된다.
ALTER TABLE member_notification ADD COLUMN title_vi VARCHAR(255) NULL, ADD COLUMN body_vi VARCHAR(500) NULL;
