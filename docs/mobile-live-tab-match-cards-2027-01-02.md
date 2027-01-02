# 홈 라이브 탭 API — 응원 팀 경기 카드·알림 신청한 경기

작성일: 2027-01-02 · 대상: 와딩 V2 홈 "라이브" 탭

새 엔드포인트는 1개다. 나머지는 기존 경기 조회 응답에 필드 3개를 더한 것이라 기존 앱·웹은 그대로 동작한다.
승부예측(투표·비율·참여자 수)과 스포일러 방지는 이 문서의 범위가 아니다.

## 화면별 호출

| 화면 | 호출 |
|---|---|
| 오늘의 응원 팀 경기 | `GET /api/mobile/schedules?date=<오늘>&league=ALL&teamId=<응원 팀 id>` |
| 오늘 경기가 없을 때의 다음 경기 | `GET /api/mobile/matches?league=ALL&teamId=<응원 팀 id>&from=<오늘>&size=1` |
| 설정 창의 "알림 신청한 경기 N건"과 그 목록 | `GET /api/mobile/me/match-subscriptions/matches` (신규) |
| 벨 켜기 | `POST /api/mobile/me/match-subscriptions` 본문 `{"matchId": "..."}` → 204 |
| 벨 끄기·목록에서 해제 | `DELETE /api/mobile/me/match-subscriptions/{matchId}` → 204 (이미 없어도 204) |

- `league` 를 생략하면 `LCK` 만 나온다. 응원 팀의 국제전까지 보이려면 `league=ALL` 을 보낸다.
- 다음 경기 호출은 첫 호출의 `matches` 가 빈 배열일 때만 한다. 응답의 `matches[0]` 이 다음 경기이고, 빈 배열이면 잡힌 일정이 없다.
- 한국 밖에서는 모든 조회에 같은 `utcOffset`(분)을 보낸다. 생략하면 540(KST)이다.

## 경기 항목에 추가된 필드

`/api/mobile/schedules`, `/api/mobile/matches`, `/api/mobile/matches/{matchId}`, 신규 목록의 경기 항목에 공통으로 들어간다.

| 필드 | 타입 | 설명 |
|---|---|---|
| `setWinnerTeamCodes` | (string \| null)[] | 끝난 세트의 승리 팀 코드. 첫 원소가 1세트이고 길이는 끝난 세트 수다. 승자를 모르는 세트는 `null`. 끝난 세트가 없으면 `[]` |
| `liveSet` | object \| null | 지금 진행 중인 세트. 경기 전·종료 후에는 `null`. 세트 사이에는 끝난 세트의 **스코어가 반영된 뒤에** `null` 이 된다(아래 "경과 시간 주의점") |
| `liveSet.setNumber` | int | 세트 번호(1부터) |
| `liveSet.gameId` | string | `/api/mobile/live/games/{gameId}/*` 에 쓰는 id |
| `liveSet.elapsedSeconds` | int | 세트 경과 시간(초), 근사값 |
| `subscribed` | boolean \| null | 로그인 회원이 이 **경기**를 알림 신청했는지. 비로그인이면 `null` |

`subscribed` 를 받으려면 경기 조회에도 `Authorization: Bearer <accessToken>` 을 보낸다.
경기 조회는 토큰이 없거나 **만료돼도 401 이 아니라 200 이고 `subscribed` 가 `null`** 이다.
로그인 상태인데 `null` 이면 토큰을 갱신하고 다시 부른다.

### 응답 예시 (경기 중)

```json
{
  "date": "2027-01-02",
  "league": "ALL",
  "teamId": 3,
  "matches": [
    {
      "matchId": "115548668059523724",
      "date": "2027-01-02",
      "scheduledTime": "17:00",
      "matchStatus": "inProgress",
      "matchTitle": "플레이-인 | GEN vs HLE",
      "leagueName": "LCK",
      "blueTeam": { "teamName": "Gen.G", "teamCode": "GEN", "teamImageUrl": "https://...", "score": 2 },
      "redTeam": { "teamName": "Hanwha Life Esports", "teamCode": "HLE", "teamImageUrl": "https://...", "score": 1 },
      "liveStreamUrl": "https://...",
      "streamLinks": [],
      "bestOf": 5,
      "games": [],
      "setWinnerTeamCodes": ["GEN", "GEN", "HLE"],
      "liveSet": { "setNumber": 4, "gameId": "115548668059523728", "elapsedSeconds": 2008 },
      "subscribed": true
    }
  ]
}
```

## 알림 신청한 경기 목록

`GET /api/mobile/me/match-subscriptions/matches` · 로그인 필요 · 선택 파라미터 `utcOffset`

```json
{ "count": 2, "matches": [ { "matchId": "...", "subscribed": true, "...": "위 경기 항목과 같다" } ] }
```

- `count` 는 `matches` 의 길이다. 설정 창의 건수와 목록 화면이 같은 응답을 쓴다. 페이징은 없다.
- 시작이 이른 순이고, 일정이 정해지지 않은 경기는 맨 뒤다.
- **끝난 경기는 빠진다.** 신청 기록은 경기가 끝나도 서버에 남지만 더 받을 알림이 없다.
  시작 시각이 24시간 넘게 지난 경기도 뺀다(업스트림이 끝난 경기를 예정 상태로 방치하는 경우가 있다).
