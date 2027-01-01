package com.toy.nar.common.i18n;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

import java.util.HashMap;
import java.util.Map;

/** ddragon 대역. 본문을 넣지 않은 경로는 503 이다. 버전은 늘 "1". */
public class FakeDdragon {

	private final Map<String, String> bodies = new HashMap<>(Map.of("/api/versions.json", "[\"1\"]"));

	/** 예: {@code put("vi_VN", "item", json)}. json 이 null 이면 그 파일을 실패로 바꾼다. */
	public void put(String locale, String file, String json) {
		String path = "/cdn/1/data/" + locale + "/" + file + ".json";
		if (json == null) {
			bodies.remove(path);
		} else {
			bodies.put(path, json);
		}
	}

	public WebClient webClient() {
		return WebClient.builder().exchangeFunction(request -> {
			String body = bodies.get(request.url().getPath());
			return Mono.just(body == null
					? ClientResponse.create(HttpStatus.SERVICE_UNAVAILABLE).build()
					: ClientResponse.create(HttpStatus.OK)
							.header("Content-Type", MediaType.APPLICATION_JSON_VALUE).body(body).build());
		}).build();
	}
}
