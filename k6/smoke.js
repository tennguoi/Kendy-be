// =============================================================================
// k6/smoke.js — SMOKE TEST: chạy MỖI lần deploy, trước khi qua tay người.
// =============================================================================
// Mục đích: xác nhận các endpoint public còn sống và nhanh (p95 < 300ms).
//           Jenkins stage "Performance (smoke)" chạy ngay sau Deploy — FAIL build nếu vi phạm ngưỡng.
// Chạy:     k6 run k6/smoke.js
//           k6 run --env BASE_URL=https://staging.example.com k6/smoke.js
// =============================================================================

import { BASE_URL, thinkTime, getPublicEndpoints } from './lib/helpers.js';

export const options = {
  vus: 1,
  duration: '30s',
  thresholds: {
    http_req_failed: ['rate<0.01'],   // < 1% lỗi
    http_req_duration: ['p(95)<300'], // p95 toàn cục < 300ms
  },
};

export default function () {
  getPublicEndpoints(); // GET /api/services, GET /api/pricing, GET /api/service-categories/root
  thinkTime();
}
