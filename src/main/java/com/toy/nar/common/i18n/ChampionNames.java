package com.toy.nar.common.i18n;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;

import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 한글 챔피언명 → 언어별 표시명("리 신" → 영어 "Lee Sin", "오공" → 베트남어 "Ngộ Không").
 *
 * <p>{@code champions.champion_name_en} 은 표시명이 아니라 정규화 키("Leesin", "Kaisa")라 쓰지 않는다.
 * ddragon {@code ko_KR} 과 각 언어의 champion.json 을 같은 키(id)로 맞춘다. 6시간마다 다시 읽고,
 * 실패하면 1분 뒤 다시 시도한다(그동안은 원문 한글이 나간다).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ChampionNames {

	private static final String DDRAGON = "https://ddragon.leagueoflegends.com";
	private static final Duration REFRESH = Duration.ofHours(6);
	private static final Duration RETRY = Duration.ofMinutes(1);
	private static final Duration TIMEOUT = Duration.ofSeconds(5);

	private final WebClient webClient;

	private volatile Map<AppLanguage, Map<String, String>> byKorean = Map.of();
	private volatile Instant nextLoad = Instant.EPOCH;
	private final AtomicBoolean loading = new AtomicBoolean();

	/** 기동 직후 첫 영어·베트남어 푸시·응답이 원문으로 나가지 않게 미리 적재를 건다(비동기 — 기동을 막지 않는다). */
	@EventListener(ApplicationReadyEvent.class)
	public void warmUp() {
		localized("", AppLanguage.EN);
	}

	/** 모르는 이름(이미 영어인 라이브 피드 값 포함)이면 null. */
	public String localized(String korean, AppLanguage language) {
		// 아무도 기다리지 않는다(응답 직렬화·푸시 스레드) — 적재는 가상 스레드에서 하고 지금 표(처음엔 빈 표 → 원문)로 간다.
		if (Instant.now().isAfter(nextLoad) && loading.compareAndSet(false, true)) {
			Thread.startVirtualThread(() -> {
				try {
					load();
				} finally {
					loading.set(false);
				}
			});
		}
		return byKorean.getOrDefault(language, Map.of()).get(korean);
	}

	private void load() {
		nextLoad = Instant.now().plus(RETRY);
		try {
			String version = get("/api/versions.json").get(0).asText();
			JsonNode ko = get("/cdn/" + version + "/data/ko_KR/champion.json").path("data");
			// 한 언어가 실패해도 다른 언어 표는 바꾼다. 실패한 언어는 지난 표를 두고 1분 뒤 다시 시도한다.
			Map<AppLanguage, Map<String, String>> tables = new EnumMap<>(AppLanguage.class);
			tables.putAll(byKorean);
			boolean complete = true;
			for (AppLanguage language : AppLanguage.TRANSLATED) {
				Map<String, String> table = loadTable(version, ko, language);
				if (table.isEmpty()) {
					complete = false;
				} else {
					tables.put(language, table);
				}
			}
			byKorean = tables;
			if (complete) {
				nextLoad = Instant.now().plus(REFRESH);
			}
		} catch (Exception e) {
			log.warn("챔피언 번역명 적재 실패: {}", e.getMessage());
		}
	}

	/** 못 읽으면 빈 표. */
	private Map<String, String> loadTable(String version, JsonNode ko, AppLanguage language) {
		try {
			JsonNode translated =
					get("/cdn/" + version + "/data/" + language.ddragonLocale() + "/champion.json").path("data");
			Map<String, String> table = new HashMap<>();
			for (Iterator<Map.Entry<String, JsonNode>> it = ko.fields(); it.hasNext(); ) {
				Map.Entry<String, JsonNode> e = it.next();
				String name = translated.path(e.getKey()).path("name").asText(null);
				if (name != null) {
					table.put(e.getValue().path("name").asText(), name);
				}
			}
			return Map.copyOf(table);
		} catch (Exception e) {
			log.warn("챔피언 번역명 적재 실패 language={}: {}", language, e.getMessage());
			return Map.of();
		}
	}

	private JsonNode get(String path) {
		return webClient.get().uri(DDRAGON + path).retrieve().bodyToMono(JsonNode.class).block(TIMEOUT);
	}
}
