#!/bin/bash
# seed-today.sh로 바꾼 published_at을 원래대로 되돌린다.
# 프로젝트 맨 위 폴더에서 실행할 것 (.env.local을 읽음)
set -e

DB_PW=$(grep '^LOCAL_DB_PASSWORD=' .env.local | cut -d= -f2- | tr -d '\r"'"'")

docker exec -i toosung-mysql mysql -utoosung_user -p"$DB_PW" toosung_local <<'SQL'
UPDATE news n
JOIN perf_news_backup b ON b.news_id = n.id
SET n.published_at = b.published_at;
SELECT COUNT(*) AS restored FROM perf_news_backup;
SQL