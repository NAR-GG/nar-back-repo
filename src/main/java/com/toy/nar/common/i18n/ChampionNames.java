package com.toy.nar.common.i18n;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

/** 한글 챔피언명 → 영어명. {@code champions} 표를 6시간마다 다시 읽는다(새 챔피언은 시즌에 몇 번뿐). */
@Slf4j
@Component
@RequiredArgsConstructor
public class ChampionNames {

	private static final Duration REFRESH = Duration.ofHours(6);

	private final JdbcTemplate jdbc;

	private volatile Map<String, String> byKorean = Map.of();
	private volatile Instant loadedAt = Instant.EPOCH;

	/** 모르는 이름(이미 영어인 라이브 피드 값 포함)이면 null. */
	public String english(String korean) {
		if (Duration.between(loadedAt, Instant.now()).compareTo(REFRESH) > 0) {
			load();
		}
		return byKorean.get(korean);
	}

	private synchronized void load() {
		if (Duration.between(loadedAt, Instant.now()).compareTo(REFRESH) <= 0) {
			return;
		}
		try {
			Map<String, String> map = new HashMap<>();
			jdbc.query("SELECT champion_name_kr, champion_name_en FROM champions WHERE champion_name_kr IS NOT NULL AND champion_name_en IS NOT NULL",
					rs -> {
						map.put(rs.getString(1), rs.getString(2));
					});
			byKorean = Map.copyOf(map);
		} catch (Exception e) {
			log.warn("챔피언 영어명 적재 실패: {}", e.getMessage());
		}
		// 실패해도 6시간 뒤에 다시 — 직렬화 경로에서 매 요청 DB 를 두드리지 않게.
		loadedAt = Instant.now();
	}
}
