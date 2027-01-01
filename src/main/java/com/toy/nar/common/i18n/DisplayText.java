package com.toy.nar.common.i18n;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.ser.std.StdSerializer;
import org.springframework.beans.factory.annotation.Autowired;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 서버가 만드는 한글 표시 문자열을 요청 언어({@code Accept-Language})의 번역으로 바꿔 내보낸다.
 * 한국어 요청과 지원하지 않는 언어({@link AppLanguage} 에 없는 것)는 원문 그대로다.
 *
 * <p>응답 DTO 필드에 {@code @JsonSerialize(using = DisplayText.class)} 로 붙인다. 바꾸는 시점이 직렬화라
 * {@code @Cacheable} 결과(한글 한 벌)를 그대로 두고 응답마다 언어를 고른다 — 캐시 키에 언어를 넣지 않아도 된다.
 * 저장용으로도 직렬화되는 클래스(위키 본문 등)에는 붙이지 않는다. 영어 요청 중 저장하면 영어가 DB 에 박힌다(베트남어도 같다).
 *
 * <p>사전에 없는 문자열은 원문 그대로 나간다(새 블록명이 생겨도 한글로 보일 뿐 깨지지 않는다).
 */
public class DisplayText extends StdSerializer<String> {

	/** 블록명·스테이지 문구·필터·중계 채널 라벨. 블록명은 prod league_match 의 한글 블록 전수(2026-12-09). */
	private static final Map<String, String> EXACT_EN = Map.ofEntries(
			Map.entry("전체", "All"),
			Map.entry("그룹", "Groups"),
			Map.entry("결승", "Finals"),
			Map.entry("4강", "Semifinals"),
			Map.entry("8강", "Quarterfinals"),
			Map.entry("16강", "Round of 16"),
			Map.entry("스위스", "Swiss"),
			Map.entry("플레이오프", "Playoffs"),
			Map.entry("플레이-인", "Play-In"),
			Map.entry("플레이-인 토너먼트 스테이지", "Play-In Knockouts"),
			Map.entry("플레이-인 그룹 스테이지", "Play-In Groups"),
			Map.entry("토너먼트 스테이지", "Knockouts"),
			Map.entry("대표 선발전", "Regional Qualifier"),
			Map.entry("승강전", "Promotion"),
			Map.entry("정규시즌 통산", "Regular Season"),
			Map.entry("그룹 스테이지", "Group Stage"),
			Map.entry("스위스 스테이지", "Swiss Stage"),
			Map.entry("이기면 8강 진출", "Win to reach Quarterfinals"),
			Map.entry("이기면 4강 진출", "Win to reach Semifinals"),
			Map.entry("이기면 결승 진출", "Win to reach Finals"),
			Map.entry("이기면 우승", "Win for the title"),
			Map.entry("지면 탈락", "Lose and out"),
			Map.entry("치지직", "CHZZK"),
			Map.entry("공식 채널", "Official"),
			Map.entry("공식", "Official"),
			Map.entry("한국어", "Korean"),
			Map.entry("한국어 중계", "Korean broadcast"),
			Map.entry("영어", "English"));

