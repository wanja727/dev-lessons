package lab.devlessons.batch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import lab.devlessons.batch.ImportJobConfig.FailureSwitch;
import lab.devlessons.batch.ImportJobConfig.WriteLog;
import lab.devlessons.support.CiOutput;
import lab.devlessons.support.PostgresContainerConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.ChunkListener;
import org.springframework.batch.core.Job;
import org.springframework.batch.core.JobExecution;
import org.springframework.batch.core.JobParameters;
import org.springframework.batch.core.JobParametersBuilder;
import org.springframework.batch.core.SkipListener;
import org.springframework.batch.core.Step;
import org.springframework.batch.core.StepExecution;
import org.springframework.batch.core.configuration.annotation.StepScope;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.launch.JobLauncher;
import org.springframework.batch.core.repository.JobInstanceAlreadyCompleteException;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.repository.dao.DefaultExecutionContextSerializer;
import org.springframework.batch.core.scope.context.ChunkContext;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.item.ExecutionContext;
import org.springframework.batch.item.ItemReader;
import org.springframework.batch.item.ItemWriter;
import org.springframework.batch.item.support.ListItemReader;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.dao.TransientDataAccessResourceException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 레슨 "스프링 배치"(S15)가 보여 줄 실제 출력을 남긴다. 겉 동작(청크, 실패와 재시작, skip)은 예전 테스트 SpringBatchTest도 확인한다.
 * 여기서는 같은 Job(ImportJobConfig)의 커밋 수와 메타데이터 테이블 값을 기록하고, 안쪽 동작은 같은 모양의 Step에 기록 장치(리스너)를
 * 단 Job(아래 TraceJobs)으로 확인한다: 청크 하나가 트랜잭션 하나이고 메타데이터도 그 트랜잭션에서 함께 커밋된다, 재시작은 리더가
 * 컨텍스트의 read.count를 읽어 건너뛴다, skip은 청크를 롤백하고 나쁜 항목을 뺀 채 다시 처리한다, retry도 롤백 뒤 다시 처리한다.
 */
@SpringBootTest
@Import(PostgresContainerConfig.class)
class SpringBatchLessonTest {

    private static final String LESSON = "spring-batch";

    @Autowired JobLauncher launcher;
    @Autowired @Qualifier("importJob") Job importJob;
    @Autowired @Qualifier("skipJob") Job skipJob;
    @Autowired @Qualifier("traceJob") Job traceJob;
    @Autowired @Qualifier("traceSkipJob") Job traceSkipJob;
    @Autowired @Qualifier("traceSkipLimitJob") Job traceSkipLimitJob;
    @Autowired @Qualifier("traceRetryJob") Job traceRetryJob;
    @Autowired @Qualifier("traceRetryFailJob") Job traceRetryFailJob;
    @Autowired @Qualifier("traceDateJob") Job traceDateJob;
    @Autowired @Qualifier("traceNoParamJob") Job traceNoParamJob;
    @Autowired JdbcTemplate jdbc;
    @Autowired FailureSwitch failureSwitch;
    @Autowired WriteLog writeLog;
    @Autowired BatchTrace trace;
    @Autowired PlatformTransactionManager txManager;

    @BeforeEach
    void setUp() {
        jdbc.execute("create table if not exists batch_target (value int primary key)");
        jdbc.execute("delete from batch_target");
        jdbc.execute("create table if not exists batch_trace_target (value int primary key)");
        jdbc.execute("delete from batch_trace_target");
        failureSwitch.failOn = null;
        writeLog.sizes.clear();
        trace.reset();
    }

    private static JobParameters params() {
        return new JobParametersBuilder().addString("run", UUID.randomUUID().toString()).toJobParameters();
    }

    private static StepExecution step(JobExecution run) {
        return run.getStepExecutions().iterator().next();
    }

    private int rows() {
        return jdbc.queryForObject("select count(*) from batch_target", Integer.class);
    }

    private int traceRows() {
        return jdbc.queryForObject("select count(*) from batch_trace_target", Integer.class);
    }

    @Test
    @DisplayName("청크 10으로 25건: writer는 10, 10, 5건, 커밋은 청크 수만큼")
    void chunks() throws Exception {
        JobExecution run = launcher.run(importJob, params());
        StepExecution s = step(run);

        assertThat(writeLog.sizes).containsExactly(10, 10, 5);
        assertThat(rows()).isEqualTo(25);
        CiOutput.record(LESSON, "chunks", "청크 크기 10, 읽을 항목 25건\nwriter가 받은 건수: " + writeLog.sizes
                + "\n읽음 " + s.getReadCount() + ", 씀 " + s.getWriteCount() + ", 커밋 " + s.getCommitCount() + "번"
                + "\n상태: " + run.getStatus() + ", 저장된 행: " + rows());
    }

