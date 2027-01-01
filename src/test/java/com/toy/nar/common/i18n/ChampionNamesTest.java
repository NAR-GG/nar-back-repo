package com.toy.nar.common.i18n;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class ChampionNamesTest {

	private final FakeDdragon ddragon = new FakeDdragon();
	private final ChampionNames names = new ChampionNames(ddragon.webClient());

	private static String champion(String name) {
		return "{\"data\":{\"MonkeyKing\":{\"name\":\"" + name + "\"}}}";
	}

	/** 비동기 트리거를 거치지 않고 바로 적재한다. 적재 뒤에는 nextLoad 가 미래라 조회가 다시 적재하지 않는다. */
	private void load() {
		ReflectionTestUtils.invokeMethod(names, "load");
	}

	private Duration untilNextLoad() {
		return Duration.between(Instant.now(), (Instant) ReflectionTestUtils.getField(names, "nextLoad"));
	}

	@Test
	void 한_언어가_처음부터_실패해도_다른_언어는_쓰고_곧_다시_시도한다() {
		ddragon.put("ko_KR", "champion", champion("오공"));
		ddragon.put("en_US", "champion", champion("Wukong"));

		load();

		assertThat(names.localized("오공", AppLanguage.EN)).isEqualTo("Wukong");
		assertThat(names.localized("오공", AppLanguage.VI)).isNull();
		assertThat(untilNextLoad()).isLessThanOrEqualTo(Duration.ofMinutes(1));
	}

	@Test
	void 갱신_때_실패한_언어는_지난_표를_두고_다른_언어만_바꾼다() {
		ddragon.put("ko_KR", "champion", champion("오공"));
		ddragon.put("en_US", "champion", champion("Wukong"));
		ddragon.put("vi_VN", "champion", champion("Ngộ Không"));
		load();
		assertThat(untilNextLoad()).isGreaterThan(Duration.ofHours(5));

		ddragon.put("en_US", "champion", champion("Wukong 2"));
		ddragon.put("vi_VN", "champion", null);
		load();

		assertThat(names.localized("오공", AppLanguage.EN)).isEqualTo("Wukong 2");
		assertThat(names.localized("오공", AppLanguage.VI)).isEqualTo("Ngộ Không");
		assertThat(untilNextLoad()).isLessThanOrEqualTo(Duration.ofMinutes(1));
	}
}
