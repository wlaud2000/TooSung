package com.project.toosung_back.domain.news.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.project.toosung_back.domain.news.entity.News;
import com.project.toosung_back.domain.news.repository.NewsAnalysisRepository;
import com.project.toosung_back.domain.news.repository.NewsRepository;
import com.project.toosung_back.domain.news.repository.NewsStockRepository;
import com.project.toosung_back.global.openai.client.OpenAiClient;
import com.project.toosung_back.global.openai.dto.OpenAiChatResponse;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Pageable;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * 재현 목표: 분석에 계속 실패하는 뉴스가 1건이라도 있으면
 * analyzeUnanalyzedNews() 의 while(true) 루프가 끝나지 않고 같은 뉴스로 AI 를 계속 호출한다.
 *
 * 스프링 컨텍스트 없이 순수 Mockito 로 실행된다.
 * 수정 후에는 이 테스트를 "루프가 종료되고, 실패 건은 FAILED 로 격리되며, 호출 수가 재시도 한도 이내" 로 바꾼다.
 */
class NewsAnalysisServiceInfiniteLoopTest {

    @Test
    @DisplayName("[재현] 영구 실패 뉴스 1건이 있으면 루프가 끝나지 않고 AI 호출이 계속 늘어난다")
    void poisonNews_causesEndlessAiCalls() throws Exception {
        NewsRepository newsRepository = mock(NewsRepository.class);
        NewsStockRepository newsStockRepository = mock(NewsStockRepository.class);
        NewsAnalysisRepository newsAnalysisRepository = mock(NewsAnalysisRepository.class);
        OpenAiClient openAiClient = mock(OpenAiClient.class);

        News poison = News.builder()
                .externalId("https://example.com/a").source("naver")
                .title("테스트 기사").url("https://example.com/a")
                .publishedAt(LocalDateTime.now()).build();
        ReflectionTestUtils.setField(poison, "id", 1L);

        // 분석 결과가 저장되지 않으므로 '미분석 뉴스' 조회는 매번 같은 1건을 돌려준다 (실제 NOT EXISTS 쿼리와 같은 결과)
        when(newsRepository.findUnanalyzedNews(any(Pageable.class))).thenReturn(List.of(poison));
        when(newsStockRepository.findAllByNewsIdIn(any())).thenReturn(List.of());

        // AI 가 정의되지 않은 감성 값을 돌려줌 -> Sentiment.valueOf("MIXED") 에서 예외 -> catch 후 계속
        String badJson = """
                {"isStockRelevant": true, "summary": ["a"], "keyPoints": ["b"],
                 "sentiment": "MIXED", "sentimentReason": "c"}""";
        OpenAiChatResponse response = new OpenAiChatResponse(
                List.of(new OpenAiChatResponse.Choice(new OpenAiChatResponse.Message("assistant", badJson), "stop")),
                null);
        when(openAiClient.chat(any())).thenReturn(response);

        NewsAnalysisService service = new NewsAnalysisService(
                newsRepository, newsStockRepository, newsAnalysisRepository, openAiClient, new ObjectMapper());

        Thread worker = new Thread(service::analyzeUnanalyzedNews);
        worker.setDaemon(true);   // 루프가 끝나지 않으므로 데몬 스레드로 실행
        worker.start();
        worker.join(1_000);

        // 1초 뒤에도 루프가 살아 있고, 같은 1건으로 AI 를 수백~수천 번 호출했다
        System.out.println("1초 동안 AI 호출 횟수 = " + mockingDetails(openAiClient).getInvocations().size());
        assertThat(worker.isAlive()).isTrue();
        verify(openAiClient, atLeast(100)).chat(any());
        verify(newsAnalysisRepository, never()).save(any());
    }
}