    @Test
    @DisplayName("17번째에서 실패하면 1~10만 남고, 같은 파라미터로 다시 실행하면 11번부터 읽어 15건만 처리한다")
    void failAndRestart() throws Exception {
        JobParameters p = params();
        failureSwitch.failOn = 17;
        JobExecution first = launcher.run(importJob, p);
        int afterFail = rows();
        StepExecution s1 = step(first);
        Map<String, Object> meta = jdbc.queryForMap(
                "select status, read_count, write_count, commit_count, rollback_count from batch_step_execution where step_execution_id = ?",
                s1.getId());

        failureSwitch.failOn = null;
        JobExecution second = launcher.run(importJob, p);
        StepExecution s2 = step(second);

        assertThat(first.getStatus()).isEqualTo(BatchStatus.FAILED);
        assertThat(afterFail).isEqualTo(10);
        assertThat(second.getStatus()).isEqualTo(BatchStatus.COMPLETED);
        assertThat(second.getJobInstance().getInstanceId()).isEqualTo(first.getJobInstance().getInstanceId());
        assertThat(s2.getReadCount()).isEqualTo(15);
        assertThat(rows()).isEqualTo(25);
        String metaLine = List.of("status", "read_count", "write_count", "commit_count", "rollback_count").stream()
                .map(k -> k + "=" + meta.get(k)).collect(Collectors.joining(", "));
        CiOutput.record(LESSON, "restart", "첫 실행: 17번째 항목에서 실패 → 상태 " + first.getStatus()
                + "\n  저장된 행: " + afterFail + "개 (1~10)"
                + "\n  batch_step_execution: " + metaLine
                + "\n같은 파라미터로 다시 실행 → 상태 " + second.getStatus()
                + "\n  같은 JobInstance? " + (second.getJobInstance().getInstanceId() == first.getJobInstance().getInstanceId())
                + "\n  이번에 읽은 건수: " + s2.getReadCount() + " (11~25)"
                + "\n  저장된 행: " + rows() + "개 (중복 없음)");
    }

    @Test
    @DisplayName("완료된 JobInstance를 같은 파라미터로 다시 돌리면 JobInstanceAlreadyCompleteException, skip은 잘못된 3건을 건너뛴다")
    void completedAndSkip() throws Exception {
        JobParameters p = params();
        launcher.run(importJob, p);
        String again;
        try {
            launcher.run(importJob, p);
            again = "실행됨";
        } catch (JobInstanceAlreadyCompleteException e) {
            again = e.getClass().getSimpleName();
        }
        jdbc.execute("delete from batch_target");
        JobExecution skip = launcher.run(skipJob, params());

        assertThat(again).isEqualTo("JobInstanceAlreadyCompleteException");
        assertThat(skip.getStatus()).isEqualTo(BatchStatus.COMPLETED);
        assertThat(step(skip).getProcessSkipCount()).isEqualTo(3);
        assertThatThrownBy(() -> launcher.run(importJob, p)).isInstanceOf(JobInstanceAlreadyCompleteException.class);
        CiOutput.record(LESSON, "complete-skip", "완료된 Job을 같은 파라미터로 다시 실행 → " + again
                + "\n\nskip(IllegalArgumentException), skipLimit 5, 7의 배수는 잘못된 데이터\n상태 " + skip.getStatus()
                + ", 건너뜀 " + step(skip).getProcessSkipCount() + "건, 저장된 행 " + rows() + "개");
    }

    @Test
    @DisplayName("청크 하나 안: 트랜잭션을 열고 10건을 읽고 처리한 뒤 한 번 쓰고, 메타데이터까지 같은 트랜잭션에서 커밋한다")
    void insideOneChunk() throws Exception {
        trace.snapshotChunks = 1;
        trace.recordChunks = 1;
        JobExecution run = launcher.run(traceJob, params());

        assertThat(run.getStatus()).isEqualTo(BatchStatus.COMPLETED);
        assertThat(trace.text()).contains("트랜잭션 안? true", "read 1~10", "process 1~10", "write 10건");
        assertThat(trace.text()).contains("같은 트랜잭션: 행 10, commit_count 1, read.count 10");
        assertThat(trace.text()).contains("다른 커넥션: 행 0, commit_count 0, read.count 0");
        assertThat(trace.text()).contains("afterChunk: 트랜잭션 안? false");
        CiOutput.record(LESSON, "chunk-inside", "트랜잭션 매니저: " + txManager.getClass().getSimpleName()
                + "\n[첫 청크]\n" + trace.text());
    }

