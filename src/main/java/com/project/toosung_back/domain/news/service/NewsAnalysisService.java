package com.project.toosung_back.domain.news.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.project.toosung_back.domain.news.ai.NewsAnalysisPrompt;
import com.project.toosung_back.domain.news.ai.dto.NewsAnalysisResult;
import com.project.toosung_back.domain.news.entity.News;
import com.project.toosung_back.domain.news.entity.NewsAnalysis;
import com.project.toosung_back.domain.news.enums.AnalysisStatus;
import com.project.toosung_back.domain.news.enums.Sentiment;
import com.project.toosung_back.domain.news.repository.NewsAnalysisRepository;
import com.project.toosung_back.domain.news.repository.NewsRepository;
import com.project.toosung_back.domain.news.repository.NewsStockRepository;
import com.project.toosung_back.global.openai.client.OpenAiClient;
import com.project.toosung_back.global.openai.dto.OpenAiChatRequest;
import com.project.toosung_back.global.openai.dto.OpenAiChatResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class NewsAnalysisService {

    private static final int BATCH_SIZE = 10;
    private static final int MAX_RETRY = 3;
    private static final int MAX_ERROR_LENGTH = 500;

    private final NewsRepository newsRepository;
    private final NewsStockRepository newsStockRepository;
    private final NewsAnalysisRepository newsAnalysisRepository;
    private final OpenAiClient openAiClient;
    private final ObjectMapper objectMapper;

    @Async("newsAnalysisExecutor")
    public void analyzeUnanalyzedNews() {
        int totalSuccess = 0;
        int totalFail = 0;
        int totalSkipped = 0;

        while (true) {
            // PENDING이고 재시도 한도 안 넘은 뉴스만 (FAILED·PROCESSING·DONE은 안 잡음)
            List<News> newsList = newsRepository.findAnalysisTargets(
                    AnalysisStatus.PENDING, MAX_RETRY, PageRequest.of(0, BATCH_SIZE));
            if (newsList.isEmpty()) {
                break;
            }

            log.info("[NewsAnalysisService] 분석 배치 시작 - {}건", newsList.size());

            List<Long> newsIds = newsList.stream().map(News::getId).toList();

            Map<Long, String> newsIdToStockName = newsStockRepository.findAllByNewsIdIn(newsIds)
                    .stream()
                    .collect(Collectors.toMap(
                            ns -> ns.getNews().getId(),
                            ns -> ns.getStock().getName(),
                            (a, b) -> a
                    ));

            for (News news : newsList) {
                // 선점: PENDING → PROCESSING 으로 바꾸는 데 성공한 일꾼만 처리
                int claimed = newsRepository.changeStatusIf(
                        news.getId(), AnalysisStatus.PENDING, AnalysisStatus.PROCESSING);
                if (claimed == 0) {
                    totalSkipped++;   // 다른 일꾼이 먼저 잡음
                    continue;
                }

                String stockName = newsIdToStockName.getOrDefault(news.getId(), "알 수 없음");
                try {
                    analyzeAndSave(news, stockName);
                    newsRepository.updateAnalysisResult(
                            news.getId(), AnalysisStatus.DONE, news.getRetryCount(), null);
                    totalSuccess++;
                } catch (Exception e) {
                    int retryCount = news.getRetryCount() + 1;
                    AnalysisStatus next = retryCount >= MAX_RETRY ? AnalysisStatus.FAILED : AnalysisStatus.PENDING;
                    newsRepository.updateAnalysisResult(news.getId(), next, retryCount, truncate(e.getMessage()));

                    log.warn("[NewsAnalysisService] 분석 실패 - newsId={}, retry={}/{}, next={}, error={}",
                            news.getId(), retryCount, MAX_RETRY, next, e.getMessage());
                    totalFail++;
                }
            }
        }

        log.info("[NewsAnalysisService] 전체 분석 완료 - 성공: {}건, 실패: {}건, 건너뜀(선점 실패): {}건",
                totalSuccess, totalFail, totalSkipped);
    }

    private String truncate(String message) {
        if (message == null) {
            return null;
        }
        return message.length() <= MAX_ERROR_LENGTH ? message : message.substring(0, MAX_ERROR_LENGTH);
    }

    private void analyzeAndSave(News news, String stockName) throws Exception {
        OpenAiChatRequest request = NewsAnalysisPrompt.build(news.getTitle(), stockName);
        OpenAiChatResponse response = openAiClient.chat(request);

        String rawJson = response.choices().get(0).message().content();
        NewsAnalysisResult result = objectMapper.readValue(rawJson, NewsAnalysisResult.class);

        boolean isRelevant = result.isStockRelevant();

        String summary = (isRelevant && result.summary() != null) ? String.join("\n", result.summary()) : "";
        String keyPoints = (isRelevant && result.keyPoints() != null && !result.keyPoints().isEmpty())
                ? String.join("\n", result.keyPoints())
                : null;
        Sentiment sentiment = isRelevant ? toSentiment(result.sentiment()) : Sentiment.NEUTRAL;

        NewsAnalysis analysis = NewsAnalysis.builder()
                .news(news)
                .summary(summary)
                .keyPoints(keyPoints)
                .sentiment(sentiment)
                .sentimentReason(result.sentimentReason())
                .isRelevant(isRelevant)
                .analyzedAt(LocalDateTime.now())
                .build();

        newsAnalysisRepository.save(analysis);

        log.info("[NewsAnalysisService] 분석 저장 완료 - newsId={}, sentiment={}", news.getId(), sentiment);
    }

    // 스키마로 막혀 있어도, 모델·설정이 바뀌면 이상한 값이 올 수 있음 → 명확한 실패로 처리해 재시도 상한으로 넘김
    private Sentiment toSentiment(String raw) {
        if (raw == null || raw.isBlank()) {
            return Sentiment.NEUTRAL;
        }
        try {
            return Sentiment.valueOf(raw.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("허용되지 않은 감성 값: " + raw);
        }
    }
}
