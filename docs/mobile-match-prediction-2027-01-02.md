# 승부예측 API

작성일: 2027-01-02 · 대상: 와딩 V2 홈 "라이브" 탭의 경기 카드

투표 API 1개가 새로 생겼고, 기존 경기 항목에 `prediction` 필드가 추가됐다. 기존 필드와 파라미터는 그대로다.
배포 순서: PR #627(스포일러 방지, V107)이 먼저 머지·배포된 뒤 이 기능(PR #628, V108)이 나간다.
경기 카드의 나머지 필드는 `mobile-live-tab-match-cards-2027-01-02.md` 를 본다.

## 규칙

- 로그인한 회원만, 경기마다 한 표. 마감 전에는 선택을 바꿀 수 있다. 투표 취소는 없다.
- 경기가 시작되면 마감된다. 판정은 서버가 하므로 앱은 시각을 계산하지 말고 `status` 만 본다.
- 비율은 투표한 회원에게만 보이고, 마감 뒤에는 비로그인을 포함해 모두에게 보인다.

## 조회: 경기 항목의 `prediction`

아래 응답의 모든 경기 항목에 들어 있다. 별도 조회 API 는 없다.

- `GET /api/mobile/schedules`
- `GET /api/mobile/matches`
- `GET /api/mobile/matches/{matchId}`
- `GET /api/mobile/me/match-subscriptions/matches`

```json
"prediction": {
  "status": "OPEN",
  "myTeamCode": "GEN",
  "participantCount": 2841,
  "bluePercent": 87.5,
  "redPercent": 12.5
}
```

| 필드 | 타입 | 설명 |
|---|---|---|
| `status` | string | `OPEN` 투표·변경 가능 / `CLOSED` 마감 / `UNDECIDED` 대진 미정이라 아직 투표 불가 |
| `myTeamCode` | string \| null | 내가 고른 팀. `blueTeam.teamCode` 또는 `redTeam.teamCode` 와 같은 문자열. 미투표·비로그인이면 `null` |
| `participantCount` | int | 참여자 수. 투표 여부와 무관하게 항상 준다 |
| `bluePercent` | number \| null | `blueTeam` 득표율(%, 소수 첫째 자리) |
| `redPercent` | number \| null | `redTeam` 득표율. 두 값을 더하면 항상 100 이다 |

- 두 비율은 함께 `null` 이거나 함께 값이 있다. `null` 인 경우는 마감 전 미투표·비로그인, 그리고 참여자 0명이다.
- `myTeamCode` 를 받으려면 조회에도 `Authorization: Bearer <accessToken>` 을 보낸다.
  토큰이 만료돼도 401 이 아니라 **200 이고 비로그인으로 처리된다**. 로그인 상태인데 `subscribed` 가 `null` 이면 토큰을 갱신하고 다시 부른다.

## 투표·변경

`PUT /api/mobile/matches/{matchId}/prediction` · 로그인 필요

```json
{ "teamCode": "GEN" }
```

- 첫 투표와 변경이 같은 호출이다. 같은 값을 다시 보내도 안전하다.
- `teamCode` 는 경기 항목의 `blueTeam.teamCode`(Blue win) 또는 `redTeam.teamCode`(Red win)를 그대로 보낸다.
- 200 응답 본문은 위의 `prediction` 객체다. 방금 투표했으므로 비율이 채워져 있어 카드를 바로 갱신할 수 있다.

| 상태 | `code` | 상황 | 앱 처리 |
|---|---|---|---|
| 400 | | `teamCode` 가 없거나 빈 문자열 | |
| 401 | | 토큰이 없거나 만료 | 토큰 갱신 또는 로그인 |
| 404 | `DATA_NOT_FOUND` | 없는 경기, 탈퇴한 회원 | |
| 409 | `MATCH_PREDICTION_CLOSED` | 이미 마감 | 경기를 다시 조회해 마감 화면으로 |
| 409 | `MATCH_PREDICTION_UNDECIDED` | 대진 미정 | 경기를 다시 조회 |
| 409 | `MATCH_PREDICTION_TEAM_MISMATCH` | 그사이 팀이 바뀜 | 경기를 다시 조회 |

400·401 응답에는 `code` 가 없을 수 있으니 HTTP 상태로 구분한다.

## 화면 상태

| 화면 | 조건 |
|---|---|
| 미참여 + Blue win / Red win 버튼 | `status == "OPEN"`, `myTeamCode == null` |
| 버튼 선택 중 | 앱 안의 상태. 서버는 모른다 |
| 투표 완료 + 막대 + 내 선택 + 변경 | `status == "OPEN"`, `myTeamCode != null` |
| 투표 마감 + `2,841명 참여` | `status == "CLOSED"`, `matchStatus != "completed"` |
| 투표 종료 | `status == "CLOSED"`, `matchStatus == "completed"` |
| 내 선택: 미참여 (마감 뒤) | `status == "CLOSED"`, `myTeamCode == null` |
| 투표 UI 숨김 또는 "대진 미정" | `status == "UNDECIDED"` |

마감됐는데 비율이 `null` 이면 참여자가 0명이다. 막대를 그리지 않는다.

## 마감 기준

예정 시각이 아니라 **실제 시작**이 기준이다. 아래 중 하나면 `CLOSED` 다.

1. 경기 상태가 미시작(`unstarted`)이 아니다.
2. 스코어가 0:0 이 아니다.
3. 예정 시각이 6시간 지났다.

| 상황 | 결과 |
|---|---|
| 앞 경기가 길어져 늦게 시작 | 시작할 때까지 투표 가능. `scheduledTime` 이 지나도 `OPEN` 일 수 있다 |
| 예정보다 일찍 시작 | 시작이 감지되면 마감. 예정 5분 전까지는 일부 감지가 막혀 있어 마감이 늦을 수 있다 |
| 일정이 다른 날로 변경 | 표를 유지한 채 새 일정에 맞춰 마감. 마감됐던 경기도 다시 `OPEN` 이 될 수 있다 |
| 취소 | 데이터에 취소 상태가 없다. 예정 시각 6시간 뒤 `CLOSED` 가 된다 |

시작 감지는 서버가 경기 데이터를 받아 온 뒤라 실제 시작보다 조금 늦을 수 있다.

## 대진이 바뀐 경기

표는 "이 대진에서 이 팀이 이긴다"는 뜻이다. 투표 뒤 두 팀 중 하나라도 바뀌면 그 표는 세지 않고,
그 회원은 `myTeamCode: null` 로 돌아가 다시 투표할 수 있다. 비율도 다시 가려진다.
두 팀이 같고 좌우만 바뀌면 표는 그대로 유지된다.

회원이 탈퇴하면 표도 지워지므로, 끝난 경기의 참여자 수와 비율이 조금 달라질 수 있다.
