package com.toy.nar.app.mobile.notification;

import com.toy.nar.app.mobile.notification.dto.MemberNotificationListResponse;
import com.toy.nar.common.i18n.AppLanguage;
import com.toy.nar.common.i18n.LocalizedText;
import com.toy.nar.domain.member.entity.Member;
import com.toy.nar.domain.member.entity.MemberNotification;
import com.toy.nar.domain.member.entity.MemberNotificationGroup;
import com.toy.nar.domain.member.entity.MemberNotificationType;
import com.toy.nar.domain.member.repository.MemberNotificationCursor;
import com.toy.nar.domain.member.repository.MemberNotificationFilter;
import com.toy.nar.domain.member.repository.MemberNotificationRepository;
import com.toy.nar.domain.member.repository.MemberRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class MemberNotificationService {

	/** 커서 방식의 첫 페이지를 요청하는 값. 이후에는 응답의 nextCursor 를 그대로 보낸다. */
	static final String FIRST_CURSOR = "first";

	private final MemberNotificationRepository notificationRepository;
	private final MemberRepository memberRepository;

	/**
	 * 푸시 발송 성공 시 알림 피드 1행을 기록한다. 피드 기록 실패가 푸시 흐름을 깨면 안 되므로
	 * 호출부(푸시 서비스)에서 예외를 흡수한다.
	 */
	@Transactional
	public void record(
			Long memberId,
			MemberNotificationType type,
			String title,
			String body,
			Map<String, String> data) {
		record(memberId, type, title, body, data, Map.of());
	}

	/** {@code translations} 는 언어별 앱이 볼 문구. 없는 언어는 한국어 문구를 보여 준다. */
	@Transactional
	public void record(
			Long memberId,
			MemberNotificationType type,
			String title,
			String body,
			Map<String, String> data,
			Map<AppLanguage, LocalizedText> translations) {
		if (memberId == null || type == null || title == null) {
			return;
		}
		Member member = memberRepository.getReferenceById(memberId);
		notificationRepository.save(new MemberNotification(member, type, title, body, data, translations));
	}

	/**
	 * 내가 글을 스크랩한 기록을 남긴다. 방금 한 행동이라 처음부터 읽음이고 푸시는 없다.
	 * 같은 글의 기록이 남아 있으면 지우고 새로 넣어 항상 하나만 둔다.
	 */
	@Transactional
	public void recordScrap(Long memberId, long postId, String postTitle) {
		deleteScrap(memberId, postId);
		Function<AppLanguage, String> title = language -> switch (language) {
			case KO -> "[" + postTitle + "] 글을 스크랩했습니다.";
			case EN -> "You saved the post [" + postTitle + "].";
			case VI -> "Bạn đã lưu bài viết [" + postTitle + "].";
		};
		MemberNotification notification = new MemberNotification(
				memberRepository.getReferenceById(memberId),
				MemberNotificationType.COMMUNITY_SCRAP,
				title.apply(AppLanguage.KO),
				null,
				Map.of("type", MemberNotificationType.COMMUNITY_SCRAP.name(), "postId", String.valueOf(postId)),
				LocalizedText.titles(title));
		notification.markRead();
		notificationRepository.save(notification);
	}

	/** 스크랩을 해제하면 기록도 없앤다. 이미 없으면 아무 일도 하지 않는다. */
	@Transactional
	public void deleteScrap(Long memberId, long postId) {
		notificationRepository.deleteScrapByMemberAndPost(memberId, String.valueOf(postId));
	}

	/**
	 * 여러 구독자에게 같은 알림을 한 번에 기록한다.
	 *
	 * <p>다중 VALUES INSERT 로 직접 넣는다({@code insertAll}). {@code saveAll} 은 이 엔티티에서
	 * 배치가 안 된다 — id 가 {@code GenerationType.IDENTITY} 라 Hibernate 가 INSERT 배치를
	 * 비활성화하고, 그러면 왕복이 구독자 수만큼 난다({@code hibernate.jdbc.batch_size} 무관).
	 * 프로덕션은 앱(EC2 서울)과 DB(OCI 춘천)가 떨어져 있어 왕복당 10ms 대이고, 실측
	 * 2026-08-11 Zeus 구독 1,440명 적재가 약 20초였다. 팬아웃이 발송 전에 피드를 남기므로
	 * 이 시간이 그대로 푸시 지연이 된다.</p>
	 */
	@Transactional
	public void recordAll(
			Collection<Long> memberIds,
			MemberNotificationType type,
			String title,
			String body,
			Map<String, String> data) {
		recordAll(memberIds, type, title, body, data, Map.of());
	}

	@Transactional
	public void recordAll(
			Collection<Long> memberIds,
			MemberNotificationType type,
			String title,
			String body,
			Map<String, String> data,
			Map<AppLanguage, LocalizedText> translations) {
		notificationRepository.insertAll(memberIds, type, title, body, data, translations);
	}

	/**
	 * types·playerIds·unreadOnly 는 AND 로 조합된다. types 와 group 이 둘 다 오면 더 좁은
	 * types 를 따른다. types 없이 group 만 있으면 unreadCount 도 그 묶음 기준이다 — 앱 알림함이
	 * 묶음별로 나뉘어 있어, 경기 알림 미읽음이 커뮤니티 벨 배지에 새면 안 된다.
	 * playerIds·unreadOnly 는 목록만 거르고 unreadCount 에는 영향을 주지 않는다.
	 *
	 * <p>cursor 가 있으면({@link #FIRST_CURSOR} 포함) page 를 무시하고 전체 수를 세지 않는다.</p>
	 */
	public MemberNotificationListResponse getNotifications(
			Long memberId,
			List<MemberNotificationType> types,
			MemberNotificationGroup group,
			List<Long> playerIds,
			boolean unreadOnly,
			String cursor,
			int page,
			int size) {
		requireLogin(memberId);
		int safePage = Math.max(0, page);
		int safeSize = Math.max(1, Math.min(size, 100));
		Set<MemberNotificationType> requestedTypes = nonNullSet(types);
		boolean byGroup = requestedTypes.isEmpty() && group != null;
		MemberNotificationFilter filter = new MemberNotificationFilter(
				byGroup ? group.types() : requestedTypes,
				nonNullSet(playerIds).stream().map(String::valueOf).collect(Collectors.toSet()),
				unreadOnly);

		if (cursor != null) {
			MemberNotificationCursor after =
					FIRST_CURSOR.equals(cursor) ? null : MemberNotificationCursor.decode(cursor);
			// 한 건 더 읽어 다음 페이지가 있는지 본다.
			List<MemberNotification> fetched = notificationRepository.findAfter(memberId, filter, after, safeSize + 1);
			boolean hasNext = fetched.size() > safeSize;
			List<MemberNotification> items = hasNext ? fetched.subList(0, safeSize) : fetched;
			return MemberNotificationListResponse.ofCursor(
					items,
					countUnread(memberId, byGroup ? group : null),
					safeSize,
					hasNext ? MemberNotificationCursor.of(items.getLast()).encode() : null);
		}
		return MemberNotificationListResponse.ofPage(
				notificationRepository.findPage(memberId, filter, safePage, safeSize),
				countUnread(memberId, byGroup ? group : null));
	}

	private long countUnread(Long memberId, MemberNotificationGroup group) {
		return group != null
				? notificationRepository.countByMember_IdAndTypeInAndReadAtIsNull(memberId, group.types())
				: notificationRepository.countByMember_IdAndReadAtIsNull(memberId);
	}

	/** 파라미터가 없으면 null, {@code type=A,} 처럼 빈 값이 섞이면 null 원소가 온다. */
	private static <T> Set<T> nonNullSet(List<T> values) {
		return values == null ? Set.of() : values.stream().filter(Objects::nonNull).collect(Collectors.toSet());
	}

	/** group 이 있으면 그 묶음만 읽음 처리한다 — 커뮤니티 알림함의 '모두 읽음'이 경기 알림을 건드리면 안 된다. */
	@Transactional
	public int markAllRead(Long memberId, MemberNotificationGroup group) {
		requireLogin(memberId);
		if (group != null) {
			return notificationRepository.markAllReadByMemberAndTypes(memberId, group.types(), LocalDateTime.now());
		}
		return notificationRepository.markAllReadByMember(memberId, LocalDateTime.now());
	}

	@Transactional
	public void markRead(Long memberId, Long notificationId) {
		requireLogin(memberId);
		MemberNotification notification = notificationRepository.findByIdAndMember_Id(notificationId, memberId)
				.orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "알림을 찾을 수 없습니다."));
		notification.markRead();
	}

	/** 단건 삭제. 본인 알림이 아니거나 없으면 404. */
	@Transactional
	public void delete(Long memberId, Long notificationId) {
		requireLogin(memberId);
		if (notificationRepository.deleteByIdAndMember_Id(notificationId, memberId) == 0) {
			throw new ResponseStatusException(HttpStatus.NOT_FOUND, "알림을 찾을 수 없습니다.");
		}
	}

	/** 선택 삭제. 이미 없거나 본인 것이 아닌 ID 는 무시하고 실제 삭제 건수를 반환한다. */
	@Transactional
	public int deleteByIds(Long memberId, List<Long> notificationIds) {
		requireLogin(memberId);
		return notificationRepository.deleteByMemberAndIds(memberId, notificationIds);
	}

	/** 회원의 알림을 모두(group 이 있으면 그 묶음만) 삭제하고 삭제 건수를 반환한다. */
	@Transactional
	public int deleteAll(Long memberId, MemberNotificationGroup group) {
		requireLogin(memberId);
		if (group != null) {
			return notificationRepository.deleteAllByMemberAndTypes(memberId, group.types());
		}
		return notificationRepository.deleteAllByMember(memberId);
	}

	/**
	 * 탈퇴한 회원의 토큰도 만료(최대 30분)까지는 유효하다. 예전엔 회원 존재를 확인하지 않아
	 * 탈퇴 후에도 이 API 만 200 + 빈 목록을 돌려줘서(다른 me/** 는 404) 앱이 로그인 상태로 오인했다.
	 * 회원이 없으면 인증 주체가 사라진 것이므로 401 로 응답해 재로그인 흐름을 타게 한다.
	 */
	private void requireLogin(Long memberId) {
		if (memberId == null) {
			throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "로그인이 필요합니다.");
		}
		if (!memberRepository.existsById(memberId)) {
			throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "탈퇴한 회원입니다. 다시 로그인해 주세요.");
		}
	}
}