    @Test
    @DisplayName("실패한 청크는 데이터와 메타데이터가 함께 롤백되고, 재시작하면 리더가 컨텍스트의 read.count(10)를 읽어 11번부터 읽는다")
    void insideRollbackAndRestart() throws Exception {
        JobParameters p = params();
        trace.failOn = 17;
        trace.recordChunks = 2;
        trace.skipChunks = 1;
        JobExecution first = launcher.run(traceJob, p);
        String failText = trace.text();

        trace.reset();
        trace.recordChunks = 1;
        JobExecution second = launcher.run(traceJob, p);
        String restartText = trace.text();

        assertThat(first.getStatus()).isEqualTo(BatchStatus.FAILED);
        assertThat(failText).contains("read 11~20", "process 17 → 예외", "롤백", "다른 커넥션: 행 10, commit_count 1, read.count 10");
        assertThat(second.getStatus()).isEqualTo(BatchStatus.COMPLETED);
        assertThat(restartText).contains("open: 컨텍스트의 traceReader.read.count=10", "jumpToItem(10)", "read 11~20");
        assertThat(traceRows()).isEqualTo(25);

        long instanceId = first.getJobInstance().getInstanceId();
        assertThat(second.getJobInstance().getInstanceId()).isEqualTo(instanceId);
        StringBuilder meta = new StringBuilder();
        Map<String, Object> inst = jdbc.queryForMap(
                "select job_instance_id, job_name, job_key from batch_job_instance where job_instance_id = ?", instanceId);
        meta.append("BATCH_JOB_INSTANCE: ").append(inst.get("job_name"))
                .append(", job_key ").append(inst.get("job_key").toString(), 0, 8).append("…");
        List<Map<String, Object>> execs = jdbc.queryForList(
                "select job_execution_id, status from batch_job_execution where job_instance_id = ? order by job_execution_id",
                instanceId);
        assertThat(execs).hasSize(2);
        int n = 0;
        for (Map<String, Object> e : execs) {
            n++;
            long execId = ((Number) e.get("job_execution_id")).longValue();
            meta.append("\n  BATCH_JOB_EXECUTION ").append(n).append("번째: ").append(e.get("status"));
            for (Map<String, Object> s : jdbc.queryForList(
                    "select step_execution_id, status, read_count, write_count, commit_count, rollback_count"
                            + " from batch_step_execution where job_execution_id = ?", execId)) {
                String ctx = jdbc.queryForObject(
                        "select short_context from batch_step_execution_context where step_execution_id = ?",
                        String.class, s.get("step_execution_id"));
                meta.append("\n    BATCH_STEP_EXECUTION: ").append(s.get("status"))
                        .append(", read ").append(s.get("read_count"))
                        .append(", write ").append(s.get("write_count"))
                        .append(", commit ").append(s.get("commit_count"))
                        .append(", rollback ").append(s.get("rollback_count"))
                        .append("\n      컨텍스트: traceReader.read.count=").append(readCount(ctx));
            }
        }
        CiOutput.record(LESSON, "rollback-inside", "[첫 실행의 둘째 청크]\n" + failText);
        CiOutput.record(LESSON, "restart-inside", "[같은 파라미터로 다시 실행, 첫 청크]\n" + restartText
                + "\n\n[다 끝난 뒤 메타데이터 테이블]\n" + meta);
    }

