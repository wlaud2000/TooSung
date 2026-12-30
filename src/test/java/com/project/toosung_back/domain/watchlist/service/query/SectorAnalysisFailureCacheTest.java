package com.project.toosung_back.domain.watchlist.service.query;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.project.toosung_back.domain.news.enums.Sentiment;
import com.project.toosung_back.domain.watchlist.dto.SectorSnapshot;
import com.project.toosung_back.domain.watchlist.dto.response.WatchlistSectorResDTO;
import com.project.toosung_back.global.openai.client.OpenAiClient;
import com.project.toosung_back.global.openai.dto.OpenAiChatResponse;
import com.project.toosung_back.global.utils.RedisUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/**
 * 섹터 분석에서 AI 분석을 못 받았을 때, 그 결과가 얼마나 오래 캐시되는지 확인한다.
 * before: 뉴스가 있는데도 "오늘 관련 뉴스가 없어요."가 자정까지 캐시됐다.
 * after : 실패 문구로 60초만 캐시하고, 성공 결과는 기존처럼 자정까지 캐시한다.
 */
@ExtendWith(MockitoExtension.class)
class SectorAnalysisFailureCacheTest {

    private static final String NO_NEWS   = "오늘 관련 뉴스가 없어요.";
    private static final String AI_FAILED = "AI 분석을 잠시 불러오지 못했어요. 잠시 후 다시 확인해 주세요.";

    @Mock private SectorDataReader sectorDataReader;
    @Mock private OpenAiClient openAiClient;
    @Mock private RedisUtil redisUtil;
    @Mock private StringRedisTemplate stringRedisTemplate;
    @Mock private RedisMessageListenerContainer listenerContainer;

    private SectorAnalysisService service;

    @BeforeEach
    void setUp() {
        service = new SectorAnalysisService(sectorDataReader, openAiClient, new ObjectMapper(), redisUtil,
                stringRedisTemplate, listenerContainer);
        // 캐시는 비어 있음(get → null, mock 기본값). 락은 항상 잡히는 상황
        given(redisUtil.tryLock(anyString(), anyLong(), any())).willReturn("token");
        given(redisUtil.unlock(anyString(), anyString())).willReturn(true);
    }

    /** 반도체·2차전지에 뉴스가 1건씩, 자동차는 뉴스 없음 */
    private SectorSnapshot snapshot() {
        return new SectorSnapshot(
                List.of(new SectorSnapshot.StockInfo(357L, "삼성전자", "반도체"),
                        new SectorSnapshot.StockInfo(401L, "LG에너지솔루션", "2차전지"),
                        new SectorSnapshot.StockInfo(953L, "현대차", "자동차")),
                Map.of(357L, Map.of(Sentiment.POSITIVE, 1),
                        401L, Map.of(Sentiment.NEGATIVE, 1)),
                Map.of("반도체",  List.of(new SectorSnapshot.NewsItem(Sentiment.POSITIVE, "HBM 공급 확대", "HBM 공급 확대 소식")),
                        "2차전지", List.of(new SectorSnapshot.NewsItem(Sentiment.NEGATIVE, "전기차 수요 둔화", "전기차 수요 둔화 소식"))));
    }

    private OpenAiChatResponse aiResponse(String content) {
        OpenAiChatResponse response = mock(OpenAiChatResponse.class, RETURNS_DEEP_STUBS);
        given(response.choices().get(0).message().content()).willReturn(content);
        return response;
    }

    private long capturedTtl() {
        ArgumentCaptor<Long> ttl = ArgumentCaptor.forClass(Long.class);
        verify(redisUtil).save(eq("sector-analysis:1"), any(), ttl.capture(), eq(TimeUnit.SECONDS));
        return ttl.getValue();
    }

    private String analysisOf(WatchlistSectorResDTO.SectorAnalysisList result, String sector) {
        return result.sectors().stream().filter(s -> s.sector().equals(sector)).findFirst().orElseThrow().analysis();
    }

    private void print(String title, WatchlistSectorResDTO.SectorAnalysisList result, long ttl) {
        System.out.println();
        System.out.println("===== 섹터 분석: " + title + " =====");
        result.sectors().forEach(s -> System.out.printf("  %-6s : %s%n", s.sector(), s.analysis()));
        System.out.printf ("  캐시 TTL : %d초 (약 %.1f시간)%n", ttl, ttl / 3600.0);
        System.out.println("=".repeat(40));
    }

    @Test
    @DisplayName("AI 전체 실패 → 실패 문구, 60초만 캐시")
    void ai_failure_cache_ttl() {
        given(sectorDataReader.read(1L)).willReturn(snapshot());
        given(openAiClient.chat(any())).willThrow(new RuntimeException("AI 타임아웃 시뮬레이션"));

        WatchlistSectorResDTO.SectorAnalysisList result = service.getSectorAnalysis(1L);
        long ttl = capturedTtl();
        print("AI 전체 실패", result, ttl);

        assertThat(analysisOf(result, "반도체")).isEqualTo(AI_FAILED);
        assertThat(analysisOf(result, "2차전지")).isEqualTo(AI_FAILED);
        assertThat(analysisOf(result, "자동차")).isEqualTo(NO_NEWS);
        assertThat(ttl).isEqualTo(60L);
    }

    @Test
    @DisplayName("AI가 섹터 하나를 빠뜨림 → 빠진 섹터만 실패 문구, 60초만 캐시")
    void ai_partial_cache_ttl() {
        given(sectorDataReader.read(1L)).willReturn(snapshot());
        OpenAiChatResponse response = aiResponse("{\"반도체\":\"HBM 수요로 분위기가 좋아요.\"}");
        given(openAiClient.chat(any())).willReturn(response);

        WatchlistSectorResDTO.SectorAnalysisList result = service.getSectorAnalysis(1L);
        long ttl = capturedTtl();
        print("AI 일부 누락", result, ttl);

        assertThat(analysisOf(result, "반도체")).isEqualTo("HBM 수요로 분위기가 좋아요.");
        assertThat(analysisOf(result, "2차전지")).isEqualTo(AI_FAILED);
        assertThat(analysisOf(result, "자동차")).isEqualTo(NO_NEWS);
        assertThat(ttl).isEqualTo(60L);
    }

    @Test
    @DisplayName("AI 성공 → 기존처럼 자정까지 캐시")
    void ai_success_cache_until_midnight() {
        given(sectorDataReader.read(1L)).willReturn(snapshot());
        OpenAiChatResponse response = aiResponse(
                "{\"반도체\":\"HBM 수요로 분위기가 좋아요.\",\"2차전지\":\"수요 둔화 걱정이 있어요.\"}");
        given(openAiClient.chat(any())).willReturn(response);

        WatchlistSectorResDTO.SectorAnalysisList result = service.getSectorAnalysis(1L);
        long ttl = capturedTtl();
        print("AI 성공", result, ttl);

        assertThat(analysisOf(result, "반도체")).isEqualTo("HBM 수요로 분위기가 좋아요.");
        assertThat(analysisOf(result, "2차전지")).isEqualTo("수요 둔화 걱정이 있어요.");
        assertThat(analysisOf(result, "자동차")).isEqualTo(NO_NEWS);
        // 자정 직전(5분 이내)에 돌리면 지터 때문에 60초 이하가 나올 수 있음
        assertThat(ttl).isGreaterThan(60L);
    }
}