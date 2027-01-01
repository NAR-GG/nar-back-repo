package com.toy.nar.api.mobile.notification;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.toy.nar.app.mobile.notification.MemberNotificationService;
import com.toy.nar.app.mobile.notification.dto.MemberNotificationListResponse;
import com.toy.nar.domain.member.entity.MemberNotificationGroup;
import com.toy.nar.domain.member.entity.MemberNotificationType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.net.URI;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.LongStream;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class MobileMemberNotificationControllerTest {

	private static final String URL = "/api/mobile/me/notifications";

	private final MemberNotificationService service = mock(MemberNotificationService.class);
	private MockMvc mockMvc;

	@BeforeEach
	void setUp() {
		mockMvc = MockMvcBuilders
				.standaloneSetup(new MobileMemberNotificationController(service))
				.setMessageConverters(new MappingJackson2HttpMessageConverter(new ObjectMapper()))
				.build();
	}

	@Test
	void 기존_앱의_page_요청은_그대로_받고_응답_값도_같다() throws Exception {
		when(service.getNotifications(null, List.of(MemberNotificationType.SET_END), null, null, false, null, 1, 50))
				.thenReturn(new MemberNotificationListResponse(List.of(), 3, 1, 50, 60L, 2, null));

		mockMvc.perform(get(URL + "?type=SET_END&page=1&size=50"))
				.andExpect(status().isOk())
				.andExpect(jsonPath("$.unreadCount").value(3))
				.andExpect(jsonPath("$.page").value(1))
				.andExpect(jsonPath("$.size").value(50))
				.andExpect(jsonPath("$.totalElements").value(60))
				.andExpect(jsonPath("$.totalPages").value(2));
	}

	@Test
	void 여러_값은_쉼표와_반복_파라미터를_모두_받는다() throws Exception {
		mockMvc.perform(get(URL + "?type=SET_START,SET_END&playerId=1&playerId=2&unreadOnly=true&cursor=first"))
				.andExpect(status().isOk());

		verify(service).getNotifications(null,
				List.of(MemberNotificationType.SET_START, MemberNotificationType.SET_END),
				null, List.of(1L, 2L), true, "first", 0, 20);
	}

	@Test
	void 잘못된_필터_값은_400이다() throws Exception {
		mockMvc.perform(get(URL + "?type=SET_END,NOPE")).andExpect(status().isBadRequest());
		mockMvc.perform(get(URL + "?group=NOPE")).andExpect(status().isBadRequest());
		mockMvc.perform(get(URL + "?playerId=faker")).andExpect(status().isBadRequest());
		// 묶음 이름이 틀렸을 때 전체 삭제로 넘어가면 안 된다.
		mockMvc.perform(delete(URL + "?group=NOPE")).andExpect(status().isBadRequest());
		verifyNoInteractions(service);
	}

	@Test
	void 모두_읽음과_전체_삭제는_묶음을_넘긴다() throws Exception {
		mockMvc.perform(post(URL + "/read?group=MATCH")).andExpect(status().isOk());
		mockMvc.perform(delete(URL + "?group=SUBSCRIPTION")).andExpect(status().isOk());
		mockMvc.perform(post(URL + "/read")).andExpect(status().isOk());
		mockMvc.perform(delete(URL)).andExpect(status().isOk());

		verify(service).markAllRead(null, MemberNotificationGroup.MATCH);
		verify(service).markAllRead(null, null);
		verify(service).deleteAll(null, MemberNotificationGroup.SUBSCRIPTION);
		verify(service).deleteAll(null, null);
	}

	@ParameterizedTest
	@ValueSource(strings = {"?group=", "?group", "?group=&group=MATCH", "?group=%20"})
	void 묶음이_비었으면_전체로_처리하지_않고_400이다(String query) throws Exception {
		mockMvc.perform(delete(URI.create(URL + query))).andExpect(status().isBadRequest());
		mockMvc.perform(post(URI.create(URL + "/read" + query))).andExpect(status().isBadRequest());
		verifyNoInteractions(service);
	}

	@Test
	void 목록의_빈_필터는_기존처럼_필터_없음이다() throws Exception {
		mockMvc.perform(get(URL + "?type=&group=&playerId=&unreadOnly=")).andExpect(status().isOk());

		verify(service).getNotifications(null, List.of(), null, List.of(), false, null, 0, 20);
	}

	@Test
	void 선택_삭제는_건수를_돌려주고_1개에서_100개까지만_받는다() throws Exception {
		when(service.deleteByIds(null, List.of(1L, 2L))).thenReturn(1);
		mockMvc.perform(deleteIds("[1,2]")).andExpect(status().isOk()).andExpect(content().string("1"));
		mockMvc.perform(deleteIds(ids(100))).andExpect(status().isOk());

		mockMvc.perform(deleteIds(ids(101))).andExpect(status().isBadRequest());
		mockMvc.perform(deleteIds("[]")).andExpect(status().isBadRequest());
		mockMvc.perform(deleteIds("null")).andExpect(status().isBadRequest());
		mockMvc.perform(deleteIds("[1,null]")).andExpect(status().isBadRequest());
	}

	private static MockHttpServletRequestBuilder deleteIds(String ids) {
		return post(URL + "/delete").contentType("application/json").content("{\"ids\":" + ids + "}");
	}

	private static String ids(int count) {
		return LongStream.rangeClosed(1, count).mapToObj(String::valueOf).collect(Collectors.joining(",", "[", "]"));
	}
}
