package com.toy.nar.api.mobile.notification;

import com.toy.nar.app.auth.CookieOAuth2AuthorizationRequestRepository;
import com.toy.nar.app.auth.CustomOAuth2UserService;
import com.toy.nar.app.auth.JwtTokenProvider;
import com.toy.nar.app.auth.OAuth2AuthenticationFailureHandler;
import com.toy.nar.app.auth.OAuth2AuthenticationSuccessHandler;
import com.toy.nar.app.mobile.notification.MobileSpoilerSettingsService;
import com.toy.nar.app.mobile.notification.dto.SpoilerSettingsResponse;
import com.toy.nar.app.mobile.notification.dto.SpoilerSettingsUpdateRequest;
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

import java.util.List;

import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(MobileSpoilerSettingsController.class)
@ContextConfiguration(classes = {
		MobileSpoilerSettingsController.class,
		SecurityConfig.class
})
@TestPropertySource(properties = {
		"spring.security.oauth2.client.registration.google.client-id=test-client",
		"spring.security.oauth2.client.registration.google.client-secret=test-secret"
})
class MobileSpoilerSettingsControllerTest {

	@Autowired
	private MockMvc mockMvc;

	@MockitoBean
	private MobileSpoilerSettingsService spoilerSettingsService;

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

	private static final String PATH = "/api/mobile/me/spoiler-settings";
	private static final String BODY =
			"{\"inAppResultHidden\":true,\"pushScoreHidden\":false,\"widgetScoreHidden\":true}";

	@Test
	void 로그인하지_않으면_401이고_서비스까지_가지_않는다() throws Exception {
		for (var request : List.of(get(PATH), put(PATH).contentType(MediaType.APPLICATION_JSON).content(BODY))) {
			mockMvc.perform(request).andExpect(status().isUnauthorized());
		}
		verifyNoInteractions(spoilerSettingsService);
	}

	@Test
	void 세_항목을_저장하고_계산된_전체_값과_함께_돌려준다() throws Exception {
		when(spoilerSettingsService.update(1L, new SpoilerSettingsUpdateRequest(true, false, true)))
				.thenReturn(new SpoilerSettingsResponse(false, true, false, true));

		mockMvc.perform(loggedInPut(BODY))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.allHidden").value(false))
				.andExpect(jsonPath("$.inAppResultHidden").value(true))
				.andExpect(jsonPath("$.pushScoreHidden").value(false))
				.andExpect(jsonPath("$.widgetScoreHidden").value(true));
	}

	@Test
	void 항목이_하나라도_빠지면_400이다() throws Exception {
		for (String body : List.of("{}", "{\"inAppResultHidden\":true,\"pushScoreHidden\":true}")) {
			mockMvc.perform(loggedInPut(body)).andExpect(status().isBadRequest());
		}
		verifyNoInteractions(spoilerSettingsService);
	}

	private static MockHttpServletRequestBuilder loggedInPut(String body) {
		return put(PATH).header("Authorization", "Bearer valid")
				.contentType(MediaType.APPLICATION_JSON).content(body);
	}
}
