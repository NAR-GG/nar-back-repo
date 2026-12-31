package com.toy.nar.app.lolesports.live;

import com.fasterxml.jackson.databind.JsonNode;
import com.toy.nar.common.i18n.AppLanguage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

@Slf4j
@Component
@RequiredArgsConstructor
public class ItemMetadataResolver {

	private static final String TAG_TRINKET = "Trinket";
	private static final String TAG_CONSUMABLE = "Consumable";
	private static final String TAG_BOOTS = "Boots";
	/** 퀘스트 없이 채울 수 있는 코어 칸 수. 7번째는 퀘스트 칸으로 뺀다. */
	private static final int CORE_SLOTS = 6;

	private final WebClient webClient;

	@Value("${lolesports.live.item-locale:ko_KR}")
	private String itemLocale;

	@Value("${lolesports.live.item-refresh-minutes:360}")
	private long refreshMinutes;

	private volatile String dataDragonVersion = null;
	/** 로케일(ko_KR·en_US·vi_VN)별 한 벌. 번역 표는 그 언어 요청이 처음 올 때 적재한다. */
	private final Map<String, Map<Integer, ItemInfo>> itemsByLocale = new ConcurrentHashMap<>();
	private final Map<String, Instant> loadedAtByLocale = new ConcurrentHashMap<>();
	private final Map<String, Instant> triedAtByLocale = new ConcurrentHashMap<>();

	/** 요청 언어(Accept-Language) 이름. */
	public List<String> resolveItemNames(List<Integer> itemIds) {
		return resolveItemNames(itemIds, AppLanguage.current());
	}

	/** 저장·공유되는 값(라이브 상태 집계)은 요청 언어와 무관하게 한국어(KO)로 부른다. */
	public List<String> resolveItemNames(List<Integer> itemIds, AppLanguage language) {
		Map<Integer, ItemInfo> itemsById = ensureLoaded(language);
		List<String> names = new ArrayList<>();
		for (Integer itemId : itemIds) {
			if (itemId == null || itemId <= 0) {
				continue;
			}
			ItemInfo itemInfo = itemsById.get(itemId);
			names.add(itemInfo != null ? itemInfo.name() : "아이템-" + itemId);
		}
		return names;
	}

	/**
	 * 아이템을 섹션별로 갈라 준다 — 코어 / 퀘스트 칸 / 장신구 / 소모품.
	 *
	 * <p>분류 기준은 ddragon 태그다: {@code Trinket} 이면 장신구(3340·3363·3364 뿐),
	 * {@code Consumable} 이면 소모품(제어와드·물약·영약), 나머지는 코어(장화 포함)다.
	 * ddragon 에 없는 id 는 코어로 둔다(구버전 아이템이 남은 경우).
	 *
	 * <p>코어가 6칸을 넘으면 2026 바텀 퀘스트 보상(신발이 7번째 칸으로 이동)이므로 신발을
	 * {@code questItemImageUrl} 로 따로 뺀다. 실데이터에서 코어는 7개를 넘지 않지만, 넘으면
	 * 하위템 잔재이므로 뒤쪽을 버린다.
	 */
	public ItemGroups resolveItemGroups(List<Integer> itemIds) {
		Map<Integer, ItemInfo> itemsById = ensureLoaded(AppLanguage.current());
		List<ResolvedItem> resolved = new ArrayList<>();
		for (Integer itemId : itemIds) {
			if (itemId == null || itemId <= 0) {
				continue;
			}
			ItemInfo itemInfo = itemsById.get(itemId);
			if (itemInfo == null) {
				// ddragon 이 모르는 id(폐기된 아이템 등)는 칸을 만들지 않는다 — 규칙상 폴백 URL 도 404 다.
				// 실측 3097 이 그런 경우(전체 아이템 등장 1% 미만). 메타데이터 로드 실패면 전부 여기로
				// 빠져 섹션이 비는데, 기존 itemImageUrls 가 그대로 남아 있어 화면이 빈칸만 되지는 않는다.
				continue;
			}
			String imageUrl = itemInfo.imageUrl() != null && !itemInfo.imageUrl().isBlank()
					? itemInfo.imageUrl()
					: buildFallbackImageUrl(itemId);
			resolved.add(new ResolvedItem(itemInfo.name(), imageUrl, itemInfo.description(), itemInfo.tags()));
		}
		return groupItems(resolved);
	}

