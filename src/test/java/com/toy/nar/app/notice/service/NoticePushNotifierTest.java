package com.toy.nar.app.notice.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.toy.nar.app.mobile.push.MobilePushResult;
import com.toy.nar.app.mobile.push.QuietAwarePushSender;
import com.toy.nar.domain.member.repository.MemberDeviceRepository;
import com.toy.nar.domain.member.repository.MemberDeviceToken;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.LongStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class NoticePushNotifierTest {

    private final MemberDeviceRepository deviceRepository = mock(MemberDeviceRepository.class);
    private final QuietAwarePushSender sender = mock(QuietAwarePushSender.class);

    @Test
    @DisplayName("한 묶음이 실패해도 나머지 회원에게 보내고, 무효 토큰은 비활성화한다")
    void failedChunkDoesNotStopTheRest() {
        when(deviceRepository.findActiveTokens()).thenReturn(LongStream.rangeClosed(1, 1200)
                .mapToObj(id -> new MemberDeviceToken(id, "t" + id)).toList());
        List<Integer> chunkSizes = new ArrayList<>();
        when(sender.send(anyMap(), any())).thenAnswer(call -> {
            chunkSizes.add(call.<java.util.Map<?, ?>>getArgument(0).size());
            if (chunkSizes.size() == 1) {
                throw new IllegalStateException("FCM 장애");
            }
            return new QuietAwarePushSender.Outcome(
                    new MobilePushResult(1, 1, List.of("dead" + chunkSizes.size()), List.of()), List.of());
        });

        new NoticePushNotifier(deviceRepository, sender).send(new NoticePushEvent(7L, "공지"));

        assertThat(chunkSizes).containsExactly(500, 500, 200);
        verify(deviceRepository).deactivateByFcmTokenIn(List.of("dead2"));
        verify(deviceRepository).deactivateByFcmTokenIn(List.of("dead3"));
    }
}
