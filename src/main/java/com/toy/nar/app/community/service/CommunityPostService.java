package com.toy.nar.app.community.service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import com.toy.nar.app.community.dto.CommunityDtos.LikeToggleResponse;
import com.toy.nar.app.community.dto.CommunityDtos.PostCreateRequest;
import com.toy.nar.app.community.dto.CommunityDtos.PostDetailResponse;
import com.toy.nar.app.community.dto.CommunityDtos.PostListResponse;
import com.toy.nar.app.community.dto.CommunityDtos.PostSummaryResponse;
import com.toy.nar.app.community.dto.CommunityDtos.PostUpdateRequest;
import com.toy.nar.app.community.dto.CommunityDtos.PostViewerResponse;
import com.toy.nar.app.community.dto.CommunityDtos.ScrapItemResponse;
import com.toy.nar.app.community.dto.CommunityDtos.ScrapListResponse;
import com.toy.nar.app.community.dto.CommunityDtos.ScrapToggleResponse;
import com.toy.nar.app.mobile.notification.MemberNotificationService;
import com.toy.nar.common.error.ErrorCode;
import com.toy.nar.common.error.exception.CustomException;
import com.toy.nar.domain.community.entity.CommunityPost;
import com.toy.nar.domain.community.repository.CommunityInteractionRepository;
import com.toy.nar.domain.community.repository.CommunityInteractionRepository.ToggleResult;
import com.toy.nar.domain.community.repository.CommunityPostRepository;
import com.toy.nar.domain.community.repository.CommunityPostRow;
import com.toy.nar.domain.member.entity.Member;
import com.toy.nar.domain.member.repository.MemberRepository;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

