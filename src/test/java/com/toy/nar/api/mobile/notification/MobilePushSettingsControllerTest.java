package com.toy.nar.api.mobile.notification;

import com.toy.nar.app.auth.CookieOAuth2AuthorizationRequestRepository;
import com.toy.nar.app.auth.CustomOAuth2UserService;
import com.toy.nar.app.auth.JwtTokenProvider;
import com.toy.nar.app.auth.OAuth2AuthenticationFailureHandler;
import com.toy.nar.app.auth.OAuth2AuthenticationSuccessHandler;
import com.toy.nar.app.mobile.notification.MobilePushSettingsService;
import com.toy.nar.app.mobile.notification.dto.PushSettingsResponse;
import com.toy.nar.config.SecurityConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.time.OffsetDateTime;
import java.util.List;

import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(MobilePushSettingsController.class)
@ContextConfiguration(classes = {
		MobilePushSettingsController.class,
		SecurityConfig.class
})
@TestPropertySource(properties = {
		"spring.security.oauth2.client.registration.google.client-id=test-client",
		"spring.security.oauth2.client.registration.google.client-secret=test-secret"
})
class MobilePushSettingsControllerTest {

	@Autowired
	private MockMvc mockMvc;

	@MockitoBean
	private MobilePushSettingsService pushSettingsService;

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

	@BeforeEach
	void setUp() {
		when(jwtTokenProvider.validate("valid")).thenReturn(true);
		when(jwtTokenProvider.getMemberId("valid")).thenReturn(1L);
	}

	@Test
	void 로그인하지_않으면_모든_메서드가_401이고_서비스까지_가지_않는다() throws Exception {
		String settings = "/api/mobile/me/push-settings";
		for (var request : List.of(
				get(settings),
				put(settings).contentType(MediaType.APPLICATION_JSON).content("{\"pushEnabled\":false}"),
				put(settings + "/pause").contentType(MediaType.APPLICATION_JSON).content("{\"minutes\":60}"),
				delete(settings + "/pause"))) {
			mockMvc.perform(request).andExpect(status().isUnauthorized());
		}
		verifyNoInteractions(pushSettingsService);
	}

	@Test
	void 일시_정지_응답은_오프셋이_붙은_시각이다() throws Exception {
		when(pushSettingsService.pause(1L, 60)).thenReturn(
				new PushSettingsResponse(true, OffsetDateTime.parse("2027-01-01T13:00:00+09:00")));

		mockMvc.perform(pause("{\"minutes\":60}"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.pushEnabled").value(true))
				.andExpect(jsonPath("$.pausedUntil").value("2027-01-01T13:00:00+09:00"));
	}

	@Test
	void 범위를_벗어난_길이와_빈_값은_400이다() throws Exception {
		for (String body : List.of("{}", "{\"minutes\":0}", "{\"minutes\":10081}")) {
			mockMvc.perform(pause(body)).andExpect(status().isBadRequest());
		}
		mockMvc.perform(loggedInPut("/api/mobile/me/push-settings", "{}")).andExpect(status().isBadRequest());
		verifyNoInteractions(pushSettingsService);
	}

	private static MockHttpServletRequestBuilder pause(String body) {
		return loggedInPut("/api/mobile/me/push-settings/pause", body);
	}

	private static MockHttpServletRequestBuilder loggedInPut(String path, String body) {
		return put(path).header("Authorization", "Bearer valid")
				.contentType(MediaType.APPLICATION_JSON).content(body);
	}
}
