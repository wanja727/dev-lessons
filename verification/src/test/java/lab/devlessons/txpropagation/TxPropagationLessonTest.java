package lab.devlessons.txpropagation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.io.IOException;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import javax.sql.DataSource;
import lab.devlessons.support.CiOutput;
import lab.devlessons.support.PostgresContainerConfig;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.annotation.Order;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.UnexpectedRollbackException;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.interceptor.TransactionAspectSupport;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 레슨 "트랜잭션 전파와 롤백 규칙"(S11)에서 예전 테스트(propagation/PropagationTest)가 다루지 않은 주장을 확인한다.
 * 테스트에는 트랜잭션이 없다. 레슨용 빈은 @Import로만 넣는다.
 * 이 검증 프로젝트는 트랜잭션 어드바이스의 순서를 0으로 정해 두었다(audit/AuditTxConfig).
 */
@SpringBootTest
@Import({PostgresContainerConfig.class, TxPropagationLessonTest.Inner.class, TxPropagationLessonTest.Outer.class,
        TxPropagationLessonTest.OrderService.class, TxPropagationLessonTest.PointService.class,
        TxPropagationLessonTest.ImportService.class, TxPropagationLessonTest.PaymentService.class,
        TxPropagationLessonTest.FailureLog.class, TxPropagationLessonTest.InsideAuditAspect.class,
        TxPropagationLessonTest.OutsideAuditAspect.class})
class TxPropagationLessonTest {

    private static final String LESSON = "tx-propagation";
    static final String INSERT = "insert into tx_prop_row(name) values (?)";

    public static class QuietException extends RuntimeException {
        public QuietException(String m) {
            super(m);
        }
    }

    public static class SoldOutException extends Exception {
        public SoldOutException(String m) {
            super(m);
        }
    }

    // ── 안에서 본 트랜잭션: 메서드 안에서 지금 트랜잭션의 상태를 묻는다 ──
    static final List<String> SEEN = new CopyOnWriteArrayList<>();

    static void see(String where, JdbcTemplate jdbc) {
        TransactionStatus s = TransactionAspectSupport.currentTransactionStatus();
        SEEN.add("[" + where + "] 새 트랜잭션 " + s.isNewTransaction() + ", 롤백 전용 " + s.isRollbackOnly()
                + ", 커넥션 " + jdbc.queryForObject("select pg_backend_pid()", Integer.class));
    }

    /** 레슨의 예측 코드의 PointService */
    public static class PointService {
        private final JdbcTemplate jdbc;

        public PointService(JdbcTemplate jdbc) {
            this.jdbc = jdbc;
        }

        @Transactional
        public void add(long userId, int n) {
            see("add 안", jdbc);
            throw new IllegalStateException("적립 실패");
        }

        @Transactional(propagation = Propagation.REQUIRES_NEW)
        public void addNew(long userId, int n) {
            see("addNew 안", jdbc);
            jdbc.update(INSERT, "적립");
            throw new IllegalStateException("적립 실패");
        }
    }

    /** 레슨의 예측 코드의 OrderService */
    public static class OrderService {
        private final PointService pointService;
        private final JdbcTemplate jdbc;

        public OrderService(PointService pointService, JdbcTemplate jdbc) {
            this.pointService = pointService;
            this.jdbc = jdbc;
        }

        @Transactional
        public void place() {
            jdbc.update(INSERT, "주문");
            see("place 안", jdbc);
            try {
                pointService.add(1L, 100);
            } catch (RuntimeException e) {
                see("catch 뒤 place 안", jdbc);
            }
        }

        @Transactional
        public void placeNew() {
            jdbc.update(INSERT, "주문");
            see("placeNew 안", jdbc);
            try {
                pointService.addNew(1L, 100);
            } catch (RuntimeException e) {
                see("catch 뒤 placeNew 안", jdbc);
            }
        }

        /** 같은 클래스의 @Transactional 메서드를 this로 부르고 예외를 잡는다 */
        @Transactional
        public void placeSelf() {
            jdbc.update(INSERT, "주문");
            try {
                this.addSelf(1L, 100);
            } catch (RuntimeException e) {
                // 넘어간다
            }
        }

