package com.toy.nar.domain.participant.entity;

/** 추적 Riot 계정을 바꾼 호출 경로. 이름이 player_riot_account_history.source 에 그대로 저장된다. */
public enum PlayerRiotAccountChangeSource {
	/** 매일 06:00 스케줄 동기화 */
	DAILY_SYNC,
	/** POST /api/players/riot/sync-primary-accounts 수동 일괄 동기화 */
	MANUAL_SYNC,
	/** PUT 백오피스 /players/{id} 의 gameAccounts 수정 */
	ADMIN_UPDATE,
	/** POST 백오피스 /players/{id}/solo-rank-account 계정 부착·교체 */
	ADMIN_REPLACE,
	/** POST 백오피스 /players/solo-rank 솔랭 전용 선수 등록 */
	ADMIN_CREATE,
	/** POST 백오피스 /players/{id}/extra-riot-accounts 보조 계정 추가 */
	ADMIN_ADD_SECONDARY
}
