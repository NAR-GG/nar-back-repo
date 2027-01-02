package com.toy.nar.app.mobile.push;

import com.toy.nar.common.i18n.AppLanguage;
import com.toy.nar.common.i18n.LocalizedText;
import com.toy.nar.domain.member.repository.DeviceTokenLanguage;
import org.mockito.InOrder;
import com.toy.nar.domain.member.repository.MemberDeviceRepository;
import com.toy.nar.domain.member.repository.MemberRepository;
import com.toy.nar.domain.member.repository.dto.MemberSpoilerShield;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class QuietAwarePushSenderTest {

	@Mock
	private MobilePushGateway pushGateway;

	@Mock
	private QuietHoursResolver quietHoursResolver;

	@Mock
	private MemberDeviceRepository deviceRepository;

	@Mock
	private MemberRepository memberRepository;

	private final MobilePushMessage message =
			new MobilePushMessage("제목", "본문", Map.of("type", "TEST"));

	private QuietAwarePushSender sender() {
		return new QuietAwarePushSender(pushGateway, quietHoursResolver, deviceRepository, memberRepository);
	}

	private static Map<Long, List<String>> tokens() {
		Map<Long, List<String>> byMember = new LinkedHashMap<>();
		byMember.put(1L, List.of("loud-a", "loud-b"));
		byMember.put(2L, List.of("quiet-a"));
		return byMember;
	}

	@Test
	void 잠자기_회원은_발송에서_빠지고_건너뛴_회원으로_돌아온다() {
		when(quietHoursResolver.quietMemberIds(any())).thenReturn(Set.of(2L));
		when(pushGateway.send(eq(List.of("loud-a", "loud-b")), any()))
				.thenReturn(new MobilePushResult(2, 0, List.of(), List.of("loud-a", "loud-b")));

		QuietAwarePushSender.Outcome outcome = sender().send(tokens(), message);

		// 잠자기 회원 토큰은 발송 목록에 아예 들어가지 않는다.
		verify(pushGateway, times(1)).send(List.of("loud-a", "loud-b"), message);
		assertThat(outcome.skippedMemberIds()).containsExactly(2L);
		assertThat(outcome.isSkipped(2L)).isTrue();
		assertThat(outcome.isSkipped(1L)).isFalse();
		assertThat(outcome.result().successTokens()).containsExactly("loud-a", "loud-b");
	}

	@Test
	void 잠자기_회원이_없으면_전원에게_한_번_보낸다() {
		when(quietHoursResolver.quietMemberIds(any())).thenReturn(Set.of());
		when(pushGateway.send(any(), any()))
				.thenReturn(new MobilePushResult(3, 0, List.of(), List.of("loud-a", "loud-b", "quiet-a")));

		QuietAwarePushSender.Outcome outcome = sender().send(tokens(), message);

		verify(pushGateway, times(1)).send(List.of("loud-a", "loud-b", "quiet-a"), message);
		assertThat(outcome.skippedMemberIds()).isEmpty();
	}

	@Test
	void 전원_잠자기면_게이트웨이를_아예_부르지_않는다() {
		when(quietHoursResolver.quietMemberIds(any())).thenReturn(Set.of(1L, 2L));

		QuietAwarePushSender.Outcome outcome = sender().send(tokens(), message);

		// 빈 토큰 리스트로 FCM 을 부르면 무의미한 왕복이 생긴다.
		verify(pushGateway, never()).send(any(), any());
		assertThat(outcome.skippedMemberIds()).containsExactly(1L, 2L);
		assertThat(outcome.result().successTokens()).isEmpty();
		assertThat(outcome.result().successCount()).isZero();
	}

	@Test
	void 토큰_순서를_보존한다() {
		when(quietHoursResolver.quietMemberIds(any())).thenReturn(Set.of());
		when(pushGateway.send(any(), any()))
				.thenReturn(new MobilePushResult(3, 0, List.of(), List.of()));

		sender().send(tokens(), message);

		// 호출처가 LinkedHashMap 을 넘기고 팬아웃 테스트가 토큰 순서로 단정한다.
		verify(pushGateway).send(List.of("loud-a", "loud-b", "quiet-a"), message);
	}

	@Test
	void 영어_문구가_있으면_영어_기기만_영어로_따로_보내고_결과를_합친다() {
		MobilePushMessage bilingual = new MobilePushMessage("제목", "본문", Map.of("type", "TEST"),
				Map.of(AppLanguage.EN, new LocalizedText("Title", "Body")));
		when(quietHoursResolver.quietMemberIds(any())).thenReturn(Set.of());
		when(deviceRepository.findTokenLanguages(any(), eq(List.of("en"))))
				.thenReturn(List.of(new DeviceTokenLanguage("loud-b", "en")));
		when(pushGateway.send(eq(List.of("loud-b")), any(), any()))
				.thenReturn(new MobilePushResult(1, 0, List.of(), List.of("loud-b")));
		when(pushGateway.send(eq(List.of("loud-a", "quiet-a")), any(), any()))
				.thenReturn(new MobilePushResult(1, 1, List.of("quiet-a"), List.of("loud-a")));

		QuietAwarePushSender.Outcome outcome = sender().send(tokens(), bilingual);

		verify(pushGateway).send(eq(List.of("loud-b")), eq(new MobilePushMessage("Title", "Body", Map.of("type", "TEST"))), any());
		verify(pushGateway).send(eq(List.of("loud-a", "quiet-a")), eq(bilingual), any());
		assertThat(outcome.result().successCount()).isEqualTo(2);
		assertThat(outcome.result().failureCount()).isEqualTo(1);
		assertThat(outcome.result().successTokens()).containsExactlyInAnyOrder("loud-a", "loud-b");
		assertThat(outcome.result().invalidTokens()).containsExactly("quiet-a");
	}

	@Test
	void 영어_문구가_없으면_언어를_조회하지_않고_한_번에_보낸다() {
		when(quietHoursResolver.quietMemberIds(any())).thenReturn(Set.of());
		when(pushGateway.send(any(), any())).thenReturn(new MobilePushResult(3, 0, List.of(), List.of()));

		sender().send(tokens(), message);

		verify(deviceRepository, never()).findTokenLanguages(any(), any());
		verify(pushGateway, times(1)).send(List.of("loud-a", "loud-b", "quiet-a"), message);
	}

	@Test
	void 영어_기기_조회가_실패해도_전원에게_한국어로_보낸다() {
		MobilePushMessage bilingual = new MobilePushMessage("제목", "본문", Map.of("type", "TEST"),
				Map.of(AppLanguage.EN, new LocalizedText("Title", "Body")));
		when(quietHoursResolver.quietMemberIds(any())).thenReturn(Set.of());
		when(deviceRepository.findTokenLanguages(any(), any())).thenThrow(new RuntimeException("pool exhausted"));
		when(pushGateway.send(any(), any())).thenReturn(new MobilePushResult(3, 0, List.of(), List.of()));

		QuietAwarePushSender.Outcome outcome = sender().send(tokens(), bilingual);

		verify(pushGateway, times(1)).send(List.of("loud-a", "loud-b", "quiet-a"), bilingual);
		assertThat(outcome.result().successCount()).isEqualTo(3);
	}

	@Test
	void 한_언어_묶음이_실패해도_다른_묶음_성공은_남는다() {
		MobilePushMessage bilingual = new MobilePushMessage("제목", "본문", Map.of("type", "TEST"),
				Map.of(AppLanguage.EN, new LocalizedText("Title", "Body")));
		when(quietHoursResolver.quietMemberIds(any())).thenReturn(Set.of());
		when(deviceRepository.findTokenLanguages(any(), eq(List.of("en"))))
				.thenReturn(List.of(new DeviceTokenLanguage("loud-b", "en")));
		when(pushGateway.send(eq(List.of("loud-a", "quiet-a")), any(), any()))
				.thenReturn(new MobilePushResult(2, 0, List.of(), List.of("loud-a", "quiet-a")));
		when(pushGateway.send(eq(List.of("loud-b")), any(), any())).thenThrow(new RuntimeException("timeout"));

		QuietAwarePushSender.Outcome outcome = sender().send(tokens(), bilingual);

		assertThat(outcome.result().successTokens()).containsExactly("loud-a", "quiet-a");
		assertThat(outcome.result().failureCount()).isEqualTo(1);
		assertThat(outcome.result().invalidTokens()).isEmpty();
	}

	private static final MobilePushMessage TRILINGUAL = new MobilePushMessage(
			"제목", "본문", Map.of("type", "TEST"),
			Map.of(AppLanguage.EN, new LocalizedText("Title", "Body"),
					AppLanguage.VI, new LocalizedText("Tiêu đề", null)));

	@Test
	void 세_언어가_섞이면_한국어부터_언어별로_보내고_묶음_안_토큰_순서를_지킨다() {
		Map<Long, List<String>> byMember = new LinkedHashMap<>();
		byMember.put(1L, List.of("vi-1", "ko-1", "en-1"));
		byMember.put(2L, List.of("vi-2", "ko-2"));
		when(quietHoursResolver.quietMemberIds(any())).thenReturn(Set.of());
		// 조회 결과 순서는 보장되지 않는다.
		when(deviceRepository.findTokenLanguages(any(), any())).thenReturn(List.of(
				new DeviceTokenLanguage("vi-2", "vi"),
				new DeviceTokenLanguage("en-1", "en"),
				new DeviceTokenLanguage("vi-1", "vi")));
		when(pushGateway.send(any(), any(), any())).thenAnswer(invocation -> {
			List<String> tokens = invocation.getArgument(0);
			return new MobilePushResult(tokens.size(), 0, List.of(), tokens);
		});

		QuietAwarePushSender.Outcome outcome = sender().send(byMember, TRILINGUAL);

		InOrder order = inOrder(pushGateway);
		order.verify(pushGateway).send(eq(List.of("ko-1", "ko-2")), eq(TRILINGUAL), any());
		order.verify(pushGateway).send(eq(List.of("en-1")), eq(new MobilePushMessage("Title", "Body", Map.of("type", "TEST"))), any());
		// 본문 번역이 없으면 원문 본문.
		order.verify(pushGateway).send(
				eq(List.of("vi-1", "vi-2")), eq(new MobilePushMessage("Tiêu đề", "본문", Map.of("type", "TEST"))), any());
		assertThat(outcome.result().successCount()).isEqualTo(5);
		assertThat(outcome.result().successTokens()).containsExactly("ko-1", "ko-2", "en-1", "vi-1", "vi-2");
	}

	@Test
	void 두_묶음이_실패해도_남은_베트남어_묶음_성공은_남는다() {
		when(quietHoursResolver.quietMemberIds(any())).thenReturn(Set.of());
		when(deviceRepository.findTokenLanguages(any(), any())).thenReturn(List.of(
				new DeviceTokenLanguage("loud-b", "en"), new DeviceTokenLanguage("quiet-a", "vi")));
		when(pushGateway.send(eq(List.of("loud-a")), any(), any())).thenThrow(new RuntimeException("timeout"));
		when(pushGateway.send(eq(List.of("loud-b")), any(), any())).thenThrow(new RuntimeException("timeout"));
		when(pushGateway.send(eq(List.of("quiet-a")), any(), any()))
				.thenReturn(new MobilePushResult(1, 0, List.of(), List.of("quiet-a")));

		QuietAwarePushSender.Outcome outcome = sender().send(tokens(), TRILINGUAL);

		assertThat(outcome.result().successTokens()).containsExactly("quiet-a");
		assertThat(outcome.result().failureCount()).isEqualTo(2);
		assertThat(outcome.result().invalidTokens()).isEmpty();
	}

	@Test
	void 모든_묶음이_실패하면_던진다() {
		when(quietHoursResolver.quietMemberIds(any())).thenReturn(Set.of());
		when(deviceRepository.findTokenLanguages(any(), any()))
				.thenReturn(List.of(new DeviceTokenLanguage("quiet-a", "vi")));
		when(pushGateway.send(any(), any(), any())).thenThrow(new IllegalStateException("firebase down"));

		assertThatThrownBy(() -> sender().send(tokens(), TRILINGUAL))
				.isInstanceOf(IllegalStateException.class).hasMessage("firebase down");
	}

	@Test
	void 언어별_묶음의_무효_토큰을_모두_합친다() {
		when(quietHoursResolver.quietMemberIds(any())).thenReturn(Set.of());
		when(deviceRepository.findTokenLanguages(any(), any())).thenReturn(List.of(
				new DeviceTokenLanguage("loud-b", "en"), new DeviceTokenLanguage("quiet-a", "vi")));
		when(pushGateway.send(any(), any(), any())).thenAnswer(invocation -> {
			List<String> tokens = invocation.getArgument(0);
			return new MobilePushResult(0, tokens.size(), tokens, List.of());
		});

		QuietAwarePushSender.Outcome outcome = sender().send(tokens(), TRILINGUAL);

		// 하나라도 빠지면 그 언어의 죽은 토큰이 비활성화되지 않는다.
		assertThat(outcome.result().invalidTokens()).containsExactly("loud-a", "loud-b", "quiet-a");
		assertThat(outcome.result().failureCount()).isEqualTo(3);
	}

	@Test
	void 스포일러_방지_회원은_자기_언어의_결과_없는_메시지를_받고_언어_조회는_한_번이다() {
		MobilePushMessage message = TRILINGUAL.withSpoilerFree(new MobilePushMessage(
				"가림", "가림 본문", Map.of("type", "HIDDEN"),
				Map.of(AppLanguage.EN, new LocalizedText("Hidden", "Hidden body"))));
		Map<Long, List<String>> byMember = new LinkedHashMap<>();
		byMember.put(1L, List.of("ko-1"));
		byMember.put(2L, List.of("ko-2", "en-2"));
		byMember.put(3L, List.of("ko-3"));
		when(quietHoursResolver.quietMemberIds(any())).thenReturn(Set.of());
		when(deviceRepository.findTokenLanguages(any(), any()))
				.thenReturn(List.of(new DeviceTokenLanguage("en-2", "en")));
		when(pushGateway.send(any(), any(), any())).thenAnswer(invocation -> {
			List<String> tokens = invocation.getArgument(0);
			return new MobilePushResult(tokens.size(), 0, List.of(), tokens);
		});

		// 3번은 앱 내 경기결과만 가린 회원 — 푸시는 그대로 받는다.
		QuietAwarePushSender.Outcome outcome = sender().send(byMember, message,
				List.of(new MemberSpoilerShield(2L, true), new MemberSpoilerShield(3L, false)));

		verify(pushGateway).send(eq(List.of("ko-1", "ko-3")), eq(message), any());
		verify(pushGateway).send(eq(List.of("ko-2")), eq(message.spoilerFree()), any());
		verify(pushGateway).send(eq(List.of("en-2")),
				eq(new MobilePushMessage("Hidden", "Hidden body", Map.of("type", "HIDDEN"))), any());
		verify(pushGateway, times(3)).send(any(), any(), any());
		verify(deviceRepository, times(1)).findTokenLanguages(any(), any());
		assertThat(outcome.result().successCount()).isEqualTo(4);
	}

	@Test
	void 잠자기면_스포일러_방지_회원도_보내지_않는다() {
		when(quietHoursResolver.quietMemberIds(any())).thenReturn(Set.of(1L, 2L));

		sender().send(tokens(), message.withSpoilerFree(message), List.of(new MemberSpoilerShield(2L, true)));

		verify(pushGateway, never()).send(any(), any());
	}

	@Test
	void 가릴_것이_없는_알림은_설정을_조회하지_않는다() {
		assertThat(sender().spoilerShields(List.of(1L), message)).isEmpty();

		verify(memberRepository, never()).findSpoilerShieldsByMemberIds(any());
	}

	@Test
	void 설정_조회가_실패하면_전원에게_결과를_뺀다() {
		when(memberRepository.findSpoilerShieldsByMemberIds(any())).thenThrow(new RuntimeException("pool exhausted"));

		assertThat(sender().spoilerShields(List.of(1L, 2L), message.withSpoilerFree(message)))
				.containsExactly(new MemberSpoilerShield(1L, true), new MemberSpoilerShield(2L, true));
	}
}
