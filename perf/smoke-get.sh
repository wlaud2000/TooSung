#!/bin/bash
# OSIV를 끈 뒤 GET API를 한 번씩 불러서 응답 코드와 LazyInitializationException을 확인한다.
# 앱(TooSung perf)이 떠 있어야 하고, 프로젝트 맨 위 폴더에서 실행한다.
set -e

DB_PW=$(grep '^LOCAL_DB_PASSWORD=' .env.local | cut -d= -f2- | tr -d '\r"'"'")
q() { docker exec -i toosung-mysql mysql -N -utoosung_user -p"$DB_PW" toosung_local -e "$1" 2>/dev/null; }

NEWS_ID=$(q "SELECT news_id FROM news_analysis WHERE is_relevant = 1 ORDER BY id DESC LIMIT 1")
DISC_ID=$(q "SELECT disclosure_id FROM disclosure_analysis ORDER BY id DESC LIMIT 1")
STOCK_ID=357
echo "사용할 ID: news=$NEWS_ID, disclosure=$DISC_ID, stock=$STOCK_ID"

BEFORE=$(grep -c 'LazyInitializationException' /tmp/app-osiv.log || true)

curl -s -c /tmp/perf-cookie.txt -H 'Content-Type: application/json' \
  -d '{"email":"perf06@test.com","password":"perf12345!"}' \
  localhost:8080/api/v1/auth/login -o /dev/null -w "로그인: %{http_code}\n"

echo "----------------------------------------------"
for p in \
  "/api/v1/briefing/today" \
  "/api/v1/briefing/today/sources" \
  "/api/v1/disclosures/$DISC_ID" \
  "/api/v1/disclosures?stockId=$STOCK_ID" \
  "/api/v1/feed" \
  "/api/v1/members/me" \
  "/api/v1/news/$NEWS_ID" \
  "/api/v1/news?stockId=$STOCK_ID" \
  "/api/news/realestate?region=%EA%B4%91%EB%AA%85%EC%8B%9C%ED%9D%A5%EC%8B%A0%EB%8F%84%EC%8B%9C" \
  "/api/v1/stocks/search?keyword=Apple" \
  "/api/v1/watchlist" \
  "/api/v1/watchlist/status?stockId=$STOCK_ID" \
  "/api/v1/watchlist/sector-analysis"
do
  code=$(curl -s -b /tmp/perf-cookie.txt -o /tmp/smoke-resp.json -w '%{http_code}' "localhost:8080$p")
  echo "$code  $p  $(head -c 100 /tmp/smoke-resp.json | tr '\n' ' ')"
done
echo "----------------------------------------------"

AFTER=$(grep -c 'LazyInitializationException' /tmp/app-osiv.log || true)
echo "이번에 새로 생긴 LazyInitializationException: $((AFTER - BEFORE))건"