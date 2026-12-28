// =============================================================================
// k6/lib/helpers.js — Hàm dùng chung cho mọi kịch bản k6 (chuẩn k6 v2, ES modules)
// =============================================================================
// Path đã xác minh trong code ngày 27/11/2026:
//   - GET /api/services, GET /api/pricing  → ServiceCatalogController (public, permitAll)
//   - GET /api/service-categories/root     → ServiceCategoryController (public, permitAll)
//   - POST /api/auth/login                 → AuthController, response AuthTokenResponse
//                                            { accessToken, expiresAt, user }
// =============================================================================

import http from 'k6/http';
import { check, sleep } from 'k6';

/** Base URL của app: env BASE_URL, mặc định http://localhost:8080 */
export const BASE_URL = __ENV.BASE_URL || 'http://localhost:8080';

/** Bộ endpoint catalogue public — đo ở smoke/load/stress/spike */
export const PUBLIC_PATHS = ['/api/services', '/api/pricing', '/api/service-categories/root'];

/**
 * Đăng nhập lấy JWT (POST /api/auth/login).
 * @param {string} email
 * @param {string} password
 * @returns {{ token: string|null }} token dùng với authHeader()/opts()
 */
export function login(email, password) {
  const res = http.post(
    `${BASE_URL}/api/auth/login`,
    JSON.stringify({ email, password }),
    {
      headers: { 'Content-Type': 'application/json' },
      tags: { name: 'POST /api/auth/login' }, // để tách ngưỡng p95 riêng cho login
    },
  );
  const ok = check(res, {
    'POST /api/auth/login → 200': (r) => r.status === 200,
  });
  if (!ok) {
    console.error(`Login FAILED (HTTP ${res.status}). Kiểm tra E2E_USER/E2E_PASS.`);
    return { token: null };
  }
  return { token: res.json('accessToken') };
}

/** Header Authorization Bearer; trả {} nếu không có token. */
export function authHeader(token) {
  return token ? { Authorization: `Bearer ${token}` } : {};
}

/**
 * Params chuẩn cho mọi request: tag `name` để phân loại threshold theo endpoint
 * (vd 'http_req_duration{name:GET /api/services}') + token tuỳ chọn.
 */
export function opts(name, token) {
  return { tags: { name }, headers: authHeader(token) };
}

/** Think time ngẫu nhiên 1–3s (mặc định) — giả lập nhịp người dùng thật. */
export function thinkTime(min = 1, max = 3) {
  sleep(min + Math.random() * (max - min));
}

/** Check phổ biến: HTTP status = 200. Trả về boolean để hiện trong summary. */
export function checkOk(res, name) {
  const label = name || 'request';
  return check(res, {
    [`${label} → 200`]: (r) => r.status === 200,
  });
}

/** GET lần lượt toàn bộ endpoint catalogue public (có check + tag per-endpoint). */
export function getPublicEndpoints() {
  for (const path of PUBLIC_PATHS) {
    const res = http.get(`${BASE_URL}${path}`, opts(`GET ${path}`));
    checkOk(res, `GET ${path}`);
  }
}