        @Transactional
        public void addSelf(long userId, int n) {
            jdbc.update(INSERT, "적립");
            throw new IllegalStateException("적립 실패");
        }
    }

    /** 레슨의 코드 checked, rollbackFor */
    public static class ImportService {
        private final JdbcTemplate jdbc;

        public ImportService(JdbcTemplate jdbc) {
            this.jdbc = jdbc;
        }

        @Transactional
        public void importFile(Path file) throws IOException {
            jdbc.update(INSERT, "header");
            Files.readAllLines(file);
        }

        @Transactional(rollbackFor = Exception.class)
        public void importFileRollbackFor(Path file) throws IOException {
            jdbc.update(INSERT, "header");
            Files.readAllLines(file);
        }

        /** 규칙이 둘 다 맞으면 예외에 더 가까운 규칙이 이긴다 */
        @Transactional(rollbackFor = Exception.class, noRollbackFor = SoldOutException.class)
        public void sell() throws SoldOutException {
            jdbc.update(INSERT, "판매 시도");
            throw new SoldOutException("품절");
        }
    }

    // ── 감사 애스펙트와 트랜잭션의 겹 ──
    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.METHOD)
    public @interface AuditInside {
        boolean newTx() default false;
    }

    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.METHOD)
    public @interface AuditOutside {
    }

    static final List<String> AUDIT_SEEN = new CopyOnWriteArrayList<>();

    public static class FailureLog {
        private final JdbcTemplate jdbc;

        public FailureLog(JdbcTemplate jdbc) {
            this.jdbc = jdbc;
        }

        @Transactional
        public void write(String msg) {
            jdbc.update("insert into tx_prop_audit(msg) values (?)", msg);
        }

        @Transactional(propagation = Propagation.REQUIRES_NEW)
        public void writeNew(String msg) {
            jdbc.update("insert into tx_prop_audit(msg) values (?)", msg);
        }
    }

    /** 트랜잭션 어드바이스(0)보다 뒤 칸, 곧 트랜잭션 안쪽 겹 */
    @Aspect
    @Order(10)
    public static class InsideAuditAspect {
        private final FailureLog log;

        public InsideAuditAspect(FailureLog log) {
            this.log = log;
        }

        @Around("@annotation(audit)")
        public Object around(ProceedingJoinPoint jp, AuditInside audit) throws Throwable {
            try {
                return jp.proceed();
            } catch (RuntimeException e) {
                AUDIT_SEEN.add(String.valueOf(TransactionSynchronizationManager.isActualTransactionActive()));
                if (audit.newTx()) {
                    log.writeNew("결제 실패");
                } else {
                    log.write("결제 실패");
                }
                throw e;
            }
        }
    }

    /** 트랜잭션 어드바이스(0)보다 앞 칸, 곧 트랜잭션 바깥 겹 */
    @Aspect
    @Order(-10)
    public static class OutsideAuditAspect {
        private final FailureLog log;

        public OutsideAuditAspect(FailureLog log) {
            this.log = log;
        }

        @Around("@annotation(audit)")
        public Object around(ProceedingJoinPoint jp, AuditOutside audit) throws Throwable {
            try {
                return jp.proceed();
            } catch (RuntimeException e) {
                AUDIT_SEEN.add(String.valueOf(TransactionSynchronizationManager.isActualTransactionActive()));
                log.write("결제 실패");
                throw e;
            }
        }
    }

    public static class PaymentService {
        private final JdbcTemplate jdbc;

        public PaymentService(JdbcTemplate jdbc) {
            this.jdbc = jdbc;
        }

        @Transactional
        @AuditInside
        public void payInside() {
            jdbc.update(INSERT, "결제");
            throw new IllegalStateException("한도 초과");
        }

        @Transactional
        @AuditInside(newTx = true)
        public void payInsideNew() {
            jdbc.update(INSERT, "결제");
            throw new IllegalStateException("한도 초과");
        }

        @Transactional
        @AuditOutside
        public void payOutside() {
            jdbc.update(INSERT, "결제");
            throw new IllegalStateException("한도 초과");
        }
    }

    public static class Inner {
        private final JdbcTemplate jdbc;

        public Inner(JdbcTemplate jdbc) {
            this.jdbc = jdbc;
        }

        int pid() {
            return jdbc.queryForObject("select pg_backend_pid()", Integer.class);
        }

        @Transactional
        public int requiredPid() {
            return pid();
        }

        @Transactional(propagation = Propagation.REQUIRES_NEW)
        public int requiresNewPid() {
            return pid();
        }

        /** 리포지토리의 저장처럼, @Transactional 메서드 안에서 유니크 제약을 어긴다 */
        @Transactional
        public void insertCoupon(String code) {
            jdbc.update("insert into tx_prop_coupon(code) values (?)", code);
        }

        /** REQUIRES_NEW로 따로 연 안쪽이 행을 넣고 런타임 예외를 던진다 */
        @Transactional(propagation = Propagation.REQUIRES_NEW)
        public void requiresNewFail(String name) {
            jdbc.update(INSERT, name);
            throw new IllegalStateException("적립 실패");
        }

        @Transactional(noRollbackFor = QuietException.class)
        public void quietFail(String name) {
            jdbc.update(INSERT, name);
            throw new QuietException("기록만 하고 넘어갈 실패");
        }
    }

    public static class Outer {
        private final Inner inner;
        private final JdbcTemplate jdbc;

        public Outer(Inner inner, JdbcTemplate jdbc) {
            this.inner = inner;
            this.jdbc = jdbc;
        }

        @Transactional
        public List<Integer> pids() {
            int outer = inner.pid();
            return List.of(outer, inner.requiredPid(), inner.requiresNewPid());
        }

        /** 입금 단계. SQL을 보내기 전에 자바 예외로 실패한다(받는 계좌가 막혀 있음) */
        void deposit() {
            throw new IllegalStateException("받는 계좌가 막혀 있어요");
        }

        /** 레슨의 코드 swallow: 같은 메서드 안에서 잡고 삼킨다 */
        @Transactional
        public void transferSwallow() {
            jdbc.update(INSERT, "출금");
            try {
                deposit();
            } catch (Exception e) {
                // 로그만 남긴다
            }
        }

        @Transactional
        public void transferRollbackOnly() {
            jdbc.update(INSERT, "출금");
            try {
                deposit();
            } catch (Exception e) {
                TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
            }
        }

        @Transactional
        public void transferRethrow() {
            jdbc.update(INSERT, "출금");
            try {
                deposit();
            } catch (IllegalStateException e) {
                throw new IllegalStateException("이체 실패", e);
            }
        }

        /** PostgreSQL: 트랜잭션 안에서 SQL 자체가 실패하면, 자바에서 삼켜도 그 트랜잭션은 커밋되지 않는다 */
        @Transactional
        public void transferSwallowSqlError() {
            jdbc.update(INSERT, "출금");
            try {
                jdbc.update("insert into tx_prop_row(name) values (null)"); // NOT NULL 위반
            } catch (DataIntegrityViolationException e) {
                // 로그만 남긴다
            }
        }

        /** 합류한 안쪽 @Transactional 메서드의 중복 예외를 잡고 넘어가려 한다 */
        @Transactional
        public void issueIgnoringDuplicate() {
            jdbc.update(INSERT, "발급 시도");
            try {
                inner.insertCoupon("WELCOME");
            } catch (DataIntegrityViolationException e) {
                // 중복이면 넘어간다
            }
        }

        /** REQUIRES_NEW 안쪽의 예외를 잡지 않는다 */
        @Transactional
        public void callRequiresNewUncaught() {
            jdbc.update(INSERT, "주문");
            inner.requiresNewFail("적립");
        }

        /** REQUIRES_NEW 안쪽의 예외를 잡는다 */
        @Transactional
        public void callRequiresNewCaught() {
            jdbc.update(INSERT, "주문");
            try {
                inner.requiresNewFail("적립");
            } catch (IllegalStateException e) {
                // 넘어간다
            }
        }

        @Transactional
        public void callQuiet() {
            jdbc.update(INSERT, "outer");
            try {
                inner.quietFail("inner");
            } catch (QuietException e) {
                // 넘어간다
            }
        }
    }

    @Autowired Outer outer;
    @Autowired OrderService orderService;
    @Autowired ImportService importService;
    @Autowired PaymentService paymentService;
    @Autowired JdbcTemplate jdbc;
    @Autowired DataSource dataSource;

    @BeforeEach
    void tables() {
        jdbc.execute("create table if not exists tx_prop_row(id serial primary key, name text not null)");
        jdbc.execute("create table if not exists tx_prop_coupon(code text primary key)");
        jdbc.execute("create table if not exists tx_prop_audit(id serial primary key, msg text not null)");
        jdbc.update("delete from tx_prop_row");
        jdbc.update("delete from tx_prop_coupon");
        jdbc.update("delete from tx_prop_audit");
        SEEN.clear();
        AUDIT_SEEN.clear();
    }

    private List<String> rows() {
        return jdbc.queryForList("select name from tx_prop_row order by id", String.class);
    }

    private List<String> audits() {
        return jdbc.queryForList("select msg from tx_prop_audit order by id", String.class);
    }

    // ── 로그로 따라가기 (앞 레슨 TxProxyLessonTest와 같은 모양) ──
    private static final Map<String, Level> TRACED = new LinkedHashMap<>();

    static {
        TRACED.put("org.springframework.transaction.interceptor.TransactionInterceptor", Level.TRACE);
        TRACED.put("org.springframework.orm.jpa.JpaTransactionManager", Level.DEBUG);
        TRACED.put("org.hibernate.resource.transaction", Level.DEBUG);
    }

    interface ThrowingRunnable {
        void run() throws Throwable;
    }

    /** 실행하는 동안 인터셉터와 트랜잭션 매니저의 로그를 차례대로 모은다. 커넥션과 EntityManager를 여닫는 줄은 뺀다 */
    static List<String> trace(ThrowingRunnable r) {
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        Map<Logger, Level> before = new LinkedHashMap<>();
        TRACED.forEach((name, level) -> {
            Logger logger = (Logger) LoggerFactory.getLogger(name);
            before.put(logger, logger.getLevel());
            logger.addAppender(appender);
            logger.setLevel(level);
        });
        try {
            r.run();
        } catch (Throwable ignored) {
            // 예외로 끝나는 경우도 로그를 본다
        } finally {
            before.forEach((logger, level) -> {
                logger.detachAppender(appender);
                logger.setLevel(level);
            });
        }
        return appender.list.stream()
                .filter(e -> !e.getFormattedMessage().matches("(Opened new|Closing JPA|Exposing JPA|Found thread-bound|Not closing).*"))
                .map(e -> who(e.getLoggerName()) + clean(e.getFormattedMessage()))
                .toList();
    }

    static String who(String logger) {
        if (logger.startsWith("org.hibernate")) {
            return "[JPA] ";
        }
        return logger.endsWith("TransactionInterceptor") ? "[인터셉터] " : "[매니저] ";
    }

    static String clean(String msg) {
        return msg
                .replace("lab.devlessons.txpropagation.TxPropagationLessonTest$", "")
                .replaceAll(": PROPAGATION_\\w+,ISOLATION_DEFAULT.*", "")
                .replaceAll(" \\[[^\\]]*(SessionImpl|@)[^\\]]*\\]", "")
                .replaceAll("after exception: (?:[\\w.]+\\.)?(\\w+):.*", "after exception: $1");
    }

    private static int indexOf(List<String> lines, String part) {
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).contains(part)) {
                return i;
            }
        }
        return -1;
    }

    @Test
    @DisplayName("합류한 안쪽은 바깥과 같은 커넥션, REQUIRES_NEW 안쪽은 다른 커넥션을 쓴다")
    void connections() {
        List<Integer> pids = outer.pids();

        assertThat(pids.get(1)).isEqualTo(pids.get(0));
        assertThat(pids.get(2)).isNotEqualTo(pids.get(0));
        CiOutput.record(LESSON, "pid", "바깥 트랜잭션의 커넥션(pg_backend_pid): " + pids.get(0)
                + "\nREQUIRED 안쪽: " + pids.get(1) + "\nREQUIRES_NEW 안쪽: " + pids.get(2));
    }

    @Test
    @DisplayName("REQUIRED 안쪽은 새 트랜잭션이 아니다. 안쪽 예외에 매니저는 롤백 대신 함께 쓰는 트랜잭션에 롤백 전용을 표시하고, 바깥의 커밋이 롤백과 UnexpectedRollbackException으로 바뀐다")
    void insideRequired() {
        List<String> log = trace(() -> orderService.place());
        Throwable thrown = catchThrowable(() -> orderService.place());
        List<String> left = rows();

        assertThat(thrown).isInstanceOf(UnexpectedRollbackException.class);
        assertThat(left).isEmpty();
        assertThat(SEEN.get(0)).contains("새 트랜잭션 true, 롤백 전용 false");
        assertThat(SEEN.get(1)).contains("새 트랜잭션 false");
        assertThat(SEEN.get(2)).contains("롤백 전용 true");
        int participate = indexOf(log, "Participating in existing transaction");
        int mark = indexOf(log, "Participating transaction failed - marking existing transaction as rollback-only");
        int global = indexOf(log, "Committing JPA transaction");
        assertThat(participate).isNotNegative().isLessThan(mark);
        assertThat(mark).isLessThan(global);
        assertThat(log).noneMatch(l -> l.contains("Rolling back JPA transaction"));

        List<String> seen = SEEN.subList(SEEN.size() - 3, SEEN.size());
        CiOutput.record(LESSON, "inside-required", String.join("\n", seen)
                + "\nplace가 끝난 뒤 호출한 쪽이 받은 예외: " + thrown.getClass().getSimpleName()
                + ": " + thrown.getMessage()
                + "\n남은 행: " + left
                + "\n\n같은 호출의 트랜잭션 로그\n" + String.join("\n", log));
    }

    @Test
    @DisplayName("REQUIRES_NEW 안쪽은 새 트랜잭션이다. 매니저가 바깥을 떼어 두고(suspend) 새로 열었다가, 안쪽이 끝나면 다시 붙인다(resume)")
    void insideRequiresNew() {
        List<String> log = trace(() -> orderService.placeNew());
        List<String> left = rows();

        assertThat(left).containsExactly("주문");
        assertThat(SEEN.get(0)).contains("새 트랜잭션 true");
        assertThat(SEEN.get(1)).contains("새 트랜잭션 true");
        assertThat(SEEN.get(2)).contains("롤백 전용 false");
        String outerPid = SEEN.get(0).replaceAll(".*커넥션 ", "");
        assertThat(SEEN.get(1)).doesNotEndWith("커넥션 " + outerPid);
        assertThat(SEEN.get(2)).endsWith("커넥션 " + outerPid);
        int suspend = indexOf(log, "Suspending current transaction, creating new transaction");
        int rollback = indexOf(log, "Rolling back JPA transaction");
        int resume = indexOf(log, "Resuming suspended transaction after completion of inner transaction");
        int commit = indexOf(log, "Committing JPA transaction");
        assertThat(suspend).isNotNegative().isLessThan(rollback);
        assertThat(rollback).isLessThan(resume);
        assertThat(resume).isLessThan(commit);

        CiOutput.record(LESSON, "inside-requires-new", String.join("\n", SEEN)
                + "\n남은 행: " + left
                + "\n\n트랜잭션 로그\n" + String.join("\n", log));
    }

    @Test
    @DisplayName("같은 클래스의 @Transactional 메서드를 this로 부르면 안쪽 프록시가 없어 롤백 전용 표시도 없다. 예외를 잡으면 실패한 쪽의 행까지 커밋된다")
    void selfCallCaught() {
        Throwable thrown = catchThrowable(() -> orderService.placeSelf());

        assertThat(thrown).isNull();
        assertThat(rows()).containsExactly("주문", "적립");
        CiOutput.record(LESSON, "self-call", "placeSelf가 this.addSelf(@Transactional)를 부르고, addSelf는 '적립' insert 뒤 예외, placeSelf가 catch"
                + "\n호출한 쪽이 받은 예외: 없음\n남은 행: " + rows());
    }

    @Test
    @DisplayName("작은 풀에서 바깥 트랜잭션의 커넥션을 쥔 채 REQUIRES_NEW로 하나를 더 빌리면 모두 기다리다 시간 초과로 실패한다. 풀이 스레드 수보다 하나 크면 성공한다")
    void requiresNewExhaustsPool() throws Exception {
        List<String> small = holdAndAskOneMore(2, 2);
        List<String> enough = holdAndAskOneMore(3, 2);

        assertThat(small).allMatch(s -> s.startsWith("CannotCreateTransactionException"));
        assertThat(small.get(0)).contains("Connection is not available, request timed out after");
        assertThat(enough).containsOnly("성공");
        CiOutput.record(LESSON, "pool", "풀의 커넥션 2개, 요청 스레드 2개가 바깥 트랜잭션을 연 채 REQUIRES_NEW로 하나씩 더 빌림"
                + "\n(풀의 대기 시간 connectionTimeout = 1000ms)"
                + "\n스레드 1 → " + small.get(0)
                + "\n스레드 2 → " + small.get(1).replaceAll("\n.*", "") + " (같은 원인)"
                + "\n\n풀의 커넥션 3개(스레드 수 + 1)로 같은 일 → " + enough);
    }

    /** 풀 크기 poolSize, 스레드 threads개가 바깥 트랜잭션을 모두 연 뒤에 REQUIRES_NEW를 부른다 */
    private List<String> holdAndAskOneMore(int poolSize, int threads) throws Exception {
        HikariDataSource base = dataSource.unwrap(HikariDataSource.class);
        HikariConfig c = new HikariConfig();
        c.setJdbcUrl(base.getJdbcUrl());
        c.setUsername(base.getUsername());
        c.setPassword(base.getPassword());
        c.setMaximumPoolSize(poolSize);
        c.setMinimumIdle(poolSize);
        c.setConnectionTimeout(1000);
        c.setPoolName("lesson-pool");
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try (HikariDataSource ds = new HikariDataSource(c)) {
            DataSourceTransactionManager tm = new DataSourceTransactionManager(ds);
            TransactionTemplate outerTx = new TransactionTemplate(tm);
            TransactionTemplate innerTx = new TransactionTemplate(tm);
            innerTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
            CyclicBarrier allHoldOne = new CyclicBarrier(threads);
            CountDownLatch innerTried = new CountDownLatch(threads);
            List<Future<String>> results = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                results.add(pool.submit(() -> {
                    try {
                        outerTx.executeWithoutResult(s -> {
                            await(allHoldOne); // 모두 바깥 커넥션을 하나씩 쥘 때까지 기다린다
                            try {
                                innerTx.executeWithoutResult(s2 -> { });
                            } finally {
                                // 모두의 안쪽 시도가 끝날 때까지 바깥 커넥션을 쥐고 있는다.
                                // 먼저 실패한 스레드가 바깥 커넥션을 돌려주면, 아직 기다리던 스레드가 그것을 받아 성공해 버린다 (CI에서 한 번 그랬다)
                                innerTried.countDown();
                                awaitQuietly(innerTried);
                            }
                        });
                        return "성공";
                    } catch (RuntimeException e) {
                        Throwable cause = e.getCause();
                        return e.getClass().getSimpleName() + ": " + e.getMessage()
                                + (cause == null ? "" : "\n  원인: " + cause.getClass().getSimpleName() + ": " + cause.getMessage());
                    }
                }));
            }
            List<String> out = new ArrayList<>();
            for (Future<String> f : results) {
                out.add(f.get());
            }
            return out;
        } finally {
            pool.shutdownNow();
        }
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static void await(CyclicBarrier barrier) {
        try {
            barrier.await();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    @Test
    @DisplayName("체크 예외가 메서드 밖으로 나오면 인터셉터는 커밋한다. rollbackFor면 롤백하고, 규칙이 둘 맞으면 예외에 더 가까운 규칙이 이긴다")
    void checkedCommits() {
        Path missing = Path.of("no-such.csv");
        List<String> log = trace(() -> importService.importFile(missing));
        jdbc.update("delete from tx_prop_row");
        Throwable thrown = catchThrowable(() -> importService.importFile(missing));
        List<String> plain = rows();
        jdbc.update("delete from tx_prop_row");
        Throwable thrownRollbackFor = catchThrowable(() -> importService.importFileRollbackFor(missing));
        List<String> withRollbackFor = rows();
        jdbc.update("delete from tx_prop_row");
        Throwable soldOut = catchThrowable(() -> importService.sell());
        List<String> closest = rows();

        assertThat(thrown).isInstanceOf(NoSuchFileException.class).isInstanceOf(IOException.class);
        assertThat(thrownRollbackFor).isInstanceOf(NoSuchFileException.class);
        assertThat(soldOut).isInstanceOf(SoldOutException.class);
        assertThat(plain).containsExactly("header");
        assertThat(withRollbackFor).isEmpty();
        assertThat(closest).containsExactly("판매 시도");
        int after = indexOf(log, "after exception: NoSuchFileException");
        int commit = indexOf(log, "Initiating transaction commit");
        assertThat(after).isNotNegative().isLessThan(commit);

        CiOutput.record(LESSON, "checked", "@Transactional importFile(없는 파일)"
                + "\n호출한 쪽이 받은 예외: " + thrown.getClass().getSimpleName() + " (IOException의 하위)"
                + "\n남은 행: " + plain
                + "\n\n예외를 받은 뒤의 트랜잭션 로그\n" + String.join("\n", log.subList(after, log.size())));
        CiOutput.record(LESSON, "rules", "@Transactional(rollbackFor = Exception.class) importFile(없는 파일)"
                + "\n→ 받은 예외: " + thrownRollbackFor.getClass().getSimpleName() + ", 남은 행: " + withRollbackFor
                + "\n\n@Transactional(rollbackFor = Exception.class,\n    noRollbackFor = SoldOutException.class) sell()"
                + "\n→ 받은 예외: " + soldOut.getClass().getSimpleName() + " (Exception의 하위), 남은 행: " + closest);
    }

    @Test
    @DisplayName("트랜잭션 안쪽 겹의 감사 애스펙트가 REQUIRED로 남긴 실패 기록은 함께 롤백된다. REQUIRES_NEW로 남기거나, 애스펙트가 트랜잭션 바깥 겹이면 남는다")
    void auditAspectOrder() {
        String[] names = {"트랜잭션 안쪽 겹(@Order(10)), 기록은 REQUIRED", "트랜잭션 안쪽 겹(@Order(10)), 기록은 REQUIRES_NEW",
                "트랜잭션 바깥 겹(@Order(-10)), 기록은 REQUIRED"};
        List<ThrowingRunnable> calls = List.of(paymentService::payInside, paymentService::payInsideNew, paymentService::payOutside);
        List<String> out = new ArrayList<>();
        List<List<String>> left = new ArrayList<>();
        for (int i = 0; i < calls.size(); i++) {
            ThrowingRunnable call = calls.get(i);
            Throwable thrown = catchThrowable(call::run);
            assertThat(thrown).isInstanceOf(IllegalStateException.class);
            left.add(audits());
            out.add(names[i] + "\n  기록할 때 트랜잭션이 열려 있었나: " + AUDIT_SEEN.get(i)
                    + "\n  남은 결제 행 " + rows() + ", 남은 감사 기록 " + audits());
            assertThat(rows()).isEmpty();
            jdbc.update("delete from tx_prop_audit");
        }

        assertThat(AUDIT_SEEN).containsExactly("true", "true", "false");
        assertThat(left.get(0)).isEmpty();
        assertThat(left.get(1)).containsExactly("결제 실패");
        assertThat(left.get(2)).containsExactly("결제 실패");
        CiOutput.record(LESSON, "audit-order", "결제 메서드(@Transactional)가 행을 넣은 뒤 런타임 예외, 감사 애스펙트가 잡아 \"결제 실패\"를 기록하고 다시 던짐"
                + "\n트랜잭션 어드바이스의 순서: 0\n\n" + String.join("\n\n", out));
    }

    @Test
    @DisplayName("같은 메서드 안에서 예외를 잡고 삼키면 커밋되어 반쯤 된 변경이 남는다. 다시 던지거나 setRollbackOnly면 롤백된다")
    void swallowCommits() {
        outer.transferSwallow();
        List<String> swallow = rows();
        jdbc.update("delete from tx_prop_row");
        Throwable rollbackOnlyThrown = catchThrowable(() -> outer.transferRollbackOnly());
        List<String> rollbackOnly = rows();
        jdbc.update("delete from tx_prop_row");
        assertThatThrownBy(() -> outer.transferRethrow()).isInstanceOf(IllegalStateException.class);
        List<String> rethrow = rows();

        assertThat(swallow).containsExactly("출금");
        assertThat(rollbackOnlyThrown).isNull();
        assertThat(rollbackOnly).isEmpty();
        assertThat(rethrow).isEmpty();
        CiOutput.record(LESSON, "swallow", "catch에서 삼킴 → 남은 행 " + swallow + " (출금만 커밋됨)"
                + "\ncatch에서 setRollbackOnly() → 호출한 쪽이 받은 예외 없음, 남은 행 " + rollbackOnly
                + "\ncatch에서 다시 던짐 → 남은 행 " + rethrow);
    }

    @Test
    @DisplayName("PostgreSQL에서는 트랜잭션 안의 SQL 오류를 자바에서 삼켜도 그 트랜잭션의 변경이 남지 않는다")
    void postgresAbortedTransaction() {
        Throwable thrown = null;
        try {
            outer.transferSwallowSqlError();
        } catch (Exception e) {
            thrown = e;
        }

        assertThat(rows()).isEmpty();
        CiOutput.record(LESSON, "pg-aborted", "출금 insert 뒤 입금 insert가 NOT NULL 위반, 자바에서 catch하고 정상 종료\n호출한 쪽이 받은 예외: "
                + (thrown == null ? "없음" : thrown.getClass().getSimpleName()) + "\n남은 행: " + rows());
    }

    @Test
    @DisplayName("합류한 안쪽 @Transactional 메서드가 던진 중복 예외를 잡아도 UnexpectedRollbackException이 나고 모두 롤백된다")
    void caughtInnerExceptionStillRollsBack() {
        jdbc.update("insert into tx_prop_coupon(code) values ('WELCOME')");

        assertThatThrownBy(() -> outer.issueIgnoringDuplicate()).isInstanceOf(UnexpectedRollbackException.class)
                .satisfies(e -> CiOutput.record(LESSON, "duplicate", "안쪽 insertCoupon(@Transactional)에서 중복 키 → 바깥이 catch\n→ "
                        + e.getClass().getSimpleName() + ": " + e.getMessage().lines().findFirst().orElse("")
                        + "\n남은 행: " + rows()));
        assertThat(rows()).isEmpty();
    }

    @Test
    @DisplayName("REQUIRES_NEW 안쪽이 런타임 예외를 던지고 바깥이 잡지 않으면 바깥도 롤백된다. 바깥이 잡으면 바깥은 커밋된다")
    void requiresNewUncaughtRollsBackOuter() {
        Throwable thrown = null;
        try {
            outer.callRequiresNewUncaught();
        } catch (RuntimeException e) {
            thrown = e;
        }
        List<String> uncaught = rows();
        jdbc.update("delete from tx_prop_row");
        outer.callRequiresNewCaught();
        List<String> caught = rows();

        assertThat(thrown).isInstanceOf(IllegalStateException.class).hasMessage("적립 실패");
        assertThat(uncaught).isEmpty();
        assertThat(caught).containsExactly("주문");
        CiOutput.record(LESSON, "requires-new-uncaught", "바깥이 '주문' insert, REQUIRES_NEW 안쪽이 '적립' insert 뒤 IllegalStateException"
                + "\n바깥이 잡지 않음 → 호출한 쪽이 받은 예외: " + thrown.getClass().getSimpleName() + ", 남은 행 " + uncaught
                + "\n바깥이 잡음 → 예외 없음, 남은 행 " + caught);
    }

    @Test
    @DisplayName("noRollbackFor에 적은 런타임 예외는 합류한 안쪽에서 나도 롤백 전용을 표시하지 않아, 바깥이 잡으면 둘 다 커밋된다")
    void noRollbackFor() {
        outer.callQuiet();

        assertThat(rows()).containsExactly("outer", "inner");
        CiOutput.record(LESSON, "no-rollback-for", "안쪽 @Transactional(noRollbackFor = QuietException.class)이 QuietException\n바깥이 catch → 남은 행 " + rows());
    }
}
