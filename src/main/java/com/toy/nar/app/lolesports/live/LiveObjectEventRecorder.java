package com.toy.nar.app.lolesports.live;

import com.fasterxml.jackson.databind.JsonNode;
import com.toy.nar.app.data.source.NotificationService;
import com.toy.nar.app.lolesports.live.entity.LiveGameObjectEvent;
import com.toy.nar.app.lolesports.live.repository.LiveGameObjectEventRepository;
import com.toy.nar.app.mobile.push.MobilePushMessage;
import com.toy.nar.common.i18n.AppLanguage;
import com.toy.nar.common.i18n.LocalizedText;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;
import java.util.concurrent.ConcurrentHashMap;

@Slf4j
@Service
@RequiredArgsConstructor
public class LiveObjectEventRecorder {

	private static final String EVENT_DRAGON = "DRAGON";
	private static final String EVENT_BARON = "BARON";
	private static final String EVENT_TOWER = "TOWER";
	private static final String EVENT_INHIBITOR = "INHIBITOR";
	private static final String EVENT_KILL = "KILL";

	/*
	 * 관측 연속성 한계값. 프레임은 정상적으로 10초 간격으로 도착하고, 한 프레임 안에서
	 * 현실적으로 가능한 증가분은 제한적이다(에이스가 5킬, 넥서스 앞 연쇄가 타워 2개).
	 * 이 한계를 넘는 diff 는 "그 사이 프레임을 놓쳤다"는 신호이므로 이벤트를 유도하지 않는다.
	 */
	private static final long MAX_FRAME_GAP_SECONDS = 60L;
	private static final int MAX_KILL_JUMP = 5;
	private static final int MAX_TOWER_JUMP = 2;
	private static final int MAX_BARON_JUMP = 1;
	private static final int MAX_INHIBITOR_JUMP = 2;
	private static final int MAX_DRAGON_JUMP = 1;

	private final LiveGameObjectEventRepository objectEventRepository;
	private final NotificationService notificationService;
	private final com.toy.nar.app.mobile.push.TeamLiveEventPushService teamLiveEventPushService;
	private final com.toy.nar.app.lolesports.LeagueConfigService leagueConfigService;
	private final TransactionOperations transactionOperations;
	private final Map<String, ObservedObjectState> lastObservedByGame = new ConcurrentHashMap<>();
	// [FCM #21] 세트마다 진영이 스왑되므로, 피드 window 의 진영별 esportsTeamId 를 게임별로 기억한다(Blue/Red → esportsTeamId).
	private final Map<String, SideTeamIds> sideTeamIdsByGame = new ConcurrentHashMap<>();

	@org.springframework.beans.factory.annotation.Value("${lolesports.live.notification.events-enabled:false}")
	private boolean eventNotificationEnabled;

	public void evict(String gameId) {
		if (gameId == null || gameId.isBlank()) {
			return;
		}
		lastObservedByGame.remove(gameId);
		sideTeamIdsByGame.remove(gameId);
	}

	/**
	 * 이벤트 저장은 트랜잭션 안에서, 디스코드·FCM 발송은 커밋한 뒤 트랜잭션 밖에서 한다.
	 *
	 * <p>예전에는 발송까지 한 트랜잭션이었다. FCM 왕복(구독자 수에 비례해 수 초) 동안 DB 커넥션을
	 * 쥐었고, 발송 예약(reserveAll)도 이 트랜잭션에 합류해 커밋 전까지 보이지 않았다. 발송 뒤 커밋
	 * 전에 파드가 죽으면 예약까지 롤백돼 다음 파드가 같은 알림을 또 보냈다.</p>
	 */
	public void record(ActiveLiveGame activeGame, JsonNode windowResponse) {
		List<Runnable> notifications = new ArrayList<>();
		ObservedObjectState observed =
				transactionOperations.execute(status -> recordEvents(activeGame, windowResponse, notifications));
		// 기준선은 커밋된 뒤에만 옮긴다. 커밋이 실패했는데 옮겨 두면 그 구간 이벤트를 다시 유도하지 못한다.
		if (observed != null) {
			lastObservedByGame.put(activeGame.gameId(), observed);
		}
		for (Runnable notification : notifications) {
			try {
				notification.run();
			} catch (Exception e) {
				log.warn("[live-notify] 발송 실패 gameId={}: {}", activeGame.gameId(), e.getMessage(), e);
			}
		}
	}