	/** 분류 규칙 본문. ddragon 로드와 분리해 단위 테스트한다. */
	static ItemGroups groupItems(List<ResolvedItem> items) {
		List<Item> core = new ArrayList<>();
		List<Item> bootsInCore = new ArrayList<>();
		Item trinket = null;
		List<Item> consumables = new ArrayList<>();

		for (ResolvedItem item : items) {
			if (item.tags().contains(TAG_TRINKET)) {
				// 장신구는 한 칸뿐이다. 잔재로 둘이 남으면 먼저 산 쪽을 남긴다.
				if (trinket == null) {
					trinket = item.toItem();
				}
			} else if (item.tags().contains(TAG_CONSUMABLE)) {
				consumables.add(item.toItem());
			} else {
				Item coreItem = item.toItem();
				core.add(coreItem);
				if (item.tags().contains(TAG_BOOTS)) {
					bootsInCore.add(coreItem);
				}
			}
		}

		// 퀘스트 칸(V26.01 바텀 퀘스트 보상)은 "신발이 7번째 칸으로 이동"하는 것이다 — 마지막에 산
		// 아이템이 아니다. 피드 items[] 는 구매 순서라 신발이 2~4번째에 있으므로(실측 29건 전부),
		// 코어가 6칸을 넘으면 신발을 뽑아 퀘스트 칸에 놓는다. 서포터 퀘스트 칸은 제어와드 전용이라
		// 이미 소모품으로 빠져 있다(코어 7 인 서포터 실측 0건).
		Item questItem = null;
		if (core.size() > CORE_SLOTS) {
			questItem = bootsInCore.isEmpty() ? core.get(CORE_SLOTS) : bootsInCore.get(0);
			core.remove(questItem);
			if (core.size() > CORE_SLOTS) {
				// 그래도 넘치면 하위템 잔재다. 뒤쪽을 버린다.
				core = new ArrayList<>(core.subList(0, CORE_SLOTS));
			}
		}

		return new ItemGroups(core, questItem, trinket, consumables);
	}

	public List<String> resolveItemImageUrls(List<Integer> itemIds) {
		// 이미지 URL 은 언어와 무관하다. 번역 표를 괜히 적재하지 않게 한국어 표로 본다.
		Map<Integer, ItemInfo> itemsById = ensureLoaded(AppLanguage.KO);
		List<String> imageUrls = new ArrayList<>();
		for (Integer itemId : itemIds) {
			if (itemId == null || itemId <= 0) {
				continue;
			}
			ItemInfo itemInfo = itemsById.get(itemId);
			if (itemInfo != null && itemInfo.imageUrl() != null && !itemInfo.imageUrl().isBlank()) {
				imageUrls.add(itemInfo.imageUrl());
				continue;
			}
			imageUrls.add(buildFallbackImageUrl(itemId));
		}
		return imageUrls;
	}


	/**
	 * 언어별 표. 번역 표를 못 얻었으면 한국어 표로 폴백한다(빈 표면 아이콘 칸까지 비므로).
	 * 실패한 적재는 1분 뒤에 다시 시도한다 — 실패 중 요청마다 ddragon 을 동기 호출하지 않게.
	 */
	private Map<Integer, ItemInfo> ensureLoaded(AppLanguage language) {
		String locale = language == AppLanguage.KO ? itemLocale : language.ddragonLocale();
		if (!fresh(locale)) {
			synchronized (this) {
				if (!fresh(locale)) {
					triedAtByLocale.put(locale, Instant.now());
					loadFromDataDragon(locale);
				}
			}
		}
		Map<Integer, ItemInfo> items = itemsByLocale.get(locale);
		if (items == null) {
			return language == AppLanguage.KO ? Map.of() : ensureLoaded(AppLanguage.KO);
		}
		return items;
	}

	private boolean fresh(String locale) {
		Instant loaded = loadedAtByLocale.get(locale);
		Instant tried = triedAtByLocale.get(locale);
		return (loaded != null && Duration.between(loaded, Instant.now()).toMinutes() < refreshMinutes)
				|| (tried != null && Duration.between(tried, Instant.now()).toMinutes() < 1);
	}

