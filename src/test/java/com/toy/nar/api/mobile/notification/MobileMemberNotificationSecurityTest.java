package com.toy.nar.api.mobile.notification;

import com.toy.nar.app.auth.CookieOAuth2AuthorizationRequestRepository;
import com.toy.nar.app.auth.CustomOAuth2UserService;
import com.toy.nar.app.auth.JwtTokenProvider;
import com.toy.nar.app.auth.OAuth2AuthenticationFailureHandler;
import com.toy.nar.app.auth.OAuth2AuthenticationSuccessHandler;
import com.toy.nar.app.mobile.notification.MemberNotificationService;
import com.toy.nar.config.SecurityConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.http.HttpMethod;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 알림 API 전 경로가 실제 {@link SecurityConfig} 에서 토큰 없이 401 이고 서비스까지 가지 않는지 확인한다. */
@WebMvcTest(MobileMemberNotificationController.class)
@ContextConfiguration(classes = {MobileMemberNotificationController.class, SecurityConfig.class})
@TestPropertySource(properties = {
		"spring.security.oauth2.client.registration.google.client-id=test-client",
		"spring.security.oauth2.client.registration.google.client-secret=test-secret"
})
class MobileMemberNotificationSecurityTest {

	private static final String URL = "/api/mobile/me/notifications";

	@Autowired
	private MockMvc mockMvc;

	@MockitoBean
	private MemberNotificationService notificationService;

	@MockitoBean
	private JwtTokenProvider jwtTokenProvider;

	@MockitoBean
	private CustomOAuth2UserService customOAuth2UserService;

	@MockitoBean
	private OAuth2AuthenticationSuccessHandler successHandler;

	@MockitoBean
	private OAuth2AuthenticationFailureHandler failureHandler;

	@MockitoBean
	private CookieOAuth2AuthorizationRequestRepository authorizationRequestRepository;

	@ParameterizedTest
	@CsvSource({
			"GET, ''",
			"GET, ?group=SUBSCRIPTION&cursor=first",
			"POST, /read",
			"POST, /read?group=SUBSCRIPTION",
			"POST, /1/read",
			"POST, /delete",
			"DELETE, ''",
			"DELETE, ?group=SUBSCRIPTION",
			"DELETE, /1"
	})
	void 토큰이_없으면_401이고_서비스를_부르지_않는다(String method, String path) throws Exception {
		mockMvc.perform(request(HttpMethod.valueOf(method), URL + path)
						.contentType("application/json")
						.content("{\"ids\":[1]}"))
				.andExpect(status().isUnauthorized());

		verifyNoInteractions(notificationService);
	}

	@Test
	void 유효한_토큰이면_선택_삭제가_토큰의_회원으로_실행된다() throws Exception {
		when(jwtTokenProvider.validate("valid")).thenReturn(true);
		when(jwtTokenProvider.getMemberId("valid")).thenReturn(7L);

		mockMvc.perform(post(URL + "/delete")
						.header("Authorization", "Bearer valid")
						.contentType("application/json")
						.content("{\"ids\":[1]}"))
				.andExpect(status().isOk());

		verify(notificationService).deleteByIds(7L, List.of(1L));
	}
}
