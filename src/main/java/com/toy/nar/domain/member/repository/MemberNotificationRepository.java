package com.toy.nar.domain.member.repository;

import com.toy.nar.domain.member.entity.MemberNotification;
import com.toy.nar.domain.member.entity.MemberNotificationType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface MemberNotificationRepository
		extends JpaRepository<MemberNotification, Long>, JpaSpecificationExecutor<MemberNotification>,
		MemberNotificationRepositoryCustom {

	/** 최신순. created_at 이 같은 행이 많아 id 로 순서를 고정한다. */
	Sort LATEST_FIRST = Sort.by(Sort.Direction.DESC, "createdAt", "id");

	default Page<MemberNotification> findPage(Long memberId, MemberNotificationFilter filter, int page, int size) {
		return findAll(filter.toSpecification(memberId, null), PageRequest.of(page, size, LATEST_FIRST));
	}

	/** 커서 다음 {@code limit} 건. 전체 수를 세지 않는다. {@code cursor} 가 null 이면 처음부터. */
	default List<MemberNotification> findAfter(
			Long memberId, MemberNotificationFilter filter, MemberNotificationCursor cursor, int limit) {
		return findBy(filter.toSpecification(memberId, cursor), query -> query.sortBy(LATEST_FIRST).limit(limit).all());
	}

	long countByMember_IdAndReadAtIsNull(Long memberId);

	long countByMember_IdAndTypeInAndReadAtIsNull(Long memberId, Collection<MemberNotificationType> types);

	Optional<MemberNotification> findByIdAndMember_Id(Long id, Long memberId);

	/** 묶음을 지정하지 않는 기존 앱용. 그 앱에 보이지 않는 서비스 공지는 건드리지 않는다. */
	@Modifying(clearAutomatically = true)
	@Query("UPDATE MemberNotification n SET n.readAt = :now WHERE n.member.id = :memberId AND n.readAt IS NULL "
			+ "AND n.type <> com.toy.nar.domain.member.entity.MemberNotificationType.SERVICE_NOTICE")
	int markAllReadByMember(@Param("memberId") Long memberId, @Param("now") LocalDateTime now);

	@Modifying(clearAutomatically = true)
	@Query("UPDATE MemberNotification n SET n.readAt = :now "
			+ "WHERE n.member.id = :memberId AND n.type IN :types AND n.readAt IS NULL")
	int markAllReadByMemberAndTypes(@Param("memberId") Long memberId,
			@Param("types") Collection<MemberNotificationType> types,
			@Param("now") LocalDateTime now);

	int deleteByIdAndMember_Id(Long id, Long memberId);

	/** 묶음을 지정하지 않는 기존 앱용. 그 앱에 보이지 않는 서비스 공지는 지우지 않는다. */
	@Modifying(clearAutomatically = true)
	@Query("DELETE FROM MemberNotification n WHERE n.member.id = :memberId "
			+ "AND n.type <> com.toy.nar.domain.member.entity.MemberNotificationType.SERVICE_NOTICE")
	int deleteAllByMember(@Param("memberId") Long memberId);

	@Modifying(clearAutomatically = true)
	@Query("DELETE FROM MemberNotification n WHERE n.member.id = :memberId AND n.type IN :types")
	int deleteAllByMemberAndTypes(@Param("memberId") Long memberId,
			@Param("types") Collection<MemberNotificationType> types);

	@Modifying(clearAutomatically = true)
	@Query("DELETE FROM MemberNotification n WHERE n.member.id = :memberId AND n.id IN :ids")
	int deleteByMemberAndIds(@Param("memberId") Long memberId, @Param("ids") Collection<Long> ids);

	/**
	 * 게시된 공지를 지금 있는 모든 회원의 알림함에 넣는다. 이후 가입한 회원에게는 생기지 않는다.
	 *
	 * <p>{@code created_at} 을 공지의 {@code published_at} 과 똑같이 둔다 — 아래 수정·삭제가
	 * {@code created_at} 인덱스로 이 공지의 행만 찾는 근거다.</p>
	 */
	@Modifying(flushAutomatically = true)
	@Query(value = """
			INSERT INTO member_notification (member_id, type, title, data, created_at)
			SELECT m.id, 'SERVICE_NOTICE', n.title,
			       JSON_OBJECT('type', 'SERVICE_NOTICE', 'noticeId', CAST(n.id AS CHAR)), n.published_at
			FROM notice n CROSS JOIN member m
			WHERE n.id = :noticeId AND n.published_at IS NOT NULL
			""", nativeQuery = true)
	int insertServiceNotice(@Param("noticeId") Long noticeId);

	/** 공지 제목 수정을 알림함에 반영한다. */
	@Modifying(flushAutomatically = true)
	@Query(value = """
			UPDATE member_notification mn JOIN notice n ON mn.created_at = n.published_at
			SET mn.title = n.title
			WHERE n.id = :noticeId AND mn.type = 'SERVICE_NOTICE'
			  AND JSON_UNQUOTE(JSON_EXTRACT(mn.data, '$.noticeId')) = CAST(n.id AS CHAR)
			""", nativeQuery = true)
	int updateServiceNoticeTitle(@Param("noticeId") Long noticeId);

	/** 공지를 모든 알림함에서 지운다. {@code published_at} 으로 찾으므로 게시를 내리거나 공지를 지우기 전에 부른다. */
	@Modifying(flushAutomatically = true)
	@Query(value = """
			DELETE mn FROM member_notification mn JOIN notice n ON mn.created_at = n.published_at
			WHERE n.id = :noticeId AND mn.type = 'SERVICE_NOTICE'
			  AND JSON_UNQUOTE(JSON_EXTRACT(mn.data, '$.noticeId')) = CAST(n.id AS CHAR)
			""", nativeQuery = true)
	int deleteServiceNotice(@Param("noticeId") Long noticeId);

	/**
	 * 보존 기간이 지난 알림을 타입별로 청크 삭제한다. 삭제한 행 수를 반환한다.
	 *
	 * <p>DB 서버가 RAM 1GB라 한 번에 지우면 언두로그·락이 버티지 못한다. JPQL 은 DELETE 에
	 * LIMIT 을 못 붙이므로 네이티브 쿼리를 쓰고, 메서드마다 트랜잭션을 열어 청크 단위로 커밋한다
	 * (호출부는 트랜잭션 밖이어야 한다).
	 */
	@Transactional
	@Modifying(clearAutomatically = true)
	@Query(value = "DELETE FROM member_notification WHERE type = :type AND created_at < :cutoff LIMIT :chunkSize",
			nativeQuery = true)
	int deleteOlderThanByType(@Param("type") String type,
			@Param("cutoff") LocalDateTime cutoff,
			@Param("chunkSize") int chunkSize);
}
