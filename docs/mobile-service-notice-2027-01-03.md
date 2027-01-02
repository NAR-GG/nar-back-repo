# 소식함 서비스 공지

작성일: 2027-01-03 · 기본 사용법은 [알림 센터 V2](mobile-notification-center-v2-2027-01-01.md)와 같다.

백오피스에서 일반 공지를 게시하면 소식함에 자동으로 나타난다. 공지 저장·목록 API 와 공지 페이지는 기존 것을 그대로 쓴다.

## 앱·웹

| 화면 | 요청 |
|---|---|
| '알림' 탭 전체 | `GET /api/mobile/me/notifications?group=SUBSCRIPTION&cursor=first` |
| '서비스 공지' 칩 | `GET /api/mobile/me/notifications?type=SERVICE_NOTICE&cursor=first` |

```json
{
  "id": 90300,
  "type": "SERVICE_NOTICE",
  "title": "[업데이트] 2027 시즌 로스터 12월 반영 예정",
  "body": null,
  "data": { "type": "SERVICE_NOTICE", "noticeId": "12" },
  "read": false,
  "createdAt": "2027-01-03T12:00:00"
}
```

- 누르면 `POST /api/mobile/me/notifications/{id}/read` 로 읽음 처리하고 **`/notice/{data.noticeId}`** 로 이동한다.
  `id`(알림 번호)와 `noticeId`(공지 번호)는 다른 값이다. `noticeId` 는 문자열이다.
- `body` 는 항상 `null` 이다. 제목과 날짜만 그린다. 제목은 언어와 상관없이 작성한 그대로다.
- 읽음, 모두 읽기, 삭제, 커서는 다른 알림과 같다. 모두 읽기와 전체 삭제에는 `group=SUBSCRIPTION` 을 보낸다.
- **공지 페이지 캐시**: 지금 웹의 `/notice/[id]` 는 공지 목록을 5분 캐시(`revalidate: 300`)한다. 게시 직후 소식함에서 누르면
  최대 5분 동안 '찾을 수 없음' 이 나올 수 있다. 공지 번호가 캐시에 없을 때 캐시 없이 한 번 더 조회해야 한다.
  공지 번호는 최근 100개(`size=100`) 안에서만 찾는다.
- `type` 도 `group` 도 없는 요청에는 공지가 나오지 않는다. `unreadCount`, 모두 읽기, 전체 삭제에서도 빠진다.
  `SERVICE_NOTICE` 를 모르는 스토어 1.0.42 앱을 위한 것이다.
- `unreadCount` 는 `type=SERVICE_NOTICE` 를 보내면 공지를 포함한 회원 전체, 다른 `type` 만 보내면 공지를 뺀 회원 전체 기준이다.
  탭 숫자는 `group=SUBSCRIPTION` 응답의 값을 쓴다.

푸시 `data` 도 `{ "type": "SERVICE_NOTICE", "noticeId": "12" }` 다. 푸시에는 알림 `id` 가 없다.
제목은 "서비스 공지"(en `Service notice`, vi `Thông báo dịch vụ`), 본문은 공지 제목이다.
1.0.42 는 이 푸시를 눌러도 앱만 열리고 공지로 이동하지 않는다.

## 백오피스

기존 `POST /api/admin/notices`, `PUT /api/admin/notices/{id}` 에 선택 필드 `sendPush`(기본 `false`)가 생겼다.
응답에는 `pushSentAt`(푸시를 보낸 시각, 없으면 `null`)이 추가된다.

| 동작 | 소식함 | 푸시 |
|---|---|---|
| 게시 | 그때 가입돼 있는 모든 회원에게 안 읽음으로 추가 | `sendPush: true` 일 때만 |
| 게시 중 제목 수정 | 제목만 바뀐다. 읽음은 그대로 | 없음 |
| 내리기(`published: false`)·삭제 | 사라진다 | 이미 간 푸시는 회수할 수 없다 |
| 다시 게시 | 모두에게 안 읽음으로 새로 추가 | 보낸 적이 있으면 `sendPush: true` 여도 안 나간다 |

- **푸시는 임시저장한 공지를 `PUT` 으로 게시할 때만 보낼 수 있다.** `POST` 에 `published: true` 와 `sendPush: true` 를 함께 보내면 400 이다.
  더블 클릭이 서로 다른 공지 두 개를 만들어 푸시가 두 번 나가는 것을 막기 위해서다.
- 이미 게시 중인 공지에 `sendPush: true` 를 보내면 무시한다.
- `slug` 가 있는 전용 페이지(광고 안내 등)는 소식함에도 푸시에도 나가지 않는다.
- 이 기능을 배포하기 전에 게시된 공지는 소식함에 넣지 않는다.
