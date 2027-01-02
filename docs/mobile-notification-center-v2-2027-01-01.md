# 모바일 알림 센터(소식함) V2 API

작성일: 2027-01-01 · 대상: `/api/mobile/me/notifications`

알림 목록을 서버에서 거르고 커서로 이어 받게 한다. 지금까지는 웹이 50개씩 받아 클라이언트에서 걸러서,
맞는 알림이 적으면 끝 페이지까지 계속 불렀다.

모든 엔드포인트는 `Authorization: Bearer <accessToken>` 이 필요하다.
새 파라미터를 보내지 않는 기존 요청(스토어 1.0.42)은 결과와 기존 응답 필드가 그대로다. 응답에 `nextCursor: null` 만 추가된다.

> **배포 순서**: 백엔드가 먼저 나가야 한다. 이전 서버는 `DELETE ?group=` 의 `group` 을 무시하므로
> 프론트가 먼저 나가면 묶음만 지우려던 요청이 **커뮤니티 알림까지 전부 삭제**한다.

## 묶음(`group`)

| 값 | 포함하는 `type` | 용도 |
|---|---|---|
| `SUBSCRIPTION` | 아래 `SOLO` + `MATCH` | '알림' 탭 전체(커뮤니티 제외) |
| `SOLO` | `PLAYER_SOLO_RANK_STARTED` | 솔랭 |
| `MATCH` | `SET_START`, `SET_END`, `LIVE_EVENT` | 경기 |
| `COMMUNITY` | `COMMUNITY_COMMENT`, `COMMUNITY_REPLY`, `COMMUNITY_LIKE`, `COMMUNITY_REPORT_RESULT`, `COMMUNITY_RESTRICTION` | 커뮤니티(기존) |
| `ACTIVITY` | 위 `COMMUNITY` + `COMMUNITY_SCRAP` | '활동' 탭 전체(스크랩 포함) |

## '활동' 탭과 스크랩 기록 (2027-01-03 추가)

내가 커뮤니티 글을 스크랩하면 **나에게** 기록이 한 건 남는다. 글쓴이에게는 아무것도 가지 않고 푸시도 없다.

| 칩 | 목록 요청 |
|---|---|
| 전체 | `group=ACTIVITY` |
| 댓글 / 추천 / 답글 | `type=COMMUNITY_COMMENT` / `type=COMMUNITY_LIKE` / `type=COMMUNITY_REPLY` |
| 스크랩 | `type=COMMUNITY_SCRAP` |

```json
{
  "id": 90301,
  "type": "COMMUNITY_SCRAP",
  "title": "[티원 우승 가자] 글을 스크랩했습니다.",
  "body": null,
  "data": { "type": "COMMUNITY_SCRAP", "postId": "1234" },
  "read": true,
  "createdAt": "2027-01-03T12:00:00"
}
```

- **`group=COMMUNITY` 와 조건 없는 목록에는 스크랩이 나오지 않는다.** 이 종류를 모르는 1.0.42 앱과 이전 웹이 쓰는 요청이라 뺐다.
  '활동' 탭은 목록·모두 읽음·전체 삭제 모두 `group=ACTIVITY` 로 보낸다.
- 탭하면 다른 커뮤니티 알림처럼 `data.postId` 의 글로 이동한다. 그 사이 글이 삭제됐으면 기록은 남아 있고 글 상세가 404 다.
- `body` 는 항상 `null` 이다. 문장 전체가 `title` 에 있고 `Accept-Language` 에 따라 한국어·영어·베트남어로 온다.
- 처음부터 `read: true` 라 `unreadCount` 에 세지 않고 `unreadOnly=true` 에도 나오지 않는다.
- 스크랩을 해제하면 기록도 사라지고, 다시 스크랩하면 새 시각으로 하나만 생긴다. 기록을 지워도 스크랩은 유지된다.
- 내가 차단한 작성자의 글은 스크랩은 되지만 기록은 남지 않는다. 기록은 다른 커뮤니티 알림처럼 30일 뒤 지워진다(스크랩은 유지).
- 이 기능을 배포하기 전에 스크랩한 글은 기록이 없다.
- 조건 없는 `DELETE` 는 기존처럼 전체가 대상이라 스크랩 기록도 지운다.
- 백엔드가 먼저 나가야 한다. 이전 서버는 `ACTIVITY` 와 `COMMUNITY_SCRAP` 을 몰라 400 을 준다.

