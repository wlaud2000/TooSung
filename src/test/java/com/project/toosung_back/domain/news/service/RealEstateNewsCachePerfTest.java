package com.project.toosung_back.domain.news.service;

import com.project.toosung_back.domain.news.dto.response.RealEstateNewsResDTO;
import com.project.toosung_back.domain.news.entity.RealEstateNews;
import com.project.toosung_back.domain.news.entity.RealEstateNewsAnalysis;
import com.project.toosung_back.domain.news.enums.Sentiment;
import com.project.toosung_back.domain.news.repository.RealEstateNewsAnalysisRepository;
import com.project.toosung_back.domain.news.repository.RealEstateNewsRepository;
import com.project.toosung_back.domain.news.service.query.RealEstateNewsQueryService;
import com.project.toosung_back.global.utils.RedisUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.util.StopWatch;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

@SpringBootTest
@ActiveProfiles("test")
class RealEstateNewsCachePerfTest {

    @Autowired private RealEstateNewsRepository newsRepository;
    @Autowired private RealEstateNewsAnalysisRepository analysisRepository;
    @Autowired private RealEstateNewsQueryService queryService;
    @Autowired private RedisUtil redisUtil;

    private static final String REGION = "판교";
    private static final int PAGE_SIZE = 10;
    private static final int TOTAL_NEWS = 100;

    private final List<LocalDateTime> pageCursors = new ArrayList<>();
    private final List<String> redisKeysToClean = new ArrayList<>();
    private List<RealEstateNews> savedNews;

    @BeforeEach
    void setUp() {
        analysisRepository.deleteAll();
        newsRepository.deleteAll();
        pageCursors.clear();
        redisKeysToClean.clear();

        // 100건 삽입 (publishedAt 내림차순 — 최신순 정렬 시뮬레이션)
        LocalDateTime base = LocalDateTime.of(2026, 7, 1, 12, 0, 0);
        savedNews = new ArrayList<>();
        for (int i = 0; i < TOTAL_NEWS; i++) {
            RealEstateNews news = RealEstateNews.builder()
                    .externalId("ext-cache-perf-" + i)
                    .source("naver")
                    .title("판교 부동산 뉴스 " + i)
                    .url("https://news.example.com/cache/" + i)
                    .region(REGION)
                    .publishedAt(base.minusHours(i))
                    .build();
            savedNews.add(newsRepository.save(news));
        }

        insertAnalysis(savedNews);

        // 10페이지 커서 추출: 각 페이지 마지막 항목의 publishedAt
        pageCursors.add(null); // 1페이지: cursor 없음
        for (int i = PAGE_SIZE; i < TOTAL_NEWS; i += PAGE_SIZE) {
            pageCursors.add(base.minusHours(i - 1));
        }
    }

    @AfterEach
    void tearDown() {
        redisKeysToClean.forEach(redisUtil::delete);
        redisKeysToClean.clear();
        analysisRepository.deleteAll();
        newsRepository.deleteAll();
    }

    // ─────────────────────────────────────────────────────────────────────
    // [Before] cursor 포함 캐시 키 → 페이지마다 키 달라져 항상 미스
    // ─────────────────────────────────────────────────────────────────────
    @Test
    @DisplayName("[Before] cursor 포함 캐시 — 10페이지 히트율·응답 시간 측정")
    void before_cursor_포함_캐시_히트율() {
        int cacheHit = 0;
        int cacheMiss = 0;
        StopWatch sw = new StopWatch();

        for (int i = 0; i < pageCursors.size(); i++) {
            LocalDateTime cursor = pageCursors.get(i);

            // 구 캐시 키: cursor 값이 달라지면 키도 달라짐
            String cacheKey = "realestate:news:" + REGION + ":null:" + cursor + ":" + PAGE_SIZE;
            redisKeysToClean.add(cacheKey);

            sw.start("page-" + (i + 1));
            if (redisUtil.hasKey(cacheKey)) {
                cacheHit++;
                redisUtil.get(cacheKey);
            } else {
                cacheMiss++;
                queryService.getRealEstateNews(REGION, null, cursor, PAGE_SIZE);
                redisUtil.save(cacheKey, "cached-result", 3600L, TimeUnit.SECONDS);
            }
            sw.stop();
        }

        long totalMs = sw.getTotalTimeMillis();
        long avgMs = totalMs / pageCursors.size();

        System.out.println();
        System.out.println("===== [Before] cursor 포함 캐시 — 무한 스크롤 10페이지 =====");
        System.out.printf("총 페이지 요청  : %d 회%n", pageCursors.size());
        System.out.printf("캐시 히트       : %d 회%n", cacheHit);
        System.out.printf("캐시 미스       : %d 회 (cursor 달라질 때마다 키 달라짐)%n", cacheMiss);
        System.out.printf("히트율          : %.0f%%%n", (double) cacheHit / pageCursors.size() * 100);
        System.out.printf("총 실행 시간    : %d ms%n", totalMs);
        System.out.printf("페이지당 평균   : %d ms (Redis 2RTT + DB 쿼리 포함)%n", avgMs);
        System.out.println("=".repeat(56));
    }

