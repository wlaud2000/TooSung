// OSIV·커넥션 고갈 측정
// A(first_view): 캐시가 빈 상태에서 사용자 N명이 동시에 브리핑·섹터를 처음 조회 (AI 5초 지연)
// B(light): 같은 시간에 가벼운 API(관심 종목 조회)를 초당 10건
// 실행: k6 run -e N=5 perf/osiv.js
import http from 'k6/http';
import { check } from 'k6';
import exec from 'k6/execution';

const BASE = __ENV.BASE || 'http://localhost:8080';
const N = parseInt(__ENV.N || '5');
const STOCK_IDS = [357, 401, 953];
const PASSWORD = 'perf12345!';
const JSON_HEADERS = { headers: { 'Content-Type': 'application/json' } };

export const options = {
    scenarios: {
        light: {
            executor: 'constant-arrival-rate',
            exec: 'light',
            rate: 10,
            timeUnit: '1s',
            duration: '30s',
            preAllocatedVUs: 20,
            maxVUs: 50,
        },
        first_view: {
            executor: 'per-vu-iterations',
            exec: 'firstView',
            vus: N,
            iterations: 1,
            startTime: '5s',      // 처음 5초는 가벼운 API만 → 평소 상태가 CSV에 남음
            maxDuration: '60s',
        },
    },
    thresholds: {
        // 기준을 넘겨도 실패 처리하지 않고, 요약에 태그별 숫자가 나오게 하려는 용도
        'http_req_duration{name:light}': ['p(95)<100000'],
        'http_req_failed{name:light}': ['rate<1'],
        'http_req_duration{name:briefing}': ['p(95)<100000'],
        'http_req_duration{name:sector}': ['p(95)<100000'],
    },
};

function login(email) {
    const res = http.post(`${BASE}/api/v1/auth/login`, JSON.stringify({ email, password: PASSWORD }), JSON_HEADERS);
    const cookie = res.cookies['access_token'];
    if (!cookie || cookie.length === 0) {
        throw new Error(`로그인 실패: ${email} status=${res.status} body=${res.body}`);
    }
    return cookie[0].value;
}

export function setup() {
    const tokens = [];
    for (let i = 1; i <= N + 1; i++) {          // 마지막 1명은 가벼운 API 전용
        const id = String(i).padStart(2, '0');
        const email = `perf${id}@test.com`;
        // 이미 있으면 실패해도 괜찮음 (다시 돌릴 때)
        http.post(`${BASE}/api/v1/auth/signup`,
            JSON.stringify({ nickname: `perf${id}`, email, password: PASSWORD }), JSON_HEADERS);

        const token = login(email);
        for (const stockId of STOCK_IDS) {
            // 이미 추가돼 있으면 실패해도 괜찮음
            http.post(`${BASE}/api/v1/watchlist`, JSON.stringify({ stockId }),
                { headers: { 'Content-Type': 'application/json' }, cookies: { access_token: token } });
        }
        tokens.push(token);
    }
    return { viewTokens: tokens.slice(0, N), lightToken: tokens[N] };
}

export function firstView(data) {
    const token = data.viewTokens[exec.scenario.iterationInTest];
    const params = (name) => ({ cookies: { access_token: token }, tags: { name } });
    const res = http.batch([
        ['GET', `${BASE}/api/v1/briefing/today`, null, params('briefing')],
        ['GET', `${BASE}/api/v1/watchlist/sector-analysis`, null, params('sector')],
    ]);
    check(res[0], { 'briefing 200': (r) => r.status === 200 });
    check(res[1], { 'sector 200': (r) => r.status === 200 });
}

export function light(data) {
    const res = http.get(`${BASE}/api/v1/watchlist`,
        { cookies: { access_token: data.lightToken }, tags: { name: 'light' } });
    check(res, { 'light 200': (r) => r.status === 200 });
}