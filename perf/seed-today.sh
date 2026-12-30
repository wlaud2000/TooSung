#!/bin/bash
# OSIV 측정용: 종목 357, 401, 953의 관련 뉴스 20건씩을 '최근 90분 이내'로 바꾼다.
# 원래 published_at은 perf_news_backup 테이블에 한 번만 저장한다 (다시 돌려도 백업은 안 덮어씀).
# 되돌리기: perf/restore-today.sh
# 프로젝트 맨 위 폴더에서 실행할 것 (.env.local을 읽음)
set -e

DB_PW=$(grep '^LOCAL_DB_PASSWORD=' .env.local | cut -d= -f2- | tr -d '\r"'"'")
BASE=$(date '+%Y-%m-%d %H:%M:%S')   # 맥 시간(KST) 기준. MySQL 컨테이너가 UTC여도 어긋나지 않게
echo "기준 시각: $BASE"

docker exec -i toosung-mysql mysql -utoosung_user -p"$DB_PW" toosung_local <<SQL
CREATE TABLE IF NOT EXISTS perf_news_backup (
  news_id BIGINT PRIMARY KEY,
  published_at DATETIME(6)
);

INSERT IGNORE INTO perf_news_backup (news_id, published_at)
SELECT n.id, n.published_at
FROM news n
WHERE n.id IN (
  SELECT news_id FROM (
    SELECT ns.news_id,
           ROW_NUMBER() OVER (PARTITION BY ns.stock_id ORDER BY n2.published_at DESC) AS rn
    FROM news_stock ns
    JOIN news_analysis na ON na.news_id = ns.news_id
    JOIN news n2 ON n2.id = ns.news_id
    WHERE ns.stock_id IN (357, 401, 953) AND na.is_relevant = 1
  ) t
  WHERE rn <= 20
);

UPDATE news n
JOIN perf_news_backup b ON b.news_id = n.id
SET n.published_at = TIMESTAMP('$BASE') - INTERVAL FLOOR(RAND() * 90) MINUTE;

SELECT ns.stock_id, COUNT(*) AS recent_news
FROM news_stock ns
JOIN news n ON n.id = ns.news_id
JOIN news_analysis na ON na.news_id = n.id
WHERE ns.stock_id IN (357, 401, 953)
  AND na.is_relevant = 1
  AND n.published_at >= TIMESTAMP('$BASE') - INTERVAL 2 HOUR
GROUP BY ns.stock_id;
SQL