# TESTING.md — Quy ước test cho KendyDigital Backend

> Tóm tắt từ `../test.md` (kế hoạch đầy đủ) dành cho dev mới — đọc xong file này là viết test đúng chuẩn ngay.
> Stack: Spring Boot 4.0.6 · Java 17 · Maven · PostgreSQL + Redis + Flyway · Jenkins CI

---

## 1. Kim tự tháp test

```
        /\        E2E (REST Assured)              ~5%  — luồng tiền/đơn hàng, HTTP thật
       /  \       IT (@SpringBootTest + Testcontainers) ~15% — PostgreSQL/Redis/Flyway thật (cần Docker)
      /----\      Slice (@WebMvcTest/@DataJpaTest/@JsonTest) ~20% — controller, repo, JSON, security
     /  Unit  \    Unit (JUnit5 + Mockito + AssertJ) ~60% — toàn bộ logic business, chạy < 10s
    /___________\   + k6: performance (smoke/load/stress/spike)
```

| Tầng | Tỷ lệ | Hậu tố | Công cụ | Đặc điểm |
|---|---|---|---|---|
| Unit | ~60% | `*Test` | JUnit 5 + Mockito + AssertJ | Không nạp Spring context, < 100ms/test |
| Slice | ~20% | `*Test` | `@WebMvcTest`, `@DataJpaTest`, `@JsonTest`, `@RestClientTest` | Nạp context thu gọn, không Docker |
| Integration | ~15% | `*IT` | `@SpringBootTest` + Testcontainers (PostgreSQL 17 + Redis 7) | Flyway chạy thật, cần Docker |
| E2E | ~5% | `*E2E` | REST Assured, HTTP thật | Chạy sau deploy staging / server local |
| Performance | — | `k6/*.js` | k6 v2 | smoke mỗi deploy, load mỗi đêm |

Ưu tiên unit test trước (137 service, constructor injection → `new Service(mock, mock)` cực dễ).

---

## 2. Quy tắc bắt buộc (mọi test mới)

1. **AAA / Given–When–Then**: mỗi test có 3 phần rõ ràng (comment `// given // when // then`), 1 hành vi / 1 lý do fail.
2. **AssertJ là mặc định**: `assertThat(...)`, `assertThatThrownBy(...)` — cấm `assertEquals` JUnit thuần trừ case đặc biệt.
3. **`@Nested`** khi > 5 test cùng chủ đề (nhóm theo hành vi); **`@ParameterizedTest`** cho MỌI boundary validation (`@CsvSource`, `@ValueSource`, `@NullAndEmptySource`).
4. **Dữ liệu unique per-test** (UUID), không phụ thuộc thứ tự, không chia sẻ state giữa các test.
5. **Không sleep** — mọi thứ bất đồng bộ dùng **Awaitility**: `await().atMost(5s).untilAsserted(() -> ...)`.
6. **Không gọi hệ thống ngoài thật**: Cloudinary, SePay, Mail, Discord, GeoIP — luôn mock ở ranh giới service.
7. **Boot 4: dùng `@MockitoBean` / `@MockitoSpyBean`** (`org.springframework.test.context.bean.override.mockito`) — `@MockBean`/`@SpyBean` đã bị XÓA khỏi Spring Boot 4.
8. **Tên test thể hiện hành vi**: `depositFails_whenAmountBelowMinimum` hoặc `@DisplayName` tiếng Việt.

Mockito nhanh: mock ở ranh giới ngoài (repository, RestClient, MailSender); service nội bộ vô hại thì dùng thật; `lenient()` khi setup chung không dùng hết.

**Bộ khung unit test chuẩn cho service:**

