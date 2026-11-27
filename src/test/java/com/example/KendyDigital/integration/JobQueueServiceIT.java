package com.example.KendyDigital.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.example.KendyDigital.model.job.JobRecord;
import com.example.KendyDigital.model.job.JobStatus;
import com.example.KendyDigital.repository.JobRecordRepository;
import com.example.KendyDigital.service.system_infrastructure.JobQueueService;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * IT hàng đợi job bất đồng bộ trên hạ tầng thật (PostgreSQL + Redis qua {@link AbstractIntegrationIT}).
 *
 * <p>Job chạy qua {@code @Async("jobExecutor")} — thay vì block bằng {@code CompletableFuture.join()}
 * (flaky khi tăng số test), mọi trạng thái được chờ bằng Awaitility.</p>
 */
@DisplayName("JobQueueService — persist trạng thái job bất đồng bộ")
class JobQueueServiceIT extends AbstractIntegrationIT {

    @Autowired
    private JobQueueService jobQueueService;

    @Autowired
    private JobRecordRepository jobRecordRepository;

    @Test
    @DisplayName("Job chạy thành công được lưu với trạng thái COMPLETED")
    void persistsCompletedStatus() {
        // given — job record được truyền vào task ngay khi task bắt đầu chạy
        AtomicReference<JobRecord> jobRef = new AtomicReference<>();
        String jobName = "successful-test-job-" + UUID.randomUUID();

        // when — chạy job, KHÔNG join()
        jobQueueService.execute(jobName, jobRef::set);

        // then — chờ bất đồng bộ: trạng thái COMPLETED phải được commit ra DB
        await().atMost(Duration.ofSeconds(10))
                .pollInterval(Duration.ofMillis(100))
                .untilAsserted(() -> {
                    JobRecord job = jobRef.get();
                    assertThat(job).as("JobRecord phải được truyền vào task").isNotNull();
                    assertThat(jobRecordRepository.findById(job.getId()))
                            .hasValueSatisfying(record ->
                                    assertThat(record.getStatus()).isEqualTo(JobStatus.COMPLETED));
                });
    }

    @Test
    @DisplayName("Task ném exception — trạng thái FAILED vẫn được lưu ngoài transaction bị rollback")
    void persistsFailedStatusOutsideRolledBackTaskTransaction() {
        // given — task fail ngay sau khi nhận được JobRecord
        AtomicReference<JobRecord> jobRef = new AtomicReference<>();
        String jobName = "failed-test-job-" + UUID.randomUUID();

        // when — chạy job thất bại, KHÔNG join() (CompletionException được nuốt trong future)
        jobQueueService.execute(jobName, job -> {
            jobRef.set(job);
            throw new IllegalStateException("expected failure");
        });

        // then — transaction của task rollback nhưng FAILED phải persist qua REQUIRES_NEW
        await().atMost(Duration.ofSeconds(10))
                .pollInterval(Duration.ofMillis(100))
                .untilAsserted(() -> {
                    JobRecord job = jobRef.get();
                    assertThat(job).as("JobRecord phải được truyền vào task trước khi fail").isNotNull();
                    assertThat(jobRecordRepository.findById(job.getId()))
                            .hasValueSatisfying(record ->
                                    assertThat(record.getStatus()).isEqualTo(JobStatus.FAILED));
                });
    }

    // Lưu ý: JobQueueService hiện KHÔNG có cơ chế timeout thật (execute không nhận timeout),
    // nên không thêm case timeout — tránh test hành vi không tồn tại.
}