	/** 이벤트를 저장하고 새 관측 기준선을 돌려준다. 유도할 프레임이 없으면 null. */
	private ObservedObjectState recordEvents(
			ActiveLiveGame activeGame, JsonNode windowResponse, List<Runnable> notifications) {
		JsonNode frames = windowResponse.path("frames");
		if (!frames.isArray() || frames.isEmpty()) {
			return null;
		}

		JsonNode gameMetadata = windowResponse.path("gameMetadata");
		Map<Integer, ParticipantMeta> metadata = parseMetadata(gameMetadata);
		// [FCM #21] 진영별 esportsTeamId 기억(세트마다 스왑되므로 window 기준이 신뢰 가능). 플래그 무관하게 가벼운 파싱.
		rememberSideTeamIds(activeGame.gameId(), gameMetadata);

		List<FrameSnapshot> snapshots = toSnapshots(frames);
		if (snapshots.isEmpty()) {
			return null;
		}

		ObservedObjectState previous = lastObservedByGame.get(activeGame.gameId());
		if (previous == null) {
			// 기준선이 없으면 첫 스냅샷은 시드만 하고 이벤트를 내보내지 않는다(아래 previous != null
			// 가드). 정책은 관측 공백과 같다 — 유도하면 전부 이 프레임에서 발생한 것으로 뭉친다.
			//
			// 그런데 그 경로는 WARN 을 남기고 여기는 침묵했다. 재기동 뒤 킬·오브젝트 알림이 한
            // 구간 비어도 사후에 찾을 방법이 없었다. 이미 킬이 있는 상태에서 기준선이 없다는 건
			// "재기동했고 그 사이 진행이 있었다" 는 뜻이라, 그때만 남긴다.
			int killsAtSeed = snapshots.get(0).blue().kills() + snapshots.get(0).red().kills();
			if (killsAtSeed > 0) {
				log.warn("[live-notify] 이벤트 기준선 없음 — 첫 프레임을 시드만 한다(그 이전 구간 미복구) "
								+ "gameId={} frame={} 누적킬={}",
						activeGame.gameId(), snapshots.get(0).frameTimestampUtc(), killsAtSeed);
			}
		}
		for (FrameSnapshot snapshot : snapshots) {
			if (previous != null && !snapshot.frameTimestampUtc().isAfter(previous.frameTimestampUtc())) {
				continue;
			}
			if (previous != null && !isContinuousObservation(previous, snapshot)) {
				// 공백 구간의 이벤트는 복구하지 않는다. 유도하면 전부 이 프레임에서 발생한 것으로 뭉친다.
				log.warn("[live-notify] 관측 공백 감지 — 이벤트 유도 생략, 상태만 동기화 "
								+ "gameId={} prevFrame={} frame={} killΔ={}/{} towerΔ={}/{}",
						activeGame.gameId(), previous.frameTimestampUtc(), snapshot.frameTimestampUtc(),
						snapshot.blue().kills() - previous.blue().kills(),
						snapshot.red().kills() - previous.red().kills(),
						snapshot.blue().towers() - previous.blue().towers(),
						snapshot.red().towers() - previous.red().towers());
				previous = new ObservedObjectState(snapshot.frameTimestampUtc(), snapshot.blue(), snapshot.red(),
						snapshot.blueParticipants(), snapshot.redParticipants());
				continue;
			}

			if (previous != null) {
				int gameTotalPrevKills = previous.blue().kills() + previous.red().kills();
				recordObjectDiff(activeGame, "Blue", previous.blue(), snapshot.blue(), snapshot.red(),
						snapshot.frameTimestampUtc(), notifications);
				recordObjectDiff(activeGame, "Red", previous.red(), snapshot.red(), snapshot.blue(),
						snapshot.frameTimestampUtc(), notifications);
				recordKills(activeGame, "Blue", previous.blue().kills(), snapshot.blue().kills(),
						snapshot.red().kills(), gameTotalPrevKills,
						previous.blueParticipants(), snapshot.blueParticipants(),
						previous.redParticipants(), snapshot.redParticipants(),
						metadata, snapshot.frameTimestampUtc(), notifications);
				recordKills(activeGame, "Red", previous.red().kills(), snapshot.red().kills(),
						snapshot.blue().kills(), gameTotalPrevKills,
						previous.redParticipants(), snapshot.redParticipants(),
						previous.blueParticipants(), snapshot.blueParticipants(),
						metadata, snapshot.frameTimestampUtc(), notifications);
			}

			previous = new ObservedObjectState(snapshot.frameTimestampUtc(), snapshot.blue(), snapshot.red(),
					snapshot.blueParticipants(), snapshot.redParticipants());
		}

		return previous;
	}

	/**
	 * previous → snapshot 이 "연속된 관측"인지 판정한다.
	 *
	 * <p>추적이 끊겼다가 재개되면(업스트림 liveGameIds 가 늦게 도착해 디스커버리가 진행 중 게임을
	 * 놓치는 케이스 — 실측 15~16분) previous 는 끊기기 전 상태다. 그 상태와 현재 프레임을 그대로
	 * diff 하면 공백 구간 이벤트 전부가 "이 프레임에서 발생"한 것으로 뭉치고, 뭉친 킬 델타를
	 * 그리디 페어링하면 같은 킬이 서로 다른 event_order 로 3~4개 복제된다.
	 * (2026-07-27 KESPA DNS vs T1: 같은 킬러·피해자 조합 3회 저장,
	 *  2026-07-28 KESPA DNS vs BRO 3세트: 19개 이벤트가 단일 프레임에 뭉침)</p>
	 *
	 * <p>공백 구간 이벤트는 복구하지 않는다. 놓친 알림보다 가짜 이벤트 3배 저장과 알림 폭탄이 나쁘다.</p>
	 */
	private boolean isContinuousObservation(ObservedObjectState previous, FrameSnapshot snapshot) {
		long gapSeconds = Duration.between(previous.frameTimestampUtc(), snapshot.frameTimestampUtc()).getSeconds();
		if (gapSeconds > MAX_FRAME_GAP_SECONDS) {
			return false;
		}
		return withinJumpLimit(previous.blue(), snapshot.blue())
				&& withinJumpLimit(previous.red(), snapshot.red());
	}

