package com.toy.nar.app.mobile.push;

import com.toy.nar.common.i18n.AppLanguage;
import com.toy.nar.domain.member.repository.MemberDeviceRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 알림 잠자기·전체 푸시 끄기·일시 정지를 반영해 멀티캐스트한다.
 *
 * <p>잠자기 시간대이거나 푸시를 끈·멈춘 회원에게는 <b>푸시를 아예 보내지 않고</b> 건너뛴다. 소리만 죽여 OS 알림창에
 * 조용히 쌓는 방식도 가능했지만, 아침에 알림창이 밤 알림으로 도배되는 게 문의 원문("밤에도
 * 너무 많이 온다")과 어긋난다. 알림함(마이구독 피드)에는 그대로 기록되므로 앱을 열면 다 보인다.</p>
 *
 * <p>보낼 대상은 한 번에 몰아 보낸다. 회원별로 쪼개지 않는다 — 2026-08-04 프로덕션에서 구독자
 * 1,502명 개별 발송이 472초 걸려 솔랭 폴 스레드를 통째로 막은 적이 있다.</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class QuietAwarePushSender {

	private final MobilePushGateway pushGateway;
	private final QuietHoursResolver quietHoursResolver;
	private final MemberDeviceRepository deviceRepository;

	/**
	 * 발송 결과.
	 *
	 * @param result           실제로 발송한 건의 결과. 건너뛴 회원은 여기 없다.
	 * @param skippedMemberIds 잠자기·푸시 끔·일시 정지라 발송하지 않은 회원. 호출처가 알림함에만 기록하고
	 *                         재예약되지 않게 마감해야 한다.
	 */
	public record Outcome(MobilePushResult result, List<Long> skippedMemberIds) {

		/** 건너뛴 회원인지. 호출처가 발송 성공/실패를 가릴 때 이들을 제외하는 데 쓴다. */
		public boolean isSkipped(Long memberId) {
			return skippedMemberIds.contains(memberId);
		}
	}

	public Outcome send(Map<Long, List<String>> tokensByMember, MobilePushMessage message) {
		Set<Long> quietMemberIds = quietHoursResolver.quietMemberIds(tokensByMember.keySet());

		List<Long> skipped = new ArrayList<>();
		List<String> sendTokens = new ArrayList<>();
		tokensByMember.forEach((memberId, tokens) -> {
			if (quietMemberIds.contains(memberId)) {
				skipped.add(memberId);
			} else {
				sendTokens.addAll(tokens);
			}
		});

		if (sendTokens.isEmpty()) {
			return new Outcome(
					new MobilePushResult(0, 0, List.of(), List.of()),
					List.copyOf(skipped));
		}
		return new Outcome(sendByLanguage(sendTokens, message), List.copyOf(skipped));
	}

	/**
	 * 번역이 있으면 기기 언어별로 묶어 따로 보낸다. 결과는 하나로 합친다 —
	 * 호출처는 토큰별 성공·무효를 보므로 어느 묶음에서 나왔는지 몰라도 된다.
	 */
	private MobilePushResult sendByLanguage(List<String> tokens, MobilePushMessage message) {
		if (message.translations().isEmpty()) {
			return pushGateway.send(tokens, message);
		}
		Map<AppLanguage, List<String>> groups;
		try {
			groups = groupByLanguage(tokens, message.translations().keySet());
		} catch (Exception e) {
			// 언어를 몰라도 알림은 나가야 한다(잠자기 조회 실패 = 전원 발송과 같은 원칙). 전원 한국어로.
			log.warn("[push] 기기 언어 조회 실패 — 전원 한국어로 보낸다 tokens={}: {}", tokens.size(), e.getMessage());
			return pushGateway.send(tokens, message);
		}
		// 한 묶음이 예외로 끝나도 다른 묶음 결과는 살린다 — 통째로 던지면 호출처가 전원을 FAILED 로 남겨
		// 이미 받은 쪽까지 재발송된다. 전부 실패할 때만 던진다(묶음이 하나일 때와 같은 실패 의미).
		List<MobilePushResult> results = new ArrayList<>();
		RuntimeException error = null;
		int failedGroups = 0;
		PushDispatch dispatch = new PushDispatch();
		for (Map.Entry<AppLanguage, List<String>> group : groups.entrySet()) {
			List<String> groupTokens = group.getValue();
			try {
				results.add(pushGateway.send(groupTokens, message.in(group.getKey()), dispatch));
			} catch (RuntimeException e) {
				log.warn("[push] {} 묶음 발송 실패 tokens={}: {}", group.getKey(), groupTokens.size(), e.getMessage());
				if (error != null && error != e) {
					e.addSuppressed(error);
				}
				error = e;
				failedGroups++;
				results.add(failed(groupTokens));
			}
		}
		if (failedGroups == groups.size()) {
			throw error;
		}
		return merge(results);
	}

	/**
	 * 언어별 토큰 묶음(빈 묶음은 없다). 묶음 안에서는 원래 순서를 지킨다(팬아웃 테스트·로그가 토큰 순서를 본다).
	 * 순서는 {@link AppLanguage} 선언순 — 대다수인 한국어가 먼저라 다른 묶음 왕복만큼 늦어지지 않는다.
	 */
	private Map<AppLanguage, List<String>> groupByLanguage(List<String> tokens, Set<AppLanguage> translated) {
		Map<String, AppLanguage> languageByToken = new HashMap<>();
		deviceRepository.findTokenLanguages(tokens, translated.stream().map(AppLanguage::code).toList())
				.forEach(row -> languageByToken.put(row.token(), AppLanguage.fromCode(row.language())));
		Map<AppLanguage, List<String>> groups = new EnumMap<>(AppLanguage.class);
		for (String token : tokens) {
			groups.computeIfAbsent(languageByToken.getOrDefault(token, AppLanguage.KO), key -> new ArrayList<>())
					.add(token);
		}
		return groups;
	}

	private static MobilePushResult merge(List<MobilePushResult> results) {
		return new MobilePushResult(
				results.stream().mapToInt(MobilePushResult::successCount).sum(),
				results.stream().mapToInt(MobilePushResult::failureCount).sum(),
				results.stream().flatMap(result -> result.invalidTokens().stream()).toList(),
				results.stream().flatMap(result -> result.successTokens().stream()).toList());
	}

	/** 예외로 끝난 묶음 — 성공 토큰 없이 전부 실패로 센다(무효 토큰 아님 — 비활성화하지 않는다). */
	private static MobilePushResult failed(List<String> tokens) {
		return new MobilePushResult(0, tokens.size(), List.of(), List.of());
	}
}
