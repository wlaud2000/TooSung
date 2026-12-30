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
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class SectorAnalysisService {

    private static final String CACHE_KEY_PREFIX = "sector-analysis:";
    private static final String LOCK_KEY_PREFIX  = "sector-analysis:lock:";
    private static final String CHANNEL_PREFIX   = "sector-analysis:ready:";

    private static final String NO_NEWS_MESSAGE   = "오늘 관련 뉴스가 없어요.";
    private static final String AI_FAILED_MESSAGE = "AI 분석을 잠시 불러오지 못했어요. 잠시 후 다시 확인해 주세요.";

    // AI 분석이 빠진 결과는 짧게만 캐시: 그 사이엔 AI를 다시 두드리지 않고, 1분 뒤엔 다시 시도
    private static final long INCOMPLETE_CACHE_TTL_SECONDS = 60L;

    // AI 총 타임아웃(40초)보다 길어야 작업 도중 락이 풀리지 않음 (브리핑과 같은 값)
    @Value("${cache.lock.ttl:45}")
    private int lockTtlSeconds;

    private final SectorDataReader sectorDataReader;
    private final OpenAiClient openAiClient;
    private final ObjectMapper objectMapper;
    private final RedisUtil redisUtil;
    private final StringRedisTemplate stringRedisTemplate;
    private final RedisMessageListenerContainer listenerContainer;

    /** 응답과 함께 "AI 분석이 다 채워졌는지"를 들고 다니기 위한 내부 결과 */
    private record BuildResult(WatchlistSectorResDTO.SectorAnalysisList dto, boolean complete) {}

    // 트랜잭션 없음: DB 조회는 SectorDataReader 안에서만, AI 호출은 트랜잭션 밖
    public WatchlistSectorResDTO.SectorAnalysisList getSectorAnalysis(Long memberId) {
        String cacheKey = CACHE_KEY_PREFIX + memberId;

        // 캐시 히트 fast-path
        WatchlistSectorResDTO.SectorAnalysisList cached = readCache(cacheKey);
        if (cached != null) return cached;

        String lockKey = LOCK_KEY_PREFIX + memberId;
        String token = redisUtil.tryLock(lockKey, lockTtlSeconds, TimeUnit.SECONDS);
        if (token != null) {
            try {
                // 락 획득 후 double-check: 앞 요청이 방금 캐시를 채웠을 수 있음
                WatchlistSectorResDTO.SectorAnalysisList rechecked = readCache(cacheKey);
                if (rechecked != null) return rechecked;

                SectorSnapshot snapshot = sectorDataReader.read(memberId);   // 트랜잭션은 여기서 끝
                BuildResult built = buildSectorAnalysis(snapshot);

                if (built.complete()) {
                    cacheUntilMidnight(cacheKey, built.dto());
                } else {
                    log.warn("[SectorAnalysisService] AI 분석이 빠진 결과 - {}초만 캐시, memberId={}", INCOMPLETE_CACHE_TTL_SECONDS, memberId);
                    cache(cacheKey, built.dto(), INCOMPLETE_CACHE_TTL_SECONDS);
                }
                return built.dto();
            } finally {
                if (!redisUtil.unlock(lockKey, token)) {
                    log.warn("[SectorAnalysisService] 락이 이미 만료돼 다른 요청이 가져감 - 삭제하지 않음, memberId={}", memberId);
                }
                stringRedisTemplate.convertAndSend(CHANNEL_PREFIX + memberId, "1");
            }
        }

        return awaitCache(cacheKey, memberId);
    }

    private WatchlistSectorResDTO.SectorAnalysisList readCache(String cacheKey) {
        String raw = redisUtil.get(cacheKey);
        if (raw == null) return null;
        try {
            return objectMapper.readValue(raw, WatchlistSectorResDTO.SectorAnalysisList.class);
        } catch (JsonProcessingException e) {
            log.warn("[SectorAnalysisService] 캐시 역직렬화 실패, 삭제 후 재생성");
            redisUtil.delete(cacheKey);
            return null;
        }
    }

    /** 락을 못 잡은 요청: 락을 잡은 요청이 끝났다는 신호를 받고 캐시를 읽음 */
    WatchlistSectorResDTO.SectorAnalysisList awaitCache(String cacheKey, Long memberId) {
        ChannelTopic topic = new ChannelTopic(CHANNEL_PREFIX + memberId);
        CompletableFuture<WatchlistSectorResDTO.SectorAnalysisList> future = new CompletableFuture<>();

        MessageListener listener = (message, pattern) -> {
            WatchlistSectorResDTO.SectorAnalysisList result = readCache(cacheKey);
            future.complete(result != null ? result : emptyList());
        };

        listenerContainer.addMessageListener(listener, topic);
        try {
            // publish가 subscribe 이전에 발행된 경우 방어
            WatchlistSectorResDTO.SectorAnalysisList existing = readCache(cacheKey);
            if (existing != null) return existing;

            return future.get(lockTtlSeconds, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            log.warn("[SectorAnalysisService] Pub/Sub 대기 타임아웃 - memberId={}", memberId);
            return emptyList();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return emptyList();
        } catch (ExecutionException e) {
            log.warn("[SectorAnalysisService] Pub/Sub 리스너 오류 - memberId={}", memberId);
            return emptyList();
        } finally {
            listenerContainer.removeMessageListener(listener, topic);
        }
    }

    private BuildResult buildSectorAnalysis(SectorSnapshot snapshot) {
        Map<String, List<SectorSnapshot.StockInfo>> bySector = snapshot.stocks().stream()
                .filter(s -> s.sector() != null && !s.sector().isBlank())
                .collect(Collectors.groupingBy(SectorSnapshot.StockInfo::sector));

        if (bySector.isEmpty()) {
            return new BuildResult(emptyList(), true);
        }

        // AI 분석 생성 (뉴스 있는 섹터만) — 트랜잭션 밖
        Map<String, List<SectorSnapshot.NewsItem>> withNews = snapshot.sectorNewsMap().entrySet().stream()
                .filter(e -> !e.getValue().isEmpty())
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));

        Map<String, String> aiAnalyses = withNews.isEmpty() ? Map.of() : generateAiAnalyses(withNews);

        // 뉴스 있는 섹터가 전부 AI 분석을 받았는지 (AI 전체 실패 + 일부 섹터 누락을 같은 기준으로 잡음)
        boolean complete = aiAnalyses.keySet().containsAll(withNews.keySet());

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
                            .analysis(analysisText(sector, withNews, aiAnalyses))
                            .positiveCount(pos)
                            .negativeCount(neg)
                            .neutralCount(neu)
                            .stockNames(stockNames)
                            .build();
                })
                .sorted(Comparator.comparingInt(WatchlistSectorResDTO.SectorAnalysis::totalNews).reversed())
                .toList();

        return new BuildResult(WatchlistSectorResDTO.SectorAnalysisList.builder().sectors(sectors).build(), complete);
    }

    /** 뉴스가 정말 없는 섹터와, 뉴스는 있는데 AI 분석을 못 받은 섹터의 문구를 구분 */
    private String analysisText(String sector,
                                Map<String, List<SectorSnapshot.NewsItem>> withNews,
                                Map<String, String> aiAnalyses) {
        if (aiAnalyses.containsKey(sector)) return aiAnalyses.get(sector);
        if (withNews.containsKey(sector))   return AI_FAILED_MESSAGE;
        return NO_NEWS_MESSAGE;
    }

    /** 실패하면 빈 Map. 실패 여부는 호출한 쪽에서 "뉴스 있는 섹터가 다 채워졌는지"로 판단 */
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
            return Map.of();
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
        long baseTtl = ChronoUnit.SECONDS.between(LocalDateTime.now(), LocalDate.now().plusDays(1).atStartOfDay());
        long jitter  = ThreadLocalRandom.current().nextLong(-300, 300); // ±5분 랜덤 분산
        cache(cacheKey, dto, Math.max(baseTtl + jitter, 1L));
    }

    private void cache(String cacheKey, WatchlistSectorResDTO.SectorAnalysisList dto, long ttlSeconds) {
        try {
            redisUtil.save(cacheKey, objectMapper.writeValueAsString(dto), ttlSeconds, TimeUnit.SECONDS);
        } catch (JsonProcessingException e) {
            log.warn("[SectorAnalysisService] 캐시 저장 실패: {}", e.getMessage());
        }
    }

    private WatchlistSectorResDTO.SectorAnalysisList emptyList() {
        return WatchlistSectorResDTO.SectorAnalysisList.builder().sectors(List.of()).build();
    }
}