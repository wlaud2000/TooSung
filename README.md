# 투성투성 (TooSungTooSung) 📰

> AI 기반 주식 뉴스 · 공시 분석 비서 — 내 관심 종목 뉴스, AI가 알아서 읽고 나한테 맞게 정리해드려요

<br>

## 🔧 2차 개선: AI 분석 무한 재시도와 스케줄러 정지 해결 ([PR #43](https://github.com/wlaud2000/TooSung/pull/43))

AI가 허용되지 않은 감성 값(`MIXED`)을 반환하면 같은 뉴스를 끝없이 다시 분석하고,
분석 풀이 가득 차면 `CallerRunsPolicy`로 하나뿐인 스케줄러 스레드가 분석을 떠안아 공시 수집까지 멈추던 문제를 해결했습니다.

| 항목 | before | after |
|---|---|---|
| 오류 뉴스 처리 | 무한 재분석 (5분간 AI 호출 457회) | 3회 시도 후 `FAILED` |
| 공시 수집 (15초 주기) | 1분 52초 후 정지 | 5분간 21회 실행 |
| 스레드 덤프 `CallerRunsPolicy` | 3 / 3장 | 0 / 3장 |
| 분석 중복 저장 | 발생 | 0건 |

> 측정 조건: WireMock으로 OpenAI 대체(응답 지연 1.5초), 같은 오류 뉴스, 5분 측정, 스레드 덤프 3회. 로컬 재현 기준이며 실제 운영 환경은 아닙니다.

**주요 변경**
- 처리 상태(`PENDING` / `PROCESSING` / `DONE` / `FAILED`) + 재시도 횟수, 3회 실패 시 `FAILED`로 확정하고 원인 기록
- 조건부 UPDATE로 작업 선점 (AI 호출 중 커넥션을 잡지 않도록 `SKIP LOCKED` 대신 선택)
- 스케줄러 스레드 1 → 3개, 분석 풀 포화 시 `CallerRunsPolicy` 대신 작업을 버림 (DB에 `PENDING`으로 남아 다음 주기에 처리)
- OpenAI Structured Outputs(JSON Schema, strict)로 감성 값을 enum으로 강제

