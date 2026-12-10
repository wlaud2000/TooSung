package com.project.toosung_back.domain.news.enums;

public enum AnalysisStatus {
    PENDING,     // 아직 안 함 (분석 대상)
    PROCESSING,  // 누가 지금 하고 있음
    DONE,        // 분석 완료
    FAILED       // 재시도 한도 초과, 다시 안 잡음
}