    @Test
    @DisplayName("JobInstance는 Job 이름과 식별 파라미터로 정해진다. 완료된 것은 다시 돌지 않고, 식별 파라미터가 없으면 다시 돌려도 Step을 건너뛴다")
    void jobInstanceIdentity() throws Exception {
        JobParameters d25 = new JobParametersBuilder().addLocalDate("date", LocalDate.of(2026, 11, 25)).toJobParameters();
        JobExecution r1 = launcher.run(traceDateJob, d25);
        String readerSaw = trace.text();
        String sameAgain;
        try {
            launcher.run(traceDateJob, d25);
            sameAgain = "실행됨";
        } catch (JobInstanceAlreadyCompleteException e) {
            sameAgain = e.getClass().getSimpleName() + ": " + e.getMessage();
        }
        JobParameters d25Other = new JobParametersBuilder()
                .addLocalDate("date", LocalDate.of(2026, 11, 25))
                .addString("requestedBy", "admin", false)
                .toJobParameters();
        String nonIdentifying;
        try {
            launcher.run(traceDateJob, d25Other);
            nonIdentifying = "실행됨";
        } catch (JobInstanceAlreadyCompleteException e) {
            nonIdentifying = e.getClass().getSimpleName();
        }
        JobExecution r3 = launcher.run(traceDateJob,
                new JobParametersBuilder().addLocalDate("date", LocalDate.of(2026, 11, 26)).toJobParameters());
        int instances = jdbc.queryForObject(
                "select count(*) from batch_job_instance where job_name = 'traceDateJob'", Integer.class);

        JobExecution e1 = launcher.run(traceNoParamJob, new JobParameters());
        JobExecution e2 = launcher.run(traceNoParamJob, new JobParameters());
        long readInSecond = e2.getStepExecutions().stream().mapToLong(StepExecution::getReadCount).sum();

        assertThat(r1.getStatus()).isEqualTo(BatchStatus.COMPLETED);
        assertThat(readerSaw).contains("2026-11-25");
        assertThat(sameAgain).startsWith("JobInstanceAlreadyCompleteException");
        assertThat(nonIdentifying).isEqualTo("JobInstanceAlreadyCompleteException");
        assertThat(r3.getStatus()).isEqualTo(BatchStatus.COMPLETED);
        assertThat(r3.getJobInstance().getInstanceId()).isNotEqualTo(r1.getJobInstance().getInstanceId());
        assertThat(instances).isEqualTo(2);
        assertThat(e2.getJobInstance().getInstanceId()).isEqualTo(e1.getJobInstance().getInstanceId());
        assertThat(readInSecond).isZero();

        CiOutput.record(LESSON, "identity", "date=2026-11-25로 실행 → " + r1.getStatus() + "\n  " + readerSaw.strip()
                + "\n같은 date로 다시 → " + sameAgain
                + "\n같은 date, 식별에 안 쓰는 requestedBy만 다르게 → " + nonIdentifying
                + "\ndate=2026-11-26으로 실행 → " + r3.getStatus() + " (새 JobInstance)"
                + "\ntraceDateJob의 BATCH_JOB_INSTANCE 행: " + instances + "개");
        CiOutput.record(LESSON, "no-params", "파라미터 없이 첫 실행 → " + e1.getStatus()
                + ", 읽음 " + step(e1).getReadCount()
                + "\n파라미터 없이 두 번째 실행 → " + e2.getStatus()
                + ", 같은 JobInstance? " + (e2.getJobInstance().getInstanceId() == e1.getJobInstance().getInstanceId())
                + "\n  이번 실행의 Step 실행 " + e2.getStepExecutions().size() + "개, 읽음 " + readInSecond);
    }

    @Test
    @DisplayName("skip: 7이 든 청크를 롤백하고 7을 뺀 채 다시 처리한다. 한도를 넘으면 Step이 실패한다")
    void insideSkip() throws Exception {
        trace.recordChunks = 1;
        JobExecution run = launcher.run(traceSkipJob, params());
        StepExecution s = step(run);
        String chunkText = trace.text();
        int processCalls = trace.processCalls.get();
        int saved = traceRows();

        assertThat(run.getStatus()).isEqualTo(BatchStatus.COMPLETED);
        assertThat(s.getProcessSkipCount()).isEqualTo(3);
        assertThat(saved).isEqualTo(22);
        assertThat(trace.skipped).containsExactly(7, 14, 21);
        // 첫 청크: 1~7을 처리하다 7에서 롤백, 7을 뺀 9건을 다시 처리한다 (processor 7번 + 9번 = 16번)
        assertThat(chunkText).contains("process 1~6\nprocess 7 → 예외\n롤백", "process 1~6\nprocess 8~10\nwrite 9건");
        assertThat(processCalls).isEqualTo(34);
        CiOutput.record(LESSON, "skip-inside", "[첫 청크]\n" + chunkText
                + "\n\n[Step 전체] 상태 " + run.getStatus()
                + ", processor 호출 " + processCalls + "번(항목은 25건)"
                + "\nrollback_count " + s.getRollbackCount() + ", process_skip_count " + s.getProcessSkipCount()
                + ", commit_count " + s.getCommitCount()
                + "\nwriter가 받은 건수: " + trace.writeSizes + ", 저장된 행 " + saved
                + "\nSkipListener가 받은 항목: " + trace.skipped);

        jdbc.execute("delete from batch_trace_target");
        trace.reset();
        JobParameters overParams = params();
        JobExecution over = launcher.run(traceSkipLimitJob, overParams);
        StepExecution so = step(over);
        Throwable cause = so.getFailureExceptions().get(0);
        int rowsAfterOver = traceRows();
        assertThat(over.getStatus()).isEqualTo(BatchStatus.FAILED);
        assertThat(cause).isInstanceOf(org.springframework.batch.core.step.skip.SkipLimitExceededException.class);
        assertThat(rowsAfterOver).isEqualTo(18);
        // 같은 파라미터로 다시 실행하면 셋째 청크(21번째)부터 이어 읽는다
        JobExecution again = launcher.run(traceSkipLimitJob, overParams);
        assertThat(again.getJobInstance().getInstanceId()).isEqualTo(over.getJobInstance().getInstanceId());
        assertThat(step(again).getReadCount()).isEqualTo(5);
        CiOutput.record(LESSON, "skip-limit", "skipLimit(2), 잘못된 데이터는 7, 14, 21\n상태 " + over.getStatus()
                + ", 저장된 행 " + rowsAfterOver + "개"
                + "\n" + cause.getClass().getName() + ": " + cause.getMessage()
                + (cause.getCause() != null ? "\nCaused by: " + cause.getCause().getClass().getName() + ": " + cause.getCause().getMessage() : ""));
    }

