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

class EnglishTextTest {

	record Row(@JsonSerialize(using = EnglishText.class) String text) {
	}

	@AfterEach
	void reset() {
		LocaleContextHolder.resetLocaleContext();
	}

	@Test
	void 블록명_스테이지_필터_중계라벨을_옮긴다() {
		assertThat(EnglishText.of("4강 | GEN vs IG")).isEqualTo("Semifinals | GEN vs IG");
		assertThat(EnglishText.of("3주 차 | T1 vs HLE")).isEqualTo("Week 3 | T1 vs HLE");
		assertThat(EnglishText.of("플레이오프 - 2라운드 | T1 vs GEN")).isEqualTo("Playoffs - Round 2 | T1 vs GEN");
		assertThat(EnglishText.of("플레이-인 토너먼트 스테이지 | A vs B")).isEqualTo("Play-In Knockouts | A vs B");
		assertThat(EnglishText.of("스위스 3라운드")).isEqualTo("Swiss Round 3");
		assertThat(EnglishText.of("1라운드")).isEqualTo("Round 1");
		assertThat(EnglishText.of("이기면 8강 진출")).isEqualTo("Win to reach Quarterfinals");
		assertThat(EnglishText.of("전체")).isEqualTo("All");
		assertThat(EnglishText.of("정규시즌 통산")).isEqualTo("Regular Season");
		assertThat(EnglishText.of("16강")).isEqualTo("Round of 16");
		assertThat(EnglishText.of("LCK 공식 채널 · 한국어")).isEqualTo("LCK Official · Korean");
		assertThat(EnglishText.of("LPL 한국어 중계")).isEqualTo("LPL Korean broadcast");
	}

	@Test
	void 모르는_문자열과_영어는_그대로() {
		assertThat(EnglishText.of("GEN vs IG")).isEqualTo("GEN vs IG");
		assertThat(EnglishText.of("새 블록 | A vs B")).isEqualTo("새 블록 | A vs B");
		// 반만 옮겨지면 원문("Finals 진출전" 같은 한영 혼용을 내보내지 않는다).
		assertThat(EnglishText.of("결승 진출전 | A vs B")).isEqualTo("결승 진출전 | A vs B");
		assertThat(EnglishText.of("새블록 2라운드")).isEqualTo("새블록 2라운드");
		assertThat(EnglishText.of("")).isEmpty();
	}

	@Test
	void 영어_요청일_때만_바꾸고_챔피언명은_주입된_표로_바꾼다() throws Exception {
		ChampionNames champions = mock(ChampionNames.class);
		when(champions.english("니코")).thenReturn("Neeko");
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

		LocaleContextHolder.setLocale(Locale.US);
		assertThat(mapper.writeValueAsString(new Row("4강"))).isEqualTo("{\"text\":\"Semifinals\"}");
		assertThat(mapper.writeValueAsString(new Row("니코"))).isEqualTo("{\"text\":\"Neeko\"}");
		assertThat(mapper.writeValueAsString(new Row(null))).isEqualTo("{\"text\":null}");
	}
}