## 1. 목록 `GET /api/mobile/me/notifications`

| 파라미터 | 타입 | 기본값 | 설명 |
|---|---|---|---|
| `type` | enum, 여러 개 | 없음 | `type=SET_START,SET_END` 또는 `type=SET_START&type=SET_END`. 여러 값은 OR |
| `group` | enum 1개 | 없음 | 위 묶음. `type` 과 함께 보내면 **`type` 만 적용**된다(기존 동작) |
| `playerId` | 숫자, 여러 개 | 없음 | `data.playerId` 와 비교한다. `playerId=383,12` 또는 반복. 여러 값은 OR |
| `unreadOnly` | boolean | `false` | `true` 면 안 읽은 알림만 |
| `cursor` | string | 없음 | 있으면 커서 방식. 첫 요청은 `first`, 이후는 직전 응답의 `nextCursor` |
| `page` | int | `0` | page 방식에서만 쓴다. `cursor` 가 있으면 무시 |
| `size` | int | `20` | 1~100. 범위를 벗어나면 가까운 값으로 맞춘다 |

- **조합은 AND** 다: (`type` 또는 `group`) AND `playerId` AND `unreadOnly`.
- `playerId` 는 솔랭 알림에만 있다. `type=SET_END&playerId=383` 이나 `group=MATCH&playerId=383` 은 항상 빈 목록이다.
  PR 509 의 현재 화면은 타입 칩과 선수 칩을 **OR** 로 합치므로(`matchesFilter`), '전체'에서 두 칩을 함께 고르는 UI 를
  유지하면 이 API 한 번으로 표현할 수 없다.
- 빈 값(`type=`, `group=`, `playerId=`, `unreadOnly=`)은 **필터 없음**이다. `type`·`group` 의 기존 동작이라 유지했고 새 필터도
  맞췄다. 1.0.42 앱과 현재 웹은 값이 없으면 파라미터를 아예 보내지 않는다. 삭제·읽음의 빈 `group` 은 400 이다(3번).
- 정렬은 `createdAt` 내림차순, 같으면 `id` 내림차순이다.
- `unreadCount` 는 `type` 없이 `group` 만 보내면 그 묶음 기준, 그 외에는 회원 전체 기준이다(기존 규칙).
  `playerId`·`unreadOnly` 는 `unreadCount` 를 바꾸지 않는다.

### 커서 방식

1. 첫 요청은 `cursor=first`. `cursor` 를 아예 안 보내면 기존 page 방식이다.
2. `nextCursor` 가 있으면 **같은 필터로** `cursor=<nextCursor>` 를 보낸다. 값은 해석하지 말고 그대로 쓴다.
3. `nextCursor` 가 `null` 이면 끝이다.
4. 필터를 바꾸거나 새로고침하면 `cursor=first` 부터 다시 시작한다.

전체 수를 세지 않으므로 `page`·`totalElements`·`totalPages` 는 `null` 이다.
커서는 마지막으로 받은 알림의 위치라서, 읽는 중에 새 알림이 오거나 받은 알림을 지워도 나머지가 밀리거나 겹치지 않는다.
새로 온 알림은 `cursor=first` 로 다시 받을 때 보인다. 빈 문자열(`cursor=`)은 400 이다.

```
GET /api/mobile/me/notifications?group=SUBSCRIPTION&unreadOnly=true&cursor=first&size=2
```
```json
{
  "notifications": [
    {
      "id": 90213,
      "type": "PLAYER_SOLO_RANK_STARTED",
      "title": "Faker 선수가 솔랭을 시작했어요",
      "body": "아리로 솔로 랭크 플레이 중",
      "data": { "type": "PLAYER_SOLO_RANK_STARTED", "playerId": "383", "playerName": "Faker" },
      "read": false,
      "createdAt": "2027-01-01T12:00:00"
    },
    {
      "id": 90188,
      "type": "SET_END",
      "title": "T1 2세트 종료",
      "body": "T1 vs GEN · 2세트 종료",
      "data": { "type": "SET_END", "matchId": "115548147900750245" },
      "read": false,
      "createdAt": "2027-01-01T11:40:00"
    }
  ],
  "unreadCount": 37,
  "page": null,
  "size": 2,
  "totalElements": null,
  "totalPages": null,
  "nextCursor": "MjAyNy0wMS0wMVQxMTo0MHw5MDE4OA"
}
```