	private boolean withinJumpLimit(TeamObjectState previous, TeamObjectState current) {
		return current.kills() - previous.kills() <= MAX_KILL_JUMP
				&& current.towers() - previous.towers() <= MAX_TOWER_JUMP
				&& current.barons() - previous.barons() <= MAX_BARON_JUMP
				&& current.inhibitors() - previous.inhibitors() <= MAX_INHIBITOR_JUMP
				&& current.dragons().size() - previous.dragons().size() <= MAX_DRAGON_JUMP;
	}

	private List<FrameSnapshot> toSnapshots(JsonNode frames) {
		List<FrameSnapshot> snapshots = new ArrayList<>();
		for (JsonNode frame : frames) {
			LocalDateTime frameTimestampUtc = parseFrameTimestamp(frame.path("rfc460Timestamp").asText(null));
			if (frameTimestampUtc == null) {
				continue;
			}
			snapshots.add(new FrameSnapshot(
					frameTimestampUtc,
					TeamObjectState.from(frame.path("blueTeam")),
					TeamObjectState.from(frame.path("redTeam")),
					parseParticipants(frame.path("blueTeam").path("participants")),
					parseParticipants(frame.path("redTeam").path("participants"))));
		}
		snapshots.sort(Comparator.comparing(FrameSnapshot::frameTimestampUtc));
		return snapshots;
	}

	private void recordObjectDiff(
			ActiveLiveGame activeGame,
			String teamSide,
			TeamObjectState previous,
			TeamObjectState current,
			TeamObjectState opponentCurrent,
			LocalDateTime frameTimestampUtc,
			List<Runnable> notifications) {
		recordCounterEvents(activeGame, teamSide, EVENT_TOWER, previous.towers(), current.towers(),
				opponentCurrent.towers(), frameTimestampUtc, notifications);
		recordCounterEvents(activeGame, teamSide, EVENT_BARON, previous.barons(), current.barons(),
				opponentCurrent.barons(), frameTimestampUtc, notifications);
		recordCounterEvents(activeGame, teamSide, EVENT_INHIBITOR, previous.inhibitors(), current.inhibitors(),
				opponentCurrent.inhibitors(), frameTimestampUtc, notifications);
		recordDragonEvents(activeGame, teamSide, previous.dragons(), current.dragons(),
				opponentCurrent.dragons().size(), frameTimestampUtc, notifications);
	}

	/**
	 * 킬 이벤트 감지. 팀 totalKills 증가분을 순서(event_order)로 쓰고,
	 * 같은 프레임 안에서 kills가 증가한 참가자(킬러)와 상대팀 deaths가 증가한 참가자(피해자)를 그리디 페어링한다.
	 * 한타로 여러 명이 동시에 죽은 프레임은 1:1 매칭이 근사적이다.
	 */
	private void recordKills(
			ActiveLiveGame activeGame,
			String killerSide,
			int previousTeamKills,
			int currentTeamKills,
			int opponentCurrentKills,
			int gameTotalPrevKills,
			Map<Integer, Kd> killerPrevKd,
			Map<Integer, Kd> killerCurKd,
			Map<Integer, Kd> victimPrevKd,
			Map<Integer, Kd> victimCurKd,
			Map<Integer, ParticipantMeta> metadata,
			LocalDateTime frameTimestampUtc,
			List<Runnable> notifications) {
		if (currentTeamKills <= previousTeamKills) {
			return;
		}

		List<Integer> killers = expandByDelta(killerPrevKd, killerCurKd, true);
		List<Integer> victims = expandByDelta(victimPrevKd, victimCurKd, false);

		int newKills = currentTeamKills - previousTeamKills;
		// 같은 (킬러, 피해자) 조합이 한 프레임에서 반복되면 페어링 결과가 잘못된 것이다 —
		// 피해자는 한 프레임에 한 번만 죽는다. order 는 소비하되 저장·발송은 건너뛴다.
		java.util.Set<String> pairsSeen = new java.util.HashSet<>();
		for (int i = 0; i < newKills; i++) {
			int order = previousTeamKills + 1 + i;
			Integer killerId = i < killers.size() ? killers.get(i) : null;
			Integer victimId = i < victims.size() ? victims.get(i) : null;
			if (killerId != null && victimId != null && !pairsSeen.add(killerId + ">" + victimId)) {
				log.warn("[live-notify] 킬 페어링 중복 — 저장 생략 gameId={} team={} order={} killer={} victim={}",
						activeGame.gameId(), killerSide, order, killerId, victimId);
				continue;
			}
			// 선취점: 이 프레임 이전까지 양팀 킬 합이 0이고, 이 팀의 첫 킬일 때.
			boolean firstBlood = gameTotalPrevKills == 0 && order == 1 && i == 0;
			saveKillEventIfAbsent(activeGame, killerSide, order, currentTeamKills, opponentCurrentKills,
					firstBlood, killerId, victimId, metadata, frameTimestampUtc, notifications);
		}
	}

	private void recordCounterEvents(
			ActiveLiveGame activeGame,
			String teamSide,
			String eventType,
			int previousValue,
			int currentValue,
			int opponentCurrentValue,
			LocalDateTime frameTimestampUtc,
			List<Runnable> notifications) {
		if (currentValue <= previousValue) {
			return;
		}

		for (int order = previousValue + 1; order <= currentValue; order++) {
			saveEventIfAbsent(
					activeGame,
					teamSide,
					eventType,
					null,
					order,
					order,
					opponentCurrentValue,
					frameTimestampUtc,
					notifications);
		}
	}

