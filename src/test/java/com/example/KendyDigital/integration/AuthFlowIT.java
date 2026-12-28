package com.example.KendyDigital.integration;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;

import com.example.KendyDigital.model.user.UserAccount;
import com.example.KendyDigital.model.user.UserStatus;
import com.example.KendyDigital.repository.UserAccountRepository;
import io.restassured.http.ContentType;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * IT luồng xác thực đầy đủ qua HTTP thật (REST Assured) trên hạ tầng
 * {@link AbstractIntegrationIT}: đăng ký → đăng nhập → /api/me → đăng xuất.
 *
 * <p>Đã đọc {@code AuthServiceImpl}: {@code register} tạo user ở trạng thái
 * {@code PENDING_VERIFY} và đăng nhập sẽ bị chặn 403 EMAIL_NOT_VERIFIED cho đến khi
 * verify email. Vì email đang tắt ({@code app.email.enabled=false}), test luồng
 * login tạo user <b>trực tiếp qua repository</b> với {@link PasswordEncoder#encode}
 * và đặt {@code status = ACTIVE} để bỏ qua bước verify email.</p>
 */
@DisplayName("Luồng xác thực: đăng ký → đăng nhập → /api/me → đăng xuất")
class AuthFlowIT extends AbstractIntegrationIT {

    private static final String PASSWORD = "Password123!";

    @LocalServerPort
    private int port;

    @Autowired
    private UserAccountRepository userAccountRepository;
    @Autowired
    private PasswordEncoder passwordEncoder;

    @Test
    @DisplayName("Đăng ký qua API tạo user mới ở trạng thái PENDING_VERIFY (chưa đăng nhập được)")
    void register_taoUserMoi_oTrangThaiPendingVerify() {
        // given — email chưa tồn tại
        String email = "auth-it-" + UUID.randomUUID() + "@example.com";

        // when — đăng ký qua endpoint public
        given().baseUri(base())
                .contentType(ContentType.JSON)
                .body(Map.of("name", "Auth IT User", "email", email, "password", PASSWORD))
                .when().post("/api/auth/register")
                .then().statusCode(200)
                .body("email", equalTo(email));

        // then — user tồn tại, chưa verify email
        UserAccount user = userAccountRepository.findByEmailIgnoreCase(email).orElseThrow();
        assertThat(user.getStatus())
                .as("Đăng ký xong phải ở PENDING_VERIFY — login sẽ bị chặn EMAIL_NOT_VERIFIED")
                .isEqualTo(UserStatus.PENDING_VERIFY);
    }

    @Test
    @DisplayName("Đăng nhập → /api/me 200 với Bearer → đăng xuất → /api/me bị từ chối 401/403")
    void login_me_logout_flow() {
        // given — user ACTIVE tạo trực tiếp qua repository (bỏ qua verify email)
        String email = "auth-flow-" + UUID.randomUUID() + "@example.com";
        UserAccount user = new UserAccount("Auth Flow User", email, null, passwordEncoder.encode(PASSWORD));
        user.setStatus(UserStatus.ACTIVE);
        userAccountRepository.save(user);

        // when — đăng nhập lấy accessToken
        String accessToken = given().baseUri(base())
                .contentType(ContentType.JSON)
                .body(Map.of("email", email, "password", PASSWORD))
                .when().post("/api/auth/login")
                .then().statusCode(200)
                .extract().path("accessToken");
        assertThat(accessToken).as("Login phải trả accessToken").isNotBlank();

        // then — /api/me với Bearer token hợp lệ = 200
        given().baseUri(base())
                .header("Authorization", "Bearer " + accessToken)
                .when().get("/api/me")
                .then().statusCode(200);

        // when — đăng xuất (revoke session)
        given().baseUri(base())
                .header("Authorization", "Bearer " + accessToken)
                .when().post("/api/auth/logout")
                .then().statusCode(200);

        // then — dùng lại token đã revoke bị từ chối
        int statusAfterLogout = given().baseUri(base())
                .header("Authorization", "Bearer " + accessToken)
                .when().get("/api/me")
                .then().extract().statusCode();
        assertThat(statusAfterLogout)
                .as("Token đã logout phải bị từ chối (401 hoặc 403)")
                .isIn(401, 403);
    }

    @Test
    @DisplayName("Đăng nhập sai mật khẩu bị từ chối 401")
    void login_saiMatKhau_biTuChoi() {
        // given — user ACTIVE với mật khẩu biết trước
        String email = "auth-wrong-" + UUID.randomUUID() + "@example.com";
        UserAccount user = new UserAccount("Auth Wrong User", email, null, passwordEncoder.encode(PASSWORD));
        user.setStatus(UserStatus.ACTIVE);
        userAccountRepository.save(user);

        // when — đăng nhập với mật khẩu sai
        int status = given().baseUri(base())
                .contentType(ContentType.JSON)
                .body(Map.of("email", email, "password", "WrongPassword999!"))
                .when().post("/api/auth/login")
                .then().extract().statusCode();

        // then
        assertThat(status).as("Sai mật khẩu phải bị từ chối 401").isEqualTo(401);
    }

    private String base() {
        return "http://localhost:" + port;
    }
}
