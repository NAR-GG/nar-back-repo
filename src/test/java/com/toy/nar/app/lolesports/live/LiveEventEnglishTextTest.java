package com.toy.nar.app.lolesports.live;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class LiveEventEnglishTextTest {

	@Test
	void 포탑_서수() {
		assertThat(List.of(1, 2, 3, 4, 11, 12, 13, 21, 22).stream().map(LiveObjectEventRecorder::ordinal).toList())
				.containsExactly("1st", "2nd", "3rd", "4th", "11th", "12th", "13th", "21st", "22nd");
	}
}
