package com.toy.nar.api.admin;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import com.toy.nar.api.admin.BackofficeController.RiotAccountRow;
import com.toy.nar.domain.participant.entity.Player;
import com.toy.nar.domain.participant.entity.PlayerRiotAccount;

class BackofficePlayerAccountsTest {

	@Test
	@DisplayName("추적 계정은 켜진 것만, 선수별로 주계정 먼저 묶는다")
	void groupTracked_enabledOnly_primaryFirst() {
		Player faker = player(1L);
		Player bdd = player(2L);

		Map<Long, List<RiotAccountRow>> grouped = BackofficeController.groupTracked(List.of(
				account(10L, faker, "Hide in bush#NYKR", false, true),
				account(11L, faker, "Hide on bush#KR1", true, true),
				account(12L, faker, "old#KR1", false, false),
				account(20L, bdd, "메탈가루몬#0509", true, true)));

		assertThat(grouped.get(1L)).extracting(RiotAccountRow::riotId)
				.containsExactly("Hide on bush#KR1", "Hide in bush#NYKR");
		assertThat(grouped.get(2L)).extracting(RiotAccountRow::riotId).containsExactly("메탈가루몬#0509");
	}

	private static Player player(Long id) {
		Player p = Player.builder().name("p" + id).build();
		ReflectionTestUtils.setField(p, "id", id);
		return p;
	}

	private static PlayerRiotAccount account(Long id, Player p, String riotId, boolean primary, boolean enabled) {
		String[] name = riotId.split("#");
		PlayerRiotAccount a = PlayerRiotAccount.builder()
				.player(p).riotId(riotId).gameName(name[0]).tagLine(name[1]).platform("KR").puuid("puuid-" + id)
				.primaryAccount(primary).enabled(enabled).build();
		ReflectionTestUtils.setField(a, "id", id);
		return a;
	}
}