```java
@ExtendWith(MockitoExtension.class)
class WalletServiceTest {

    @Mock WalletRepository walletRepository;
    @InjectMocks WalletService walletService;   // constructor injection tự dây mock

    @Nested
    @DisplayName(" khi nạp tiền (deposit) ")
    class Deposit {

        @Test
        void creditsBalance_andSavesTransaction() {
            // given
            var wallet = aWallet().balance(100_000).build();
            given(walletRepository.findByUserId(USER_ID)).willReturn(Optional.of(wallet));

            // when
            walletService.deposit(USER_ID, new DepositRequest(50_000, "REF-1"));

            // then
            assertThat(wallet.getBalance()).isEqualTo(150_000);
        }
    }

    @ParameterizedTest(name = "[{index}] {0} → {1}")
    @CsvSource({
            "0,    AMOUNT_MUST_BE_POSITIVE",
            "-100, AMOUNT_MUST_BE_POSITIVE"
    })
    void rejectsInvalidAmounts(BigDecimal amount, ErrorCode expected) {
        assertThatThrownBy(() -> walletService.deposit(USER_ID, new DepositRequest(amount, "R")))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining(expected.name());
    }
}
```

**Bộ khung slice test chuẩn cho controller (Boot 4) — đã kiểm chứng chạy thật:**

```java
@WebMvcTest(CheckoutController.class)
@Import({ApiExceptionHandler.class, SecurityConfig.class,
        WebMvcSliceSupport.OAuth2ClientTestConfig.class})   // oauth2Login cần ClientRegistrationRepository
@EnableConfigurationProperties(AppSecurityProperties.class)
class CheckoutControllerTest {

    @Autowired MockMvc mockMvc;
    @MockitoBean CheckoutService checkoutService;   // ⚠️ @MockBean đã bị xóa ở Boot 4
    // Mock TẤT CẢ bean SecurityConfig cần (10 filter + 2 handler OAuth2) — xem test có sẵn
    @MockitoBean BearerTokenAuthenticationFilter bearerTokenAuthenticationFilter;
    // ... ApiKeyAuthenticationFilter, RequestIdFilter, RateLimitFilter, MaintenanceModeFilter,
    //     ServerTimeFilter, SecurityHeadersFilter, IpBanFilter, AttackPatternFilter,
    //     SecurityResponseSignalFilter, OAuth2Authentication{Success,Failure}Handler

    @BeforeEach
    void setUp() throws Exception {
        // Filter mock mặc định "nuốt" request → phải bảo pass-through thì request mới tới controller
        WebMvcSliceSupport.passThroughFilters(bearerTokenAuthenticationFilter, /* ... */);
    }

    @Test
    void returns200WithCheckoutCode_whenCheckoutValid() throws Exception {
        given(checkoutService.checkout(any(), any())).willReturn(checkoutResponse());

        mockMvc.perform(post("/api/checkout/service")
                        .with(WebMvcSliceSupport.authenticatedUser(1L, "a@b.c", UserRole.USER))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(""" {"serviceId":"...","idempotencyKey":"..."} """))
                .andExpect(status().isOk())              // controller trả DTO trực tiếp → 200, không 201
                .andExpect(jsonPath("$.checkoutCode").exists());
    }

    @Test
    void returns403_whenNoToken() { ... }  // ⚠️ KHÔNG token → 403 (Http403ForbiddenEntryPoint), không phải 401
}
```

> ⚠️ Ba bẫy đã kiểm chứng (đừng lặp lại): (1) `SecurityMockMvcRequestPostProcessors.jwt()` **không dùng được** — principal của nó là `Jwt` trong khi `CurrentUser.require()` cần `AuthenticatedUser` → dùng `WebMvcSliceSupport.authenticatedUser(...)`; (2) filter mock phải pass-through; (3) controller trả DTO trực tiếp → 200 (không có `@ResponseStatus(CREATED)`).

Phạm vi bắt buộc của từng controller test: status code đúng · validation 400 + message · phân quyền 403 theo role · shape JSON (field có/không) · exception qua `ApiExceptionHandler`.

**Ưu tiên unit test trước — nhóm P1 (tiền + xác thực, sai là mất tiền):**

