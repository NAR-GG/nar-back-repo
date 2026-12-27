-- 'CBLOL-BRAZIL' 로 저장된 경기를 'CBLOL' 로 합치고 비어 있는 시즌을 채운다.
--
-- 원인: lolesports 가 CBLOL 의 slug 를 'cblol-brazil' 로 준다. 동기화가 slug 를 대문자로만 바꿔 저장해
--       앱이 아는 리그명(CBLOL)과 어긋났다. 코드는 LeagueConstants.fromApiSlug 에서 함께 고친다.
-- 대상: 2026-12-27 기준 156건(UTC 2024-09-07 ~ 2027-02-14). 다른 리그 행은 건드리지 않는다.
--
-- 시즌을 여기서 채우는 이유: 리그명이 어긋난 동안 LeagueSeasonResolver 가 리그 ID 를 못 찾아 비어 있고,
-- 앱은 seasonYear 로 거르므로 이름만 바꾸면 여전히 안 나온다. 동기화는 최근 페이지만 다시 읽어 옛 경기를 못 채운다.
-- 기간은 lolesports getTournamentsForLeague 의 CBLOL 토너먼트 기간이고, 비교는 리졸버와 같이 UTC 날짜로 한다.
--
-- 후방호환: 값만 바꾼다. 롤아웃 중 옛 스케줄러의 동기화가 최근 경기를 'CBLOL-BRAZIL' 로 되돌릴 수 있으나,
-- 새 코드의 다음 동기화가 같은 범위를 다시 'CBLOL' 로 고친다.

UPDATE league_match
SET season_split = CASE
        WHEN match_date >= '2024-05-31' AND match_date < '2024-09-09' THEN 'Split 2'
        WHEN match_date >= '2026-01-17' AND match_date < '2026-03-02' THEN 'Split 1'
        WHEN match_date >= '2026-03-28' AND match_date < '2026-06-08' THEN 'Split 2'
        WHEN match_date >= '2026-07-25' AND match_date < '2026-10-12' THEN 'Split 3'
        WHEN match_date >= '2027-01-23' AND match_date < '2027-03-16' THEN 'Split 1'
    END,
    season_year = YEAR(match_date)
WHERE league_name = 'CBLOL-BRAZIL'
  AND season_year IS NULL
  AND ((match_date >= '2024-05-31' AND match_date < '2024-09-09')
    OR (match_date >= '2026-01-17' AND match_date < '2026-03-02')
    OR (match_date >= '2026-03-28' AND match_date < '2026-06-08')
    OR (match_date >= '2026-07-25' AND match_date < '2026-10-12')
    OR (match_date >= '2027-01-23' AND match_date < '2027-03-16'));

UPDATE league_match
SET league_name = 'CBLOL'
WHERE league_name = 'CBLOL-BRAZIL';
