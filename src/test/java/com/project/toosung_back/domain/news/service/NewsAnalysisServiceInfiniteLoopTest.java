package com.project.toosung_back.domain.news.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.project.toosung_back.domain.news.entity.News;
import com.project.toosung_back.domain.news.enums.AnalysisStatus;
import com.project.toosung_back.domain.news.repository.NewsAnalysisRepository;
import com.project.toosung_back.domain.news.repository.NewsRepository;
import com.project.toosung_back.domain.news.repository.NewsStockRepository;
import com.project.toosung_back.global.openai.client.OpenAiClient;
import com.project.toosung_back.global.openai.dto.OpenAiChatResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.data.domain.Pageable;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * 수정 후 검증: 분석에 계속 실패하는 뉴스가 있어도
 * - 재시도 한도(3회)까지만 AI를 호출하고 FAILED로 빠진 뒤 루프가 끝난다
 * - 다른 일꾼이 먼저 선점한 뉴스는 분석하지 않는다
 *
 * 스프링 컨텍스트 없이 Mockito로 서비스 로직만 검증한다.
 * DB 상태 변화(retryCount 증가, FAILED 제외)는 조회 결과를 순서대로 바꿔서 흉내 낸다.
 * 실제 DB에서의 동작은 실제 앱 + WireMock 재측정으로 확인한다.
 */
class NewsAnalysisServiceInfiniteLoopTest {

    private NewsRepository newsRepository;
    private NewsStockRepository newsStockRepository;
    private NewsAnalysisRepository newsAnalysisRepository;
    private OpenAiClient openAiClient;
    private NewsAnalysisService service;

    @BeforeEach
    void setUp() {
        newsRepository = mock(NewsRepository.class);
        newsStockRepository = mock(NewsStockRepository.class);
        newsAnalysisRepository = mock(NewsAnalysisRepository.class);
        openAiClient = mock(OpenAiClient.class);

        when(newsStockRepository.findAllByNewsIdIn(any())).thenReturn(List.of());

        // AI가 enum에 없는 감성 값(MIXED)을 돌려줌 → Sentiment.valueOf 에서 예외
        String badJson = """
                {"isStockRelevant": true, "summary": ["a"], "keyPoints": ["b"],
                 "sentiment": "MIXED", "sentimentReason": "c"}""";
        OpenAiChatResponse badResponse = new OpenAiChatResponse(
                List.of(new OpenAiChatResponse.Choice(new OpenAiChatResponse.Message("assistant", badJson), "stop")),
                null);
        when(openAiClient.chat(any())).thenReturn(badResponse);

        service = new NewsAnalysisService(
                newsRepository, newsStockRepository, newsAnalysisRepository, openAiClient, new ObjectMapper());
    }

    @Test
    @DisplayName("[수정 후] 영구 실패 뉴스는 3번 시도 후 FAILED가 되고 루프가 끝난다")
    void poisonNews_failsThreeTimes_thenLoopEnds() throws Exception {
        // DB 흉내: 실패할 때마다 retryCount가 오른 같은 뉴스가 조회되다가, FAILED가 되면 더 이상 안 잡힘
        when(newsRepository.findAnalysisTargets(eq(AnalysisStatus.PENDING), eq(3), any(Pageable.class)))
                .thenReturn(List.of(poison(0)), List.of(poison(1)), List.of(poison(2)), List.of());
        when(newsRepository.changeStatusIf(anyLong(), eq(AnalysisStatus.PENDING), eq(AnalysisStatus.PROCESSING)))
                .thenReturn(1);   // 선점 성공

        Thread worker = new Thread(service::analyzeUnanalyzedNews);
        worker.setDaemon(true);
        worker.start();
        worker.join(1_000);

        // 1초 안에 루프가 끝난다 (수정 전에는 1초 동안 15,864번 호출하며 안 끝났음)
        assertThat(worker.isAlive()).isFalse();
        // AI 호출은 재시도 한도만큼, 딱 3번
        verify(openAiClient, times(3)).chat(any());

        // 실패할 때마다 retryCount를 DB에 올리고, 3번째에 FAILED
        InOrder inOrder = inOrder(newsRepository);
        inOrder.verify(newsRepository).updateAnalysisResult(eq(1L), eq(AnalysisStatus.PENDING), eq(1), anyString());
        inOrder.verify(newsRepository).updateAnalysisResult(eq(1L), eq(AnalysisStatus.PENDING), eq(2), anyString());
        inOrder.verify(newsRepository).updateAnalysisResult(eq(1L), eq(AnalysisStatus.FAILED), eq(3), anyString());

        verify(newsAnalysisRepository, never()).save(any());
    }

    @Test
    @DisplayName("[수정 후] 다른 일꾼이 먼저 선점한 뉴스는 AI를 부르지 않고 건너뛴다")
    void newsClaimedByOtherWorker_isSkipped() throws Exception {
        when(newsRepository.findAnalysisTargets(eq(AnalysisStatus.PENDING), eq(3), any(Pageable.class)))
                .thenReturn(List.of(poison(0)), List.of());
        when(newsRepository.changeStatusIf(anyLong(), eq(AnalysisStatus.PENDING), eq(AnalysisStatus.PROCESSING)))
                .thenReturn(0);   // 선점 실패 = 다른 일꾼이 이미 PROCESSING으로 바꿈

        Thread worker = new Thread(service::analyzeUnanalyzedNews);
        worker.setDaemon(true);
        worker.start();
        worker.join(1_000);

        assertThat(worker.isAlive()).isFalse();
        verify(openAiClient, never()).chat(any());
        verify(newsRepository, never()).updateAnalysisResult(anyLong(), any(), anyInt(), any());
    }

    private News poison(int retryCount) {
        News news = News.builder()
                .externalId("poison-1").source("test")
                .title("[POISON] 무한 루프 재현용 뉴스").url("https://example.com/poison-1")
                .publishedAt(LocalDateTime.now())
                .retryCount(retryCount)
                .build();
        ReflectionTestUtils.setField(news, "id", 1L);
        return news;
    }
}