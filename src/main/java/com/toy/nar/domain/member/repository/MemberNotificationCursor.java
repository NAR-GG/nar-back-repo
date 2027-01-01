package com.toy.nar.domain.member.repository;

import com.toy.nar.common.error.ErrorCode;
import com.toy.nar.common.error.exception.CustomException;
import com.toy.nar.domain.member.entity.MemberNotification;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.Base64;

/**
 * 알림 목록 커서 — 마지막으로 받은 알림의 (created_at, id).
 *
 * <p>팬아웃이 여러 알림을 같은 초에 적재하고 created_at 이 초 단위라, 시각만으로는 경계에서
 * 빠지거나 겹친다. 그래서 id 까지 함께 비교한다. 앱에는 불투명한 문자열로만 내려간다.</p>
 */
public record MemberNotificationCursor(LocalDateTime createdAt, long id) {

	private static final String DELIMITER = "|";

	/**
	 * 조작된 커서의 연도가 DATETIME 범위(1000~9999년)를 벗어나면 쿼리가 실패해 500 이 된다.
	 * 9999년은 소수 초 반올림으로 10000년이 될 수 있어 뺀다.
	 */
	private static final int MIN_YEAR = 1000;
	private static final int MAX_YEAR = 9998;

	public static MemberNotificationCursor of(MemberNotification notification) {
		return new MemberNotificationCursor(notification.getCreatedAt(), notification.getId());
	}

	public String encode() {
		return Base64.getUrlEncoder().withoutPadding()
				.encodeToString((createdAt + DELIMITER + id).getBytes(StandardCharsets.UTF_8));
	}

	/** 서버가 준 값이 아니면 400. 빈 문자열도 400 이다 — 첫 페이지로 넘기면 앱 실수가 무한 반복 조회가 된다. */
	public static MemberNotificationCursor decode(String cursor) {
		try {
			String decoded = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
			int delimiter = decoded.indexOf(DELIMITER);
			LocalDateTime createdAt = LocalDateTime.parse(decoded.substring(0, delimiter));
			if (createdAt.getYear() < MIN_YEAR || createdAt.getYear() > MAX_YEAR) {
				throw new IllegalArgumentException("커서 연도 범위 초과");
			}
			return new MemberNotificationCursor(createdAt, Long.parseLong(decoded.substring(delimiter + 1)));
		} catch (RuntimeException e) {
			throw new CustomException(ErrorCode.INVALID_INPUT_VALUE);
		}
	}
}
