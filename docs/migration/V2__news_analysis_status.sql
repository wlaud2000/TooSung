-- 뉴스 분석 처리 상태 추가 (무한 재시도 + 중복 분석 방지)
ALTER TABLE news
    ADD COLUMN analysis_status VARCHAR(20) NOT NULL DEFAULT 'PENDING',
    ADD COLUMN retry_count     INT         NOT NULL DEFAULT 0,
    ADD COLUMN last_error      VARCHAR(500) NULL;

-- 이미 분석된 뉴스는 DONE
UPDATE news n
SET n.analysis_status = 'DONE'
WHERE EXISTS (SELECT 1 FROM news_analysis na WHERE na.news_id = n.id);

-- "PENDING인 뉴스를 id 역순으로" 조회용
CREATE INDEX idx_news_analysis_status_id ON news (analysis_status, id);