	private void loadFromDataDragon(String itemLocale) {
		try {
			JsonNode versions = webClient.get()
					.uri("https://ddragon.leagueoflegends.com/api/versions.json")
					.retrieve()
					.bodyToMono(JsonNode.class)
					.block();

			if (versions == null || !versions.isArray() || versions.isEmpty()) {
				log.warn("Failed to load Data Dragon versions for items.");
				return;
			}

			String latestVersion = versions.get(0).asText();
			JsonNode itemDataResponse = webClient.get()
					.uri("https://ddragon.leagueoflegends.com/cdn/{version}/data/{locale}/item.json",
							latestVersion, itemLocale)
					.retrieve()
					.bodyToMono(JsonNode.class)
					.block();

			JsonNode itemData = itemDataResponse == null ? null : itemDataResponse.path("data");
			if (itemData == null || !itemData.isObject()) {
				log.warn("Failed to load Data Dragon item metadata for version: {}", latestVersion);
				return;
			}

			Map<Integer, ItemInfo> newItemsById = new HashMap<>();
			itemData.fields().forEachRemaining(entry -> {
				try {
					int itemId = Integer.parseInt(entry.getKey());
					JsonNode itemNode = entry.getValue();
					String name = itemNode.path("name").asText("");
					// 설명은 description(스탯+효과, 마크업 포함)을 줄 구조를 살려 평문화한다. 비면 plaintext 폴백.
					String description = toMultilineText(itemNode.path("description").asText(null));
					if (description == null) {
						description = itemNode.path("plaintext").asText(null);
					}
					String imageFull = itemNode.path("image").path("full").asText("");
					String imageUrl = imageFull.isBlank()
							? null
							: "https://ddragon.leagueoflegends.com/cdn/" + latestVersion + "/img/item/" + imageFull;
					Set<String> tags = new LinkedHashSet<>();
					for (JsonNode tag : itemNode.path("tags")) {
						tags.add(tag.asText(""));
					}
					newItemsById.put(itemId, new ItemInfo(name, imageUrl, description, tags));
				} catch (NumberFormatException ignore) {
					// Ignore non-numeric item id keys.
				}
			});

			this.itemsByLocale.put(itemLocale, newItemsById);
			this.dataDragonVersion = latestVersion;
			this.loadedAtByLocale.put(itemLocale, Instant.now());
			log.info("Loaded item metadata from Data Dragon: version={}, locale={}, itemCount={}",
					latestVersion, itemLocale, newItemsById.size());
		} catch (Exception e) {
			log.warn("Failed to refresh item metadata: {}", e.getMessage());
		}
	}

	/**
	 * ddragon 아이템 description 을 줄 구조를 살려 평문으로 만든다.
	 *
	 * <p>룬의 {@link RuneMetadataResolver#stripMarkup} 은 {@code <br>} 을 공백으로 뭉개는데, 아이템은
	 * 그러면 스탯("공격력 40 공격 속도 20%")과 효과 이름("마공학 충전")과 본문이 한 줄에 붙어 읽을 수
	 * 없다(2026-09-06 실측 피드백). 아이템 마크업은 {@code <br>} = 줄바꿈, {@code <br><br>} = 단락으로
	 * 일관되게 쓰이므로(스탯 블록 → 빈 줄 → 효과 이름 → 본문) 그 구조를 그대로 살린다.
	 */
	static String toMultilineText(String html) {
		if (html == null) {
			return null;
		}
		String text = html.replaceAll("<br\\s*/?>", "\n")
				.replaceAll("<li>", "\n· ")
				.replaceAll("<[^>]+>", "");
		StringBuilder out = new StringBuilder();
		int blankRun = 0;
		for (String rawLine : text.split("\n")) {
			String line = rawLine.replaceAll("\\s+", " ").trim();
			if (line.isEmpty()) {
				blankRun++;
				continue;
			}
			if (out.length() > 0) {
				// 빈 줄이 몇 개 있었든 단락 구분 하나로 접는다. <stats></stats> 가 빈 장신구는 앞 빈 줄이 사라진다.
				out.append(blankRun > 0 ? "\n\n" : "\n");
			}
			out.append(line);
			blankRun = 0;
		}
		return out.length() == 0 ? null : out.toString();
	}

	private String buildFallbackImageUrl(Integer itemId) {
		if (dataDragonVersion == null || dataDragonVersion.isBlank()) {
			return null;
		}
		return "https://ddragon.leagueoflegends.com/cdn/" + dataDragonVersion + "/img/item/" + itemId + ".png";
	}

	private record ItemInfo(String name, String imageUrl, String description, Set<String> tags) {
	}

	/** 분류 입력 — 이름·이미지 URL·설명 평문·ddragon 태그. */
	record ResolvedItem(String name, String imageUrl, String description, Set<String> tags) {
		Item toItem() {
			return new Item(name, imageUrl, description);
		}
	}

	/** 빌드 시트용 아이템 한 칸. description 은 줄 구조를 살린 평문({@link #toMultilineText}). */
	public record Item(String name, String imageUrl, String description) {
	}

	/** 스코어보드 아이템 칸 구성. 장신구·퀘스트 칸은 없으면 null. */
	public record ItemGroups(
			List<Item> core,
			Item questItem,
			Item trinket,
			List<Item> consumables) {

		public List<String> coreImageUrls() {
			return core.stream().map(Item::imageUrl).toList();
		}

		public String questItemImageUrl() {
			return questItem == null ? null : questItem.imageUrl();
		}

		public String trinketImageUrl() {
			return trinket == null ? null : trinket.imageUrl();
		}

		public List<String> consumableImageUrls() {
			return consumables.stream().map(Item::imageUrl).toList();
		}
	}
}
