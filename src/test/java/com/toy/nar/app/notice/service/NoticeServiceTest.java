package com.toy.nar.app.notice.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import com.toy.nar.app.mobile.push.MobilePushGateway;
import com.toy.nar.common.error.exception.CustomException;
import com.toy.nar.domain.member.repository.MemberNotificationRepository;
import com.toy.nar.domain.notice.entity.Notice;
import com.toy.nar.domain.notice.repository.NoticeRepository;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Optional;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

@ExtendWith(MockitoExtension.class)
class NoticeServiceTest {

    @InjectMocks
    private NoticeService noticeService;

    @Mock
    private NoticeRepository noticeRepository;

    @Mock
    private MemberNotificationRepository notificationRepository;

    @Mock
    private MobilePushGateway pushGateway;

    @Mock
    private ApplicationEventPublisher eventPublisher;

    @Test
    @DisplayName("발행 생성: publishedAt 이 찍히고 배너 종료일은 그날 23:59:59")
    void createPublished() {
        when(noticeRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        Notice notice = noticeService.create(
                "[업데이트] 안내", "본문", true, LocalDate.of(2026, 8, 4), true);

        assertThat(notice.getPublishedAt()).isNotNull();
        assertThat(notice.getPromoteUntil())
                .isEqualTo(LocalDateTime.of(2026, 8, 4, 23, 59, 59));
        assertThat(notice.isPinned()).isTrue();
    }

    @Test
    @DisplayName("임시저장 생성: publishedAt null")
    void createDraft() {
        when(noticeRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        Notice notice = noticeService.create("초안", "본문", false, null, false);

        assertThat(notice.getPublishedAt()).isNull();
        assertThat(notice.getPromoteUntil()).isNull();
    }

    @Test
    @DisplayName("재발행해도 최초 발행 시각 유지, 임시저장으로 내리면 null")
    void publishTransitions() {
        Notice notice = new Notice("제목", "본문", false, null);
        notice.changePublished(true);
        LocalDateTime firstPublishedAt = notice.getPublishedAt();
        when(noticeRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(notice));

        noticeService.update(1L, "제목", "본문", false, null, true);
        assertThat(notice.getPublishedAt()).isEqualTo(firstPublishedAt);

        noticeService.update(1L, "제목", "본문", false, null, false);
        assertThat(notice.getPublishedAt()).isNull();
    }

    @Test
    @DisplayName("조회수 증가: 갱신 행 없으면 NOTICE_NOT_FOUND")
    void increaseViewCount() {
        when(noticeRepository.increaseViewCount(1L)).thenReturn(1);
        when(noticeRepository.increaseViewCount(99L)).thenReturn(0);

        noticeService.increaseViewCount(1L);

        assertThatThrownBy(() -> noticeService.increaseViewCount(99L))
                .isInstanceOf(CustomException.class);
    }

    @Test
    @DisplayName("없는 공지 수정/삭제는 NOTICE_NOT_FOUND")
    void notFound() {
        when(noticeRepository.findByIdForUpdate(99L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> noticeService.update(99L, "t", "c", false, null, true))
                .isInstanceOf(CustomException.class);
        assertThatThrownBy(() -> noticeService.delete(99L))
                .isInstanceOf(CustomException.class);
    }

    @Test
    @DisplayName("전용 페이지 생성: slug·https 버튼 주소 저장, 중복 slug 거부")
    void createPage() {
        when(noticeRepository.existsBySlug("ad-guide")).thenReturn(false, true);
        when(noticeRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        Notice page = noticeService.create("광고 안내", "본문", false, null, true,
                "ad-guide", "https://forms.gle/abc", false);

        assertThat(page.getSlug()).isEqualTo("ad-guide");
        assertThat(page.getActionUrl()).isEqualTo("https://forms.gle/abc");
        assertThatThrownBy(() -> noticeService.create("광고 안내", "본문", false, null, true,
                "ad-guide", null, false)).isInstanceOf(CustomException.class);
    }

    @Test
    @DisplayName("slug 형식·버튼 주소 스킴 검증: 대문자/공백 slug, http·javascript 주소는 거부")
    void rejectInvalidInput() {
        assertThatThrownBy(() -> noticeService.create("t", "c", false, null, true, "Ad Guide", null, false))
                .isInstanceOf(CustomException.class);
        assertThatThrownBy(() -> noticeService.create("t", "c", false, null, true, null, "http://x.com", false))
                .isInstanceOf(CustomException.class);
        assertThatThrownBy(() -> noticeService.create("t", "c", false, null, true, null, "javascript:alert(1)", false))
                .isInstanceOf(CustomException.class);
    }

    @Test
    @DisplayName("수정 시 actionUrl: null 은 유지, 빈 문자열은 제거")
    void updateActionUrl() {
        Notice page = new Notice("t", "c", false, null, "ad-guide", "https://forms.gle/abc");
        when(noticeRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(page));

        noticeService.update(1L, "t", "c", false, null, true);
        assertThat(page.getActionUrl()).isEqualTo("https://forms.gle/abc");

        noticeService.update(1L, "t", "c", false, null, true, "", false);
        assertThat(page.getActionUrl()).isNull();
    }

    @Test
    @DisplayName("전용 페이지는 삭제 불가")
    void pageNotDeletable() {
        Notice page = new Notice("t", "c", false, null, "ad-guide", null);
        when(noticeRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(page));

        assertThatThrownBy(() -> noticeService.delete(1L)).isInstanceOf(CustomException.class);
    }
}