    @Test
    @DisplayName("retry: 일시적 오류가 나면 청크를 롤백하고 다시 처리한다. retryLimit(3)이면 한 항목을 세 번까지 해 본다")
    void insideRetry() throws Exception {
        trace.recordChunks = 1;
        trace.failTimes = 2;
        JobExecution ok = launcher.run(traceRetryJob, params());
        StepExecution s = step(ok);
        String chunkText = trace.text();
        int item5 = trace.item5Calls.get();
        assertThat(ok.getStatus()).isEqualTo(BatchStatus.COMPLETED);
        assertThat(item5).isEqualTo(3);
        assertThat(s.getRollbackCount()).isEqualTo(2);
        assertThat(chunkText).contains("롤백\n  롤백 뒤 다른 커넥션: 행 0, commit_count 0, read.count 0\nbeforeChunk: 트랜잭션 안? true\nprocess 1~4");
        assertThat(traceRows()).isEqualTo(25);
        CiOutput.record(LESSON, "retry-inside", "retryLimit(3), 5번 항목은 처음 두 번 일시적 오류\n[첫 청크]\n" + chunkText
                + "\n\n[Step 전체] 상태 " + ok.getStatus() + ", 5번을 처리한 횟수 " + item5
                + ", rollback_count " + s.getRollbackCount() + ", 저장된 행 " + traceRows());

        jdbc.execute("delete from batch_trace_target");
        trace.reset();
        trace.failTimes = Integer.MAX_VALUE;
        JobExecution fail = launcher.run(traceRetryFailJob, params());
        StepExecution sf = step(fail);
        Throwable cause = sf.getFailureExceptions().get(0);
        assertThat(fail.getStatus()).isEqualTo(BatchStatus.FAILED);
        assertThat(trace.item5Calls.get()).isEqualTo(3);
        CiOutput.record(LESSON, "retry-exhausted", "retryLimit(3), 5번 항목은 늘 일시적 오류\n상태 " + fail.getStatus()
                + ", 5번을 처리한 횟수 " + trace.item5Calls.get() + ", 저장된 행 " + traceRows() + "개"
                + "\n" + cause.getClass().getName() + ": " + cause.getMessage());
    }

    @Test
    @DisplayName("jobParameters를 읽는 빈에 @StepScope가 없으면 컨테이너가 뜰 때 실패한다")
    void jobParametersWithoutStepScope() {
        Throwable root;
        try (var ctx = new AnnotationConfigApplicationContext(NoStepScopeConfig.class)) {
            root = null;
        } catch (Exception e) {
            root = e;
            while (root.getCause() != null) {
                root = root.getCause();
            }
        }
        assertThat(root).isNotNull();
        assertThat(root.getMessage()).contains("jobParameters");
        CiOutput.record(LESSON, "no-step-scope", root.getClass().getName() + ": " + root.getMessage());
    }