	private void recordDragonEvents(
			ActiveLiveGame activeGame,
			String teamSide,
			List<String> previousDragons,
			List<String> currentDragons,
			int opponentDragonCount,
			LocalDateTime frameTimestampUtc,
			List<Runnable> notifications) {
		if (currentDragons.size() <= previousDragons.size()) {
			return;
		}

		for (int index = previousDragons.size(); index < currentDragons.size(); index++) {
			String dragonType = currentDragons.get(index);
			saveEventIfAbsent(
					activeGame,
					teamSide,
					EVENT_DRAGON,
					dragonType,
					index + 1,
					index + 1,
					opponentDragonCount,
					frameTimestampUtc,
					notifications);
		}
	}

	private void saveEventIfAbsent(
			ActiveLiveGame activeGame,
			String teamSide,
			String eventType,
			String eventSubType,
			int eventOrder,
			int valueAfter,
			int opponentCurrentValue,
			LocalDateTime frameTimestampUtc,
			List<Runnable> notifications) {
		// 이미 저장된 이벤트라도 FCM 푸시는 다시 시도한다. 저장 직후 푸시 전에 프로세스가 죽으면
		// (배포 중 컨테이너 교체) 다음 컨테이너가 exists 로 조기 return 해 그 알림이 영구 유실됐다.
		// 발송 멱등은 delivery 테이블(reserve/reactivateStale)이 보장하므로 이미 SENT 인 건은 다시 안 나간다.
		// 디스코드 알림은 멱등 장치가 없으므로 신규 저장 시에만 보낸다.
		LiveGameObjectEvent event = objectEventRepository
				.findByGameIdAndTeamSideAndEventTypeAndEventOrder(
						activeGame.gameId(), teamSide, eventType, eventOrder)
				.orElse(null);
		boolean newlySaved = event == null;

		if (newlySaved) {
			event = objectEventRepository.save(new LiveGameObjectEvent(
					activeGame.gameId(),
					activeGame.matchId(),
					activeGame.leagueName(),
					teamSide,
					eventType,
					eventSubType,
					eventOrder,
					valueAfter,
					frameTimestampUtc));
			log.info("[live-notify] event saved type={} team={} order={} gameId={} notify={}",
					eventType, teamSide, eventOrder, activeGame.gameId(), eventNotificationEnabled);
		}

		if (newlySaved && eventNotificationEnabled && isNotifiableLeague(activeGame.leagueName())) {
			String teamName = teamNameOf(activeGame, teamSide);
			notifications.add(() -> notificationService.sendLiveObjectEventNotification(
					activeGame.leagueName(),
					teamName,
					teamSide,
					eventType,
					eventSubType,
					eventOrder,
					activeGame.gameId()));
		}

		// [FCM #21] LIVE_EVENT 푸시. live.notification.fcm.enabled 플래그로 게이트.
		// 멱등 키 event_order 는 킬/오브젝트 충돌을 막기 위해 저장된 이벤트의 전역 id 를 쓴다.
		if (teamLiveEventPushService.isEnabled() && isNotifiableLeague(activeGame.leagueName())) {
			PushText text = PushText.of(
					language -> objectEventTitle(activeGame, teamSide, eventType, eventSubType, valueAfter, language),
					language -> objectEventBody(
							activeGame, teamSide, eventType, valueAfter, opponentCurrentValue, language));
			MobilePushMessage spoilerFree = MobilePushMessage.localized(
					language -> EVENT_TOWER.equals(eventType)
							? towerTitleWithoutCount(activeGame, teamSide, language)
							: objectEventTitle(activeGame, teamSide, eventType, eventSubType, valueAfter, language),
					language -> bodyWithoutCounts(activeGame, teamSide, language),
					Map.of());
			long eventId = event.getId();
			notifications.add(() -> fireLiveEventPush(activeGame, teamSide, eventType, text, spoilerFree, eventId));
		}
	}

