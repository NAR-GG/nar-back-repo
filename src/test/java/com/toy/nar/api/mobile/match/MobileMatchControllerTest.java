package com.toy.nar.api.mobile.match;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.toy.nar.app.mobile.schedule.MobileScheduleService;
import com.toy.nar.app.mobile.schedule.dto.MobileMatchGamesResponse;
import com.toy.nar.app.mobile.schedule.dto.MobileMatchPageResponse;
import com.toy.nar.app.mobile.schedule.dto.MobileScheduleListResponse;
import com.toy.nar.app.data.source.NotificationService;
import com.toy.nar.common.error.exception.GlobalExceptionHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;

import static org.hamcrest.Matchers.nullValue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class MobileMatchControllerTest {

	private MobileScheduleService mobileScheduleService;
	private MockMvc mockMvc;

	@BeforeEach
	void setUp() {
		mobileScheduleService = mock(MobileScheduleService.class);
		mockMvc = MockMvcBuilders
				.standaloneSetup(new MobileMatchController(mobileScheduleService,
						mock(com.toy.nar.app.mobile.prediction.MatchPredictionService.class)))
				.setMessageConverters(new MappingJackson2HttpMessageConverter(new ObjectMapper().findAndRegisterModules()))
				.setControllerAdvice(new GlobalExceptionHandler(mock(NotificationService.class)))
				.build();
	}

	@Test
	void getMatchReturnsSingleMatchSummary() throws Exception {
		when(mobileScheduleService.getMatch("match-1", MobileScheduleService.DEFAULT_OFFSET, null))
				.thenReturn(new MobileScheduleListResponse.MobileMatchSummary(
						"match-1",
						"2026-07-06",
						"17:00",
						"inProgress",
						"T1 vs FUR",
						"MSI",
						new MobileScheduleListResponse.MobileTeamResult("T1", "T1", "https://example.com/t1.png", 1),
						new MobileScheduleListResponse.MobileTeamResult("Furia", "FUR", "https://example.com/fur.png", 0),
						"https://chzzk.naver.com/abc",
						List.of(new MobileScheduleListResponse.MobileStreamLink(
								"chzzk", "치지직", "LCK 공식 채널 · 한국어", "https://chzzk.naver.com/abc")),
						3,
						List.of(new MobileScheduleListResponse.MobileGameSummary(1, "game-1", null, "LIVE", null, null)),
						List.of("T1"), new MobileScheduleListResponse.MobileLiveSet(2, "game-2", 61), null, null));

		mockMvc.perform(get("/api/mobile/matches/match-1"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.matchId").value("match-1"))
				.andExpect(jsonPath("$.matchStatus").value("inProgress"))
				.andExpect(jsonPath("$.blueTeam.teamName").value("T1"))
				.andExpect(jsonPath("$.blueTeam.score").value(1))
				.andExpect(jsonPath("$.streamLinks[0].provider").value("chzzk"));
	}

	@Test
	void getMatchesReturnsCursorPageShape() throws Exception {
		when(mobileScheduleService.getMatchPage("LCK", null, null, null, null, 20, null, null, null, MobileScheduleService.DEFAULT_OFFSET, null))
				.thenReturn(MobileMatchPageResponse.forward(
						"LCK",
						null,
						List.of(new MobileScheduleListResponse.MobileMatchSummary(
								"match-1",
								"2026-04-01",
								"18:00",
								"completed",
								"T1 vs GEN",
								"LCK",
								new MobileScheduleListResponse.MobileTeamResult("T1", "T1", "https://example.com/t1.png", 2),
								new MobileScheduleListResponse.MobileTeamResult("Gen.G", "GEN", "https://example.com/gen.png", 1),
								null,
								List.of(),
								3,
								List.of(new MobileScheduleListResponse.MobileGameSummary(1, "game-1", 100L, "ENDED", null, "GEN")),
								List.of(), null, null, null)),
						"cursor-token"));

		mockMvc.perform(get("/api/mobile/matches").param("league", "LCK"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.league").value("LCK"))
				.andExpect(jsonPath("$.matches[0].matchId").value("match-1"))
				.andExpect(jsonPath("$.matches[0].date").value("2026-04-01"))
				.andExpect(jsonPath("$.matches[0].games[0].gameOrder").value(1))
				.andExpect(jsonPath("$.matches[0].games[0].gameId").value("game-1"))
				.andExpect(jsonPath("$.matches[0].games[0].recordGameId").value(100L))
				.andExpect(jsonPath("$.nextCursor").value("cursor-token"))
				.andExpect(jsonPath("$.hasNext").value(true));
	}

	@Test
	void getMatchesBindsFromAsLocalDate() throws Exception {
		when(mobileScheduleService.getMatchPage("ALL", null, null, null, null, 20, LocalDate.of(2026, 8, 9), null, null, MobileScheduleService.DEFAULT_OFFSET, null))
				.thenReturn(MobileMatchPageResponse.forward("ALL", null, List.of(), null));

		mockMvc.perform(get("/api/mobile/matches").param("league", "ALL").param("from", "2026-08-09"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.league").value("ALL"));

		verify(mobileScheduleService).getMatchPage("ALL", null, null, null, null, 20, LocalDate.of(2026, 8, 9), null, null, MobileScheduleService.DEFAULT_OFFSET, null);
	}

	@Test
	void getMatchesBindsAroundAsLocalDateAndExposesPrevFields() throws Exception {
		when(mobileScheduleService.getMatchPage(
				"ALL", null, null, null, null, 50, null, LocalDate.of(2026, 8, 14), null, MobileScheduleService.DEFAULT_OFFSET, null))
				.thenReturn(new MobileMatchPageResponse(
						"ALL", null, List.of(), "next-token", true, "prev-token", true));

		mockMvc.perform(get("/api/mobile/matches")
						.param("league", "ALL")
						.param("size", "50")
						.param("around", "2026-08-14"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.prevCursor").value("prev-token"))
				.andExpect(jsonPath("$.hasPrev").value(true))
				.andExpect(jsonPath("$.nextCursor").value("next-token"))
				.andExpect(jsonPath("$.hasNext").value(true));

		verify(mobileScheduleService).getMatchPage(
				"ALL", null, null, null, null, 50, null, LocalDate.of(2026, 8, 14), null, MobileScheduleService.DEFAULT_OFFSET, null);
	}

	@Test
	void getMatchesBindsBeforeCursor() throws Exception {
		when(mobileScheduleService.getMatchPage("ALL", null, null, null, null, 20, null, null, "prev-token", MobileScheduleService.DEFAULT_OFFSET, null))
				.thenReturn(new MobileMatchPageResponse("ALL", null, List.of(), null, false, null, false));

		mockMvc.perform(get("/api/mobile/matches").param("league", "ALL").param("before", "prev-token"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.hasPrev").value(false));

		verify(mobileScheduleService).getMatchPage("ALL", null, null, null, null, 20, null, null, "prev-token", MobileScheduleService.DEFAULT_OFFSET, null);
	}

	@Test
	void getMatchesKeepsPrevFieldsFalseOnLegacyCall() throws Exception {
		when(mobileScheduleService.getMatchPage("LCK", null, null, null, null, 20, null, null, null, MobileScheduleService.DEFAULT_OFFSET, null))
				.thenReturn(MobileMatchPageResponse.forward("LCK", null, List.of(), null));

		mockMvc.perform(get("/api/mobile/matches").param("league", "LCK"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.prevCursor").value(nullValue()))
				.andExpect(jsonPath("$.hasPrev").value(false));
	}

	@Test
	void getMatchGamesReturnsGameIdentifiers() throws Exception {
		when(mobileScheduleService.getMatchGames("match-1"))
				.thenReturn(new MobileMatchGamesResponse(
						"match-1",
						List.of(
								new MobileScheduleListResponse.MobileGameSummary(1, "game-1", 100L, "ENDED", "https://youtu.be/vod-1", "T1"),
								new MobileScheduleListResponse.MobileGameSummary(2, "game-2", null, null, null, null))));

		mockMvc.perform(get("/api/mobile/matches/match-1/games"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.matchId").value("match-1"))
				.andExpect(jsonPath("$.games[0].gameId").value("game-1"))
				.andExpect(jsonPath("$.games[0].recordGameId").value(100L))
				.andExpect(jsonPath("$.games[0].vodUrl").value("https://youtu.be/vod-1"))
				.andExpect(jsonPath("$.games[1].gameOrder").value(2))
				.andExpect(jsonPath("$.games[1].recordGameId").doesNotExist())
				.andExpect(jsonPath("$.games[1].vodUrl").doesNotExist());
	}

	@Test
	void getMatchesPassesUtcOffset() throws Exception {
		when(mobileScheduleService.getMatchPage(
				"ALL", null, null, null, null, 20, LocalDate.of(2026, 10, 25), null, null, ZoneOffset.ofHours(-7), null))
				.thenReturn(MobileMatchPageResponse.forward("ALL", null, List.of(), null));

		mockMvc.perform(get("/api/mobile/matches")
						.param("league", "ALL")
						.param("from", "2026-10-25")
						.param("utcOffset", "-420"))
				.andExpect(status().isOk());
	}

	@Test
	void getMatchPassesUtcOffset() throws Exception {
		mockMvc.perform(get("/api/mobile/matches/match-1").param("utcOffset", "-420"))
				.andExpect(status().isOk());
		verify(mobileScheduleService).getMatch("match-1", ZoneOffset.ofHours(-7), null);
	}

	@Test
	void getMatchUtcOffsetOutOfRangeIsBadRequest() throws Exception {
		mockMvc.perform(get("/api/mobile/matches/match-1").param("utcOffset", "841"))
				.andExpect(status().isBadRequest());
		verifyNoInteractions(mobileScheduleService);
	}
}
