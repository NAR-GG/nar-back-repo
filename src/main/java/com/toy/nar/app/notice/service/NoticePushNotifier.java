package com.toy.nar.app.notice.service;

import com.toy.nar.app.mobile.push.MobilePushMessage;
import com.toy.nar.app.mobile.push.MobilePushResult;
import com.toy.nar.app.mobile.push.QuietAwarePushSender;
import com.toy.nar.domain.member.entity.MemberNotificationType;
import com.toy.nar.domain.member.repository.MemberDeviceRepository;
import com.toy.nar.domain.member.repository.MemberDeviceToken;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * 공지 푸시. 알림함 적재는 {@link NoticeService} 가 게시와 함께 끝냈고 여기서는 발송만 한다.
 *
 * <p>전 회원 발송은 수십 초가 걸려 백오피스 요청을 붙잡지 않도록 별도 스레드에서 보낸다.
 * 두 번 보내지 않는 쪽을 택했다 — 중간에 실패하거나 파드가 내려가면 남은 회원은 푸시를 못 받고 알림함에서 본다.</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class NoticePushNotifier {

    /** 한 묶음이 실패해도 나머지 회원에게는 나가도록 나눠 보낸다. */
    private static final int MEMBERS_PER_SEND = 500;

    private final MemberDeviceRepository deviceRepository;
    private final QuietAwarePushSender quietAwarePushSender;

    @TransactionalEventListener
    public void onNoticePush(NoticePushEvent event) {
        Thread.ofVirtual().name("notice-push-" + event.noticeId()).start(() -> send(event));
    }

    void send(NoticePushEvent event) {
        Map<Long, List<String>> tokensByMember;
        try {
            tokensByMember = deviceRepository.findActiveTokens().stream().collect(Collectors.groupingBy(
                    MemberDeviceToken::memberId, LinkedHashMap::new,
                    Collectors.mapping(MemberDeviceToken::token, Collectors.toList())));
        } catch (Exception e) {
            log.error("[notice-push] 발송 대상 조회 실패 noticeId={}", event.noticeId(), e);
            return;
        }

        MobilePushMessage message = MobilePushMessage.localized(
                language -> switch (language) {
                    case KO -> "서비스 공지";
                    case EN -> "Service notice";
                    case VI -> "Thông báo dịch vụ";
                },
                language -> event.title(),
                Map.of("type", MemberNotificationType.SERVICE_NOTICE.name(),
                        "noticeId", String.valueOf(event.noticeId())));

        List<Long> memberIds = new ArrayList<>(tokensByMember.keySet());
        int success = 0;
        int failure = 0;
        int skipped = 0;
        for (int start = 0; start < memberIds.size(); start += MEMBERS_PER_SEND) {
            Map<Long, List<String>> chunk = new LinkedHashMap<>();
            memberIds.subList(start, Math.min(start + MEMBERS_PER_SEND, memberIds.size()))
                    .forEach(memberId -> chunk.put(memberId, tokensByMember.get(memberId)));
            try {
                QuietAwarePushSender.Outcome outcome = quietAwarePushSender.send(chunk, message);
                MobilePushResult result = outcome.result();
                success += result.successCount();
                failure += result.failureCount();
                skipped += outcome.skippedMemberIds().size();
                if (!result.invalidTokens().isEmpty()) {
                    deviceRepository.deactivateByFcmTokenIn(result.invalidTokens());
                }
            } catch (Exception e) {
                log.warn("[notice-push] 묶음 발송 실패 noticeId={} members={}", event.noticeId(), chunk.size(), e);
            }
        }
        log.info("[notice-push] 완료 noticeId={} members={} success={} failure={} skippedMembers={}",
                event.noticeId(), memberIds.size(), success, failure, skipped);
    }
}
