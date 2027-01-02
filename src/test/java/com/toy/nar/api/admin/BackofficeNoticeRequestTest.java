package com.toy.nar.api.admin;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;

class BackofficeNoticeRequestTest {

    @Test
    @DisplayName("sendPush 를 안 보내는 지금 백오피스 화면의 요청은 푸시 없음으로 읽힌다")
    void sendPushDefaultsToFalse() throws Exception {
        var request = Jackson2ObjectMapperBuilder.json().build().readValue(
                "{\"title\":\"t\",\"content\":\"c\",\"pinned\":false,\"promoteUntil\":null,\"published\":true}",
                BackofficeController.NoticeSaveRequest.class);

        assertThat(request.published()).isTrue();
        assertThat(request.sendPush()).isFalse();
    }
}
