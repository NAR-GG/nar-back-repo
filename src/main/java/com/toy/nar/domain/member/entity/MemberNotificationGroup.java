package com.toy.nar.domain.member.entity;

import java.util.Set;

/**
 * 알림 타입 묶음. 앱 알림함이 커뮤니티 전용이 되면서(단일 게시판 전환) 목록·미읽음·
 * 모두읽음을 타입 하나가 아니라 묶음 단위로 걸러야 해서 생겼다. 새 타입이 늘 때
 * 앱 배포 없이 서버 묶음만 고치면 되도록, 앱은 타입 나열이 아니라 그룹 이름을 보낸다.
 */
public enum MemberNotificationGroup {

	COMMUNITY(Set.of(
			MemberNotificationType.COMMUNITY_COMMENT,
			MemberNotificationType.COMMUNITY_REPLY,
			MemberNotificationType.COMMUNITY_LIKE,
			MemberNotificationType.COMMUNITY_REPORT_RESULT,
			MemberNotificationType.COMMUNITY_RESTRICTION)),

	/**
	 * 소식함의 '활동' 탭({@link #COMMUNITY} + 내 스크랩 기록). COMMUNITY 에 스크랩을 넣지 않는 이유:
	 * 스토어 1.0.42 와 이전 웹이 COMMUNITY 를 조회하는데 스크랩 종류를 몰라 기본 종 아이콘으로 그린다.
	 */
	ACTIVITY(Set.of(
			MemberNotificationType.COMMUNITY_COMMENT,
			MemberNotificationType.COMMUNITY_REPLY,
			MemberNotificationType.COMMUNITY_LIKE,
			MemberNotificationType.COMMUNITY_SCRAP,
			MemberNotificationType.COMMUNITY_REPORT_RESULT,
			MemberNotificationType.COMMUNITY_RESTRICTION)),

	/** 구독한 선수의 솔랭 알림. */
	SOLO(Set.of(MemberNotificationType.PLAYER_SOLO_RANK_STARTED)),

	/** 구독한 팀·경기의 세트·라이브 알림. */
	MATCH(Set.of(
			MemberNotificationType.SET_START,
			MemberNotificationType.SET_END,
			MemberNotificationType.LIVE_EVENT)),

	/** 마이구독 알림 전체({@link #SOLO} + {@link #MATCH}). 소식함의 '알림' 탭이 쓴다. */
	SUBSCRIPTION(Set.of(
			MemberNotificationType.PLAYER_SOLO_RANK_STARTED,
			MemberNotificationType.SET_START,
			MemberNotificationType.SET_END,
			MemberNotificationType.LIVE_EVENT));

	private final Set<MemberNotificationType> types;

	MemberNotificationGroup(Set<MemberNotificationType> types) {
		this.types = types;
	}

	public Set<MemberNotificationType> types() {
		return types;
	}
}