@Slf4j
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class CommunityPostService {

	private static final int DEFAULT_PAGE_SIZE = 20;
	private static final int MAX_PAGE_SIZE = 50;
	private static final int PREVIEW_LENGTH = 150;
	private static final int MAX_TITLE_LENGTH = 100;
	private static final int MAX_BODY_LENGTH = 10_000;
	private static final int MAX_IMAGES = 5;
	private static final int MAX_IMAGE_URL_LENGTH = 500; // 컬럼 상한
	private static final int MAX_RAW_BLOCKS_LENGTH = 100_000; // 블록 JSON 원문 안전 상한
	private static final int MIN_SEARCH_LENGTH = 2;
	private static final int MAX_SEARCH_LENGTH = 50;

	/** 목록 썸네일 파생용 파서. static 메서드(toSummary)에서 쓰므로 주입이 아니라 상수다. */
	private static final com.fasterxml.jackson.databind.ObjectMapper SUMMARY_MAPPER =
			new com.fasterxml.jackson.databind.ObjectMapper();

	private final CommunityPostRepository postRepository;
	private final CommunityInteractionRepository interactionRepository;
	private final MemberRepository memberRepository;
	private final CommunityWriteGuard writeGuard;
	private final CommunityBlockValidator blockValidator;
	private final CommunityPollService pollService;
	private final CommunityTesterRegistry testerRegistry;
	private final MemberNotificationService notificationService;
	private final org.springframework.context.ApplicationEventPublisher eventPublisher;
	private final com.toy.nar.app.auth.profile.CloudinarySignatureService cloudinarySignatureService;

	/** 인기순이 보는 기간. 짧으면 글이 거의 없고, 길면 같은 글이 늘 위에 있다(2026-09 홈 개편 결정). */
	static final Duration HOT_WINDOW = Duration.ofDays(7);

	public PostListResponse getPosts(Long boardTeamId, Long cursor, Integer size, String sort, Long viewerId) {
		int pageSize = clampSize(size);
		List<Long> blocked = viewerId == null
				? List.of()
				: interactionRepository.findBlockedMemberIds(viewerId);
		boolean includeTest = testerRegistry.isTester(viewerId);
		boolean hot = "hot".equalsIgnoreCase(sort);
		List<CommunityPostRow> rows = hot
				? postRepository.findHotPage(boardTeamId, LocalDateTime.now().minus(HOT_WINDOW), blocked, pageSize, includeTest)
				: postRepository.findPage(boardTeamId, cursor, blocked, pageSize, includeTest);
		var imagesByPost = imagesByPost(rows);
		List<PostSummaryResponse> posts = rows.stream()
				.map(row -> toSummary(row, imagesByPost.getOrDefault(row.id(), List.of())))
				.toList();
		Long next = hot ? null : nextCursor(rows, pageSize);
		return new PostListResponse(posts, next, boardViewer(boardTeamId, viewerId));
	}

	/**
	 * 쓰기 자격 + 작성 간격 판정. 로그인 상태면 <b>전체 게시판에도</b> 실어 준다 —
	 * 자격은 전체가 항상 통과지만 작성 간격은 전체에도 걸리기 때문이다.
	 *
	 * <p>화면과 데이터가 같이 오게 목록 응답에 실어, 앱이 쓰기 시도(403·429) 전에
	 * 잠금 바를 그리고 글쓰기 버튼을 잠근다.</p>
	 */
	private com.toy.nar.app.community.dto.CommunityDtos.BoardViewerResponse boardViewer(
			Long boardTeamId, Long viewerId) {
		if (viewerId == null) {
			return null;
		}
		return memberRepository.findById(viewerId)
				.map(member -> {
					var result = writeGuard.evaluateBoardWritability(member, boardTeamId);
					return new com.toy.nar.app.community.dto.CommunityDtos.BoardViewerResponse(
							result.canWrite(), result.reason(),
							writeGuard.nextPostWritableAt(viewerId, boardTeamId),
							testerRegistry.isTester(viewerId));
				})
				.orElse(null);
	}

	/**
	 * 키워드 검색(제목·미리보기·평문 본문, 최신순). 목록과 같은 응답 모양이라 앱은
	 * 같은 카드를 쓴다. boardViewer 는 안 싣는다 — 검색 결과에서 글을 쓰지 않는다.
	 *
	 * <p>키워드는 2~50자. 한 글자를 허용하면 사실상 전체 목록을 풀스캔으로 훑게 되고,
	 * 너무 길면 매칭이 없으면서 스캔 비용만 든다.</p>
	 */
	public PostListResponse searchPosts(String keyword, Long cursor, Integer size, Long viewerId) {
		String trimmed = keyword == null ? "" : keyword.trim();
		if (trimmed.length() < MIN_SEARCH_LENGTH || trimmed.length() > MAX_SEARCH_LENGTH) {
			throw new CustomException(ErrorCode.INVALID_INPUT_VALUE);
		}
		int pageSize = clampSize(size);
		List<Long> blocked = viewerId == null
				? List.of()
				: interactionRepository.findBlockedMemberIds(viewerId);
		List<CommunityPostRow> rows = postRepository.searchPage(trimmed, cursor, blocked, pageSize,
				testerRegistry.isTester(viewerId));
		var imagesByPost = imagesByPost(rows);
		List<PostSummaryResponse> posts = rows.stream()
				.map(row -> toSummary(row, imagesByPost.getOrDefault(row.id(), List.of())))
				.toList();
		return new PostListResponse(posts, nextCursor(rows, pageSize), null);
	}

	public PostDetailResponse getPost(long postId, Long viewerId) {
		// 테스트 글(TEST)은 테스터에게만 열린다 — 남은 링크·딥링크로도 남에게 안 보인다.
		CommunityPostRow row = postRepository.findRowById(postId)
				.filter(r -> "VISIBLE".equals(r.status())
						|| ("TEST".equals(r.status()) && testerRegistry.isTester(viewerId)))
				.orElseThrow(() -> new CustomException(ErrorCode.COMMUNITY_POST_NOT_FOUND));

		boolean liked = false;
		boolean scrapped = false;
		boolean mine = false;
		boolean blockedAuthor = false;
		boolean notificationEnabled = true;
		if (viewerId != null) {
			liked = interactionRepository.existsPostLike(postId, viewerId);
			scrapped = interactionRepository.existsScrap(postId, viewerId);
			mine = viewerId.equals(row.authorMemberId());
			notificationEnabled = !interactionRepository.isNotificationMuted(postId, viewerId);
			// 목록은 숨기지만 상세 직진입(딥링크·스크랩 경유)은 자리만 마스킹해서 내려준다.
			blockedAuthor = row.authorMemberId() != null
					&& interactionRepository.findBlockedMemberIds(viewerId).contains(row.authorMemberId());
		}
		PostViewerResponse viewer = new PostViewerResponse(liked, scrapped, mine, blockedAuthor,
				notificationEnabled);
		List<com.toy.nar.app.community.dto.CommunityDtos.PostImageResponse> images = blockedAuthor
				? List.of()
				: postRepository.findVisibleImages(postId).stream()
						.map(img -> new com.toy.nar.app.community.dto.CommunityDtos.PostImageResponse(
								img.id(), img.imageUrl()))
						.toList();
		return new PostDetailResponse(row.id(), row.boardTeamId(), row.boardTeamCode(),
				blockedAuthor ? null : row.title(),
				blockedAuthor ? null : row.body(),
				row.bodyFormat(),
				toAuthor(row), row.viewCount(), row.likeCount(), row.commentCount(),
				row.editedAt() != null, row.createdAt(), viewer, images,
				// 차단한 작성자의 글은 본문처럼 투표도 가린다.
				blockedAuthor ? null : pollService.findForViewer(postId, viewerId));
	}

	@Transactional
	public long create(Long memberId, PostCreateRequest request) {
		Member member = requireMember(memberId);
		String title = requireLength(request.title(), MAX_TITLE_LENGTH);
		writeGuard.checkBoardWritable(member, request.boardTeamId());
		writeGuard.checkPostInterval(memberId, request.boardTeamId());

		ValidatedBody validated = validateBody(request.body(), request.bodyFormat(), request.imageUrls(),
				// 투표만 있는 글은 본문이 비는 게 정상이다 — 질문이 곧 내용.
				request.poll() != null);

		Long authorTeamId = member.getFavoriteTeam() == null ? null : member.getFavoriteTeam().getId();
		CommunityPost post = CommunityPost.builder()
				.boardTeamId(request.boardTeamId())
				.memberId(memberId)
				.authorTeamId(authorTeamId)
				.title(title)
				.body(validated.body())
				.bodyFormat(validated.format())
				.preview(validated.preview())
				.build();
		// 테스터가 test:true 로 올린 글은 TEST 상태 — 목록·상세에서 테스터에게만 보인다.
		// 테스터가 아니면 플래그를 무시한다(일반 사용자가 숨은 글을 만들 수는 없다).
		if (Boolean.TRUE.equals(request.test()) && testerRegistry.isTester(memberId)) {
			post.markTest();
		}
		long postId = postRepository.save(post).getId();
		if (!validated.imageUrls().isEmpty()) {
			postRepository.replaceImages(postId, validated.imageUrls());
		}
		if (request.poll() != null) {
			// 같은 트랜잭션 — 투표 검증 실패면 글도 함께 롤백된다.
			pollService.attachPoll(postId, request.poll());
		}
		return postId;
	}

	@Transactional
	public void update(long postId, Long memberId, PostUpdateRequest request) {
		requireLogin(memberId);
		CommunityPost post = requireVisiblePost(postId);
		if (!post.isAuthor(memberId)) {
			throw new CustomException(ErrorCode.COMMUNITY_NOT_AUTHOR);
		}
		// 수정에서도 빈 본문을 허용한다 — 투표만 있는 글의 제목만 고치는 경우.
		ValidatedBody validated = validateBody(request.body(), request.bodyFormat(),
				request.imageUrls(), true);
		post.edit(requireLength(request.title(), MAX_TITLE_LENGTH),
				validated.body(), validated.format(), validated.preview());
		if ("BLOCKS".equals(validated.format())) {
			// 블록이 이미지의 진실 — 항상 블록에서 추출한 목록으로 동기화한다.
			postRepository.replaceImages(postId, validated.imageUrls());
		} else if (request.imageUrls() != null) {
			// PLAIN 은 기존 계약: null = 이미지 변경 없음, 빈 배열 = 전부 제거
			postRepository.replaceImages(postId, validated.imageUrls());
		}
	}

	@Transactional
	public void delete(long postId, Long memberId) {
		requireLogin(memberId);
		CommunityPost post = requireVisiblePost(postId);
		if (!post.isAuthor(memberId)) {
			throw new CustomException(ErrorCode.COMMUNITY_NOT_AUTHOR);
		}
		post.softDelete();
	}

	/**
	 * 조회수 +1. UPDATE 한 문장짜리 최소 트랜잭션 — 클래스 기본이 readOnly 라 여기만 쓰기로
	 * 연다. 다른 쓰기와 묶지 않으니 락은 찰나고, 틀려도 되는 숫자라 실패는 삼킨다(설계 문서 2장).
	 */
	@Transactional
	public void increaseViewCount(long postId) {
		try {
			postRepository.increaseViewCount(postId);
		} catch (Exception e) {
			log.warn("[community] view_count 증가 실패 postId={}", postId, e);
		}
	}

	@Transactional
	public LikeToggleResponse toggleLike(long postId, Long memberId) {
		requireLogin(memberId);
		CommunityPost post = requireVisiblePost(postId);
		ToggleResult result = interactionRepository.togglePostLike(postId, memberId);
		int likeCount = switch (result) {
			case ADDED -> postRepository.applyLikeDelta(postId, 1);
			case REMOVED -> postRepository.applyLikeDelta(postId, -1);
			case ALREADY_ADDED -> postRepository.applyLikeDelta(postId, 0);
		};
		if (result == ToggleResult.ADDED) {
			// 알림(원글 작성자)은 커밋 후 리스너가 보낸다 — 최초 1회 dedupe 도 리스너 몫.
			memberRepository.findById(memberId).ifPresent(actor ->
					eventPublisher.publishEvent(new CommunityPostLikedEvent(
							postId, memberId, actor.getNickname(), post.getMemberId(), post.getTitle())));
		}
		return new LikeToggleResponse(result != ToggleResult.REMOVED, likeCount);
	}

	/** 이 글의 알림 켬/끔 토글. mute 행 존재 = 끔 — 응답은 켜짐 여부로 뒤집어 준다. */
	@Transactional
	public com.toy.nar.app.community.dto.CommunityDtos.NotificationToggleResponse toggleNotification(
			long postId, Long memberId) {
		requireLogin(memberId);
		requireVisiblePost(postId);
		ToggleResult result = interactionRepository.toggleNotificationMute(postId, memberId);
		// ADDED = mute 생성(끔), REMOVED = mute 해제(켬). 중복 생성 레이스는 끔 유지.
		return new com.toy.nar.app.community.dto.CommunityDtos.NotificationToggleResponse(
				result == ToggleResult.REMOVED);
	}

	/**
	 * 스크랩과 소식함 기록을 한 트랜잭션에서 바꾼다 — 커밋 후 리스너로 남기면 연타 때 순서가 뒤집혀
	 * 해제한 글의 기록이 남을 수 있다.
	 *
	 * <p>동시 요청의 데드락(500)을 두 가지로 막는다. 기본 격리(REPEATABLE READ)에서는 없는 행을 지우는
	 * DELETE 가 갭 락을 잡으므로 READ COMMITTED 로 낮춘다. 방금 해제된 행이 남아 있으면 INSERT 의 중복
	 * 검사도 갭을 잠그므로 같은 글의 토글은 글 행 락으로 순서대로 처리한다.</p>
	 */
	@Transactional(isolation = Isolation.READ_COMMITTED)
	public ScrapToggleResponse toggleScrap(long postId, Long memberId) {
		requireLogin(memberId);
		CommunityPost post = requireVisiblePost(postId);
		interactionRepository.lockPost(postId);
		ToggleResult result = interactionRepository.toggleScrap(postId, memberId);
		if (result == ToggleResult.REMOVED) {
			notificationService.deleteScrap(memberId, postId);
		} else if (result == ToggleResult.ADDED
				// 차단한 작성자의 글 제목은 다른 커뮤니티 알림처럼 소식함에 나타나지 않게 한다.
				&& !interactionRepository.findBlockedMemberIds(memberId).contains(post.getMemberId())) {
			notificationService.recordScrap(memberId, postId, post.getTitle());
		}
		return new ScrapToggleResponse(result != ToggleResult.REMOVED);
	}

	public PostListResponse getMyPosts(Long memberId, Long cursor, Integer size) {
		requireLogin(memberId);
		int pageSize = clampSize(size);
		List<CommunityPostRow> rows = postRepository.findMyPostPage(memberId, cursor, pageSize, testerRegistry.isTester(memberId));
		var imagesByPost = imagesByPost(rows);
		List<PostSummaryResponse> posts = rows.stream()
				.map(row -> toSummary(row, imagesByPost.getOrDefault(row.id(), List.of())))
				.toList();
		return new PostListResponse(posts, nextCursor(rows, pageSize), null);
	}

	public com.toy.nar.app.community.dto.CommunityDtos.LikedPostListResponse getMyLikedPosts(
			Long memberId, Long cursor, Integer size) {
		requireLogin(memberId);
		int pageSize = clampSize(size);
		List<CommunityPostRow> rows = postRepository.findLikedPage(memberId, cursor, pageSize, testerRegistry.isTester(memberId));
		var imagesByPost = imagesByPost(rows);
		var items = rows.stream()
				.map(row -> new com.toy.nar.app.community.dto.CommunityDtos.LikedPostItemResponse(
						row.scrapId(), toSummary(row, imagesByPost.getOrDefault(row.id(), List.of()))))
				.toList();
		Long nextCursor = rows.size() < pageSize ? null : rows.get(rows.size() - 1).scrapId();
		return new com.toy.nar.app.community.dto.CommunityDtos.LikedPostListResponse(items, nextCursor);
	}

	public ScrapListResponse getMyScraps(Long memberId, Long cursor, Integer size) {
		requireLogin(memberId);
		int pageSize = clampSize(size);
		List<CommunityPostRow> rows = postRepository.findScrapPage(memberId, cursor, pageSize, testerRegistry.isTester(memberId));
		var imagesByPost = imagesByPost(rows);
		List<ScrapItemResponse> items = rows.stream()
				.map(row -> new ScrapItemResponse(row.scrapId(),
						toSummary(row, imagesByPost.getOrDefault(row.id(), List.of()))))
				.toList();
		Long nextCursor = rows.size() < pageSize ? null : rows.get(rows.size() - 1).scrapId();
		return new ScrapListResponse(items, nextCursor);
	}

	/* ---------- 내부 ---------- */

	static PostSummaryResponse toSummary(CommunityPostRow row,
			List<com.toy.nar.domain.community.repository.CommunityPostImageRow> images) {
		// BLOCKS 는 body 가 JSON 이라 절단하면 미리보기가 깨진다 — 저장 시 계산한 preview 사용.
		String preview = "BLOCKS".equals(row.bodyFormat())
				? (row.preview() == null ? "" : row.preview())
				: (row.body().length() <= PREVIEW_LENGTH
						? row.body()
						: row.body().substring(0, PREVIEW_LENGTH));
		// 첨부 사진이 없어도 본문에 유튜브 임베드·링크 카드가 있으면 그 썸네일을 쓴다 —
		// 클립 공유 글이 목록에서 빈 줄로 보이면 안 된다(v1.0.23 피드백).
		String thumbnailUrl = images.isEmpty()
				? embedThumbnail(row)
				: images.get(0).imageUrl();
		return new PostSummaryResponse(row.id(), row.boardTeamId(), row.boardTeamCode(), row.title(), preview,
				toAuthor(row), row.viewCount(), row.likeCount(), row.commentCount(),
				row.editedAt() != null, row.createdAt(), thumbnailUrl, images.size(), row.hasPoll());
	}

	/**
	 * 블록 본문에서 목록 썸네일로 쓸 이미지를 찾는다 — 유튜브 임베드는 영상
	 * 썸네일(img.youtube.com), 링크 카드는 저장된 OG 이미지. 없으면 null.
	 *
	 * <p>파생값이라 저장하지 않는다(썸네일 규칙이 바뀌면 배포만으로 반영된다).
	 * 목록 한 페이지에서 블록 글만 파싱하고, 첫 후보를 찾으면 멈춘다.</p>
	 */
	static String embedThumbnail(CommunityPostRow row) {
		if (!"BLOCKS".equals(row.bodyFormat())) {
			return null;
		}
		try {
			com.fasterxml.jackson.databind.JsonNode blocks =
					SUMMARY_MAPPER.readTree(row.body());
			if (!blocks.isArray()) {
				return null;
			}
			for (com.fasterxml.jackson.databind.JsonNode block : blocks) {
				String type = block.path("type").asText("");
				if ("embed".equals(type) && "youtube".equals(block.path("provider").asText(""))) {
					String videoId = youtubeVideoId(block.path("url").asText(""));
					if (videoId != null) {
						return "https://img.youtube.com/vi/" + videoId + "/hqdefault.jpg";
					}
				}
				if ("link".equals(type) && block.hasNonNull("imageUrl")) {
					return block.path("imageUrl").asText();
				}
			}
		} catch (Exception e) {
			// 목록 썸네일은 있으면 좋은 값이다 — 파싱 실패로 목록이 깨지면 안 된다.
			log.debug("[community] 임베드 썸네일 추출 실패 postId={}", row.id());
		}
		return null;
	}

	/** youtu.be/{id}, watch?v={id}, /shorts|embed|live/{id} 에서 영상 id 추출. */
	private static String youtubeVideoId(String url) {
		try {
			java.net.URI uri = java.net.URI.create(url.trim());
			String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(java.util.Locale.ROOT);
			if (host.endsWith("youtu.be")) {
				String path = uri.getPath();
				return path == null || path.length() <= 1 ? null : path.substring(1).split("/")[0];
			}
			if (host.contains("youtube.com")) {
				String query = uri.getQuery();
				if (query != null) {
					for (String param : query.split("&")) {
						if (param.startsWith("v=")) {
							return param.substring(2);
						}
					}
				}
				String[] segments = uri.getPath() == null ? new String[0] : uri.getPath().split("/");
				for (int i = 0; i < segments.length - 1; i++) {
					if (segments[i].equals("shorts") || segments[i].equals("embed")
							|| segments[i].equals("live")) {
						return segments[i + 1];
					}
				}
			}
		} catch (IllegalArgumentException e) {
			return null;
		}
		return null;
	}

	/** 페이지의 글 id 들로 VISIBLE 사진을 한 방에 긁어 post_id 로 접는다(썸네일·개수용). */
	private java.util.Map<Long, List<com.toy.nar.domain.community.repository.CommunityPostImageRow>> imagesByPost(
			List<CommunityPostRow> rows) {
		if (rows.isEmpty()) {
			return java.util.Map.of();
		}
		return postRepository.findVisibleImagesByPostIds(rows.stream().map(CommunityPostRow::id).toList())
				.stream()
				.collect(java.util.stream.Collectors.groupingBy(
						com.toy.nar.domain.community.repository.CommunityPostImageRow::postId));
	}

	/** 검증이 끝난 본문. PLAIN 은 preview=null(목록에서 body 절단), BLOCKS 는 저장 시 계산. */
	record ValidatedBody(String body, String format, String preview, List<String> imageUrls) {
	}

	/**
	 * PLAIN 은 기존 규칙(본문 1만자 + imageUrls 검증). BLOCKS 는 블록 JSON 을 파싱·정규화하고
	 * 이미지도 블록에서 추출한다 — imageUrls 파라미터는 무시된다(블록이 진실).
	 * 블록 JSON 원문은 텍스트 1만자 + 메타라 10K 를 넘을 수 있어 원문 자체는 100K 로만 막는다.
	 */
	private ValidatedBody validateBody(String body, String bodyFormat, List<String> imageUrls,
			boolean allowEmptyBody) {
		if ("BLOCKS".equals(bodyFormat)) {
			if (body == null || body.isBlank() || body.length() > MAX_RAW_BLOCKS_LENGTH) {
				throw new CustomException(ErrorCode.INVALID_INPUT_VALUE);
			}
			var parsed = blockValidator.validate(body, allowEmptyBody);
			return new ValidatedBody(parsed.normalizedBody(), "BLOCKS", parsed.preview(), parsed.imageUrls());
		}
		if (bodyFormat != null && !"PLAIN".equals(bodyFormat)) {
			throw new CustomException(ErrorCode.INVALID_INPUT_VALUE);
		}
		return new ValidatedBody(requireLength(body, MAX_BODY_LENGTH), "PLAIN", null,
				validateImageUrls(imageUrls));
	}

	private List<String> validateImageUrls(List<String> imageUrls) {
		if (imageUrls == null || imageUrls.isEmpty()) {
			return List.of();
		}
		if (imageUrls.size() > MAX_IMAGES) {
			throw new CustomException(ErrorCode.INVALID_INPUT_VALUE);
		}
		for (String url : imageUrls) {
			// 서명 업로드를 거친 우리 Cloudinary URL 만 — 외부 URL 주입(핫링크·우회 첨부)을 막는다
			if (!cloudinarySignatureService.isOurSecureUrl(url) || url.length() > MAX_IMAGE_URL_LENGTH) {
				throw new CustomException(ErrorCode.INVALID_INPUT_VALUE);
			}
		}
		return imageUrls;
	}

	static com.toy.nar.app.community.dto.CommunityDtos.AuthorResponse toAuthor(CommunityPostRow row) {
		if (row.authorMemberId() == null) {
			return null; // 탈퇴한 사용자 — 앱이 자리 문구를 그린다
		}
		return new com.toy.nar.app.community.dto.CommunityDtos.AuthorResponse(
				row.authorMemberId(), row.authorName() + "#" + row.authorTag(),
				row.authorProfileImageUrl(), row.authorTeamId(), row.authorTeamCode(), row.authorTeamImageUrl());
	}

	private static Long nextCursor(List<CommunityPostRow> rows, int pageSize) {
		return rows.size() < pageSize ? null : rows.get(rows.size() - 1).id();
	}

	private CommunityPost requireVisiblePost(long postId) {
		return postRepository.findById(postId)
				.filter(CommunityPost::isVisible)
				.orElseThrow(() -> new CustomException(ErrorCode.COMMUNITY_POST_NOT_FOUND));
	}

	private Member requireMember(Long memberId) {
		requireLogin(memberId);
		return memberRepository.findById(memberId)
				.orElseThrow(() -> new CustomException(ErrorCode.COMMUNITY_LOGIN_REQUIRED));
	}

	static void requireLogin(Long memberId) {
		if (memberId == null) {
			throw new CustomException(ErrorCode.COMMUNITY_LOGIN_REQUIRED);
		}
	}

	static String requireLength(String value, int maxLength) {
		if (value == null || value.isBlank() || value.trim().length() > maxLength) {
			throw new CustomException(ErrorCode.INVALID_INPUT_VALUE);
		}
		return value.trim();
	}

	int clampSize(Integer size) {
		if (size == null) {
			return DEFAULT_PAGE_SIZE;
		}
		return Math.max(1, Math.min(size, MAX_PAGE_SIZE));
	}
}
