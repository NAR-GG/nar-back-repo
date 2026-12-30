package com.toy.nar.domain.participant.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.Objects;

/** 추적 Riot 계정이 바뀐 기록 한 줄. 원본이 지워져도 남도록 선수·계정은 연관관계 없이 id 로만 둔다. */
@Entity
@Table(name = "player_riot_account_history", indexes = {
		@Index(name = "idx_player_riot_account_history_player", columnList = "player_id, id")
})
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class PlayerRiotAccountHistory {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@Column(name = "player_id", nullable = false)
	private Long playerId;

	@Column(name = "player_riot_account_id", nullable = false)
	private Long playerRiotAccountId;

	@Column(name = "previous_riot_id", length = 120)
	private String previousRiotId;

	@Column(name = "new_riot_id", nullable = false, length = 120)
	private String newRiotId;

	@Column(name = "previous_platform", length = 20)
	private String previousPlatform;

	@Column(name = "new_platform", nullable = false, length = 20)
	private String newPlatform;

	@Column(name = "previous_puuid", length = 128)
	private String previousPuuid;

	@Column(name = "new_puuid", nullable = false, length = 128)
	private String newPuuid;

	@Column(name = "primary_account", nullable = false)
	private boolean primaryAccount;

	@Enumerated(EnumType.STRING)
	@Column(name = "source", nullable = false, length = 30)
	private PlayerRiotAccountChangeSource source;

	@Column(name = "changed_at", nullable = false)
	private LocalDateTime changedAt;

	/** @param previous 바뀌기 전 식별자. 계정 행이 새로 생겼으면 null. */
	public PlayerRiotAccountHistory(
			PlayerRiotAccount account,
			Identity previous,
			PlayerRiotAccountChangeSource source,
			LocalDateTime changedAt) {
		this(account, previous, Identity.of(account), source, changedAt);
	}

	/** @param current 바뀐 뒤 식별자. 닉네임만 바뀐 기록은 riot_id 컬럼이 아니라 현재 이름을 담는다. */
	public PlayerRiotAccountHistory(
			PlayerRiotAccount account,
			Identity previous,
			Identity current,
			PlayerRiotAccountChangeSource source,
			LocalDateTime changedAt) {
		this.playerId = account.getPlayer().getId();
		this.playerRiotAccountId = account.getId();
		if (previous != null) {
			this.previousRiotId = previous.riotId();
			this.previousPlatform = previous.platform();
			this.previousPuuid = previous.puuid();
		}
		this.newRiotId = current.riotId();
		this.newPlatform = current.platform();
		this.newPuuid = current.puuid();
		this.primaryAccount = account.isPrimaryAccount();
		this.source = Objects.requireNonNull(source, "source must not be null");
		this.changedAt = changedAt;
	}

	public boolean isCreated() {
		return previousPuuid == null;
	}

	/** 이름만 바뀐 게 아니라 다른 계정으로 갈렸는지. 새로 생긴 행은 해당하지 않는다. */
	public boolean isPuuidChanged() {
		return !isCreated() && !previousPuuid.equals(newPuuid);
	}

	/** 이 기록의 전후 어느 쪽에서든 {@code riotId} 라는 이름이 {@code puuid} 에 붙어 있었는지. */
	public boolean links(String riotId, String puuid) {
		return riotId.equalsIgnoreCase(newRiotId) && puuid.equals(newPuuid)
				|| riotId.equalsIgnoreCase(previousRiotId) && puuid.equals(previousPuuid);
	}

	/** 이 기록에서 {@code riotId} 라는 이름이 붙어 있던 puuid. 없으면 null, 전후 모두 같은 이름이면 바뀐 뒤 값. */
	public String puuidOf(String riotId) {
		if (riotId.equalsIgnoreCase(newRiotId)) {
			return newPuuid;
		}
		return riotId.equalsIgnoreCase(previousRiotId) ? previousPuuid : null;
	}

	/** 이력을 남길지 가르는 값. 셋 중 하나라도 다르면 바뀐 것이다. */
	public record Identity(String riotId, String platform, String puuid) {
		public static Identity of(PlayerRiotAccount account) {
			return new Identity(account.getRiotId(), account.getPlatform(), account.getPuuid());
		}

		/** 표시용 현재 이름으로 본 식별자. */
		public static Identity ofCurrentName(PlayerRiotAccount account) {
			return new Identity(account.currentRiotId(), account.getPlatform(), account.getPuuid());
		}
	}
}
