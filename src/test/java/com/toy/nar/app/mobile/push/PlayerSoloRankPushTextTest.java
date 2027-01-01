package com.toy.nar.app.mobile.push;

import com.toy.nar.common.i18n.AppLanguage;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class PlayerSoloRankPushTextTest {

	@Test
	void 영어_결과_문구는_승패_KDA_분을_잇는다() {
		assertThat(PlayerSoloRankPushService.resultLineIn(AppLanguage.EN, "Ahri", true, "4/2/8", 1694)).isEqualTo("Ahri Win · 4/2/8 · 28m");
		assertThat(PlayerSoloRankPushService.resultLineIn(AppLanguage.EN, "Ahri", false, null, 30)).isEqualTo("Ahri Loss");
		assertThat(PlayerSoloRankPushService.resultLineIn(AppLanguage.EN, "Ahri", null, null, null)).isEqualTo("Ahri game ended");
	}


	@Test
	void 베트남어_결과_문구() {
		assertThat(PlayerSoloRankPushService.resultLineIn(AppLanguage.VI, "Ahri", true, "4/2/8", 1694))
				.isEqualTo("Ahri thắng · 4/2/8 · 28 phút");
		assertThat(PlayerSoloRankPushService.resultLineIn(AppLanguage.VI, "Ahri", false, null, 30)).isEqualTo("Ahri thua");
		assertThat(PlayerSoloRankPushService.resultLineIn(AppLanguage.VI, "Ahri", null, null, null))
				.isEqualTo("Ahri · trận đấu đã kết thúc");
	}
}