재현 방법은 아래 [장애 재현 (perf 프로필)](#-장애-재현-perf-프로필)에 있습니다.

<br>

## 📌 프로젝트 소개

개인 투자자는 매일 쏟아지는 뉴스와 공시를 직접 읽고 해석하기가 어렵습니다.

**투성투성**은 이 문제를 해결하기 위해 만든 AI 기반 금융 뉴스 분석 서비스입니다.

- 관심 종목의 뉴스를 자동 수집하고 **호재/악재를 근거와 함께 판단**합니다
- 어려운 공시를 **쉬운 말로 번역**하고 투자 포인트를 짚어줍니다
- 관심 종목의 오늘 분석 결과를 바탕으로 **개인화된 아침 브리핑**을 제공합니다

> 개인 프로젝트로, 실제 사용자 대상 운영은 하지 않았습니다. 로컬과 성능 테스트 환경에서 검증했습니다.

<br>

## 🛠 기술 스택

### Backend
![Java](https://img.shields.io/badge/Java_21-007396?style=flat-square&logo=openjdk&logoColor=white)
![Spring Boot](https://img.shields.io/badge/Spring_Boot_4.0.1-6DB33F?style=flat-square&logo=springboot&logoColor=white)
![MySQL](https://img.shields.io/badge/MySQL_8-4169E1?style=flat-square&logo=mysql&logoColor=white)
![Redis](https://img.shields.io/badge/Redis-DC382D?style=flat-square&logo=redis&logoColor=white)

### Frontend ([toosung-front](https://github.com/wlaud2000/toosung-front))
![React](https://img.shields.io/badge/React-61DAFB?style=flat-square&logo=react&logoColor=black)
![TypeScript](https://img.shields.io/badge/TypeScript-3178C6?style=flat-square&logo=typescript&logoColor=white)
![TailwindCSS](https://img.shields.io/badge/Tailwind_CSS-06B6D4?style=flat-square&logo=tailwindcss&logoColor=white)

### AI
![OpenAI](https://img.shields.io/badge/OpenAI_gpt--4o--mini-412991?style=flat-square&logo=openai&logoColor=white)

### Test / 측정
![WireMock](https://img.shields.io/badge/WireMock-1E1E1E?style=flat-square)
- Spring Boot Actuator, `jcmd` 스레드 덤프

### External APIs
- **DART OpenAPI** — 국내 전자공시 수집
- **SEC EDGAR** — 미국 공시 수집
- **네이버 뉴스 API / Google News RSS** — 뉴스 수집
- **Yahoo Finance API** — 주가 및 종목 정보

<br>

## 🏗 시스템 아키텍처

<img width="1581" height="1041" alt="투성투성v2전체아키텍처다이어그램 drawio" src="https://github.com/user-attachments/assets/f302c717-4fdf-483f-b096-60ed8a3d7032" />


<br>

## 📊 ERD

<img width="826" height="467" alt="image" src="https://github.com/user-attachments/assets/c541b40c-8b6e-42f0-ad85-5ed279b47458" />


<br>

## 🚀 로컬 실행 방법

### 사전 요구사항

- Java 21
- Docker & Docker Compose (MySQL, Redis)

### 1. 저장소 클론
```bash
git clone https://github.com/wlaud2000/TooSung.git
cd TooSung
```

### 2. 환경 변수 설정
```bash
cp .env.example .env.local
# .env.local 파일에 아래 값 입력
# OPENAI_API_KEY=
# DART_API_KEY=
# NAVER_CLIENT_ID=
# NAVER_CLIENT_SECRET=
```

### 3. 인프라 실행
```bash
docker compose --env-file .env.local up -d
```

### 4. DB 마이그레이션 (2차 개선 이후 필요)
```bash
# docs/migration/V2__news_analysis_status.sql 을 MySQL에 적용
```

### 5. 애플리케이션 실행
```bash
./gradlew bootRun
```

서버는 기본적으로 `http://localhost:8080`에서 실행됩니다.

<br>

## 🧪 장애 재현 (perf 프로필)

OpenAI 대신 WireMock을 붙여, 특정 뉴스에만 허용되지 않은 응답을 돌려주는 상황을 재현합니다.

```bash
# 1. WireMock 실행 (8089 포트, wiremock/mappings 의 스텁 사용)
docker run -d --name toosung-wiremock -p 8089:8080 \
  -v "$(pwd)/wiremock:/home/wiremock" wiremock/wiremock

# 2. perf 프로필로 앱 실행 (OpenAI 주소가 WireMock으로, 스케줄러 주기가 짧게 바뀜)
SPRING_PROFILES_ACTIVE=perf ./gradlew bootRun

# 3. AI 호출 수 확인
curl -s localhost:8089/__admin/requests/count -X POST -d '{"method":"POST"}'

# 4. 스레드 덤프
jcmd <PID> Thread.print > dump.txt
```

- 스텁: `01-news-poison.json`(감성 값 `MIXED` 반환), `05-news-normal.json`(정상 응답), 둘 다 응답 지연 1.5초
- 측정 결과 파일은 `측정/` 폴더에 저장하며 git에는 올리지 않습니다.

<br>

## 📁 프로젝트 구조
```
TooSung_back/
├── src/
│   ├── main/
│   │   ├── java/
│   │   │   └── com/project/toosung_back/
│   │   │       ├── domain/          # 도메인별 패키지 (news, disclosure, user, briefing...)
│   │   │       └── global/          # 공통 설정, 예외 처리, 보안, OpenAI 클라이언트
│   │   │
│   │   └── resources/
│   │       ├── application.yml
│   │       └── application-perf.yml # 장애 재현용 프로필
│   └── test/
├── docs/migration/                  # 수동 적용 SQL
├── wiremock/mappings/               # OpenAI 대체 스텁
└── docker-compose.yml
```

<br>

## 🔑 주요 기술적 도전과 해결

### 1. AI 분석 무한 재시도와 스케줄러 정지 (2차 개선)

위 [2차 개선](#-2차-개선-ai-분석-무한-재시도와-스케줄러-정지-해결-pr-43) 참고.

### 2. AI 브리핑 Cache Stampede 방어

브리핑 캐시가 자정에 한꺼번에 만료되면 OpenAI 호출이 몰리는 문제를 Redis SETNX 분산 락 + Double-Check + TTL Jitter(±5분)로 막았습니다. 락을 기다리는 스레드는 10ms 폴링 대신 Redis Pub/Sub 완료 신호로 깨우도록 바꿨습니다.

- 같은 키 동시 요청 10,000건: AI 호출 10,000회 → **1회**
- 동시 1,000 요청 락 대기 지연: 268ms → **4ms**, Redis 폴링 2,000회 → 완료 신호 1회

### 3. 뉴스 수집 배치의 중복 확인 쿼리

뉴스 1건마다 URL 중복을 SELECT로 확인하던 구조를 종목별 IN절 일괄 조회로 바꿨습니다.

- 종목 50개 × 뉴스 100건 기준 SELECT 5,000회 → **50회**, 실행 시간 2,812ms → **909ms**

### 4. 관심 종목 기반 개인화 브리핑

관심 종목 목록을 기준으로 당일 LLM 분석이 완료된 뉴스와 공시를 필터링해 수집하고, 이를 컨텍스트로 구성해 LLM에 전달합니다. 유사도 검색 없이도 사용자별로 다른 브리핑을 생성할 수 있으며, Redis 캐싱으로 반복 요청 시 응답 속도를 개선했습니다.

### 5. 공시 자동 해석 파이프라인

DART API로 수집한 공시 원문을 LLM에 전달해 "쉬운 말 번역 + 투자 포인트" 구조로 재가공합니다. 프롬프트 설계 시 전문용어 해석 일관성을 유지하기 위해 Few-shot 예시를 활용했습니다.

### 6. 호재/악재 판단 + 근거 제시

감성 점수만 반환하는 기존 방식 대신, LLM이 판단 근거를 함께 생성하도록 Chain-of-Thought 프롬프팅을 적용했습니다.

> 2번, 3번 측정 환경: MacBook M1 · 16GB, Java 21 Virtual Thread 기반 로컬 동시성 테스트

<br>

## 🙋 개발자

| 이름 | 역할 | GitHub |
|------|------|--------|
| 김지명 | Backend / AI | [@wlaud2000](https://github.com/wlaud2000) |

<br>