	/** {@link #EXACT_EN} 과 같은 키를 갖는다. */
	private static final Map<String, String> EXACT_VI = Map.ofEntries(
			Map.entry("전체", "Tất cả"),
			Map.entry("그룹", "Bảng"),
			Map.entry("결승", "Chung kết"),
			Map.entry("4강", "Bán kết"),
			Map.entry("8강", "Tứ kết"),
			Map.entry("16강", "Vòng 16 đội"),
			Map.entry("스위스", "Thụy Sĩ"),
			Map.entry("플레이오프", "Playoffs"),
			Map.entry("플레이-인", "Play-In"),
			Map.entry("플레이-인 토너먼트 스테이지", "Play-In - Vòng loại trực tiếp"),
			Map.entry("플레이-인 그룹 스테이지", "Play-In - Vòng bảng"),
			Map.entry("토너먼트 스테이지", "Vòng loại trực tiếp"),
			Map.entry("대표 선발전", "Vòng loại khu vực"),
			Map.entry("승강전", "Vòng thăng hạng"),
			Map.entry("정규시즌 통산", "Mùa giải thường"),
			Map.entry("그룹 스테이지", "Vòng bảng"),
			Map.entry("스위스 스테이지", "Vòng Thụy Sĩ"),
			Map.entry("이기면 8강 진출", "Thắng để vào Tứ kết"),
			Map.entry("이기면 4강 진출", "Thắng để vào Bán kết"),
			Map.entry("이기면 결승 진출", "Thắng để vào Chung kết"),
			Map.entry("이기면 우승", "Thắng để vô địch"),
			Map.entry("지면 탈락", "Thua là bị loại"),
			Map.entry("치지직", "CHZZK"),
			Map.entry("공식 채널", "Chính thức"),
			Map.entry("공식", "Chính thức"),
			Map.entry("한국어", "Tiếng Hàn"),
			Map.entry("한국어 중계", "Bình luận tiếng Hàn"),
			Map.entry("영어", "Tiếng Anh"));

	static final Map<AppLanguage, Map<String, String>> EXACT =
			Map.of(AppLanguage.EN, EXACT_EN, AppLanguage.VI, EXACT_VI);

	private static final Pattern WEEK = Pattern.compile("(\\d+)주 차");
	private static final Pattern HANGUL = Pattern.compile("[가-힣]");
	private static final Pattern ROUND = Pattern.compile("(.*?)\\s*(\\d+)라운드");
	/** 굵은 구분자부터 자른다. "LCK 공식 채널 · 한국어" → "LCK Official · Korean". */
	private static final List<String> SEPARATORS = List.of(" | ", " - ", " · ", " ");

	private ChampionNames champions;

	public DisplayText() {
		super(String.class);
	}

	/** 스프링 ObjectMapper 가 만들 때만 주입된다. 테스트의 맨 ObjectMapper 에서는 챔피언명을 건너뛴다. */
	@Autowired(required = false)
	public void setChampions(ChampionNames champions) {
		this.champions = champions;
	}

	@Override
	public void serialize(String value, JsonGenerator gen, SerializerProvider provider) throws IOException {
		AppLanguage language = AppLanguage.current();
		if (language == AppLanguage.KO) {
			gen.writeString(value);
			return;
		}
		String champion = champions == null ? null : champions.localized(value, language);
		gen.writeString(champion != null ? champion : of(value, language));
	}

	/** 한글 문구 → 그 언어. 모르는 조각은 그대로 둔다. */
	public static String of(String ko, AppLanguage language) {
		if (ko == null || ko.isEmpty() || language == AppLanguage.KO) {
			return ko;
		}
		String exact = EXACT.get(language).get(ko);
		if (exact != null) {
			return exact;
		}
		Matcher week = WEEK.matcher(ko);
		if (week.matches()) {
			return word(language, "Week ", "Tuần ") + week.group(1);
		}
		Matcher round = ROUND.matcher(ko);
		if (round.matches()) {
			String head = round.group(1);
			String translated = (head.isEmpty() ? "" : of(head, language) + " ")
					+ word(language, "Round ", "Vòng ") + round.group(2);
			return HANGUL.matcher(translated).find() ? ko : translated;
		}
		// 조각마다 번역해 다시 잇는다. 아무 조각도 사전에 없으면 원문과 같은 문자열이 된다("GEN vs IG").
		// 한글이 남으면 반만 옮긴 셈("Finals 진출전")이라 원문을 그대로 둔다.
		for (String sep : SEPARATORS) {
			int i = ko.indexOf(sep);
			if (i > 0) {
				String joined = of(ko.substring(0, i), language) + sep + of(ko.substring(i + sep.length()), language);
				return HANGUL.matcher(joined).find() ? ko : joined;
			}
		}
		return ko;
	}

	private static String word(AppLanguage language, String en, String vi) {
		return switch (language) {
			case EN -> en;
			case VI -> vi;
			case KO -> throw new IllegalArgumentException("한국어는 원문을 그대로 쓴다");
		};
	}
}
