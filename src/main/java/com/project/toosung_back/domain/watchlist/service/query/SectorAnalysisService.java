package com.project.toosung_back.domain.watchlist.service.query;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.project.toosung_back.domain.news.enums.Sentiment;
import com.project.toosung_back.domain.watchlist.ai.SectorAnalysisPrompt;
import com.project.toosung_back.domain.watchlist.dto.SectorSnapshot;
import com.project.toosung_back.domain.watchlist.dto.response.WatchlistSectorResDTO;
import com.project.toosung_back.global.openai.client.OpenAiClient;
import com.project.toosung_back.global.openai.dto.OpenAiChatResponse;
import com.project.toosung_back.global.utils.RedisUtil;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class SectorAnalysisService {

    private static final String CACHE_KEY_PREFIX = "sector-analysis:";

    private final SectorDataReader sectorDataReader;
    private final OpenAiClient openAiClient;
    private final ObjectMapper objectMapper;
    private final RedisUtil redisUtil;

    // 트랜잭션 없음: DB 조회는 SectorDataReader 안에서만, AI 호출은 트랜잭션 밖
    public WatchlistSectorResDTO.SectorAnalysisList getSectorAnalysis(Long memberId) {
        String cacheKey = CACHE_KEY_PREFIX + memberId;

        if (redisUtil.hasKey(cacheKey)) {
            try {
                return objectMapper.readValue(redisUtil.get(cacheKey), WatchlistSectorResDTO.SectorAnalysisList.class);
            } catch (JsonProcessingException e) {
                redisUtil.delete(cacheKey);
            }
        }

        SectorSnapshot snapshot = sectorDataReader.read(memberId);   // 트랜잭션은 여기서 끝
        WatchlistSectorResDTO.SectorAnalysisList result = buildSectorAnalysis(snapshot);
        cacheUntilMidnight(cacheKey, result);
        return result;
    }

    private WatchlistSectorResDTO.SectorAnalysisList buildSectorAnalysis(SectorSnapshot snapshot) {
        Map<String, List<SectorSnapshot.StockInfo>> bySector = snapshot.stocks().stream()
                .filter(s -> s.sector() != null && !s.sector().isBlank())
                .collect(Collectors.groupingBy(SectorSnapshot.StockInfo::sector));

        if (bySector.isEmpty()) {
            return WatchlistSectorResDTO.SectorAnalysisList.builder().sectors(List.of()).build();
        }

        // AI 분석 생성 (뉴스 있는 섹터만) — 트랜잭션 밖
        Map<String, List<SectorSnapshot.NewsItem>> withNews = snapshot.sectorNewsMap().entrySet().stream()
                .filter(e -> !e.getValue().isEmpty())
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));

        Map<String, String> aiAnalyses = withNews.isEmpty() ? Map.of() : generateAiAnalyses(withNews);

        List<WatchlistSectorResDTO.SectorAnalysis> sectors = bySector.entrySet().stream()
                .map(entry -> {
                    String sector = entry.getKey();
                    List<String> stockNames = entry.getValue().stream().map(SectorSnapshot.StockInfo::name).toList();

                    int pos = 0, neg = 0, neu = 0;
                    for (SectorSnapshot.StockInfo stock : entry.getValue()) {
                        Map<Sentiment, Integer> counts = snapshot.sentimentMap().getOrDefault(stock.id(), Map.of());
                        pos += counts.getOrDefault(Sentiment.POSITIVE, 0);
                        neg += counts.getOrDefault(Sentiment.NEGATIVE, 0);
                        neu += counts.getOrDefault(Sentiment.NEUTRAL, 0);
                    }

                    return WatchlistSectorResDTO.SectorAnalysis.builder()
                            .sector(sector)
                            .sentiment(determineSentiment(pos, neg, neu))
                            .analysis(aiAnalyses.getOrDefault(sector, "오늘 관련 뉴스가 없어요."))
                            .positiveCount(pos)
                            .negativeCount(neg)
                            .neutralCount(neu)
                            .stockNames(stockNames)
                            .build();
                })
                .sorted(Comparator.comparingInt(WatchlistSectorResDTO.SectorAnalysis::totalNews).reversed())
                .toList();

        return WatchlistSectorResDTO.SectorAnalysisList.builder().sectors(sectors).build();
    }

    private Map<String, String> generateAiAnalyses(Map<String, List<SectorSnapshot.NewsItem>> sectorNewsMap) {
        try {
            OpenAiChatResponse response = openAiClient.chat(SectorAnalysisPrompt.build(sectorNewsMap));
            String rawJson = response.choices().get(0).message().content();
            JsonNode node = objectMapper.readTree(rawJson);

            Map<String, String> result = new HashMap<>();
            node.fields().forEachRemaining(e -> result.put(e.getKey(), e.getValue().asText()));
            return result;
        } catch (Exception e) {
            log.warn("[SectorAnalysisService] AI 분석 실패: {}", e.getMessage());
            return Map.of();   // TODO: 실패 결과가 자정까지 캐시되는 문제 — OSIV 측정 끝난 뒤 수정
        }
    }

    private String determineSentiment(int pos, int neg, int neu) {
        int total = pos + neg + neu;
        if (total == 0) return "NEUTRAL";
        double posRate = (double) pos / total;
        double negRate = (double) neg / total;
        if (posRate >= 0.5) return "BULLISH";
        if (negRate >= 0.4) return "BEARISH";
        return "NEUTRAL";
    }

    private void cacheUntilMidnight(String cacheKey, WatchlistSectorResDTO.SectorAnalysisList dto) {
        try {
            String json = objectMapper.writeValueAsString(dto);
            long baseTtl = ChronoUnit.SECONDS.between(LocalDateTime.now(), LocalDate.now().plusDays(1).atStartOfDay());
            long jitter   = ThreadLocalRandom.current().nextLong(-300, 300); // ±5분 랜덤 분산
            long ttl      = Math.max(baseTtl + jitter, 1L);
            redisUtil.save(cacheKey, json, ttl, TimeUnit.SECONDS);
        } catch (JsonProcessingException e) {
            log.warn("[SectorAnalysisService] 캐시 저장 실패: {}", e.getMessage());
        }
    }
}