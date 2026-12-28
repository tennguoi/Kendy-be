package com.example.KendyDigital.service.audit;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.KendyDigital.model.audit.AuditLog;
import java.util.stream.Stream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Unit test chuỗi hash audit log — mỗi bản ghi cam kết với hash của bản ghi trước,
 * nên việc sửa/xóa/chèn bản ghi trực tiếp trong DB sẽ làm chuỗi lệch.
 *
 * <p>Kỹ thuật hash: SHA-256 trên payload {@code prevHash|actorUserId|actorRole|action|
 * targetType|targetId|metadata|ipAddress}; bản ghi đầu dùng GENESIS_HASH (64 số 0).
 * Cách xác minh giống {@code AuditIntegrityService}: tính lại hash từ bản ghi trước
 * rồi so với hash đã lưu.</p>
 */
@DisplayName("AuditHashChain — chuỗi hash audit log")
class AuditHashChainTest {

    private static AuditLog log(Long actorUserId, String actorRole, String action, String targetType,
            Long targetId, String metadata, String ipAddress) {
        AuditLog auditLog = new AuditLog(actorUserId, actorRole, action, targetType, targetId, metadata);
        if (ipAddress != null) {
            auditLog.recordIpAddress(ipAddress);
        }
        return auditLog;
    }

    @Nested
    @DisplayName(" khi tính hash của một bản ghi ")
    class Compute {

        @Test
        @DisplayName("GENESIS_HASH là 64 số 0")
        void genesisHash_is64Zeros() {
            assertThat(AuditHashChain.GENESIS_HASH).isEqualTo("0".repeat(64));
        }

        @Test
        @DisplayName("hash là chuỗi hex 64 ký tự, xác định (cùng input → cùng hash)")
        void returnsDeterministic64HexHash() {
            // given
            AuditLog entry = log(1L, "ADMIN", "LOGIN", "USER", 5L, "{}", "1.1.1.1");

            // when
            String hash = AuditHashChain.compute(AuditHashChain.GENESIS_HASH, entry);

            // then
            assertThat(hash).hasSize(64).matches("^[0-9a-f]{64}$");
            assertThat(AuditHashChain.compute(AuditHashChain.GENESIS_HASH, log(1L, "ADMIN", "LOGIN", "USER",
                    5L, "{}", "1.1.1.1"))).isEqualTo(hash);
        }

        @Test
        @DisplayName("prevHash null/rỗng → dùng GENESIS_HASH làm mốc đầu chuỗi")
        void fallsBackToGenesis_whenPrevHashMissing() {
            // given
            AuditLog entry = log(1L, "ADMIN", "LOGIN", "USER", 5L, "{}", "1.1.1.1");

            // when/then — null, rỗng và genesis cho cùng một hash
            assertThat(AuditHashChain.compute(null, entry))
                    .isEqualTo(AuditHashChain.compute(AuditHashChain.GENESIS_HASH, entry))
                    .isEqualTo(AuditHashChain.compute("", entry));
        }

        @ParameterizedTest(name = "[{index}] bản ghi bị sửa trường {0} → hash khác")
        @MethodSource("tamperedVariants")
        @DisplayName("mọi trường payload đều tham gia hash — sửa trường nào cũng bị phát hiện")
        void recomputeProducesDifferentHash_whenAnyFieldTampered(String fieldName, AuditLog tampered) {
            // given — hash gốc của bản ghi hợp lệ
            String original = AuditHashChain.compute(AuditHashChain.GENESIS_HASH,
                    log(1L, "ADMIN", "AUDIT", "USER", 5L, "{}", "1.1.1.1"));

            // when — tính lại hash trên bản ghi đã bị sửa trường fieldName
            String recomputed = AuditHashChain.compute(AuditHashChain.GENESIS_HASH, tampered);

            // then
            assertThat(recomputed).isNotEqualTo(original).hasSize(64);
        }

        static Stream<Arguments> tamperedVariants() {
            return Stream.of(
                    Arguments.of("actorUserId", log(2L, "ADMIN", "AUDIT", "USER", 5L, "{}", "1.1.1.1")),
                    Arguments.of("actorRole", log(1L, "USER", "AUDIT", "USER", 5L, "{}", "1.1.1.1")),
                    Arguments.of("action", log(1L, "ADMIN", "AUDIT_EDITED", "USER", 5L, "{}", "1.1.1.1")),
                    Arguments.of("targetType", log(1L, "ADMIN", "AUDIT", "ORDER", 5L, "{}", "1.1.1.1")),
                    Arguments.of("targetId", log(1L, "ADMIN", "AUDIT", "USER", 6L, "{}", "1.1.1.1")),
                    Arguments.of("metadata", log(1L, "ADMIN", "AUDIT", "USER", 5L, "{\"amount\":999999}",
                            "1.1.1.1")),
                    Arguments.of("ipAddress", log(1L, "ADMIN", "AUDIT", "USER", 5L, "{}", "6.6.6.6")),
                    Arguments.of("ipAddressBịXóa", log(1L, "ADMIN", "AUDIT", "USER", 5L, "{}", null)));
        }

