package com.toy.nar.domain.member.repository;

import com.toy.nar.domain.member.entity.MemberNotification;
import com.toy.nar.domain.member.entity.MemberNotificationGroup;
import com.toy.nar.domain.member.entity.MemberNotificationType;
import jakarta.persistence.criteria.Expression;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.jpa.domain.Specification;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** 알림 목록 조건. 비어 있는 항목은 거르지 않고, 채운 항목끼리는 AND 다. 단 {@code types} 가 비면 서비스 공지는 뺀다. */
public record MemberNotificationFilter(
		Set<MemberNotificationType> types,
		Set<String> playerIds,
		boolean unreadOnly) {

	Specification<MemberNotification> toSpecification(Long memberId, MemberNotificationCursor cursor) {
		return (root, query, cb) -> {
			List<Predicate> conditions = new ArrayList<>();
			conditions.add(cb.equal(root.get("member").get("id"), memberId));
			if (!types.isEmpty()) {
				conditions.add(root.get("type").in(types));
			} else {
				// 종류를 지정하지 않는 요청은 공지를 모르는 기존 앱(1.0.42)이다.
				conditions.add(cb.notEqual(root.get("type"), MemberNotificationType.SERVICE_NOTICE));
			}
			if (!playerIds.isEmpty()) {
				// data.playerId 는 솔랭 알림에만 있다. 타입을 함께 걸어야 회원의 전체 행을 읽지 않고
				// (member_id, type) 인덱스로 솔랭 행만 읽는다.
				conditions.add(root.get("type").in(MemberNotificationGroup.SOLO.types()));
				Expression<String> playerId = cb.function("json_unquote", String.class,
						cb.function("json_extract", String.class, root.get("data"), cb.literal("$.playerId")));
				conditions.add(playerId.in(playerIds));
			}
			if (unreadOnly) {
				conditions.add(cb.isNull(root.get("readAt")));
			}
			if (cursor != null) {
				// 바깥의 <= 는 결과를 바꾸지 않는다. OR 만 있으면 (member_id, created_at) 범위 스캔을 못 탄다.
				conditions.add(cb.lessThanOrEqualTo(root.get("createdAt"), cursor.createdAt()));
				conditions.add(cb.or(
						cb.lessThan(root.get("createdAt"), cursor.createdAt()),
						cb.lessThan(root.get("id"), cursor.id())));
			}
			return cb.and(conditions.toArray(Predicate[]::new));
		};
	}
}
