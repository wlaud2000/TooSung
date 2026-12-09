package com.project.toosung_back.domain.news.service;

import com.project.toosung_back.domain.news.client.NaverNewsClient;
import com.project.toosung_back.domain.news.dto.response.NaverNewsResponse;
import com.project.toosung_back.domain.news.entity.News;
import com.project.toosung_back.domain.news.entity.NewsStock;
import com.project.toosung_back.domain.news.repository.NewsRepository;
import com.project.toosung_back.domain.news.repository.NewsStockRepository;
import com.project.toosung_back.domain.stock.entity.Stock;
import com.project.toosung_back.domain.watchlist.repository.WatchlistRepository;
import com.project.toosung_back.global.cache.CacheEvictService;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.util.StopWatch;

import java.time.LocalDateTime;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;

@SpringBootTest
@ActiveProfiles("test")
class NewsCollectorServicePerfTest {

    @Autowired private NewsCollectorService newsCollectorService;
    @Autowired private EntityManagerFactory emf;
    @Autowired private NewsRepository newsRepository;
    @Autowired private NewsStockRepository newsStockRepository;

    @MockitoBean private NaverNewsClient naverNewsClient;
    @MockitoBean private WatchlistRepository watchlistRepository;
    @MockitoBean private CacheEvictService cacheEvictService;

    private static final int STOCK_COUNT   = 50;
    private static final int NEWS_PER_STOCK = 100;

    @BeforeEach
    void setUp() {
        List<Stock> stocks = generateStocks();
        given(watchlistRepository.findAllDistinctStocks()).willReturn(stocks);
        given(naverNewsClient.fetchNews(any())).willAnswer(invocation -> generateItems());
    }

    @AfterEach
    void tearDown() {
        newsStockRepository.deleteAll();
        newsRepository.deleteAll();
    }

    // ─────────────────────────────────────────────────────────────────────
    // Before: URL마다 단건 SELECT — N+1 패턴 재현
    //   실제 구 코드는 삭제됐으므로 테스트 내부에서 직접 시뮬레이션
    // ─────────────────────────────────────────────────────────────────────
    @Test
    @DisplayName("[Before] 종목 50개 × 100건 — N+1 URL 단건 SELECT")
    void before_N1_방식() {
        AtomicInteger selectCount = new AtomicInteger(0); // existsByUrl 호출 수
        AtomicInteger saveCount   = new AtomicInteger(0); // save() 호출 수 (News + NewsStock)

        Statistics stats = emf.unwrap(SessionFactory.class).getStatistics();
        stats.clear();
        StopWatch sw = new StopWatch();
        sw.start();

        for (Stock stock : generateStocks()) {
            List<String> recentTitles = new ArrayList<>();

            for (NaverNewsResponse.NaverNewsItem item : generateItems()) {
                String url = item.originalLink() != null ? item.originalLink() : item.link();
                if (url == null) continue;

                // N+1: URL마다 단건 SELECT
                selectCount.incrementAndGet();
                if (newsRepository.existsByUrl(url)) continue;

                String title = item.title();
                if (legacyIsSimilar(title, recentTitles)) continue;

                // 건당 INSERT 2회 (News 1 + NewsStock 1)
                News news = newsRepository.save(
                        News.builder().externalId(url).source("naver")
                                .title(title).url(url).publishedAt(LocalDateTime.now()).build());
                newsStockRepository.save(NewsStock.builder().news(news).stock(stock).build());
                saveCount.addAndGet(2);
                recentTitles.add(title);
            }
        }

        sw.stop();

        System.out.println();
        System.out.println("===== [Before] N+1 방식 — 종목 50개 × 100건 =====");
        System.out.printf("총 실행 시간    : %d ms%n", sw.getTotalTimeMillis());
        System.out.printf("URL SELECT 수   : %,d 건 (URL마다 단건 조회 × %d종목 × %d건)%n",
                selectCount.get(), STOCK_COUNT, NEWS_PER_STOCK);
        System.out.printf("개별 저장 수    : %,d 건 (News + NewsStock 건당 각 1회)%n", saveCount.get());
        System.out.printf("총 DB 작업      : %,d 건%n", selectCount.get() + saveCount.get());
        System.out.println("================================================");
    }

    // ─────────────────────────────────────────────────────────────────────
    // After: IN절 배치 조회 + saveAll — 현재 코드 실행
    // ─────────────────────────────────────────────────────────────────────
    @Test
    @DisplayName("[After] 종목 50개 × 100건 — IN절 배치 + saveAll")
    void after_배치_IN절_방식() {
        Statistics stats = emf.unwrap(SessionFactory.class).getStatistics();
        stats.clear();
        StopWatch sw = new StopWatch();
        sw.start();

        newsCollectorService.collectAll();

        sw.stop();

        // 종목당: findExistingUrls(1) + findTitlesByStockId(1) = SELECT 2건
        long selectQueries = stats.getQueryExecutionCount();
        // 종목당: saveAll(News)(1) + saveAll(NewsStock)(1) = saveAll 2건
        int saveAllCalls = STOCK_COUNT * 2;

        System.out.println();
        System.out.println("===== [After] IN절 배치 — 종목 50개 × 100건 =====");
        System.out.printf("총 실행 시간    : %d ms%n", sw.getTotalTimeMillis());
        System.out.printf("SELECT 쿼리 수  : %d 건 (종목당 IN절+제목조회 2건 × %d종목)%n",
                selectQueries, STOCK_COUNT);
        System.out.printf("saveAll 호출 수 : %d 건 (종목당 2건 × %d종목, 각 N건 일괄 저장)%n",
                saveAllCalls, STOCK_COUNT);
        System.out.printf("총 DB 작업      : %d 건%n", selectQueries + saveAllCalls);
        System.out.println("================================================");
    }

    // ── 테스트 데이터 생성 ────────────────────────────────────────────────
    private List<Stock> generateStocks() {
        return IntStream.range(1, STOCK_COUNT + 1)
                .mapToObj(i -> Stock.builder()
                        .id((long) i)
                        .name("테스트종목" + i)
                        .symbol("TEST" + i)
                        .build())
                .toList();
    }

    private List<NaverNewsResponse.NaverNewsItem> generateItems() {
        return IntStream.range(0, NEWS_PER_STOCK)
                .mapToObj(i -> new NaverNewsResponse.NaverNewsItem(
                        "뉴스 제목 " + UUID.randomUUID(),
                        "https://news.example.com/" + UUID.randomUUID(),
                        null,
                        "설명 " + i,
                        "Thu, 05 Jun 2026 10:00:00 +0900"
                ))
                .toList();
    }

    // ── 레거시 유사도 로직 재현 ──────────────────────────────────────────
    private boolean legacyIsSimilar(String title, List<String> recentTitles) {
        Set<String> tokensA = legacyTokenize(title);
        return recentTitles.stream().anyMatch(t -> {
            Set<String> tokensB = legacyTokenize(t);
            Set<String> intersection = new HashSet<>(tokensA);
            intersection.retainAll(tokensB);
            Set<String> union = new HashSet<>(tokensA);
            union.addAll(tokensB);
            return !union.isEmpty() && (double) intersection.size() / union.size() >= 0.4;
        });
    }

    private Set<String> legacyTokenize(String title) {
        return Arrays.stream(title.split("[\\s\\p{Punct}]+"))
                .filter(w -> w.length() >= 2)
                .collect(Collectors.toSet());
    }
}
