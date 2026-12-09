package com.toy.nar.app.mobile.push;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PlayerSoloRankPushTextTest {

	@Test
	void 영어_결과_문구는_승패_KDA_분을_잇는다() {
		assertThat(PlayerSoloRankPushService.resultLineEn("Ahri", true, "4/2/8", 1694)).isEqualTo("Ahri Win · 4/2/8 · 28m");
		assertThat(PlayerSoloRankPushService.resultLineEn("Ahri", false, null, 30)).isEqualTo("Ahri Loss");
		assertThat(PlayerSoloRankPushService.resultLineEn("Ahri", null, null, null)).isEqualTo("Ahri game ended");
	}

}
