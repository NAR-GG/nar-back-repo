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

	@Modifying(clearAutomatically = true)
	@Query("UPDATE MemberNotification n SET n.readAt = :now WHERE n.member.id = :memberId AND n.readAt IS NULL")
	int markAllReadByMember(@Param("memberId") Long memberId, @Param("now") LocalDateTime now);

	@Modifying(clearAutomatically = true)
	@Query("UPDATE MemberNotification n SET n.readAt = :now "
			+ "WHERE n.member.id = :memberId AND n.type IN :types AND n.readAt IS NULL")
	int markAllReadByMemberAndTypes(@Param("memberId") Long memberId,
			@Param("types") Collection<MemberNotificationType> types,
			@Param("now") LocalDateTime now);

	int deleteByIdAndMember_Id(Long id, Long memberId);

	@Modifying(clearAutomatically = true)
	@Query("DELETE FROM MemberNotification n WHERE n.member.id = :memberId")
	int deleteAllByMember(@Param("memberId") Long memberId);

	@Modifying(clearAutomatically = true)
	@Query("DELETE FROM MemberNotification n WHERE n.member.id = :memberId AND n.type IN :types")
	int deleteAllByMemberAndTypes(@Param("memberId") Long memberId,
			@Param("types") Collection<MemberNotificationType> types);

	@Modifying(clearAutomatically = true)
	@Query("DELETE FROM MemberNotification n WHERE n.member.id = :memberId AND n.id IN :ids")
	int deleteByMemberAndIds(@Param("memberId") Long memberId, @Param("ids") Collection<Long> ids);

	/** 글 하나에 대한 내 스크랩 기록을 지운다. (member_id, type) 인덱스로 내 스크랩 행만 읽는다. */
	@Modifying(clearAutomatically = true)
	@Query(value = "DELETE FROM member_notification WHERE member_id = :memberId AND type = 'COMMUNITY_SCRAP' "
			+ "AND JSON_UNQUOTE(JSON_EXTRACT(data, '$.postId')) = :postId", nativeQuery = true)
	int deleteScrapByMemberAndPost(@Param("memberId") Long memberId, @Param("postId") String postId);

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
