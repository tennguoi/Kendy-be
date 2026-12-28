package com.example.KendyDigital.testsupport;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Tiện ích lấy JWT/session token cho test tích hoá và E2E.
 *
 * <p>Gọi đúng luồng đăng nhập thật: POST /api/auth/login → accessToken.
 * Token dùng kèm header {@code Authorization: Bearer <token>}.</p>
 */
public final class JwtTestUtils {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    private JwtTestUtils() {
    }

    /** Đăng nhập và trả về accessToken; fail nhanh (IllegalStateException) nếu đăng nhập lỗi. */
    public static String login(int port, String email, String password) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/auth/login"))
                    .timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(
                            "{\"email\":\"" + email + "\",\"password\":\"" + password + "\"}"))
                    .build();
            HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new IllegalStateException("Login failed (" + response.statusCode() + "): " + response.body());
            }
            JsonNode body = OBJECT_MAPPER.readTree(response.body());
            String token = body.path("accessToken").asText(null);
            if (token == null || token.isBlank()) {
                throw new IllegalStateException("Login response has no accessToken: " + response.body());
            }
            return token;
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("Login request failed for " + email, e);
        }
    }

    /** Header Authorization chuẩn cho request theo sau. */
    public static String bearer(String accessToken) {
        return "Bearer " + accessToken;
    }
}