1. `WalletLedgerServiceImpl` — credit/debit, pessimistic lock, chặn ví freeze, ledger balanceBefore/After
2. `DepositServiceImpl` — vòng đời nạp tiền (min 1.000đ, expiry, mã unique, IDOR)
3. `SePayWebhookServiceImpl` — idempotency webhook, match deposit, tiền vào đúng 1 lần
4. `CheckoutServiceImpl` — idempotency key, áp coupon, trừ ví/tạo deposit
5. `OrderServiceImpl` — 21 method vòng đời đơn + optimistic locking
6. `AuthServiceImpl` + `AuthTokenServiceImpl` — login/2FA/reset, session revocation
7. `CouponServiceImpl`, `AccountInventoryServiceImpl` — coupon, kho credential
8. `RateLimitFilter`, `IpBanFilter`, `BearerTokenAuthenticationFilter` — bộ lọc an ninh

---

## 3. Hậu tố file & runner tương ứng

| Hậu tố | Loại | Runner | Chạy khi |
|---|---|---|---|
| `*Test` | Unit + slice (nhanh, không Docker) | Surefire | Mọi nơi, mọi lần build |
| `*IT` | Integration Testcontainers | Failsafe, profile `-Pintegration` | Jenkins + local có Docker |
| `*E2E` | REST Assured HTTP thật | Failsafe, profile `-Pe2e` | Sau khi deploy staging / manual |

---

## 4. Lệnh chạy hằng ngày

```bash
mvn test                      # unit + slice — nhanh, KHÔNG cần Docker
mvn verify -Pintegration      # chạy *IT — CẦN Docker (Testcontainers PostgreSQL + Redis)
mvn verify -Pe2e              # chạy *E2E — trỏ server thật qua env E2E_BASE_URL
k6 run k6/smoke.js            # smoke — MỖI lần deploy, fail build nếu vi phạm ngưỡng
```

**Coverage JaCoCo**: sau `mvn verify`, mở `target/site/jacoco/index.html`.
Bật gate (chặn build nếu dưới ngưỡng): `mvn verify -Djacoco.check.skip=false` (mặc định **tắt** — cờ cũ `jacoco.check.enabled` có semantics đảo ngược, đã bỏ).
Mốc: BUNDLE 60% line / 55% branch; **package tiền (wallet, checkout, deposit, auth) gate riêng 80%**.

**k6** (thư mục `be/k6/`):

| File | Kịch bản | Khi nào chạy | Ngưỡng chính |
|---|---|---|---|
| `k6/smoke.js` | 1 VU, 30s | MỖI lần deploy | p95 < 300ms, lỗi < 1% |
| `k6/load.js` | ramp 10→50 VU, 5 phút | Hàng đêm | p95 < 800ms; services < 300, login < 500, wallet < 400 |
| `k6/stress.js` | 100→500 VU, mỗi bậc 2 phút | Theo tuần | Không gate — xuất `summary.json` (`--summary-export`) |
| `k6/spike.js` | 5→200 VU trong 30s (flash sale) | Khi có sự kiện | Lỗi ≤ 5% |

Chạy: `k6 run k6/load.js` (env `BASE_URL`, mặc định `http://localhost:8080`; env `E2E_USER`/`E2E_PASS` để đo thêm login + wallet).

---

## 5. Cấu trúc thư mục test

Mirror đúng package của `src/main`, file test nằm ở package tương ứng với class được test:

```
src/test/java/com/example/KendyDigital/
├── common/                  # mirror common (ClientIpResolverTest, ApiExceptionHandlerTest)
├── controller/              # @WebMvcTest cho từng controller
├── service/
│   ├── auth/                # mirror đúng package service
│   ├── checkout/
│   ├── wallet/
│   └── security/monitor/
├── repository/              # @DataJpaTest
├── integration/             # @SpringBootTest + Testcontainers (*IT)
│   └── AbstractIntegrationIT.java   # class cha: containers, JWT helper
├── e2e/                     # REST Assured (*E2E)
└── testsupport/             # KHÔNG chứa test
    ├── builder/             # UserAccountBuilder, OrderBuilder, CouponBuilder...
    ├── annotation/          # @IntegrationTest, @WithAdminUser...
    └── JwtTestUtils.java
```

