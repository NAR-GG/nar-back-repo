package com.toy.nar.domain.member.entity;

import com.toy.nar.common.i18n.AppLanguage;
import com.toy.nar.common.i18n.LocalizedText;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.LocalDateTime;
import java.util.Map;

/**
 * 마이구독 알림 피드 1건. 푸시 발송 성공 시점에 기록된다.
 * 조회 전용에 가깝고, 읽음 처리({@link #markRead()})만 상태를 바꾼다.
 */
@Entity
@Table(name = "member_notification")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class MemberNotification {

	@Id
	@GeneratedValue(strategy = GenerationType.IDENTITY)
	private Long id;

	@ManyToOne(fetch = FetchType.LAZY, optional = false)
	@JoinColumn(name = "member_id", nullable = false)
	private Member member;

	@Enumerated(EnumType.STRING)
	@Column(name = "type", nullable = false, length = 40)
	private MemberNotificationType type;

	@Column(name = "title", nullable = false, length = 255)
	private String title;

	@Column(name = "body", length = 500)
	private String body;

	/** 언어별 앱용 문구. null 이면 한국어 문구를 보여 준다(옛 알림·번역 없는 종류). {@link #textIn} 으로 읽는다. */
	@Column(name = "title_en", length = 255)
	private String titleEn;

	@Column(name = "body_en", length = 500)
	private String bodyEn;

	@Column(name = "title_vi", length = 255)
	private String titleVi;

	@Column(name = "body_vi", length = 500)
	private String bodyVi;

	/** 딥링크·참조 식별자(playerId/matchId/gameId/setNumber 등). 푸시 data 를 그대로 보존한다. */
	@JdbcTypeCode(SqlTypes.JSON)
	@Column(name = "data")
	private Map<String, String> data;

	@Column(name = "read_at")
	private LocalDateTime readAt;

	@Column(name = "created_at", nullable = false, updatable = false)
	private LocalDateTime createdAt;

	public MemberNotification(
			Member member,
			MemberNotificationType type,
			String title,
			String body,
			Map<String, String> data) {
		this(member, type, title, body, data, Map.of());
	}

	public MemberNotification(
			Member member,
			MemberNotificationType type,
			String title,
			String body,
			Map<String, String> data,
			Map<AppLanguage, LocalizedText> translations) {
		this.member = member;
		this.type = type;
		this.title = title;
		this.body = body;
		this.data = data;
		LocalizedText en = translations.get(AppLanguage.EN);
		if (en != null) {
			this.titleEn = en.title();
			this.bodyEn = en.body();
		}
		LocalizedText vi = translations.get(AppLanguage.VI);
		if (vi != null) {
			this.titleVi = vi.title();
			this.bodyVi = vi.body();
		}
		this.createdAt = LocalDateTime.now();
	}

	/** 그 언어로 보여 줄 문구. 번역 제목이 없으면 통째로 한국어, 본문 번역만 없으면 본문만 원문. */
	public LocalizedText textIn(AppLanguage language) {
		String translatedTitle = switch (language) {
			case KO -> null;
			case EN -> titleEn;
			case VI -> titleVi;
		};
		if (translatedTitle == null) {
			return new LocalizedText(title, body);
		}
		String translatedBody = language == AppLanguage.EN ? bodyEn : bodyVi;
		return new LocalizedText(translatedTitle, translatedBody != null ? translatedBody : body);
	}

	public boolean isRead() {
		return readAt != null;
	}

	public void markRead() {
		if (readAt == null) {
			this.readAt = LocalDateTime.now();
		}
	}
}
