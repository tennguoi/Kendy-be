// =============================================================================
// k6/stress.js — STRESS / BREAKPOINT TEST: chạy theo tuần hoặc khi có thay đổi lớn.
// =============================================================================
// Ramp 100 → 500 VU theo bậc (mỗi bậc 2 phút) để tìm điểm gãy của hệ thống.
// KHÔNG có threshold fail cứng — chỉ thu thập số liệu để phân tích sau.
//
// BẮT BUỘC xuất summary để lưu kết quả so sánh giữa các lần chạy:
//   k6 run --summary-export=summary.json k6/stress.js
//
// Gợi ý: chạy kèm --quiet, đồng thời theo dõi CPU/RAM/connection pool/DB
// ở máy chạy app (endpoint /actuator/prometheus) để ghép với số liệu k6.
// =============================================================================

import { thinkTime, getPublicEndpoints } from './lib/helpers.js';

export const options = {
  stages: [
    { duration: '2m', target: 100 }, // bậc 1
    { duration: '2m', target: 200 }, // bậc 2
    { duration: '2m', target: 300 }, // bậc 3
    { duration: '2m', target: 400 }, // bậc 4
    { duration: '2m', target: 500 }, // bậc 5 — vùng breakpoint
    { duration: '2m', target: 500 }, // giữ đỉnh để quan sát degradation
    { duration: '2m', target: 0 },   // ramp down — hệ thống có hồi phục không
  ],
  // Cố ý KHÔNG khai báo thresholds: bài stress chỉ đo, không chặn build.
  summaryTrendStats: ['min', 'med', 'avg', 'p(90)', 'p(95)', 'p(99)', 'max'],
};

export default function () {
  getPublicEndpoints();
  thinkTime();
}
