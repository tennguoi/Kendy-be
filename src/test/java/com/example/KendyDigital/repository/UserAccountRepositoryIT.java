package com.example.KendyDigital.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.example.KendyDigital.model.user.UserAccount;
import com.example.KendyDigital.testsupport.builder.UserAccountBuilder;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.context.ActiveProfiles;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

/**
 * Slice test {@code @DataJpaTest} cho {@link UserAccountRepository}: khoá bi quan
 * {@code findByIdForUpdate} (SELECT ... FOR UPDATE), tra cứu theo {@code publicId}
 * và ràng buộc unique email ({@code uk_users_email}) trên PostgreSQL thật.
 * <p>Flyway V1–V11 tạo schema; mỗi test method rollback trong transaction.</p>
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("integration")
@Tag("integration")
@Testcontainers
@DisplayName("UserAccountRepository — khoá ví & ràng buộc unique (PostgreSQL thật)")
class UserAccountRepositoryIT {

    @Container
    @ServiceConnection
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:17-alpine")
            .withReuse(true);

    @Autowired
    private UserAccountRepository userAccountRepository;

    @PersistenceContext
    private EntityManager entityManager;

    @Nested
    @DisplayName(" khi khoá bi quan theo id (findByIdForUpdate) ")
    class FindByIdForUpdate {

        @Test
        @DisplayName("trả đúng user đang cần khoá, kèm số dư ví")
        void findByIdForUpdate_returnsMatchingUser() {
            // given — user có số dư 150.000
            UserAccount saved = userAccountRepository.save(
                    UserAccountBuilder.aUser()
                            .withName("Người dùng ví")
                            .withBalance(150_000)
                            .build());

            // when — SELECT ... FOR UPDATE
            Optional<UserAccount> found = userAccountRepository.findByIdForUpdate(saved.getId());

            // then — đúng user vừa seed
            assertThat(found).isPresent();
            assertThat(found.get().getId()).isEqualTo(saved.getId());
            assertThat(found.get().getEmail()).isEqualTo(saved.getEmail());
            assertThat(found.get().getBalance()).isEqualByComparingTo(new BigDecimal("150000.00"));
        }

        @Test
        @DisplayName("id không tồn tại → Optional.empty, không lỗi")
        void findByIdForUpdate_returnsEmpty_whenIdUnknown() {
            // when/then
            assertThat(userAccountRepository.findByIdForUpdate(9_999_999L)).isEmpty();
        }

        @Test
        @DisplayName("sau khi clear persistence context vẫn đọc được bản ghi đã commit trong transaction")
        void findByIdForUpdate_readsFreshState_afterClear() {
            // given — lưu rồi clear PC để ép đọc từ DB
            UserAccount saved = userAccountRepository.save(
                    UserAccountBuilder.aUser().withName("Người dùng reload").build());
            entityManager.clear();

            // when — khoá bi quan + đọc lại
            Optional<UserAccount> found = userAccountRepository.findByIdForUpdate(saved.getId());

            // then — dữ liệu khớp state trong DB
            assertThat(found).isPresent();
            assertThat(found.get().getName()).isEqualTo("Người dùng reload");
        }
    }

    @Nested
    @DisplayName(" khi tra cứu theo publicId ")
    class FindByPublicId {

        @Test
        @DisplayName("trả đúng user theo publicId (UUID lộ ra API)")
        void findByPublicId_returnsMatchingUser() {
            // given
            UserAccount saved = userAccountRepository.save(
                    UserAccountBuilder.aUser().withName("Người dùng public").build());

            // when
            Optional<UserAccount> found = userAccountRepository.findByPublicId(saved.getPublicId());

            // then — đúng user, id nội bộ khớp
            assertThat(found).isPresent();
            assertThat(found.get().getId()).isEqualTo(saved.getId());
            assertThat(found.get().getPublicId()).isEqualTo(saved.getPublicId());
        }

        @Test
        @DisplayName("publicId của user khác → Optional.empty")
        void findByPublicId_returnsEmpty_whenPublicIdUnknown() {
            // when/then — UUID ngẫu nhiên không thuộc user nào
            assertThat(userAccountRepository.findByPublicId(UUID.randomUUID())).isEmpty();
        }
    }

    @Nested
    @DisplayName(" khi vi phạm ràng buộc unique email (uk_users_email) ")
    class UniqueEmail {

        @Test
        @DisplayName("chèn 2 user trùng email → DataIntegrityViolationException khi flush")
        void duplicateEmail_throwsDataIntegrityViolationException() {
            // given — user đầu tiên dùng email X
            String email = "dupe-" + UUID.randomUUID() + "@kendydigital.com";
            userAccountRepository.save(UserAccountBuilder.aUser().withEmail(email).build());
            userAccountRepository.flush();

            // and — user thứ hai cố dùng lại đúng email X (tên và publicId khác)
            UserAccount duplicate = UserAccountBuilder.aUser()
                    .withName("Bản sao trùng email")
                    .withEmail(email)
                    .build();

            // when/then — INSERT thứ hai vi phạm uk_users_email
            assertThatThrownBy(() -> userAccountRepository.saveAndFlush(duplicate))
                    .isInstanceOf(DataIntegrityViolationException.class);
        }

        @Test
        @DisplayName("hai email khác nhau → cả hai lưu thành công")
        void distinctEmails_bothPersisted() {
            // given — 2 email unique
            UserAccount first = userAccountRepository.save(UserAccountBuilder.aUser()
                    .withEmail("first-" + UUID.randomUUID() + "@kendydigital.com").build());
            UserAccount second = userAccountRepository.save(UserAccountBuilder.aUser()
                    .withEmail("second-" + UUID.randomUUID() + "@kendydigital.com").build());

            // when — flush hết xuống DB
            userAccountRepository.flush();

            // then — cả hai đều tra cứu được theo publicId
            assertThat(userAccountRepository.findByPublicId(first.getPublicId())).isPresent();
            assertThat(userAccountRepository.findByPublicId(second.getPublicId())).isPresent();
        }
    }
}
