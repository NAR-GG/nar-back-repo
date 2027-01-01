# 모바일 전체 푸시 설정 API — 전체 푸시 끄기·알림 일시 정지

작성일: 2027-01-01 · 대상: `/api/mobile/me/push-settings`

회원 단위 설정이다(기기 단위 아님). 꺼졌거나 정지 중이면 FCM 푸시만 건너뛰고 **알림함에는 그대로 쌓인다.**
건너뛴 알림은 다시 켜도 뒤늦게 발송되지 않는다. 기존 `/api/mobile/me/quiet-hours` 는 바뀌지 않았고 서로 독립이다.
셋(전체 끄기·일시 정지·방해 금지 시간) 중 하나라도 해당하면 푸시가 나가지 않는다.

## 엔드포인트

전부 `Authorization: Bearer <accessToken>` 이 필요하고, 성공하면 200 과 같은 모양의 응답을 준다.

| 메서드 | 경로 | 본문 | 동작 |
|---|---|---|---|
| GET | `/api/mobile/me/push-settings` | 없음 | 조회 |
| PUT | `/api/mobile/me/push-settings` | `{"pushEnabled": false}` | 전체 푸시 켜기/끄기. 일시 정지는 건드리지 않는다 |
| PUT | `/api/mobile/me/push-settings/pause` | `{"minutes": 60}` | 지금부터 `minutes` 분 정지. 이미 정지 중이면 지금부터 다시 센다 |
| DELETE | `/api/mobile/me/push-settings/pause` | 없음 | 정지 해제. 정지 중이 아니어도 200 |

### 요청 필드

| 필드 | 타입 | 필수 | 범위 |
|---|---|---|---|
| `pushEnabled` | boolean | 예 | |
| `minutes` | int | 예 | 1 ~ 10080(7일) |

시안의 선택지가 바뀌어도 서버는 그대로다. "내일 아침까지" 같은 선택지는 앱이 남은 분으로 바꿔 보낸다.
종료 시각은 기기 시계 오차를 피하려고 서버가 계산한다.

### 응답

| 필드 | 타입 | 설명 |
|---|---|---|
| `pushEnabled` | boolean | 전체 푸시. 기본 `true` |
| `pausedUntil` | string \| null | 정지 종료 시각(ISO 8601, `+09:00`). 정지 중이 아니면 `null` |

```
PUT /api/mobile/me/push-settings/pause
{ "minutes": 60 }
→ 200 { "pushEnabled": true, "pausedUntil": "2027-01-01T13:00:00+09:00" }

DELETE /api/mobile/me/push-settings/pause
→ 200 { "pushEnabled": true, "pausedUntil": null }
```

`pausedUntil` 이 지나면 별도 호출 없이 풀리고, 이후 조회는 `null` 을 준다.
화면을 켜 둔 채 만료되면 앱이 `pausedUntil` 로 직접 표시를 바꾼다.
`pushEnabled: false` 인 동안에도 정지 값은 따로 남는다 — 다시 켰을 때 정지 시간이 남아 있으면 계속 정지다.

## 오류

| 상태 | 상황 | 본문 |
|---|---|---|
| 400 | 필드 누락, `minutes` 범위 밖, JSON 형식 오류 | Spring ProblemDetail(`status`, `title`, `detail`) |
| 401 | 토큰 없음·만료 | 없음 |
| 404 | 탈퇴 등으로 회원이 없음 | Spring ProblemDetail |

기존 `ErrorResponse` 의 `code` 필드가 없으므로 상태 코드로 분기한다.

## 적용 범위

| 경로 | 판정 적용 |
|---|---|
| 솔랭 시작·종료 | 예 |
| 경기(세트 시작·종료, 라이브 이벤트, 팀·경기 구독) | 예 |
| 커뮤니티 댓글·답글 | 예 |
| 커뮤니티 추천 | 예 |
| iOS Live Activity(APNs 잠금화면 카드) | **아니오** — 방해 금지 시간과 같은 기존 동작 |