	private void saveKillEventIfAbsent(
			ActiveLiveGame activeGame,
			String killerSide,
			int eventOrder,
			int teamKillsAfter,
			int opponentKillsCurrent,
			boolean firstBlood,
			Integer killerId,
			Integer victimId,
			Map<Integer, ParticipantMeta> metadata,
			LocalDateTime frameTimestampUtc,
			List<Runnable> notifications) {
		ParticipantMeta killer = killerId == null ? null : metadata.get(killerId);
		ParticipantMeta victim = victimId == null ? null : metadata.get(victimId);
		String killerChampion = killer == null ? null : killer.champion();

		// 오브젝트 이벤트와 같은 이유로, 이미 저장된 킬이라도 FCM 푸시는 다시 시도한다(saveEventIfAbsent 주석 참고).
		LiveGameObjectEvent event = objectEventRepository
				.findByGameIdAndTeamSideAndEventTypeAndEventOrder(
						activeGame.gameId(), killerSide, EVENT_KILL, eventOrder)
				.orElse(null);
		boolean newlySaved = event == null;

		if (newlySaved) {
			// event_sub_type 은 하위호환을 위해 킬러 챔피언을 유지하고, 킬러/피해자 선수명과 피해자 챔피언을 신규 컬럼에 함께 저장한다.
			event = objectEventRepository.save(new LiveGameObjectEvent(
					activeGame.gameId(),
					activeGame.matchId(),
					activeGame.leagueName(),
					killerSide,
					EVENT_KILL,
					killerChampion,
					eventOrder,
					teamKillsAfter,
					killer == null ? null : killer.summonerName(),
					victim == null ? null : victim.champion(),
					victim == null ? null : victim.summonerName(),
					frameTimestampUtc));
			log.info("[live-notify] kill saved order={} team={} killer={} victim={} gameId={} notify={}",
					eventOrder, killerSide,
					killer == null ? "?" : killer.summonerName(),
					victim == null ? "?" : victim.summonerName(),
					activeGame.gameId(), eventNotificationEnabled);
		}

		if (newlySaved && eventNotificationEnabled && isNotifiableLeague(activeGame.leagueName())) {
			String teamName = teamNameOf(activeGame, killerSide);
			notifications.add(() -> notificationService.sendLiveKillNotification(
					activeGame.leagueName(),
					teamName,
					killerSide,
					killer == null ? null : killer.summonerName(),
					killerChampion,
					victim == null ? null : victim.summonerName(),
					victim == null ? null : victim.champion(),
					eventOrder,
					activeGame.gameId()));
		}

		// [FCM #21] LIVE_EVENT(킬) 푸시. live.notification.fcm.enabled 플래그로 게이트.
		if (teamLiveEventPushService.isEnabled() && isNotifiableLeague(activeGame.leagueName())) {
			String killerName = killer == null ? null : killer.summonerName();
			String victimName = victim == null ? null : victim.summonerName();
			PushText text = PushText.of(
					language -> killEventTitle(
							activeGame, killerSide, firstBlood, killerName, victimName, teamKillsAfter, language),
					language -> killEventBody(activeGame, killerSide, firstBlood, killerName, victimName,
							teamKillsAfter, opponentKillsCurrent, language));
			MobilePushMessage spoilerFree = MobilePushMessage.localized(
					language -> killerName == null
							? killTitleWithoutCount(activeGame, killerSide, language)
							: killEventTitle(activeGame, killerSide, firstBlood, killerName, victimName,
									teamKillsAfter, language),
					language -> bodyWithoutCounts(activeGame, killerSide, language),
					Map.of());
			long eventId = event.getId();
			notifications.add(() -> fireLiveEventPush(activeGame, killerSide, EVENT_KILL, text, spoilerFree, eventId));
		}
	}

	/**
	 * 진영(Blue/Red)의 표시용 팀명. 세트마다 진영이 스왑되므로 매치 기준 blue/redTeamName 을 그대로 쓰면
	 * 팀명과 선수가 어긋난다(#: HLE Gumayusi 가 BILIBILI GAMING 으로 표기). window 의 진영별
	 * esportsTeamId 를 매치 메타데이터의 id↔팀명 쌍과 대조해 실제 팀명을 찾고, 대조가 불가능할 때만
	 * 매치 기준으로 폴백한다.
	 */
	private String teamNameOf(ActiveLiveGame activeGame, String teamSide) {
		String fromWindow = windowSideTeamName(activeGame, teamSide);
		if (fromWindow != null) {
			return fromWindow;
		}
		if ("Blue".equalsIgnoreCase(teamSide)) {
			return activeGame.blueTeamName();
		}
		if ("Red".equalsIgnoreCase(teamSide)) {
			return activeGame.redTeamName();
		}
		return null;
	}

	/** window 진영별 esportsTeamId 를 매치 메타데이터와 대조해 팀명을 찾는다. 못 찾으면 null. */
	private String windowSideTeamName(ActiveLiveGame activeGame, String teamSide) {
		SideTeamIds sideIds = sideTeamIdsByGame.get(activeGame.gameId());
		if (sideIds == null) {
			return null;
		}
		String sideTeamId = "Blue".equalsIgnoreCase(teamSide) ? sideIds.blue() : sideIds.red();
		if (sideTeamId == null || sideTeamId.isBlank()) {
			return null;
		}
		if (sideTeamId.equals(activeGame.blueEsportsTeamId())) {
			return activeGame.blueTeamName();
		}
		if (sideTeamId.equals(activeGame.redEsportsTeamId())) {
			return activeGame.redTeamName();
		}
		return null;
	}

	/** prev 대비 cur에서 kills(또는 deaths)가 증가한 참가자를 증가분만큼 펼친 목록(참가자 ID 오름차순). */
	private List<Integer> expandByDelta(Map<Integer, Kd> prev, Map<Integer, Kd> cur, boolean useKills) {
		List<Integer> expanded = new ArrayList<>();
		for (Map.Entry<Integer, Kd> entry : new TreeMap<>(cur).entrySet()) {
			int pid = entry.getKey();
			Kd before = prev.get(pid);
			int prevValue = before == null ? 0 : (useKills ? before.kills() : before.deaths());
			int curValue = useKills ? entry.getValue().kills() : entry.getValue().deaths();
			for (int n = 0; n < curValue - prevValue; n++) {
				expanded.add(pid);
			}
		}
		return expanded;
	}