⚠️ Cấm tạo file test ở root package — luôn mirror package.

---

## 6. Checklist review mỗi PR có test (tick đủ trước khi merge)

- [ ] Đặt đúng tầng (unit/slice/IT/E2E), đúng hậu tố `*Test`/`*IT`/`*E2E`, đúng package mirror
- [ ] AssertJ; `@Nested` khi > 5 test cùng chủ đề; `@ParameterizedTest` cho mọi boundary
- [ ] `given/when/then` (AAA) rõ ràng, 1 hành vi/test, tên test nói được hành vi
- [ ] Không sleep, không phụ thuộc thứ tự/chia sẻ state, dữ liệu unique (UUID)
- [ ] Không chạm hệ thống ngoài thật; async dùng Awaitility (không `.join()`, không polling tay)
- [ ] Boot 4: dùng `@MockitoBean`/`@MockitoSpyBean` (không `@MockBean`)
- [ ] Chạy được xanh khi chạy **đơn lẻ** lẫn **cả bộ** (`mvn test` vẫn nhanh)
- [ ] Bug đang sửa có regression test tái hiện bug (mục 8)

---

## 7. Quy trình xử lý flaky test

**Nhận diện**: test đỏ khi chạy cả bộ nhưng xanh khi chạy đơn lẻ; hoặc đỏ/xanh xen lẫn khi chạy lại nhiều lần.

1. **Quarantine ngay**: tách khỏi bộ chính (`@Tag("flaky")` + loại khỏi gate, hoặc `@Disabled` kèm issue) — không để test đỏ bám CI.
2. **Tìm nguyên nhân gốc** — các thủ phạm thường gặp:
   - Async/polling tay → thay bằng **Awaitility** (`untilAsserted`)
   - Dữ liệu chia sẻ/thứ tự chạy → dữ liệu unique per-test bằng UUID
   - Đồng hồ/thời gian thực → inject `Clock`, tránh `Instant.now()` trực tiếp
   - Shared state tĩnh, `@Transactional` kéo dài, port/seed cố định
3. **Sửa xong phải chứng minh**: chạy lại **10 lần liên tiếp phải 0 flake** (DoD của Giai đoạn 3).
4. **Cấm**: tăng timeout/retry cho "hết chuyện" — đó là che giấu bug, không phải sửa.

---

## 8. Bug production → regression test

Quy tắc: **mỗi bug production được sửa kèm 1 test tái hiện bug** (nguyên tắc số 7 trong `test.md`).

1. **Viết test TRƯỚC khi fix** — test phải **đỏ** với code cũ (chứng minh test đúng chỗ), **xanh** sau khi fix.
2. **Tên test nêu rõ tình huống lỗi**, ví dụ: `checkoutReturnsSameSession_whenIdempotencyKeyReused`, `walletDebitRejected_whenBalanceInsufficient`.
3. **Đặt ở đúng tầng của bug**: logic tính toán → unit; câu query/constraint → `*IT` (PostgreSQL thật); validate HTTP/dto → slice; cả luồng → `*E2E`.
4. Test regression **ở lại vĩnh viễn** trong bộ chính — là "vaccine" cho bug đó.

---

## 9. Tham khảo nhanh

- Kế hoạch đầy đủ (nguyên nhân, ánh xạ 30 controller, danh mục service + hành vi bắt buộc test): `../test.md`
- Phụ lục C của plan: ma trận phân quyền endpoint (permitAll / ADMIN / authenticated) + bộ lọc security
- Lỗi chung: `ApiExceptionHandler` + `common/error/` — test message/mã lỗi qua slice test
