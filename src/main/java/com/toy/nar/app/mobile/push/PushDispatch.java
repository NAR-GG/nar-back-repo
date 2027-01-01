package com.toy.nar.app.mobile.push;

/**
 * 알림 한 건의 발송. 언어별로 나눠 {@link MobilePushGateway#send} 를 여러 번 불러도 같은 인스턴스를 넘기면
 * 게이트웨이가 인프라 실패를 알림당 한 번만 센다. 한 스레드에서 차례로 쓴다.
 */
public final class PushDispatch {

	private boolean infraFailureCounted;

	/** 이 알림의 첫 인프라 실패면 true. 이후로는 false. */
	boolean countInfraFailure() {
		if (infraFailureCounted) {
			return false;
		}
		infraFailureCounted = true;
		return true;
	}
}