다음 페이지:

```
GET /api/mobile/me/notifications?group=SUBSCRIPTION&unreadOnly=true&cursor=MjAyNy0wMS0wMVQxMTo0MHw5MDE4OA&size=2
```

### page 방식(기존)

`GET /api/mobile/me/notifications?type=SET_END&page=0&size=50`

```json
{ "notifications": [], "unreadCount": 37, "page": 0, "size": 50, "totalElements": 0, "totalPages": 0, "nextCursor": null }
```

새 필터도 쓸 수 있다. `nextCursor` 는 항상 `null` 이며 끝이라는 뜻이 아니다 — `totalPages` 로 판단한다.

## 2. 선택 삭제 `POST /api/mobile/me/notifications/delete`

```json
{ "ids": [90213, 90188] }
```

- 응답 `200`, 본문은 실제 삭제 건수(숫자 하나): `2`
- `ids` 는 1~100개. 더 많으면 나눠 보내거나, 묶음 전체라면 3번을 쓴다.
- 이미 없는 ID 와 다른 회원의 ID 는 무시하고 건수에서 뺀다. 그래서 건수가 보낸 개수보다 적어도 오류가 아니다.

## 3. 모두 읽음·전체 삭제

| 요청 | 동작 | 응답 |
|---|---|---|
| `POST /api/mobile/me/notifications/read?group=SUBSCRIPTION` | 그 묶음만 읽음 처리 | `200`, 처리 건수 |
| `DELETE /api/mobile/me/notifications?group=SUBSCRIPTION` | 그 묶음만 삭제 | `200`, 삭제 건수 |

`group` 을 아예 보내지 않으면 기존처럼 **커뮤니티를 포함한 전체**가 대상이다. '알림' 탭에서는 `group=SUBSCRIPTION` 을 꼭 보낸다.
`group=` 처럼 파라미터는 있는데 값이 비었으면 아무것도 처리하지 않고 400 이다.
단건 읽음(`POST /{id}/read`)과 단건 삭제(`DELETE /{id}`)는 바뀌지 않았다.

## 오류

| 상태 | 경우 |
|---|---|
| `400` | 모르는 `type`·`group`, 숫자가 아닌 `playerId`, 잘못되거나 빈 `cursor`, 모두 읽음·전체 삭제의 빈 `group`, `ids` 가 없음·빈 배열·`null` 포함·100개 초과 |
| `401` | 토큰 없음·만료, 탈퇴한 회원 |

클라이언트는 상태 코드로만 분기한다. 400 본문 형식은 원인에 따라 다르다.

## 인덱스

새 인덱스는 추가하지 않았다(V106 미사용). MySQL 8.0.39 에 72만 행, 최다 회원 2,432건을 넣고 `EXPLAIN ANALYZE` 로 확인했다.
시간은 로컬 컨테이너(버퍼풀 128MB) 1회 측정값이며 prod 수치가 아니다.

| 조회 | 사용 인덱스 | 읽은 행 | 시간 |
|---|---|---|---|
| 커서 | `(member_id, created_at)` 역방향 범위 스캔 | 51 | 2.7ms |
| `SUBSCRIPTION` + 커서 | 같음 | 53 | 0.6ms |
| `SOLO` | `(member_id, type)` + 정렬 | 192 | 17.5ms |
| `SOLO` + `playerId` | 같음 | 192 | 1.4ms |
| `unreadOnly` | `(member_id, read_at)` + 정렬 | 422 | 3.3ms |
| `SUBSCRIPTION` 미읽음 수 | `(member_id, read_at)` | 422 | 1.3ms |

`playerId` 만 걸면 회원의 전체 행(2,432건, 421ms)을 읽었다. 그래서 서버가 솔랭 타입 조건을 함께 걸어
`(member_id, type)` 인덱스로 솔랭 행만 읽게 했다.
