package com.toy.nar.app.mobile.push;

import com.toy.nar.domain.member.repository.MemberRepository;
import com.toy.nar.domain.member.repository.dto.MemberQuietHours;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Collection;
import java.util.Set;
import java.util.stream.Collectors;

/** 지금 푸시를 받지 않을 회원(잠자기 구간·전체 푸시 끔·일시 정지 중)을 가려낸다. */
@Slf4j
@Component
@RequiredArgsConstructor
public class QuietHoursResolver {

	/** 잠자기 판정은 KST 기준이다. 주입된 시계의 존이 무엇이든 여기서 고정한다. */
	private static final ZoneId KOREA = ZoneId.of("Asia/Seoul");

	private final MemberRepository memberRepository;
	private final Clock clock;

	/**
	 * [memberIds] 중 지금 푸시를 건너뛸 회원 id. 일시 정지는 종료 시각이 지나면 저절로 풀린다.
	 *
	 * <p>조회가 실패하면 빈 집합을 준다 — 조용해지는 것보다 알림이 나가는 게 낫고,
	 * 이 조회 장애가 푸시 전체를 막아선 안 된다.</p>
	 */
	public Set<Long> quietMemberIds(Collection<Long> memberIds) {
		if (memberIds.isEmpty()) {
			return Set.of();
		}
		LocalDateTime now = LocalDateTime.now(clock.withZone(KOREA));
		try {
			return memberRepository.findQuietHoursByMemberIds(memberIds).stream()
					.filter(quiet -> isMuted(now, quiet))
					.map(MemberQuietHours::memberId)
					.collect(Collectors.toSet());
		} catch (Exception e) {
			log.warn("[push] 수신 제한(전체 끄기·일시 정지·잠자기) 조회 실패 — 끄거나 멈춘 회원 포함 전원에게 발송 members={}", memberIds.size(), e);
			return Set.of();
		}
	}

	private static boolean isMuted(LocalDateTime now, MemberQuietHours quiet) {
		return !quiet.pushEnabled()
				|| (quiet.pausedUntil() != null && now.isBefore(quiet.pausedUntil()))
				|| (quiet.enabled() && isWithin(now.toLocalTime(), quiet.startTime(), quiet.endTime()));
	}

	/** 시작 포함, 종료 제외. start > end 면 자정을 넘는 구간이다. */
	static boolean isWithin(LocalTime now, LocalTime start, LocalTime end) {
		return start.isBefore(end)
				? !now.isBefore(start) && now.isBefore(end)
				: !now.isBefore(start) || now.isBefore(end);
	}
}
