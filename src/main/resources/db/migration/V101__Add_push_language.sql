-- 앱 영어 모드 알림(푸시·알림함).
-- member_device.language: 기기 등록 요청의 Accept-Language 로 채운다('en' | 'ko'). NULL 은 옛 등록 = 한국어.
-- member_notification.title_en/body_en: 알림을 만들 때 영어 문구도 함께 남긴다. NULL 이면 한국어 문구를 쓴다.
-- 끝에 붙는 NULL 허용 칸이라 MySQL 8 INSTANT ADD COLUMN — 테이블 재작성·잠금 없이 끝나고 옛 코드와도 호환된다.
ALTER TABLE member_device ADD COLUMN language VARCHAR(8) NULL;
ALTER TABLE member_notification ADD COLUMN title_en VARCHAR(255) NULL, ADD COLUMN body_en VARCHAR(500) NULL;