	private Map<Integer, Kd> parseParticipants(JsonNode participantsNode) {
		Map<Integer, Kd> result = new HashMap<>();
		if (participantsNode == null || !participantsNode.isArray()) {
			return result;
		}
		for (JsonNode p : participantsNode) {
			if (!p.path("participantId").isNumber()) {
				continue;
			}
			int pid = p.path("participantId").asInt();
			int kills = p.path("kills").isNumber() ? p.path("kills").asInt() : 0;
			int deaths = p.path("deaths").isNumber() ? p.path("deaths").asInt() : 0;
			result.put(pid, new Kd(kills, deaths));
		}
		return result;
	}

	private Map<Integer, ParticipantMeta> parseMetadata(JsonNode gameMetadata) {
		Map<Integer, ParticipantMeta> result = new HashMap<>();
		if (gameMetadata == null || gameMetadata.isMissingNode()) {
			return result;
		}
		for (String teamKey : new String[] { "blueTeamMetadata", "redTeamMetadata" }) {
			JsonNode arr = gameMetadata.path(teamKey).path("participantMetadata");
			if (!arr.isArray()) {
				continue;
			}
			for (JsonNode p : arr) {
				if (!p.path("participantId").isNumber()) {
					continue;
				}
				int pid = p.path("participantId").asInt();
				String summoner = p.path("summonerName").asText(null);
				String champion = p.path("championId").asText(null);
				result.put(pid, new ParticipantMeta(summoner, champion));
			}
		}
		return result;
	}

	/**
	 * [FCM #21] 피드 window 의 진영별 esportsTeamId 를 기억한다. 세트마다 진영이 스왑되므로
	 * 매치 고정 ID 가 아니라 이 값으로 진영-팀을 맞춰야 한다.
	 */
	private void rememberSideTeamIds(String gameId, JsonNode gameMetadata) {
		if (gameId == null || gameMetadata == null || gameMetadata.isMissingNode()) {
			return;
		}
		String blue = textOrNull(gameMetadata.path("blueTeamMetadata"), "esportsTeamId");
		String red = textOrNull(gameMetadata.path("redTeamMetadata"), "esportsTeamId");
		if (blue != null || red != null) {
			sideTeamIdsByGame.put(gameId, new SideTeamIds(blue, red));
		}
	}

	/** 푸시 문구 한국어 원문과 번역. 번역은 그 언어 기기(member_device.language)로 간다. */
	private record PushText(String title, String body, Map<AppLanguage, LocalizedText> translations) {

		static PushText of(Function<AppLanguage, String> title, Function<AppLanguage, String> body) {
			return new PushText(title.apply(AppLanguage.KO), body.apply(AppLanguage.KO),
					LocalizedText.translations(title, body));
		}
	}

	/** [FCM #21] LIVE_EVENT 푸시 호출. 진영별 esportsTeamId(window 기준)로 이벤트를 일으킨 팀 구독자에게 발송. */
	private void fireLiveEventPush(ActiveLiveGame activeGame, String teamSide, String eventType,
			PushText text, MobilePushMessage spoilerFree, long eventOrder) {
		try {
			SideTeamIds sideIds = sideTeamIdsByGame.get(activeGame.gameId());
			if (sideIds == null) {
				return;
			}
			String actingEsportsTeamId = "Blue".equalsIgnoreCase(teamSide) ? sideIds.blue() : sideIds.red();
			if (actingEsportsTeamId == null || actingEsportsTeamId.isBlank()) {
				return;
			}
			teamLiveEventPushService.notifyLiveEvent(
					activeGame.matchId(),
					activeGame.setNumber() != null ? activeGame.setNumber() : 0,
					eventOrder,
					actingEsportsTeamId,
					eventType,
					text.title(),
					text.body(),
					text.translations(),
					spoilerFree);
		} catch (Exception e) {
			log.warn("[live-notify] live-event FCM failed gameId={} matchId={}: {}",
					activeGame.gameId(), activeGame.matchId(), e.getMessage());
		}
	}

	/* ---------- 푸시 문구 빌더 (경기 흐름을 알 수 있게 상대 카운트를 함께 보여준다) ---------- */

	private String opponentNameOf(ActiveLiveGame activeGame, String teamSide) {
		return teamNameOf(activeGame, "Blue".equalsIgnoreCase(teamSide) ? "Red" : "Blue");
	}

	private String setSuffix(ActiveLiveGame activeGame, AppLanguage language) {
		Integer setNumber = activeGame.setNumber();
		if (setNumber == null || setNumber <= 0) {
			return "";
		}
		return " · " + switch (language) {
			case KO -> setNumber + "세트";
			case EN -> "Game " + setNumber;
			case VI -> "Ván " + setNumber;
		};
	}

	private String dragonEn(String dragonType) {
		if (dragonType == null) {
			return "Dragon";
		}
		return switch (dragonType.toLowerCase(Locale.ROOT)) {
			case "cloud" -> "Cloud Drake";
			case "ocean" -> "Ocean Drake";
			case "mountain" -> "Mountain Drake";
			case "infernal" -> "Infernal Drake";
			case "hextech" -> "Hextech Drake";
			case "chemtech" -> "Chemtech Drake";
			case "elder" -> "Elder Dragon";
			default -> "Dragon";
		};
	}

	private String dragonKo(String dragonType) {
		if (dragonType == null) {
			return "드래곤";
		}
		return switch (dragonType.toLowerCase(Locale.ROOT)) {
			case "cloud" -> "바람용";
			case "ocean" -> "바다용";
			case "mountain" -> "대지용";
			case "infernal" -> "화염용";
			case "hextech" -> "마공학용";
			case "chemtech" -> "화학공학용";
			case "elder" -> "장로용";
			default -> "드래곤";
		};
	}

