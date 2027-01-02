# 모바일 스포일러 방지 설정 API

작성일: 2027-01-02 · 대상: `/api/mobile/me/spoiler-settings`

회원 단위 설정이다(기기 단위 아님). 기본은 모두 꺼짐이다.
**푸시와 알림함 문구는 서버가 가리고, 앱 화면과 위젯·Live Activity 는 앱이 가린다.**

## 엔드포인트

`Authorization: Bearer <accessToken>` 이 필요하고, 둘 다 200 과 같은 모양의 응답을 준다.

| 메서드 | 경로 | 본문 |
|---|---|---|
| GET | `/api/mobile/me/spoiler-settings` | 없음 |
| PUT | `/api/mobile/me/spoiler-settings` | 세 항목 모두 필수 |

```
PUT /api/mobile/me/spoiler-settings
{ "inAppResultHidden": true, "pushScoreHidden": true, "widgetScoreHidden": false }
→ 200 { "allHidden": false, "inAppResultHidden": true, "pushScoreHidden": true, "widgetScoreHidden": false }
```

| 필드 | 화면 항목 | 설명 |
|---|---|---|
| `inAppResultHidden` | 앱 내 경기결과 | 앱이 화면을 가린다. 서버는 알림함 문구에서도 결과를 뺀다 |
| `pushScoreHidden` | 푸시 알림 스코어 | 서버가 푸시와 알림함 문구·`data` 에서 결과를 뺀다 |
| `widgetScoreHidden` | 위젯·실시간 현황 | 앱이 가린다. 서버 동작은 아직 바뀌지 않는다 |
| `allHidden` | 모든 스포일러 가리기 | 응답 전용. 셋이 모두 `true` 일 때만 `true` |

- "모든 스포일러 가리기" 토글은 세 항목을 같은 값으로 보낸다. 별도로 저장하지 않으므로 항목과 어긋나지 않는다.
- 토글 하나만 바꿔도 세 값을 모두 보낸다. 토글을 연달아 누르면 앞 요청이 끝난 뒤 다음 요청을 보낸다.

| 상태 | 상황 | 본문 |
|---|---|---|
| 400 | 필드 누락, JSON 형식 오류 | Spring ProblemDetail |
| 401 | 토큰 없음·만료 | 없음 |
| 404 | 탈퇴 등으로 회원이 없음 | Spring ProblemDetail |

## 푸시·알림함 문구

알림 수와 수신 조건은 그대로고 문구와 `data` 만 바뀐다. 영어·베트남어도 같은 규칙이다.

| 알림 | 평소 | 켠 회원 | `data` 에서 빠지는 키 |
|---|---|---|---|
| 세트 시작 | `T1 vs GEN · 2세트 시작` | 같음 | `blueScore`, `redScore` |
| 세트 종료(마지막 세트 포함) | `T1 1 vs 1 GEN · 2세트 종료` | `T1 vs GEN · 2세트 종료` | `blueScore`, `redScore` |
| 용·바론·억제기 | `T1 바론 처치` / `T1 바론 1 vs 0 GEN · 3세트` | `T1 바론 처치` / `T1 vs GEN · 3세트` | 없음 |
| 포탑 | `T1 3번째 포탑 파괴` / `T1 포탑 3 vs 1 GEN · 3세트` | `T1 포탑 파괴` / `T1 vs GEN · 3세트` | 없음 |
| 킬 | `A님이 B님을 처치했습니다` / `T1 5 Kill vs 3 Kill GEN · 3세트` | 제목 같음 / `T1 vs GEN · 3세트` | 없음 |
| 솔랭 종료 | `아리로 승리 · 18/1/11 · 28분` | `아리 경기 종료 · 28분` | `win`, `kda` |
| 솔랭 시작·커뮤니티 | | 같음 | 없음 |

- 알림함은 `pushScoreHidden` 또는 `inAppResultHidden` 이 켜져 있으면 결과를 뺀 문구로 **저장한다.**
  설정을 바꿔도 이미 쌓인 알림은 바뀌지 않는다.
- `data` 의 `setNumber`·`bestOf` 는 남는다. Bo3 의 3세트 시작처럼 세트 번호로 스코어를 짐작할 수 있는 경우는 가리지 않는다.

## 앱이 가려야 하는 곳

경기 API 응답은 바뀌지 않는다. 비회원과 함께 쓰는 공용 응답·캐시라 회원별로 나누지 않는다.
`inAppResultHidden` 이면 앱이 아래 값을 가린다.

| API | 결과가 드러나는 값 |
|---|---|
| `/api/mobile/schedules`, `/api/mobile/matches` | 팀별 `score` |
| `/api/mobile/matches/{id}`, `/api/mobile/matches/{id}/games` | 팀별 `score`, 세트별 `winnerTeamCode`, 세트 개수 |
| `/api/mobile/live/games/*` | 킬·오브젝트 이벤트, 선수 기록·평점 |
| 선수 페이지·솔랭 현황 | 경기별 `win`, 승·패 합계 |

홈 위젯(1.0.42, 현재 앱)은 스코어를 그리지 않아 지금은 가릴 것이 없다. 스코어를 추가할 때 `widgetScoreHidden` 을 따른다.

## Live Activity — 아직 가려지지 않는다

`MatchLiveAttributes.ContentState` 의 `scoreA`·`scoreB` 가 1.0.42 와 현재 앱 모두 필수 `Int` 다.
키를 빼면 디코딩이 실패해 카드가 갱신되지 않고, 0 을 보내면 틀린 스코어(0 : 0)가 보인다. 그래서 서버는 그대로 둔다.

1. **(권장) 앱이 가린다.** 앱이 `widgetScoreHidden` 을 App Group 에 저장하고, 카드가 그 값을 보고 `- : -` 로 그린다.
   서버 변경이 없고 이미 떠 있는 카드에도 다음 갱신부터 적용된다. 다른 기기에서 바꾼 값은 앱을 열어야 반영된다.
2. **서버가 표시를 보낸다.** 앱이 `ContentState` 에 `scoreHidden: Bool?` 을 추가하고 서버가 켠 회원에게 `true` 를 보낸다.
   구버전은 이 키를 모르므로 토큰 등록 때 앱 버전을 받아 지원 버전에만 보내야 한다.

카드의 "경기 종료" 표시와 `winnerTeamCode`(현재 카드는 그리지 않음)도 앱 작업 때 함께 정한다.

## 기존 앱 내 "스포방지" 와의 관계

지금 앱에는 기기에 저장하는 `spoilerPrevention` 이 있고 **기본값이 켜짐**이다(일정 카드만 가린다). 서버 설정의 기본은 꺼짐이다.
V2 가 서버 값만 읽으면 가려져 있던 스코어가 보이게 되므로, 첫 실행 때 기기 값을 `inAppResultHidden` 으로 옮길지 정해야 한다.
