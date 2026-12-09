package com.project.toosung_back.domain.disclosure.scheduler;

import com.project.toosung_back.domain.disclosure.service.DisclosureAnalysisService;
import com.project.toosung_back.domain.disclosure.service.DisclosureCollectorService;
import com.project.toosung_back.domain.disclosure.service.EdgarCollectorService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class DisclosureScheduler {

    private final DisclosureCollectorService disclosureCollectorService;
    private final EdgarCollectorService edgarCollectorService;
    private final DisclosureAnalysisService disclosureAnalysisService;

    // 기본 1시간 간격 (서버 시작 후 2분 뒤 첫 실행), perf 프로파일에서는 설정값으로 단축
    @Scheduled(initialDelayString = "${scheduler.disclosure.initial-delay:120000}",
            fixedRateString   = "${scheduler.disclosure.fixed-rate:3600000}")
    public void collectDisclosures() {
        log.info("[DisclosureScheduler] 스케줄 실행 시작");
        disclosureCollectorService.collectAll();
        edgarCollectorService.collectAll();
        disclosureAnalysisService.analyzeUnanalyzedDisclosures();
    }
}