	/** 초안 — 공식 표기인지 원어민 검수가 필요하다. */
	private String dragonVi(String dragonType) {
		if (dragonType == null) {
			return "Rồng";
		}
		return switch (dragonType.toLowerCase(Locale.ROOT)) {
			case "cloud" -> "Rồng Gió";
			case "ocean" -> "Rồng Nước";
			case "mountain" -> "Rồng Đất";
			case "infernal" -> "Rồng Lửa";
			case "hextech" -> "Rồng Hextech";
			case "chemtech" -> "Rồng Hóa Kỹ";
			case "elder" -> "Rồng Ngàn Tuổi";
			default -> "Rồng";
		};
	}

	private String objectEventTitle(ActiveLiveGame activeGame, String teamSide, String eventType,
			String eventSubType, int valueAfter, AppLanguage language) {
		String acting = teamNameOf(activeGame, teamSide);
		return acting + " " + switch (language) {
			case KO -> switch (eventType) {
				case EVENT_DRAGON -> dragonKo(eventSubType) + " 처치";
				case EVENT_BARON -> "바론 처치";
				case EVENT_TOWER -> valueAfter + "번째 포탑 파괴";
				case EVENT_INHIBITOR -> "억제기 파괴";
				default -> eventType;
			};
			case EN -> switch (eventType) {
				case EVENT_DRAGON -> "slew the " + dragonEn(eventSubType);
				case EVENT_BARON -> "slew Baron";
				case EVENT_TOWER -> "took their " + ordinal(valueAfter) + " tower";
				case EVENT_INHIBITOR -> "destroyed an inhibitor";
				default -> eventType;
			};
			case VI -> switch (eventType) {
				case EVENT_DRAGON -> "đã hạ gục " + dragonVi(eventSubType);
				case EVENT_BARON -> "đã hạ gục Baron";
				case EVENT_TOWER -> "đã phá hủy trụ " + (valueAfter == 1 ? "đầu tiên" : "thứ " + valueAfter);
				case EVENT_INHIBITOR -> "đã phá hủy nhà lính";
				default -> eventType;
			};
		};
	}

	private String objectEventBody(ActiveLiveGame activeGame, String teamSide, String eventType,
			int valueAfter, int opponentValue, AppLanguage language) {
		String acting = teamNameOf(activeGame, teamSide);
		String opponent = opponentNameOf(activeGame, teamSide);
		if (language == AppLanguage.KO && EVENT_DRAGON.equals(eventType)) {
			return acting + " " + valueAfter + "용 vs " + opponentValue + "용 " + opponent
					+ setSuffix(activeGame, language);
		}
		String label = switch (language) {
			case KO -> switch (eventType) {
				case EVENT_BARON -> "바론 ";
				case EVENT_TOWER -> "포탑 ";
				case EVENT_INHIBITOR -> "억제기 ";
				default -> "";
			};
			case EN -> switch (eventType) {
				case EVENT_DRAGON -> "Dragons ";
				case EVENT_BARON -> "Barons ";
				case EVENT_TOWER -> "Towers ";
				case EVENT_INHIBITOR -> "Inhibitors ";
				default -> "";
			};
			case VI -> switch (eventType) {
				case EVENT_DRAGON -> "Rồng: ";
				case EVENT_BARON -> "Baron: ";
				case EVENT_TOWER -> "Trụ: ";
				case EVENT_INHIBITOR -> "Nhà lính: ";
				default -> "";
			};
		};
		String counts = valueAfter + " vs " + opponentValue + " " + opponent;
		// 베트남어는 항목을 앞에 둔다: "Rồng: T1 2 vs 1 GEN".
		return (language == AppLanguage.VI ? label + acting + " " : acting + " " + label)
				+ counts + setSuffix(activeGame, language);
	}

	/**
	 * 킬 알림 문구는 선수명(summonerName)만 쓴다. summonerName 에 팀 태그가 이미 포함되고
	 * ("HLE Zeka"), 태그와 정식 팀명(Hanwha Life Esports)이 달라 팀명을 덧붙이면
	 * "Hanwha Life Esports HLE Zeka" 처럼 중복돼 보인다.
	 */
	private String killEventTitle(ActiveLiveGame activeGame, String killerSide, boolean firstBlood,
			String killerName, String victimName, int teamKillsAfter, AppLanguage language) {
		if (killerName == null) {
			String acting = teamNameOf(activeGame, killerSide);
			return switch (language) {
				case KO -> acting + " " + teamKillsAfter + "킬 달성";
				case EN -> acting + " " + teamKillsAfter + " kills";
				case VI -> acting + " đạt " + teamKillsAfter + " mạng";
			};
		}
		if (firstBlood) {
			return killerName + switch (language) {
				case KO -> " 선취점 달성";
				case EN -> " drew First Blood";
				case VI -> " giành Chiến Công Đầu";
			};
		}
		return killLine(killerName, victimName == null ? opponentNameOf(activeGame, killerSide) : victimName, language);
	}

	private String killLine(String killer, String victim, AppLanguage language) {
		return switch (language) {
			case KO -> killer + "님이 " + victim + "님을 처치했습니다";
			case EN -> killer + " slew " + victim;
			case VI -> killer + " đã hạ gục " + victim;
		};
	}