        @Test
        @DisplayName("hash phụ thuộc vào prevHash của bản ghi trước")
        void hashDependsOnPreviousHash() {
            // given
            AuditLog entry = log(1L, "ADMIN", "LOGIN", "USER", 5L, "{}", "1.1.1.1");
            String otherPrev = "a".repeat(64);

            // when
            String fromGenesis = AuditHashChain.compute(AuditHashChain.GENESIS_HASH, entry);
            String fromOther = AuditHashChain.compute(otherPrev, entry);

            // then — cùng bản ghi nhưng nối vào chỗ khác → hash khác
            assertThat(fromOther).isNotEqualTo(fromGenesis);
        }

        @Test
        @DisplayName("các trường null được xử lý như chuỗi rỗng, không ném exception")
        void toleratesNullFields() {
            // given — bản ghi chỉ có action bắt buộc
            AuditLog minimal = log(null, null, "SYSTEM_JOB", null, null, null, null);

            // when
            String hash = AuditHashChain.compute(null, minimal);

            // then
            assertThat(hash).hasSize(64).matches("^[0-9a-f]{64}$");
        }
    }

    @Nested
    @DisplayName(" khi xác minh chuỗi nhiều bản ghi ")
    class ChainVerification {

        @Test
        @DisplayName("hash nối tiếp đúng: mỗi bản ghi dùng hash bản ghi trước làm prevHash")
        void linksEachRecord_toPreviousHash() {
            // given — chuỗi 2 bản ghi
            AuditLog first = log(1L, "ADMIN", "LOGIN", "USER", 5L, "{}", "1.1.1.1");
            AuditLog second = log(2L, "ADMIN", "WALLET_FROZEN", "USER", 5L, "{}", "1.1.1.1");

            // when
            String h1 = AuditHashChain.compute(AuditHashChain.GENESIS_HASH, first);
            String h2 = AuditHashChain.compute(h1, second);

            // then — h2 khác h1 và tái tính vẫn ra đúng h2
            assertThat(h1).isNotEqualTo(AuditHashChain.GENESIS_HASH);
            assertThat(h2).isNotEqualTo(h1);
            assertThat(AuditHashChain.compute(h1, log(2L, "ADMIN", "WALLET_FROZEN", "USER", 5L, "{}",
                    "1.1.1.1"))).isEqualTo(h2);
        }

        @Test
        @DisplayName("sửa bản ghi ở giữa → hash bản ghi đó và mọi bản ghi sau lệch → verify fail")
        void chainVerificationFails_whenMiddleRecordEdited() {
            // given — chuỗi 3 bản ghi hợp lệ
            AuditLog first = log(1L, "ADMIN", "LOGIN", "USER", 5L, "{}", "1.1.1.1");
            AuditLog second = log(2L, "ADMIN", "WALLET_FROZEN", "USER", 5L, "{\"reason\":\"fraud\"}", "1.1.1.1");
            AuditLog third = log(3L, "ADMIN", "ORDER_REFUND", "ORDER", 9L, "{}", "1.1.1.1");
            String h1 = AuditHashChain.compute(AuditHashChain.GENESIS_HASH, first);
            String h2 = AuditHashChain.compute(h1, second);
            String h3 = AuditHashChain.compute(h2, third);

            // when — kẻ tấn công sửa metadata của bản ghi giữa (trực tiếp trong DB)
            AuditLog edited = log(2L, "ADMIN", "WALLET_FROZEN", "USER", 5L, "{\"reason\":\"clean\"}", "1.1.1.1");
            String h2Recomputed = AuditHashChain.compute(h1, edited);

            // then — hash không còn khớp và bản ghi cuối cũng lệch theo
            assertThat(h2Recomputed).isNotEqualTo(h2);
            assertThat(AuditHashChain.compute(h2Recomputed, third)).isNotEqualTo(h3);
        }

        @Test
        @DisplayName("chèn bản ghi ở giữa chuỗi → hash các bản ghi sau lệch → verify fail")
        void chainVerificationFails_whenRecordInsertedInTheMiddle() {
            // given — chuỗi 2 bản ghi hợp lệ
            AuditLog first = log(1L, "ADMIN", "LOGIN", "USER", 5L, "{}", "1.1.1.1");
            AuditLog last = log(3L, "ADMIN", "ORDER_REFUND", "ORDER", 9L, "{}", "1.1.1.1");
            String h1 = AuditHashChain.compute(AuditHashChain.GENESIS_HASH, first);
            String h3 = AuditHashChain.compute(h1, last);

            // when — chèn thêm một bản ghi giả giữa chuỗi
            AuditLog injected = log(2L, "ADMIN", "FAKE_ACTION", "USER", 5L, "{}", "1.1.1.1");
            String injectedHash = AuditHashChain.compute(h1, injected);

            // then — hash đã lưu của bản ghi cuối không còn tái hiện được
            assertThat(injectedHash).hasSize(64);
            assertThat(AuditHashChain.compute(injectedHash, last)).isNotEqualTo(h3);
        }
    }
}
