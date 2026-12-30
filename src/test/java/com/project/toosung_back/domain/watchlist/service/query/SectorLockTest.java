package com.project.toosung_back.domain.watchlist.service.query;

import com.project.toosung_back.domain.news.enums.Sentiment;
import com.project.toosung_back.domain.watchlist.dto.SectorSnapshot;
import com.project.toosung_back.domain.watchlist.dto.response.WatchlistSectorResDTO;
import com.project.toosung_back.global.openai.client.OpenAiClient;
import com.project.toosung_back.global.openai.dto.OpenAiChatResponse;
import com.project.toosung_back.global.utils.RedisUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;

/**
 * 같은 사용자가 섹터 분석을 동시에 여러 번 요청했을 때 AI가 몇 번 불리는지 확인한다.
 * 같은 JVM에서 두 라운드를 돌려, 첫 라운드에만 드는 준비 비용(Pub/Sub 구독 등)을 구분한다.
 */
@SpringBootTest
@ActiveProfiles("test")
class SectorLockTest {

    private static final long   MEMBER_ID   = 999_001L;               // 실제 회원과 겹치지 않게
    private static final int    CONCURRENCY = 5;
    private static final long   AI_DELAY_MS = 1500;
    private static final String AI_TEXT     = "HBM 수요로 분위기가 좋아요.";

    @Autowired private SectorAnalysisService sectorAnalysisService;
    @Autowired private RedisUtil redisUtil;

    @MockitoBean private SectorDataReader sectorDataReader;
    @MockitoBean private OpenAiClient openAiClient;

    private final AtomicInteger aiCalls = new AtomicInteger();

    @BeforeEach
    void setUp() {
        clean();
        SectorSnapshot snapshot = new SectorSnapshot(
                List.of(new SectorSnapshot.StockInfo(357L, "삼성전자", "반도체")),
                Map.of(357L, Map.of(Sentiment.POSITIVE, 1)),
                Map.of("반도체", List.of(new SectorSnapshot.NewsItem(Sentiment.POSITIVE, "HBM 공급 확대", "HBM 공급 확대 소식"))));
        given(sectorDataReader.read(MEMBER_ID)).willReturn(snapshot);

        OpenAiChatResponse response = mock(OpenAiChatResponse.class, RETURNS_DEEP_STUBS);
        given(response.choices().get(0).message().content()).willReturn("{\"반도체\":\"" + AI_TEXT + "\"}");

        given(openAiClient.chat(any())).willAnswer(inv -> {
            aiCalls.incrementAndGet();
            Thread.sleep(AI_DELAY_MS);
            return response;
        });
    }

    @AfterEach
    void clean() {
        redisUtil.delete("sector-analysis:" + MEMBER_ID);
        redisUtil.delete("sector-analysis:lock:" + MEMBER_ID);
    }

    @Test
    @DisplayName("같은 사용자 동시 요청 5개 → AI 호출 수 (2라운드)")
    void concurrent_same_member() throws Exception {
        runRound("1라운드 (앱 뜬 직후)");
        clean();                    // 캐시를 비워 2라운드도 다시 AI를 부르게
        runRound("2라운드 (준비 끝난 뒤)");
    }

    private void runRound(String label) throws Exception {
        aiCalls.set(0);
        ExecutorService pool = Executors.newFixedThreadPool(CONCURRENCY);
        CountDownLatch ready = new CountDownLatch(CONCURRENCY);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<long[]>> futures = new ArrayList<>();   // [소요 ms, 분석 받았으면 1]

        for (int i = 0; i < CONCURRENCY; i++) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                start.await();
                long t0 = System.currentTimeMillis();
                WatchlistSectorResDTO.SectorAnalysisList r = sectorAnalysisService.getSectorAnalysis(MEMBER_ID);
                long ms = System.currentTimeMillis() - t0;
                boolean ok = !r.sectors().isEmpty() && AI_TEXT.equals(r.sectors().get(0).analysis());
                return new long[]{ms, ok ? 1 : 0};
            }));
        }

        ready.await();
        long begin = System.currentTimeMillis();
        start.countDown();

        List<Long> times = new ArrayList<>();
        int gotAnalysis = 0;
        for (Future<long[]> f : futures) {
            long[] res = f.get(60, TimeUnit.SECONDS);
            times.add(res[0]);
            gotAnalysis += (int) res[1];
        }
        long elapsed = System.currentTimeMillis() - begin;
        pool.shutdown();
        times.sort(null);

        System.out.println();
        System.out.println("===== 섹터 분석: 같은 사용자 동시 요청 - " + label + " =====");
        System.out.printf ("  동시 요청        : %d개 (AI %.1f초)%n", CONCURRENCY, AI_DELAY_MS / 1000.0);
        System.out.printf ("  AI 호출 수       : %d번%n", aiCalls.get());
        System.out.printf ("  분석 받은 응답   : %d / %d%n", gotAnalysis, CONCURRENCY);
        System.out.printf ("  전체 소요        : %dms%n", elapsed);
        System.out.printf ("  요청별 소요(ms)  : %s%n", times);
        System.out.println("=".repeat(40));
    }
}
