package com.toy.nar.app.mobile.push;

import java.util.List;

public interface MobilePushGateway {

	boolean isAvailable();

	/** 한 번의 호출이 곧 알림 한 건인 발송. */
	default MobilePushResult send(List<String> tokens, MobilePushMessage message) {
		return send(tokens, message, new PushDispatch());
	}

	/** 알림 한 건을 여러 번에 나눠 보낼 때. 나눈 호출끼리 같은 {@code dispatch} 를 넘긴다. */
	MobilePushResult send(List<String> tokens, MobilePushMessage message, PushDispatch dispatch);
}
