package com.example.KendyDigital.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.restassured.http.ContentType;
import java.util.Map;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static io.restassured.RestAssured.given;

/**
 * ⚠️⚠️⚠️  CẢNH BÁO  ⚠️⚠️⚠️
 * <p>
 * E2E chạy HTTP THẬT vào server tại {@code E2E_BASE_URL} — <b>CHỈ chạy vào môi trường
 * TEST/STAGING có dữ liệu test</b> (local {@code mvn spring-boot:run} hoặc Jenkins deploy
 * staging). TUYỆT ĐỐI KHÔNG trỏ vào PROD: các test này đăng nhập bằng tài khoản thật
 * ({@code E2E_USER}/{@code E2E_PASS}) và tạo dữ liệu (đơn, phiên checkout).
 * </p>
 *
 * <p>Không khởi động Spring — chạy ngoài server thật. Bật bằng {@code mvn verify -Pe2e}
 * (Failsafe, sau khi deploy staging). Khi env chưa set, cả class bị SKIP (assumption
 * aborted), không fail build.</p>
 *
 * <p>Luồng: (1) login → accessToken; (2) GET /api/services thấy list;
 * (3) GET /api/wallet với Bearer; (4) GET /api/me với Bearer.
 * 4 test độc lập, dùng chung token tĩnh (login đúng 1 lần).</p>
 */
@Tag("e2e")
@DisplayName("E2E — luồng xem dịch vụ & ví qua HTTP thật")
class CheckoutFlowE2E {

    private static final String BASE_URI =
            java.util.Optional.ofNullable(System.getenv("E2E_BASE_URL"))
                    .filter(value -> !value.isBlank())
                    .orElse("http://localhost:8080");
    private static final String E2E_USER = System.getenv("E2E_USER");
    private static final String E2E_PASS = System.getenv("E2E_PASS");

    /** Token dùng chung giữa các test — volatile vì JUnit có thể chạy method trên thread khác. */
    private static volatile String accessToken;

    @BeforeAll
    static void requireEnvironmentVariables() {
        assumeTrue(E2E_USER != null && E2E_PASS != null,
                "E2E cần biến môi trường E2E_USER/E2E_PASS (và E2E_BASE_URL, mặc định http://localhost:8080) — bỏ qua khi chưa set");
    }

    @Test
    @DisplayName("(1) Đăng nhập → trả accessToken")
    void login_traVeAccessToken() {
        String token = ensureToken();
        assertThat(token).as("Login E2E phải trả accessToken").isNotBlank();
    }

    @Test
    @DisplayName("(2) GET /api/services — danh sách dịch vụ public xem được")
    void servicesList_public_xemDuoc() {
        ensureToken();

        String body = given().baseUri(BASE_URI)
                .when().get("/api/services")
                .then().statusCode(200)
                .extract().body().asString();
        assertThat(body).as("GET /api/services phải trả nội dung list").isNotBlank();
    }

    @Test
    @DisplayName("(3) GET /api/wallet với Bearer token — 200")
    void wallet_voiBearerToken_traVe200() {
        given().baseUri(BASE_URI)
                .header("Authorization", "Bearer " + ensureToken())
                .when().get("/api/wallet")
                .then().statusCode(200);
    }

    @Test
    @DisplayName("(4) GET /api/me với Bearer token — 200")
    void me_voiBearerToken_traVe200() {
        given().baseUri(BASE_URI)
                .header("Authorization", "Bearer " + ensureToken())
                .when().get("/api/me")
                .then().statusCode(200);
    }

    /** Login đúng 1 lần (idempotent) — các test độc lập đều gọi qua đây. */
    private static synchronized String ensureToken() {
        if (accessToken == null) {
            accessToken = given().baseUri(BASE_URI)
                    .contentType(ContentType.JSON)
                    .body(Map.of("email", E2E_USER, "password", E2E_PASS))
                    .when().post("/api/auth/login")
                    .then().statusCode(200)
                    .extract().path("accessToken");
        }
        return accessToken;
    }
}
