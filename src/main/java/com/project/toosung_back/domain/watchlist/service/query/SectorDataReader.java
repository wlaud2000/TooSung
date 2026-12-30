package com.project.toosung_back.domain.watchlist.service.query;

import com.project.toosung_back.domain.news.entity.NewsAnalysis;
import com.project.toosung_back.domain.news.enums.Sentiment;
import com.project.toosung_back.domain.news.repository.NewsAnalysisRepository;
import com.project.toosung_back.domain.watchlist.dto.SectorSnapshot;
import com.project.toosung_back.domain.watchlist.entity.Watchlist;
import com.project.toosung_back.domain.watchlist.repository.WatchlistRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

/**
 * 섹터 분석용 DB 조회만 담당한다.
 * SectorAnalysisService 안에 두면 같은 클래스 안 호출이라 @Transactional이 안 걸린다(self-invocation).
 * 그래서 별도 빈으로 분리했다.
 */
@Service
@RequiredArgsConstructor
public class SectorDataReader {

    private static final int MAX_NEWS_PER_SECTOR = 5;

    private final WatchlistRepository watchlistRepository;
    private final NewsAnalysisRepository newsAnalysisRepository;

    @Transactional(readOnly = true)
    public SectorSnapshot read(Long memberId) {
        List<Watchlist> watchlists = watchlistRepository.findByMember_IdAndDeletedAtIsNullOrderByPositionAsc(memberId);
        if (watchlists.isEmpty()) {
            return SectorSnapshot.empty();
        }

        // 지연 로딩(getStock)은 트랜잭션 안인 여기서 끝낸다
        List<SectorSnapshot.StockInfo> stocks = watchlists.stream()
                .map(w -> new SectorSnapshot.StockInfo(
                        w.getStock().getId(), w.getStock().getName(), w.getStock().getSector()))
                .toList();

        boolean hasSector = stocks.stream().anyMatch(s -> s.sector() != null && !s.sector().isBlank());
        if (!hasSector) {
            return new SectorSnapshot(stocks, Map.of(), Map.of());
        }

        List<Long> allStockIds = stocks.stream().map(SectorSnapshot.StockInfo::id).toList();
        LocalDateTime from = LocalDateTime.now().minusHours(12);

        Map<Long, Map<Sentiment, Integer>> sentimentMap = buildSentimentMap(allStockIds, from);

        List<Object[]> rows = newsAnalysisRepository.findTodayByStockIdsWithStockId(
                allStockIds, from, PageRequest.of(0, 50));

        Map<Long, String> stockIdToSector = stocks.stream()
                .filter(s -> s.sector() != null)
                .collect(Collectors.toMap(SectorSnapshot.StockInfo::id, SectorSnapshot.StockInfo::sector, (a, b) -> a));

        // 뉴스를 섹터별로 분류 (기존 로직 그대로), 엔티티 대신 필요한 값만 꺼내 담는다
        Map<String, List<SectorSnapshot.NewsItem>> sectorNewsMap = new LinkedHashMap<>();
        Set<Long> seenNewsIds = new HashSet<>();
        for (Object[] row : rows) {
            NewsAnalysis na = (NewsAnalysis) row[0];
            Long stockId = (Long) row[1];
            if (!seenNewsIds.add(na.getNews().getId())) continue;
            String sector = stockIdToSector.get(stockId);
            if (sector == null) continue;

            List<SectorSnapshot.NewsItem> list = sectorNewsMap.computeIfAbsent(sector, k -> new ArrayList<>());
            if (list.size() < MAX_NEWS_PER_SECTOR) {
                list.add(new SectorSnapshot.NewsItem(na.getSentiment(), na.getNews().getTitle(), na.getSummary()));
            }
        }

        return new SectorSnapshot(stocks, sentimentMap, sectorNewsMap);
    }

    private Map<Long, Map<Sentiment, Integer>> buildSentimentMap(List<Long> stockIds, LocalDateTime from) {
        Map<Long, Map<Sentiment, Integer>> result = new HashMap<>();
        for (Object[] row : newsAnalysisRepository.countSentimentByStockIds(stockIds, from)) {
            Long stockId = (Long) row[0];
            Sentiment sentiment = (Sentiment) row[1];
            int count = ((Number) row[2]).intValue();
            result.computeIfAbsent(stockId, k -> new HashMap<>()).put(sentiment, count);
        }
        return result;
    }
}