    private static Object readCount(String shortContext) {
        try {
            Map<String, Object> m = new DefaultExecutionContextSerializer()
                    .deserialize(new ByteArrayInputStream(shortContext.getBytes(StandardCharsets.UTF_8)));
            return m.getOrDefault("traceReader.read.count", "없음");
        } catch (Exception e) {
            return "읽지 못함(" + e.getClass().getSimpleName() + ")";
        }
    }

    /** @StepScope 없이 jobParameters를 읽는 빈. @Configuration을 붙이지 않아 @SpringBootTest가 이 클래스를 설정으로 쓰지 않는다 */
    static class NoStepScopeConfig {
        @Bean
        ItemReader<String> dailyReader(@Value("#{jobParameters['date']}") String date) {
            return new ListItemReader<>(List.of(date));
        }
    }

    /** 기록 장치가 남긴 줄. 같은 종류가 이어지면 "read 1~10"처럼 묶는다 */
    static class BatchTrace {
        final List<String> lines = new ArrayList<>();
        final List<Integer> writeSizes = new ArrayList<>();
        final List<Integer> skipped = new ArrayList<>();
        final AtomicInteger processCalls = new AtomicInteger();
        final AtomicInteger item5Calls = new AtomicInteger();
        volatile Integer failOn;
        volatile int failTimes;
        int recordChunks = Integer.MAX_VALUE;
        int skipChunks;
        int snapshotChunks = Integer.MAX_VALUE;
        int done;
        private String lastKind;
        private int lastFrom;
        private int lastTo;

        synchronized void reset() {
            lines.clear();
            writeSizes.clear();
            skipped.clear();
            processCalls.set(0);
            item5Calls.set(0);
            failOn = null;
            failTimes = 0;
            recordChunks = Integer.MAX_VALUE;
            skipChunks = 0;
            snapshotChunks = Integer.MAX_VALUE;
            done = 0;
            lastKind = null;
        }

        /** 지금 도는 청크(커밋을 마친 청크 수 + 1)가 기록할 범위에 드는가. 롤백 뒤 같은 청크를 다시 해도 번호는 그대로다 */
        boolean on() {
            int cur = done + 1;
            return cur > skipChunks && cur <= skipChunks + recordChunks;
        }

        synchronized void line(String s) {
            if (on()) {
                lastKind = null;
                lines.add(s);
            }
        }

        synchronized void event(String kind, Integer v) {
            if (!on() || v == null) {
                return;
            }
            if (kind.equals(lastKind) && v == lastTo + 1) {
                lastTo = v;
                lines.set(lines.size() - 1, kind + " " + lastFrom + "~" + lastTo);
                return;
            }
            lastKind = kind;
            lastFrom = v;
            lastTo = v;
            lines.add(kind + " " + v);
        }

        synchronized String text() {
            return String.join("\n", lines);
        }
    }

    /** 예제 리더(NumberReader)에 기록만 더한 리더 */
    static class TracingReader extends ImportJobConfig.NumberReader {
        private final BatchTrace trace;

        TracingReader(BatchTrace trace) {
            this.trace = trace;
            setName("traceReader");
        }

        @Override
        public void open(ExecutionContext ec) {
            String key = "traceReader.read.count";
            trace.line("open: 컨텍스트의 " + key + "=" + (ec.containsKey(key) ? ec.getInt(key) : "없음"));
            super.open(ec);
        }

        @Override
        protected void jumpToItem(int itemIndex) {
            trace.line("  → jumpToItem(" + itemIndex + "): 앞의 " + itemIndex + "건을 건너뜀");
            super.jumpToItem(itemIndex);
        }

        @Override
        protected Integer doRead() {
            Integer v = super.doRead();
            trace.event("read", v);
            return v;
        }
    }

    /** 예측의 Step과 같은 모양(청크 10, 숫자 1~25)에 기록 장치를 단 Job들. 이 테스트에만 쓰인다 */
    @TestConfiguration(proxyBeanMethods = false)
    static class TraceJobs {

        @Bean
        BatchTrace batchTrace() {
            return new BatchTrace();
        }

        @Bean
        @StepScope
        TracingReader traceReader(BatchTrace trace) {
            return new TracingReader(trace);
        }