	private String killEventBody(ActiveLiveGame activeGame, String killerSide, boolean firstBlood,
			String killerName, String victimName, int teamKillsAfter, int opponentKills, AppLanguage language) {
		String acting = teamNameOf(activeGame, killerSide);
		String opponent = opponentNameOf(activeGame, killerSide);
		if (firstBlood && killerName != null && victimName != null) {
			return killLine(killerName, victimName, language) + setSuffix(activeGame, language);
		}
		String counts = acting + " " + teamKillsAfter + " vs " + opponentKills + " " + opponent;
		return switch (language) {
			case KO -> acting + " " + teamKillsAfter + " Kill vs " + opponentKills + " Kill " + opponent;
			case EN -> "Kills " + counts;
			case VI -> "Mạng hạ gục: " + counts;
		} + setSuffix(activeGame, language);
	}

	/* 스포일러 방지를 켠 회원용. 누적 킬·오브젝트 수도 그 세트의 스코어라 뺀다. 베트남어는 초안 — 원어민 검수가 필요하다. */

	private String towerTitleWithoutCount(ActiveLiveGame activeGame, String teamSide, AppLanguage language) {
		return teamNameOf(activeGame, teamSide) + switch (language) {
			case KO -> " 포탑 파괴";
			case EN -> " took a tower";
			case VI -> " đã phá hủy một trụ";
		};
	}

	private String killTitleWithoutCount(ActiveLiveGame activeGame, String killerSide, AppLanguage language) {
		return teamNameOf(activeGame, killerSide) + switch (language) {
			case KO -> " 킬 획득";
			case EN -> " got a kill";
			case VI -> " đã hạ gục đối thủ";
		};
	}

	/** 예: "T1 vs GEN · 3세트". */
	private String bodyWithoutCounts(ActiveLiveGame activeGame, String teamSide, AppLanguage language) {
		return teamNameOf(activeGame, teamSide) + " vs " + opponentNameOf(activeGame, teamSide)
				+ setSuffix(activeGame, language);
	}

	/** 1st, 2nd, 3rd, 4th … 11th·12th·13th 포함. */
	static String ordinal(int n) {
		int mod100 = n % 100;
		String suffix = mod100 >= 11 && mod100 <= 13 ? "th" : switch (n % 10) {
			case 1 -> "st";
			case 2 -> "nd";
			case 3 -> "rd";
			default -> "th";
		};
		return n + suffix;
	}

	private String textOrNull(JsonNode node, String field) {
		if (node == null || node.isMissingNode()) {
			return null;
		}
		JsonNode target = node.path(field);
		if (target.isMissingNode() || target.isNull()) {
			return null;
		}
		String value = target.asText(null);
		return value == null || value.isBlank() ? null : value;
	}

	/** 알림 대상 리그인지 (백오피스 리그 설정 notification_enabled). 폴러(LivePollingScheduler)와 같은 기준. */
	private boolean isNotifiableLeague(String league) {
		return leagueConfigService.isNotificationEnabled(league);
	}

	private LocalDateTime parseFrameTimestamp(String raw) {
		if (raw == null || raw.isBlank()) {
			return null;
		}
		try {
			return LocalDateTime.ofInstant(Instant.parse(raw), ZoneOffset.UTC);
		} catch (Exception e) {
			log.debug("Failed to parse object frame timestamp: {}", raw);
			return null;
		}
	}

	private record Kd(int kills, int deaths) {
	}

	/** [FCM #21] 피드 window 기준 진영별 esportsTeamId. 세트마다 스왑되므로 게임별로 캐시한다. */
	private record SideTeamIds(String blue, String red) {
	}

	private record ParticipantMeta(String summonerName, String champion) {
	}

	private record TeamObjectState(int towers, int barons, int inhibitors, int kills, List<String> dragons) {

		static TeamObjectState from(JsonNode teamNode) {
			int towers = teamNode.path("towers").isNumber() ? teamNode.path("towers").asInt() : 0;
			int barons = teamNode.path("barons").isNumber() ? teamNode.path("barons").asInt() : 0;
			int inhibitors = teamNode.path("inhibitors").isNumber() ? teamNode.path("inhibitors").asInt() : 0;
			int kills = teamNode.path("totalKills").isNumber() ? teamNode.path("totalKills").asInt() : 0;

			List<String> dragons = new ArrayList<>();
			JsonNode dragonNode = teamNode.path("dragons");
			if (dragonNode.isArray()) {
				for (JsonNode dragon : dragonNode) {
					String dragonType = dragon.asText(null);
					if (dragonType != null && !dragonType.isBlank()) {
						dragons.add(dragonType);
					}
				}
			}
			return new TeamObjectState(towers, barons, inhibitors, kills, dragons);
		}
	}

	private record FrameSnapshot(
			LocalDateTime frameTimestampUtc,
			TeamObjectState blue,
			TeamObjectState red,
			Map<Integer, Kd> blueParticipants,
			Map<Integer, Kd> redParticipants) {
	}

	private record ObservedObjectState(
			LocalDateTime frameTimestampUtc,
			TeamObjectState blue,
			TeamObjectState red,
			Map<Integer, Kd> blueParticipants,
			Map<Integer, Kd> redParticipants) {
	}
}