    // ─────────────────────────────────────────────────────────────────────
    // [After] DB 직접 조회 — 캐시 없이 동일 응답 시간
    // ─────────────────────────────────────────────────────────────────────
    @Test
    @DisplayName("[After] DB 직접 조회 — 10페이지 응답 시간 측정")
    void after_DB_직접_조회() {
        StopWatch sw = new StopWatch();

        for (int i = 0; i < pageCursors.size(); i++) {
            sw.start("page-" + (i + 1));
            queryService.getRealEstateNews(REGION, null, pageCursors.get(i), PAGE_SIZE);
            sw.stop();
        }

        long totalMs = sw.getTotalTimeMillis();
        long avgMs = totalMs / pageCursors.size();

        System.out.println();
        System.out.println("===== [After] DB 직접 조회 — 무한 스크롤 10페이지 =====");
        System.out.printf("총 페이지 요청  : %d 회%n", pageCursors.size());
        System.out.printf("총 실행 시간    : %d ms%n", totalMs);
        System.out.printf("페이지당 평균   : %d ms (DB 쿼리만)%n", avgMs);
        System.out.println("=".repeat(51));
    }

    // ─────────────────────────────────────────────────────────────────────
    // [Before] Stale 버그 — AI 분석 완료 후에도 빈 결과 TTL 동안 서빙
    // ─────────────────────────────────────────────────────────────────────
    @Test
    @DisplayName("[Before] Stale 버그 — AI 분석 완료 후에도 빈 결과 1시간 서빙")
    void before_Stale_버그_시연() {
        // 1. 분석 결과 삭제 → AI 분석 완료 전 상태
        analysisRepository.deleteAll();

        String cacheKey = "realestate:news:" + REGION + ":null:null:" + PAGE_SIZE;
        redisKeysToClean.add(cacheKey);

        // 2. [구 방식] 분석 전 조회 → 빈 결과 → 캐시 저장 (TTL 3600초)
        RealEstateNewsResDTO.RealEstateNewsList emptyResult =
                queryService.getRealEstateNews(REGION, null, null, PAGE_SIZE);
        redisUtil.save(cacheKey, "[]", 3600L, TimeUnit.SECONDS);

        // 3. AI 분석 완료 (분석 결과 삽입)
        insertAnalysis(savedNews);

        // 4. [구 방식] 캐시 히트 → 여전히 빈 결과 (Stale 고착)
        boolean cacheHit = redisUtil.hasKey(cacheKey);
        String cachedValue = redisUtil.get(cacheKey);

        // 5. [현재 방식] DB 직접 조회 → 실시간 데이터
        RealEstateNewsResDTO.RealEstateNewsList freshResult =
                queryService.getRealEstateNews(REGION, null, null, PAGE_SIZE);

        System.out.println();
        System.out.println("===== Stale 버그 시연 =====");
        System.out.println("[Before]");
        System.out.printf("AI 분석 전 캐싱된 결과          : %d 건 (빈 데이터)%n", emptyResult.items().size());
        System.out.printf("AI 분석 완료 후 캐시 히트        : %b → 캐시 그대로 사용%n", cacheHit);
        System.out.printf("캐시에서 반환된 값               : \"%s\" ← Stale 고착 (TTL 3600초 남음)%n", cachedValue);
        System.out.println("[After]");
        System.out.printf("DB 직접 조회 결과                : %d 건 (실시간 데이터)%n", freshResult.items().size());
        System.out.println("--------------------------------");
        System.out.println("→ 캐시 방식: AI 완료 후에도 최대 1시간 빈 결과 서빙");
        System.out.println("→ DB 직접 조회: 항상 최신 데이터, 정합성 100%");
        System.out.println("=".repeat(40));
    }

    // ─────────────────────────────────────────────────────────────────────
    private void insertAnalysis(List<RealEstateNews> newsList) {
        for (RealEstateNews news : newsList) {
            analysisRepository.save(RealEstateNewsAnalysis.builder()
                    .realEstateNews(news)
                    .summary("AI 요약 내용")
                    .keyPoints("핵심 포인트")
                    .sentiment(Sentiment.POSITIVE)
                    .sentimentReason("긍정적 시장 전망")
                    .isRelevant(true)
                    .analyzedAt(LocalDateTime.now())
                    .build());
        }
    }
}