        @Bean
        Job traceJob(JobRepository repo, PlatformTransactionManager tx, TracingReader traceReader,
                     JdbcTemplate jdbc, DataSource ds, BatchTrace trace) {
            Step step = new StepBuilder("traceStep", repo)
                    .<Integer, Integer>chunk(10, tx)
                    .reader(traceReader)
                    .processor(item -> {
                        if (item.equals(trace.failOn)) {
                            trace.line("process " + item + " → 예외");
                            throw new IllegalStateException("처리 중 실패: " + item);
                        }
                        trace.event("process", item);
                        return item;
                    })
                    .writer(traceWriter(jdbc, trace))
                    .listener(chunkTrace(jdbc, ds, trace))
                    .build();
            return new JobBuilder("traceJob", repo).start(step).build();
        }

        @Bean
        Job traceSkipJob(JobRepository repo, PlatformTransactionManager tx, TracingReader traceReader,
                         JdbcTemplate jdbc, DataSource ds, BatchTrace trace) {
            return new JobBuilder("traceSkipJob", repo).start(skipStep("traceSkipStep", 5, repo, tx, traceReader, jdbc, ds, trace)).build();
        }

        @Bean
        Job traceSkipLimitJob(JobRepository repo, PlatformTransactionManager tx, TracingReader traceReader,
                              JdbcTemplate jdbc, DataSource ds, BatchTrace trace) {
            return new JobBuilder("traceSkipLimitJob", repo).start(skipStep("traceSkipLimitStep", 2, repo, tx, traceReader, jdbc, ds, trace)).build();
        }

        private static Step skipStep(String name, int limit, JobRepository repo, PlatformTransactionManager tx,
                                     TracingReader reader, JdbcTemplate jdbc, DataSource ds, BatchTrace trace) {
            return new StepBuilder(name, repo)
                    .<Integer, Integer>chunk(10, tx)
                    .reader(reader)
                    .processor(item -> {
                        trace.processCalls.incrementAndGet();
                        if (item % 7 == 0) {
                            trace.line("process " + item + " → 예외");
                            throw new IllegalArgumentException("잘못된 데이터: " + item);
                        }
                        trace.event("process", item);
                        return item;
                    })
                    .writer(traceWriter(jdbc, trace))
                    .faultTolerant()
                    .skip(IllegalArgumentException.class)
                    .skipLimit(limit)
                    .listener(new SkipListener<Integer, Integer>() {
                        @Override
                        public void onSkipInProcess(Integer item, Throwable t) {
                            trace.skipped.add(item);
                            trace.line("SkipListener.onSkipInProcess(" + item + ") 트랜잭션 안? "
                                    + TransactionSynchronizationManager.isActualTransactionActive());
                        }
                    })
                    .listener(chunkTrace(jdbc, ds, trace))
                    .build();
        }

        @Bean
        Job traceRetryJob(JobRepository repo, PlatformTransactionManager tx, TracingReader traceReader,
                          JdbcTemplate jdbc, DataSource ds, BatchTrace trace) {
            return new JobBuilder("traceRetryJob", repo).start(retryStep("traceRetryStep", repo, tx, traceReader, jdbc, ds, trace)).build();
        }

        @Bean
        Job traceRetryFailJob(JobRepository repo, PlatformTransactionManager tx, TracingReader traceReader,
                              JdbcTemplate jdbc, DataSource ds, BatchTrace trace) {
            return new JobBuilder("traceRetryFailJob", repo).start(retryStep("traceRetryFailStep", repo, tx, traceReader, jdbc, ds, trace)).build();
        }

        private static Step retryStep(String name, JobRepository repo, PlatformTransactionManager tx,
                                      TracingReader reader, JdbcTemplate jdbc, DataSource ds, BatchTrace trace) {
            return new StepBuilder(name, repo)
                    .<Integer, Integer>chunk(10, tx)
                    .reader(reader)
                    .processor(item -> {
                        trace.processCalls.incrementAndGet();
                        if (item == 5) {
                            int n = trace.item5Calls.incrementAndGet();
                            if (n <= trace.failTimes) {
                                trace.line("process 5 → 일시적 오류 (" + n + "번째 시도)");
                                throw new TransientDataAccessResourceException("일시적 오류: " + item);
                            }
                            trace.line("process 5 → 성공 (" + n + "번째 시도)");
                            return item;
                        }
                        trace.event("process", item);
                        return item;
                    })
                    .writer(traceWriter(jdbc, trace))
                    .faultTolerant()
                    .retry(TransientDataAccessException.class)
                    .retryLimit(3)
                    .listener(chunkTrace(jdbc, ds, trace))
                    .build();
        }

