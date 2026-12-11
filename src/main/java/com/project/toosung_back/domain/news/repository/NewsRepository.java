package com.project.toosung_back.domain.news.repository;

import com.project.toosung_back.domain.news.entity.News;
import com.project.toosung_back.domain.news.enums.AnalysisStatus;
import com.project.toosung_back.domain.news.enums.Sentiment;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Slice;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

public interface NewsRepository extends JpaRepository<News, Long> {

    boolean existsByUrl(String url);

    @Query("SELECT n.url FROM News n WHERE n.url IN :urls")
    List<String> findExistingUrls(@Param("urls") List<String> urls);

    @Query("SELECT n FROM News n " +
            "JOIN NewsStock ns ON ns.news = n " +
            "JOIN NewsAnalysis na ON na.news = n " +
            "WHERE ns.stock.id = :stockId " +
            "AND na.isRelevant = true " +
            "AND (:cursor IS NULL OR n.id < :cursor) " +
            "ORDER BY n.id DESC")
    Slice<News> findByStockIdWithCursor(@Param("stockId") Long stockId, @Param("cursor") Long cursor, Pageable pageable);

    @Query("SELECT n FROM News n " +
            "JOIN NewsStock ns ON ns.news = n " +
            "JOIN NewsAnalysis na ON na.news.id = n.id " +
            "WHERE ns.stock.id = :stockId " +
            "AND na.isRelevant = true " +
            "AND na.sentiment = :sentiment " +
            "AND (:cursor IS NULL OR n.id < :cursor) " +
            "ORDER BY n.id DESC")
    Slice<News> findByStockIdAndSentimentWithCursor(@Param("stockId") Long stockId, @Param("sentiment") Sentiment sentiment, @Param("cursor") Long cursor, Pageable pageable);

    // 지워도 되는 메서드
//    @Query("SELECT n FROM News n " +
//            "WHERE NOT EXISTS (SELECT 1 FROM NewsAnalysis na WHERE na.news.id = n.id) " +
//            "ORDER BY n.id DESC")
//    List<News> findUnanalyzedNews(Pageable pageable);

    @Query("SELECT n.title FROM News n " +
            "JOIN NewsStock ns ON ns.news = n " +
            "WHERE ns.stock.id = :stockId " +
            "AND n.publishedAt >= :since")
    List<String> findTitlesByStockIdSince(@Param("stockId") Long stockId, @Param("since") LocalDateTime since);

    // 분석 대상: PENDING이고 재시도 한도 안 넘은 뉴스
    @Query("SELECT n FROM News n " +
            "WHERE n.analysisStatus = :status AND n.retryCount < :maxRetry " +
            "ORDER BY n.id DESC")
    List<News> findAnalysisTargets(@Param("status") AnalysisStatus status,
                                   @Param("maxRetry") int maxRetry,
                                   Pageable pageable);

    // 선점: from 상태일 때만 to 로 바꿈. 1이면 내가 잡음, 0이면 남이 먼저 잡음
    @Modifying
    @Transactional
    @Query("UPDATE News n SET n.analysisStatus = :to " +
            "WHERE n.id = :id AND n.analysisStatus = :from")
    int changeStatusIf(@Param("id") Long id,
                       @Param("from") AnalysisStatus from,
                       @Param("to") AnalysisStatus to);

    // 분석 결과 반영 (성공 → DONE / 실패 → PENDING 또는 FAILED)
    @Modifying
    @Transactional
    @Query("UPDATE News n SET n.analysisStatus = :status, n.retryCount = :retryCount, n.lastError = :lastError " +
            "WHERE n.id = :id")
    int updateAnalysisResult(@Param("id") Long id,
                             @Param("status") AnalysisStatus status,
                             @Param("retryCount") int retryCount,
                             @Param("lastError") String lastError);
}
