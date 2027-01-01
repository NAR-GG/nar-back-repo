package com.toy.nar.common.i18n;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.i18n.LocaleContextHolder;
import org.springframework.http.converter.json.SpringHandlerInstantiator;

import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DisplayTextTest {

	record Row(@JsonSerialize(using = DisplayText.class) String text) {
	}

	@AfterEach
	void reset() {
		LocaleContextHolder.resetLocaleContext();
	}

	@Test
	void 블록명_스테이지_필터_중계라벨을_옮긴다() {
		assertThat(DisplayText.of("4강 | GEN vs IG", AppLanguage.EN)).isEqualTo("Semifinals | GEN vs IG");
		assertThat(DisplayText.of("3주 차 | T1 vs HLE", AppLanguage.EN)).isEqualTo("Week 3 | T1 vs HLE");
		assertThat(DisplayText.of("플레이오프 - 2라운드 | T1 vs GEN", AppLanguage.EN)).isEqualTo("Playoffs - Round 2 | T1 vs GEN");
		assertThat(DisplayText.of("플레이-인 토너먼트 스테이지 | A vs B", AppLanguage.EN)).isEqualTo("Play-In Knockouts | A vs B");
		assertThat(DisplayText.of("스위스 3라운드", AppLanguage.EN)).isEqualTo("Swiss Round 3");
		assertThat(DisplayText.of("1라운드", AppLanguage.EN)).isEqualTo("Round 1");
		assertThat(DisplayText.of("이기면 8강 진출", AppLanguage.EN)).isEqualTo("Win to reach Quarterfinals");
		assertThat(DisplayText.of("전체", AppLanguage.EN)).isEqualTo("All");
		assertThat(DisplayText.of("정규시즌 통산", AppLanguage.EN)).isEqualTo("Regular Season");
		assertThat(DisplayText.of("16강", AppLanguage.EN)).isEqualTo("Round of 16");
		assertThat(DisplayText.of("LCK 공식 채널 · 한국어", AppLanguage.EN)).isEqualTo("LCK Official · Korean");
		assertThat(DisplayText.of("LPL 한국어 중계", AppLanguage.EN)).isEqualTo("LPL Korean broadcast");
	}

	@Test
	void 모르는_문자열과_영어는_그대로() {
		assertThat(DisplayText.of("GEN vs IG", AppLanguage.EN)).isEqualTo("GEN vs IG");
		assertThat(DisplayText.of("새 블록 | A vs B", AppLanguage.EN)).isEqualTo("새 블록 | A vs B");
		// 반만 옮겨지면 원문("Finals 진출전" 같은 한영 혼용을 내보내지 않는다).
		assertThat(DisplayText.of("결승 진출전 | A vs B", AppLanguage.EN)).isEqualTo("결승 진출전 | A vs B");
		assertThat(DisplayText.of("새블록 2라운드", AppLanguage.EN)).isEqualTo("새블록 2라운드");
		assertThat(DisplayText.of("", AppLanguage.EN)).isEmpty();
	}

	@Test
	void 베트남어로_옮기고_모르는_문자열은_그대로() {
		assertThat(DisplayText.of("4강 | GEN vs IG", AppLanguage.VI)).isEqualTo("Bán kết | GEN vs IG");
		assertThat(DisplayText.of("3주 차 | T1 vs HLE", AppLanguage.VI)).isEqualTo("Tuần 3 | T1 vs HLE");
		assertThat(DisplayText.of("플레이오프 - 2라운드 | T1 vs GEN", AppLanguage.VI))
				.isEqualTo("Playoffs - Vòng 2 | T1 vs GEN");
		assertThat(DisplayText.of("LCK 공식 채널 · 한국어", AppLanguage.VI)).isEqualTo("LCK Chính thức · Tiếng Hàn");
		assertThat(DisplayText.of("결승 진출전 | A vs B", AppLanguage.VI)).isEqualTo("결승 진출전 | A vs B");
		assertThat(DisplayText.of("새블록 2라운드", AppLanguage.VI)).isEqualTo("새블록 2라운드");
	}

	@Test
	void 모든_번역_언어가_같은_키의_사전을_갖는다() {
		assertThat(DisplayText.EXACT.keySet()).containsExactlyInAnyOrderElementsOf(AppLanguage.TRANSLATED);
		assertThat(DisplayText.EXACT.values()).allSatisfy(dictionary ->
				assertThat(dictionary.keySet()).isEqualTo(DisplayText.EXACT.get(AppLanguage.EN).keySet()));
	}

	@Test
	void 영어_요청일_때만_바꾸고_챔피언명은_주입된_표로_바꾼다() throws Exception {
		ChampionNames champions = mock(ChampionNames.class);
		when(champions.localized("니코", AppLanguage.EN)).thenReturn("Neeko");
		// 스프링 부트 ObjectMapper 와 같은 방식(SpringHandlerInstantiator)으로 직렬화기를 만들어 @Autowired 를 확인한다.
		AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext();
		context.registerBean(ChampionNames.class, () -> champions);
		context.refresh();
		ObjectMapper mapper = new ObjectMapper();
		mapper.setHandlerInstantiator(new SpringHandlerInstantiator(context.getAutowireCapableBeanFactory()));

		// 요청 밖(스케줄러 등)과 한국어 요청은 원문.
		assertThat(mapper.writeValueAsString(new Row("4강"))).isEqualTo("{\"text\":\"4강\"}");
		LocaleContextHolder.setLocale(Locale.KOREA);
		assertThat(mapper.writeValueAsString(new Row("니코"))).isEqualTo("{\"text\":\"니코\"}");

		when(champions.localized("오공", AppLanguage.VI)).thenReturn("Ngộ Không");
		LocaleContextHolder.setLocale(Locale.forLanguageTag("vi-VN"));
		assertThat(mapper.writeValueAsString(new Row("4강"))).isEqualTo("{\"text\":\"Bán kết\"}");
		assertThat(mapper.writeValueAsString(new Row("오공"))).isEqualTo("{\"text\":\"Ngộ Không\"}");
		// 지원하지 않는 언어는 원문.
		LocaleContextHolder.setLocale(Locale.JAPAN);
		assertThat(mapper.writeValueAsString(new Row("4강"))).isEqualTo("{\"text\":\"4강\"}");

		LocaleContextHolder.setLocale(Locale.US);
		assertThat(mapper.writeValueAsString(new Row("4강"))).isEqualTo("{\"text\":\"Semifinals\"}");
		assertThat(mapper.writeValueAsString(new Row("니코"))).isEqualTo("{\"text\":\"Neeko\"}");
		assertThat(mapper.writeValueAsString(new Row(null))).isEqualTo("{\"text\":null}");
	}
}
