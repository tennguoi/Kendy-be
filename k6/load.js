// =============================================================================
// k6/load.js — LOAD TEST: chạy HÀNG ĐÊM (nightly schedule).
// =============================================================================
// Ramping 10 → 50 VU trong 5 phút theo khung Giai đoạn 4 (test.md mục 4.5).
// Chạy:      k6 run k6/load.js
// Có user E2E (đo thêm POST /api/auth/login và GET /api/wallet với JWT):
//            k6 run --env E2E_USER=user@example.com --env E2E_PASS=... k6/load.js
// Xuất kết quả: k6 run --summary-export=summary-load.json k6/load.js
// =============================================================================

import http from 'k6/http';
import {
  BASE_URL,
  login,
  opts,
  thinkTime,
  checkOk,
  getPublicEndpoints,
} from './lib/helpers.js';

const E2E_USER = __ENV.E2E_USER;
const E2E_PASS = __ENV.E2E_PASS;
const HAS_CREDENTIALS = !!(E2E_USER && E2E_PASS);

export const options = {
  stages: [
    { duration: '1m', target: 10 }, // khởi động
    { duration: '3m', target: 50 }, // giữ tải cao
    { duration: '1m', target: 0 },  // ramp down
  ],
  thresholds: {
    http_req_failed: ['rate<0.01'],   // < 1% lỗi
    http_req_duration: ['p(95)<800'], // p95 toàn cục
    // Per-endpoint (dựa vào tag name trên từng request):
    'http_req_duration{name:GET /api/services}': ['p(95)<300'],
    // Chỉ khai báo ngưỡng login/wallet khi có credential — tránh sub-metric rỗng:
    ...(HAS_CREDENTIALS
      ? {
          'http_req_duration{name:POST /api/auth/login}': ['p(95)<500'],
          'http_req_duration{name:GET /api/wallet}': ['p(95)<400'],
        }
      : {}),
  },
};

// Token cache per-VU: mỗi VU login đúng 1 lần (init scope của k6 chạy riêng cho từng VU).
// Token TTL 12h nên đủ dùng trong cả run 5 phút — tránh dội bom /api/auth (có rate limit riêng).
let cachedToken = null;

function getToken() {
  if (cachedToken) return cachedToken;
  const { token } = login(E2E_USER, E2E_PASS);
  cachedToken = token;
  return token;
}

export default function () {
  getPublicEndpoints();

  if (HAS_CREDENTIALS) {
    const token = getToken();
    if (token) {
      const wallet = http.get(`${BASE_URL}/api/wallet`, opts('GET /api/wallet', token));
      checkOk(wallet, 'GET /api/wallet');
    }
  }

  thinkTime();
}