- **팀 구독으로 알림을 받는 경기는 빠진다.** 팀 구독은 `/api/mobile/me/notification-subscriptions` 의 별도 설정이고,
  경기 단위 해제 API 로는 끌 수 없다.
- 기존 `GET /api/mobile/me/match-subscriptions` (matchId 문자열 배열, 끝난 경기 포함)는 바뀌지 않았다.
  건수를 이 배열의 길이로 세면 끝난 경기까지 세게 된다.

## 화면 요소와 필드

| 화면 요소 | 필드 |
|---|---|
| 시각 `17:00` | `scheduledTime` |
| `LCK 플레이-인` | `leagueName` + `matchTitle` 을 `" \| "` 로 나눈 앞부분(구분자가 없으면 단계 이름 없음) |
| 팀 이름·코드·로고 | `blueTeam` / `redTeam` 의 `teamName`, `teamCode`, `teamImageUrl` |
| 점수 `2 : 1` | `blueTeam.score`, `redTeam.score` (`matchStatus` 가 `unstarted` 면 `- : -`) |
| `LIVE 3-SET 33:28` | `matchStatus == "inProgress"` 이면 LIVE, `liveSet.setNumber`, `liveSet.elapsedSeconds` |
| 점의 개수 | `bestOf` (`null` 이면 점을 그리지 않는다) |
| 점의 색 | 아래 표 |
| 벨 | `subscribed` |
| 앞으로 남은 경기 / 지난 경기 | `matchStatus` 가 `unstarted` / `completed` |
| 경기 끝 삼각 화살표 | `matchStatus == "completed"` 이고 `score` 가 큰 쪽 |
| `다음 경기 · 12월 27일(일) 17:00 GEN vs T1` | 다음 경기 호출의 `date`, `scheduledTime`, 양 팀 `teamCode` |
| `알림 신청한 경기 2건` | 알림 신청 목록의 `count` |

`n` 번째 점(1부터)은 위에서부터 처음 맞는 줄로 정한다.

| 조건 | 점 |
|---|---|
| `setWinnerTeamCodes[n-1]` 이 `blueTeam.teamCode` / `redTeam.teamCode` | 블루 승 / 레드 승 |
| `n <= setWinnerTeamCodes.length` 이고 값이 `null` | 끝났지만 승자 미상(중립 색) |
| `n < liveSet.setNumber` 인데 `setWinnerTeamCodes[n-1]` 이 없음 | 끝났지만 승자 미상(중립 색). 스코어 반영이 늦은 경우다. 예정으로 그리지 않는다 |
| `n == liveSet.setNumber` | 진행 중 |
| `matchStatus == "completed"` | 경기 없음 |
| 그 외 | 예정 |

블루·레드는 대진표의 좌우 팀 기준이다. 세트마다 바뀌는 실제 진영이 아니다.

`setWinnerTeamCodes` 와 경기 상세의 `GET /api/mobile/matches/{matchId}/games` 는 같은 세트에 다른 값을 줄 수 있다.
`/games` 는 나중에 적재되는 경기 기록까지 보고 승자를 정하지만, 경기 항목은 스코어가 바뀔 때 적어 둔 값만 본다.
그래서 그 값이 없거나 미상인 세트는 카드에서 `null` 이어도 `/games` 의 `winnerTeamCode` 에는 승자가 나올 수 있다.

## 경과 시간 주의점

- 서버가 처음 받은 프레임부터 마지막으로 받은 프레임까지의 시간이라 인게임 시계와 정확히 같지 않다. 일시 정지한 시간도 포함된다.
  수집이 세트 도중에 시작됐으면 실제보다 짧다.
- 응답을 받은 시점부터 앱이 1초씩 더해 그리고, 다시 조회할 때 서버 값으로 맞춘다.
- **세트가 끝나도 `liveSet` 이 바로 사라지지 않는다.** 끝난 세트인지는 스코어로 판단하므로, 스코어가 반영되기 전에는
  마지막 프레임 이후 최대 3분쯤 끝난 세트가 그대로 내려온다. 이때 앱이 1초씩 더하면 끝난 세트의 시계가 계속 간다.
  다시 조회한 `elapsedSeconds` 가 그대로면 세트가 끝났거나 멈춘 것이므로 더하기를 멈추고 서버 값을 그대로 보여 준다.
- 프레임이 3분 넘게 끊기면(긴 일시 정지 등) `liveSet` 이 `null` 이 된다. 이때는 세트·시간 없이 `LIVE` 만 표시한다.

## 오류

| 상태 | 상황 |
|---|---|
| 400 | `utcOffset` 범위(-720~840) 밖, 모르는 `league`, 날짜 형식 오류 |
| 401 | `/api/mobile/me/match-subscriptions/**` 에 토큰이 없거나 만료 |
| 404 | 없는 `teamId` 로 조회, 없는 `matchId` 를 조회하거나 알림 신청 |