        @Bean
        @StepScope
        ItemReader<String> traceDateReader(@Value("#{jobParameters['date']}") LocalDate date, BatchTrace trace) {
            trace.line("@StepScope 리더가 받은 date: " + date);
            return new ListItemReader<>(List.of(date + " 주문 1", date + " 주문 2"));
        }

        @Bean
        Job traceDateJob(JobRepository repo, PlatformTransactionManager tx,
                         @Qualifier("traceDateReader") ItemReader<String> traceDateReader) {
            Step step = new StepBuilder("traceDateStep", repo)
                    .<String, String>chunk(10, tx)
                    .reader(traceDateReader)
                    .writer(chunk -> { })
                    .build();
            return new JobBuilder("traceDateJob", repo).start(step).build();
        }

        @Bean
        @StepScope
        ItemReader<String> traceNoParamReader() {
            return new ListItemReader<>(List.of("a", "b", "c"));
        }

        @Bean
        Job traceNoParamJob(JobRepository repo, PlatformTransactionManager tx,
                            @Qualifier("traceNoParamReader") ItemReader<String> traceNoParamReader) {
            Step step = new StepBuilder("traceNoParamStep", repo)
                    .<String, String>chunk(10, tx)
                    .reader(traceNoParamReader)
                    .writer(chunk -> { })
                    .build();
            return new JobBuilder("traceNoParamJob", repo).start(step).build();
        }

        private static ItemWriter<Integer> traceWriter(JdbcTemplate jdbc, BatchTrace trace) {
            return chunk -> {
                trace.writeSizes.add(chunk.size());
                int pid = jdbc.queryForObject("select pg_backend_pid()", Integer.class);
                trace.line("write " + chunk.size() + "건 " + chunk.getItems()
                        + " 트랜잭션 안? " + TransactionSynchronizationManager.isActualTransactionActive()
                        + ", 커넥션 " + pid);
                for (Integer value : chunk) {
                    jdbc.update("insert into batch_trace_target (value) values (?)", value);
                }
            };
        }

        /** 청크마다: 트랜잭션 안에서 시작하는지, 커밋 직전에 같은 트랜잭션과 다른 커넥션이 보는 값, 커밋과 롤백 */
        private static ChunkListener chunkTrace(JdbcTemplate jdbc, DataSource ds, BatchTrace trace) {
            return new ChunkListener() {
                @Override
                public void beforeChunk(ChunkContext context) {
                    long stepId = context.getStepContext().getStepExecution().getId();
                    trace.line("beforeChunk: 트랜잭션 안? " + TransactionSynchronizationManager.isActualTransactionActive());
                    boolean snapshot = trace.done + 1 <= trace.snapshotChunks;
                    TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                        @Override
                        public void beforeCommit(boolean readOnly) {
                            if (!snapshot || !trace.on()) {
                                return;
                            }
                            int pid = jdbc.queryForObject("select pg_backend_pid()", Integer.class);
                            trace.line("커밋 직전");
                            trace.line("  같은 트랜잭션: " + view(jdbc, stepId) + " (커넥션 " + pid + ")");
                            trace.line("  다른 커넥션: " + outside(ds, stepId));
                        }

                        @Override
                        public void afterCompletion(int status) {
                            if (status == STATUS_COMMITTED) {
                                trace.line("커밋");
                            } else {
                                trace.line("롤백");
                                if (snapshot && trace.on()) {
                                    trace.line("  롤백 뒤 다른 커넥션: " + outside(ds, stepId));
                                }
                            }
                        }
                    });
                }

                @Override
                public void afterChunk(ChunkContext context) {
                    trace.line("afterChunk: 트랜잭션 안? " + TransactionSynchronizationManager.isActualTransactionActive());
                    trace.done++;
                }
            };
        }

        private static String outside(DataSource ds, long stepId) {
            try (Connection c = ds.getConnection()) {
                return view(new JdbcTemplate(new SingleConnectionDataSource(c, true)), stepId);
            } catch (Exception e) {
                return "읽지 못함: " + e;
            }
        }

        private static String view(JdbcTemplate t, long stepId) {
            int rows = t.queryForObject("select count(*) from batch_trace_target", Integer.class);
            Object commits = t.queryForObject(
                    "select commit_count from batch_step_execution where step_execution_id = ?", Object.class, stepId);
            List<String> ctx = t.queryForList(
                    "select short_context from batch_step_execution_context where step_execution_id = ?", String.class, stepId);
            return "행 " + rows + ", commit_count " + commits + ", read.count "
                    + (ctx.isEmpty() ? "없음" : readCount(ctx.get(0)));
        }
    }
}
