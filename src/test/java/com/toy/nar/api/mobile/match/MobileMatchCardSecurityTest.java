package com.toy.nar.api.mobile.match;

import com.toy.nar.api.mobile.schedule.MobileScheduleController;
import com.toy.nar.api.mobile.subscription.MobileMatchSubscriptionController;
import com.toy.nar.app.auth.CookieOAuth2AuthorizationRequestRepository;
import com.toy.nar.app.auth.CustomOAuth2UserService;
import com.toy.nar.app.auth.JwtTokenProvider;
import com.toy.nar.app.auth.OAuth2AuthenticationFailureHandler;
import com.toy.nar.app.auth.OAuth2AuthenticationSuccessHandler;
import com.toy.nar.app.mobile.prediction.MatchPredictionService;
import com.toy.nar.app.mobile.prediction.dto.MatchPredictionResponse;
import com.toy.nar.app.mobile.schedule.MobileScheduleCacheableService;
import com.toy.nar.app.mobile.schedule.MobileScheduleService;
import com.toy.nar.app.mobile.schedule.dto.MobileScheduleListResponse.MobileMatchSummary;
import com.toy.nar.app.mobile.schedule.dto.MobileScheduleListResponse.MobileTeamResult;
import com.toy.nar.app.mobile.subscription.MobileMatchSubscriptionService;
import com.toy.nar.config.SecurityConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 경기 조회는 비로그인도 되고 토큰이 있으면 회원을 넘긴다. 알림 신청 목록은 로그인이 필요하다. */
@WebMvcTest({ MobileMatchController.class, MobileScheduleController.class, MobileMatchSubscriptionController.class })
@ContextConfiguration(classes = {
		MobileMatchController.class,
		MobileScheduleController.class,
		MobileMatchSubscriptionController.class,
		SecurityConfig.class
})
@TestPropertySource(properties = {
		"spring.security.oauth2.client.registration.google.client-id=test-client",
		"spring.security.oauth2.client.registration.google.client-secret=test-secret"
})
class MobileMatchCardSecurityTest {

	private static final ZoneOffset KST = MobileScheduleService.DEFAULT_OFFSET;

	@Autowired
	private MockMvc mockMvc;
	@MockitoBean
	private MobileScheduleService scheduleService;
	@MockitoBean
	private MobileScheduleCacheableService scheduleCacheableService;
	@MockitoBean
	private MobileMatchSubscriptionService subscriptionService;
	@MockitoBean
	private MatchPredictionService predictionService;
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
	void token() {
		when(jwtTokenProvider.validate("good")).thenReturn(true);
		when(jwtTokenProvider.getMemberId("good")).thenReturn(7L);
	}

	@Test
	void 경기_조회는_토큰이_있으면_회원을_넘기고_없거나_만료면_비로그인으로_처리한다() throws Exception {
		mockMvc.perform(get("/api/mobile/matches/m1").header("Authorization", "Bearer good"))
				.andExpect(status().isOk());
		verify(scheduleService).getMatch("m1", KST, 7L);

		mockMvc.perform(get("/api/mobile/matches/m2")).andExpect(status().isOk());
		verify(scheduleService).getMatch("m2", KST, null);

		mockMvc.perform(get("/api/mobile/matches/m3").header("Authorization", "Bearer expired"))
				.andExpect(status().isOk());
		verify(scheduleService).getMatch("m3", KST, null);
	}

	@Test
	void 일정과_경기_목록도_회원을_넘긴다() throws Exception {
		mockMvc.perform(get("/api/mobile/schedules").param("date", "2027-01-02").header("Authorization", "Bearer good"))
				.andExpect(status().isOk());
		verify(scheduleService).getDailySchedules(LocalDate.of(2027, 1, 2), List.of("LCK"), null, KST, 7L);

		mockMvc.perform(get("/api/mobile/matches").header("Authorization", "Bearer good"))
				.andExpect(status().isOk());
		verify(scheduleService).getMatchPage("LCK", null, null, null, null, 20, null, null, null, KST, 7L);
	}

	@Test
	void 알림_신청_목록은_건수와_경기를_주고_기존_matchId_배열은_그대로다() throws Exception {
		MobileTeamResult team = new MobileTeamResult("Gen.G", "GEN", null, 0);
		when(scheduleService.getSubscribedMatches(7L, KST)).thenReturn(List.of(new MobileMatchSummary(
				"m1", "2027-01-03", "17:00", "unstarted", "플레이-인 | GEN vs HLE", "LCK", team, team,
				null, List.of(), 5, List.of(), List.of(), null, true, null)));
		when(subscriptionService.getSubscribedMatchIds(7L)).thenReturn(List.of("m1", "done"));

		mockMvc.perform(get("/api/mobile/me/match-subscriptions/matches").header("Authorization", "Bearer good"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.count").value(1))
				.andExpect(jsonPath("$.matches[0].matchId").value("m1"))
				.andExpect(jsonPath("$.matches[0].subscribed").value(true));
		mockMvc.perform(get("/api/mobile/me/match-subscriptions").header("Authorization", "Bearer good"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$[1]").value("done"));
	}

	@Test
	void 알림_신청_목록은_로그인이_없으면_401() throws Exception {
		mockMvc.perform(get("/api/mobile/me/match-subscriptions/matches")).andExpect(status().isUnauthorized());
		verifyNoInteractions(scheduleService);
	}

	@Test
	void 승부예측_투표는_로그인이_필요하고_투표_결과를_돌려준다() throws Exception {
		when(predictionService.vote(7L, "m1", "GEN")).thenReturn(new MatchPredictionResponse(
				MatchPredictionResponse.Status.OPEN, "GEN", 8, 87.5, 12.5));

		mockMvc.perform(put("/api/mobile/matches/m1/prediction").header("Authorization", "Bearer good")
						.contentType(MediaType.APPLICATION_JSON).content("{\"teamCode\":\"GEN\"}"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.status").value("OPEN"))
				.andExpect(jsonPath("$.myTeamCode").value("GEN"))
				.andExpect(jsonPath("$.participantCount").value(8))
				.andExpect(jsonPath("$.bluePercent").value(87.5))
				.andExpect(jsonPath("$.redPercent").value(12.5));
		mockMvc.perform(put("/api/mobile/matches/m1/prediction").header("Authorization", "Bearer good")
						.contentType(MediaType.APPLICATION_JSON).content("{\"teamCode\":\" \"}"))
				.andExpect(status().isBadRequest());
	}

	@Test
	void 승부예측_투표는_로그인이_없거나_만료면_401() throws Exception {
		mockMvc.perform(put("/api/mobile/matches/m1/prediction")
						.contentType(MediaType.APPLICATION_JSON).content("{\"teamCode\":\"GEN\"}"))
				.andExpect(status().isUnauthorized());
		mockMvc.perform(put("/api/mobile/matches/m1/prediction").header("Authorization", "Bearer expired")
						.contentType(MediaType.APPLICATION_JSON).content("{\"teamCode\":\"GEN\"}"))
				.andExpect(status().isUnauthorized());
		verifyNoInteractions(predictionService);
	}
}
