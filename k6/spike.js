// =============================================================================
// k6/spike.js — SPIKE TEST: mô phỏng flash sale.
// =============================================================================
// Từ 5 VU nhảy đột biến lên 200 VU trong 30 giây (mở sale), giữ 1 phút, về 0.
// Ngưỡng duy nhất: error rate không vượt 5% — hệ thống phải sống sót sau cú sốc,
// được phép chậm lại nhưng KHÔNG được sập (5xx/rớt kết nối).
//
// Chạy: k6 run k6/spike.js
//       k6 run --summary-export=summary-spike.json k6/spike.js
// =============================================================================

import { thinkTime, getPublicEndpoints } from './lib/helpers.js';

export const options = {
  scenarios: {
    flash_sale: {
      executor: 'ramping-vus',
      startVUs: 5,
      stages: [
        { duration: '30s', target: 200 }, // nhảy đột biến khi sale mở
        { duration: '1m', target: 200 },  // giữ đỉnh 1 phút
        { duration: '30s', target: 0 },   // đóng sale
      ],
    },
  },
  thresholds: {
    http_req_failed: ['rate<0.05'], // error rate ≤ 5%
  },
};

export default function () {
  getPublicEndpoints();
  thinkTime(0.5, 1.5); // người dùng flash sale bấm nhanh hơn thường
}
