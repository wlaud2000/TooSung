package com.project.toosung_back.domain.briefing.service;

import com.project.toosung_back.domain.briefing.ai.dto.BriefingResult;
import com.project.toosung_back.domain.briefing.service.query.BriefingQueryService;
import com.project.toosung_back.global.utils.RedisUtil;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static org.mockito.BDDMockito.given;

/**
 * 브리핑 락 소유권 문제 재현.
 *
 * 실제 상황: 락 TTL 30초, OpenAI 응답 타임아웃 30초(+연결 5초, 재시도 최대 3회).
 * AI가 느려지면 작업이 끝나기 전에 락이 만료되고, 고정값 "1" 락을 확인 없이 delete 해서
 * 다른 요청의 락까지 지운다.
 *
 * 테스트에서는 30초를 기다리지 않고 비율을 줄여 재현한다.
 *   - 락 TTL 1초 (cache.lock.ttl=1)
 *   - 가짜 AI 지연 1.5초 (TTL보다 김)
 *   - 요청을 한꺼번에가 아니라 3초 동안 나눠서 보냄 (만료 뒤에 들어오는 요청이 있어야 연쇄가 생김)
 *
 * 잴 것
 *   - generate 호출 수 (= AI 호출 수)
 *   - 동시에 generate 를 실행한 최대 개수 (락이 제대로 동작하면 1)
 */
@SpringBootTest(properties = "cache.lock.ttl=1")
@ActiveProfiles("test")
class BriefingLockOwnershipTest {

    @Autowired private BriefingQueryService briefingQueryService;
    @Autowired private RedisUtil redisUtil;

    @MockitoBean private BriefingGeneratorService briefingGeneratorService;

    private static final Long MEMBER_ID = 998L;
    private static final String CACHE_KEY = "briefing:" + MEMBER_ID;
    private static final String LOCK_KEY = "briefing:lock:" + MEMBER_ID;

    private static final long AI_DELAY_MS = 1_500;   // 락 TTL(1초)보다 긴 AI 응답
    private static final int REQUESTS = 300;         // 총 요청 수
    private static final long SPREAD_MS = 3_000;     // 요청을 나눠 보내는 시간

    private final AtomicInteger running = new AtomicInteger();
    private final AtomicInteger maxRunning = new AtomicInteger();

    @Value("${cache.lock.ttl}")
    int lockTtl;

    @BeforeEach
    void setUp() {
        redisUtil.delete(CACHE_KEY);
        redisUtil.delete(LOCK_KEY);
        running.set(0);
        maxRunning.set(0);
    }

    @AfterEach
    void tearDown() {
        redisUtil.delete(CACHE_KEY);
        redisUtil.delete(LOCK_KEY);
    }

    @Test
    @DisplayName("AI가 느리지만 성공 — TTL 만료 후 다른 요청이 또 AI 호출")
    void slow_success() throws Exception {
        stubGenerate(false);
        Result r = run();
        print("AI 1.5초 · 성공 · 락 TTL " + lockTtl + "초", r);
    }

    @Test
    @DisplayName("AI가 느리고 실패(타임아웃) — 남의 락 삭제로 AI 호출 연쇄")
    void slow_failure() throws Exception {
        stubGenerate(true);
        Result r = run();
        print("AI 1.5초 · 실패 · 락 TTL " + lockTtl + "초", r);
    }

    // ── 가짜 AI: 지연 + 동시 실행 수 기록 ─────────────────────────────
    private void stubGenerate(boolean fail) throws Exception {
        given(briefingGeneratorService.generate(MEMBER_ID)).willAnswer(inv -> {
            int now = running.incrementAndGet();
            maxRunning.accumulateAndGet(now, Math::max);
            try {
                Thread.sleep(AI_DELAY_MS);
                if (fail) {
                    throw new RuntimeException("AI 타임아웃 시뮬레이션");
                }
                return new BriefingResult("오늘의 브리핑", "요약 내용", List.of(), List.of());
            } finally {
                running.decrementAndGet();
            }
        });
    }

    // ── 요청을 SPREAD_MS 동안 고르게 나눠 보냄 ──────────────────────
    private Result run() throws InterruptedException {
        CountDownLatch done = new CountDownLatch(REQUESTS);
        long startNs = System.nanoTime();

        IntStream.range(0, REQUESTS).forEach(i ->
                Thread.ofVirtual().start(() -> {
                    try {
                        long fireAtMs = SPREAD_MS * i / REQUESTS;
                        long waitMs = fireAtMs - (System.nanoTime() - startNs) / 1_000_000;
                        if (waitMs > 0) Thread.sleep(waitMs);
                        briefingQueryService.getTodayBriefing(MEMBER_ID);
                    } catch (Exception ignored) {
                    } finally {
                        done.countDown();
                    }
                }));

        done.await();
        long elapsedMs = (System.nanoTime() - startNs) / 1_000_000;

        long calls = Mockito.mockingDetails(briefingGeneratorService).getInvocations().stream()
                .filter(inv -> inv.getMethod().getName().equals("generate"))
                .count();

        return new Result(calls, maxRunning.get(), elapsedMs);
    }

    private void print(String label, Result r) {
        System.out.println();
        System.out.println("===== " + label + " =====");
        System.out.printf("  요청 수            : %d개 (%.1f초 동안 나눠 보냄)%n", REQUESTS, SPREAD_MS / 1000.0);
        System.out.printf("  AI 호출 횟수       : %d회%n", r.calls);
        System.out.printf("  동시 AI 호출 최대  : %d개 (정상이면 1)%n", r.maxRunning);
        System.out.printf("  총 실행 시간       : %d ms%n", r.elapsedMs);
        System.out.println("=".repeat(40));
    }

    private record Result(long calls, int maxRunning, long elapsedMs) {}
}
