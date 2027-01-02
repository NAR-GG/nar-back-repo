package com.toy.nar.app.notice.service;

/** 공지가 게시됐고 푸시도 보내야 한다. 공지 하나에 한 번만 발행된다({@code Notice.claimPush}). */
public record NoticePushEvent(Long noticeId, String title) {
}
