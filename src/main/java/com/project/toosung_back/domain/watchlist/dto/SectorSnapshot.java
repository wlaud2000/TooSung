package com.project.toosung_back.domain.watchlist.dto;

import com.project.toosung_back.domain.news.enums.Sentiment;

import java.util.List;
import java.util.Map;

/**
 * 섹터 분석에 필요한 DB 데이터를 트랜잭션 안에서 다 읽어 담아 두는 객체.
 * 트랜잭션 밖(AI 호출, 결과 조립)에서는 엔티티 대신 이것만 쓴다.
 * → 트랜잭션 밖에서 지연 로딩으로 커넥션을 다시 잡지 않게 하려는 것.
 */
public record SectorSnapshot(
        List<StockInfo> stocks,
        Map<Long, Map<Sentiment, Integer>> sentimentMap,
        Map<String, List<NewsItem>> sectorNewsMap
) {
    public record StockInfo(Long id, String name, String sector) {}

    public record NewsItem(Sentiment sentiment, String title, String summary) {}

    public static SectorSnapshot empty() {
        return new SectorSnapshot(List.of(), Map.of(), Map.of());
    }
}
