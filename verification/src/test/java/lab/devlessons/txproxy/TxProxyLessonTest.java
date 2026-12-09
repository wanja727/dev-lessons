package lab.devlessons.txproxy;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.zaxxer.hikari.HikariDataSource;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import java.io.IOException;
import java.lang.reflect.Method;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import lab.devlessons.support.CiOutput;
import lab.devlessons.support.PostgresContainerConfig;
import lab.devlessons.transaction.Point;
import lab.devlessons.transaction.PointRepository;
import lab.devlessons.transaction.PurchaseOrder;
import lab.devlessons.transaction.PurchaseOrderRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.aop.Advisor;
import org.springframework.aop.framework.Advised;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.ConnectionHolder;
import org.springframework.transaction.TransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.interceptor.TransactionAttribute;
import org.springframework.transaction.interceptor.TransactionAttributeSource;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 레슨 "@Transactional 동작 원리"(S10)의 주장을 확인한다.
 * 예전 테스트(transaction/TransactionalProxyTest, SelfInvocationTest)는 내부 호출과 빈을 나눈 결과를 DB의 행으로 본다.
 * 여기서는 프록시 안쪽(어드바이저, 트랜잭션 속성, 트랜잭션 매니저의 로그, 스레드에 묶인 자원)을 들여다본다.
 * 테스트 메서드 자체에는 트랜잭션이 없다. 레슨용 빈은 @Import로만 넣는다.
 */
@SpringBootTest
@Import({PostgresContainerConfig.class, TxProxyLessonTest.Probe.class, TxProxyLessonTest.ReadOnlyByDefault.class,
        TxProxyLessonTest.TemplateOrderService.class, TxProxyLessonTest.Self.OrderService.class,
        TxProxyLessonTest.Outer.OrderService.class, TxProxyLessonTest.ReadOnly.PointQueryService.class})
class TxProxyLessonTest {

    private static final String LESSON = "transactional-proxy";
    private static final long USER_ID = 1L;
    static final String INSERT = "insert into tx_proxy_order(name) values (?)";

    static boolean active() {
        return TransactionSynchronizationManager.isActualTransactionActive();
    }

    /** 레슨의 예측 코드: placeOrder에는 어노테이션이 없고 같은 클래스의 @Transactional addPoint를 부른다 */
    static class Self {
        public static class OrderService {
            private final PurchaseOrderRepository orders;
            private final PointRepository points;

            public OrderService(PurchaseOrderRepository orders, PointRepository points) {
                this.orders = orders;
                this.points = points;
            }

            public void placeOrder(PurchaseOrder o) {
                orders.save(o);
                this.addPoint(o.getUserId(), 100);
            }

            @Transactional
            public void addPoint(Long userId, int amount) {
                Point p = points.findByUserId(userId);
                p.add(amount);
            }
        }
    }

    /** 레슨의 코드 outer: 바깥 메서드 placeOrder에 @Transactional */
    static class Outer {
        public static class OrderService {
            private static final org.slf4j.Logger LOG = LoggerFactory.getLogger("lesson");
            private final PurchaseOrderRepository orders;
            private final PointRepository points;
            private final DataSource dataSource;

            public OrderService(PurchaseOrderRepository orders, PointRepository points, DataSource dataSource) {
                this.orders = orders;
                this.points = points;
                this.dataSource = dataSource;
            }

            @Transactional
            public void placeOrder(PurchaseOrder o) {
                LOG.info("[placeOrder 안] 트랜잭션 {}, 스레드에 묶인 커넥션의 자동 커밋 {}", active(), boundAutoCommit(dataSource));
                orders.save(o);
                this.addPoint(o.getUserId(), 100);
                LOG.info("[placeOrder 끝] 포인트는 객체의 값만 바뀌었고 UPDATE는 아직 없음");
            }

            @Transactional
            public void addPoint(Long userId, int amount) {
                Point p = points.findByUserId(userId);
                p.add(amount);
            }
        }
    }

    static String boundAutoCommit(DataSource ds) {
        ConnectionHolder holder = (ConnectionHolder) TransactionSynchronizationManager.getResource(ds);
        if (holder == null) {
            return "(묶인 커넥션 없음)";
        }
        try {
            return String.valueOf(holder.getConnection().getAutoCommit());
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    /** 실무에서는: 클래스에 readOnly = true를 붙이고 쓰기 메서드에 @Transactional을 빠뜨린 모양 */
    static class ReadOnly {
        @Transactional(readOnly = true)
        public static class PointQueryService {
            private final PointRepository points;
            private final PurchaseOrderRepository orders;

            public PointQueryService(PointRepository points, PurchaseOrderRepository orders) {
                this.points = points;
                this.orders = orders;
            }

            public int balance(Long userId) {
                return points.findByUserId(userId).getAmount();
            }

            /** 쓰기인데 @Transactional을 빠뜨렸다 */
            public void addPoint(Long userId, int amount) {
                points.findByUserId(userId).add(amount);
            }

            /** 쓰기인데 @Transactional을 빠뜨렸다 */
            public void saveOrder(PurchaseOrder o) {
                orders.save(o);
            }

            /** 고친 코드 */
            @Transactional
            public void addPointFixed(Long userId, int amount) {
                points.findByUserId(userId).add(amount);
            }
        }
    }

    public static class Probe {
        private final JdbcTemplate jdbc;
        private final DataSource dataSource;
        private final EntityManager em;

        public Probe(JdbcTemplate jdbc, DataSource dataSource, EntityManager em) {
            this.jdbc = jdbc;
            this.dataSource = dataSource;
            this.em = em;
        }

        @Transactional
        public boolean annotated() {
            return active();
        }

        /** 메서드 안에서 지금 스레드에 묶인 자원과 연결 번호를 본다 */
        @Transactional
        public List<String> inside() throws Exception {
            List<String> out = new ArrayList<>();
            out.add("[@Transactional 메서드 안]");
            out.add("SQL을 보내기 전 풀에서 빌려 간 커넥션: " + activeConnections() + "개");
            out.add("스레드에 묶인 것:");
            TransactionSynchronizationManager.getResourceMap().entrySet().stream()
                    .map(e -> "  " + keyName(e.getKey()) + " → " + e.getValue().getClass().getSimpleName())
                    .sorted()
                    .forEach(out::add);
            Integer jdbcPid = jdbc.queryForObject("select pg_backend_pid()", Integer.class);
            Integer jdbcPid2 = jdbc.queryForObject("select pg_backend_pid()", Integer.class);
            Number jpaPid = (Number) em.createNativeQuery("select pg_backend_pid()").getSingleResult();
            out.add("JdbcTemplate의 연결 번호: " + jdbcPid + ", 한 번 더: " + jdbcPid2);
            out.add("JPA(EntityManager)의 연결 번호: " + jpaPid);
            out.add("묶인 커넥션의 자동 커밋: " + boundAutoCommit(dataSource));
            String other = CompletableFuture.supplyAsync(() -> "트랜잭션 " + active() + ", 연결 번호 "
                    + jdbc.queryForObject("select pg_backend_pid()", Integer.class)).get();
            out.add("[이 메서드 안에서 시작한 다른 스레드]");
            out.add(other);
            return out;
        }

        /** 레슨의 코드 otherThread: 다른 스레드에서 넣은 행은 이 트랜잭션 밖이다 */
        @Transactional
        public void insertThenFail() {
            jdbc.update(INSERT, "order");
            CompletableFuture.runAsync(() ->
                    jdbc.update(INSERT, "log"))
                    .join();
            throw new IllegalStateException("결제 실패");
        }

        @Transactional
        public void failWith(Throwable t) throws Throwable {
            jdbc.update("insert into tx_proxy_order(name) values (?)", t.getClass().getSimpleName());
            throw t;
        }

        @Transactional
        protected boolean protectedMethod() {
            return active();
        }

        @Transactional
        boolean packageMethod() {
            return active();
        }

        @Transactional
        public final boolean finalMethod() {
            return active();
        }

        public boolean callPrivate() {
            return privateMethod();
        }

        @Transactional
        private boolean privateMethod() {
            return active();
        }

        /** 트랜잭션 안에서 외부 호출을 흉내 내는 동안 풀의 활성 커넥션 수를 읽는다 */
        @Transactional
        public int activeDuringExternalCallInTx() throws InterruptedException {
            jdbc.update("insert into tx_proxy_order(name) values ('paying')");
            int during = activeConnections();
            Thread.sleep(50); // 외부 결제 API
            return during;
        }

        public int activeDuringExternalCallOutside() throws InterruptedException {
            int during = activeConnections();
            Thread.sleep(50);
            return during;
        }

        int activeConnections() {
            return ((HikariDataSource) dataSource).getHikariPoolMXBean().getActiveConnections();
        }
    }

    static String keyName(Object key) {
        if (key instanceof DataSource) {
            return "DataSource";
        }
        if (key instanceof EntityManagerFactory) {
            return "EntityManagerFactory";
        }
        return key.getClass().getSimpleName();
    }

    /** 레슨에서 일부러 던지는 Error */
    static class LessonError extends Error {
        LessonError(String msg) {
            super(msg);
        }
    }

    @Transactional(readOnly = true)
    public static class ReadOnlyByDefault {
        public boolean read() {
            return TransactionSynchronizationManager.isCurrentTransactionReadOnly();
        }

        @Transactional
        public boolean write() {
            return TransactionSynchronizationManager.isCurrentTransactionReadOnly();
        }
    }

    /** 레슨의 코드 template과 externalFix */
    public static class TemplateOrderService {
        private final TransactionTemplate tx;
        private final JdbcTemplate jdbc;
        private final DataSource dataSource;
        boolean insideActive;
        boolean outsideActive;

        public TemplateOrderService(TransactionTemplate tx, JdbcTemplate jdbc, DataSource dataSource) {
            this.tx = tx;
            this.jdbc = jdbc;
            this.dataSource = dataSource;
        }

        public void placeOrder(String name, boolean failNotify) {
            outsideActive = active();
            tx.executeWithoutResult(s -> {
                insideActive = active();
                jdbc.update("insert into tx_proxy_order(name) values (?)", name);
            });
            if (failNotify) {
                throw new IllegalStateException("알림 실패");
            }
        }

        /** 외부 호출까지 람다 안에 넣은 모양: 기다리는 동안의 활성 커넥션 수 */
        public int approveInsideLambda() {
            int[] during = new int[1];
            tx.executeWithoutResult(s -> {
                jdbc.update("insert into tx_proxy_order(name) values ('paying')");
                during[0] = activeConnections();
                sleep(); // pgClient.approve(o)
            });
            return during[0];
        }

        /** 고친 코드 externalFix: 두 람다 사이에서 외부 호출 */
        public int approveBetweenLambdas() {
            tx.executeWithoutResult(s -> jdbc.update("insert into tx_proxy_order(name) values ('paying')"));
            int during = activeConnections();
            sleep(); // pgClient.approve(o)
            tx.executeWithoutResult(s -> jdbc.update("update tx_proxy_order set name = 'paid'"));
            return during;
        }

        private int activeConnections() {
            return ((HikariDataSource) dataSource).getHikariPoolMXBean().getActiveConnections();
        }

        private static void sleep() {
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @Autowired Probe probe;
    @Autowired ReadOnlyByDefault readOnly;
    @Autowired TemplateOrderService templateService;
    @Autowired Self.OrderService selfOrderService;
    @Autowired Outer.OrderService outerOrderService;
    @Autowired ReadOnly.PointQueryService pointQueryService;
    @Autowired PurchaseOrderRepository orderRepository;
    @Autowired PointRepository pointRepository;
    @Autowired JdbcTemplate jdbc;
    @Autowired DataSource dataSource;
    @Autowired EntityManager em;
    @Autowired TransactionAttributeSource attributeSource;
    @Autowired TransactionManager transactionManager;
    @Autowired ApplicationContext ctx;

    @BeforeEach
    void table() {
        jdbc.execute("create table if not exists tx_proxy_order(id serial primary key, name text not null)");
        jdbc.update("delete from tx_proxy_order");
        orderRepository.deleteAll();
        pointRepository.deleteAll();
        pointRepository.save(new Point(USER_ID, 0));
    }

    // ── 로그로 따라가기 ──
    private static final Map<String, Level> TRACED = new LinkedHashMap<>();

    static {
        TRACED.put("org.springframework.transaction.interceptor.TransactionInterceptor", Level.TRACE);
        TRACED.put("org.springframework.orm.jpa.JpaTransactionManager", Level.DEBUG);
        TRACED.put("org.hibernate.SQL", Level.DEBUG);
        TRACED.put("lesson", Level.INFO);
    }

    /** 실행하는 동안 트랜잭션 인터셉터, 트랜잭션 매니저, Hibernate SQL의 로그를 차례대로 모은다 */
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
        return appender.list.stream().map(e -> who(e.getLoggerName()) + clean(e.getFormattedMessage())).toList();
    }

    interface ThrowingRunnable {
        void run() throws Throwable;
    }

    static String who(String logger) {
        return switch (logger) {
            case "org.springframework.transaction.interceptor.TransactionInterceptor" -> "[인터셉터] ";
            case "org.springframework.orm.jpa.JpaTransactionManager" -> "[매니저] ";
            case "org.hibernate.SQL" -> "[SQL] ";
            default -> "";
        };
    }

    static String clean(String msg) {
        return msg
                .replace("lab.devlessons.txproxy.TxProxyLessonTest$Self$", "")
                .replace("lab.devlessons.txproxy.TxProxyLessonTest$Outer$", "")
                .replace("lab.devlessons.txproxy.TxProxyLessonTest$ReadOnly$", "")
                .replace("org.springframework.data.jpa.repository.support.", "")
                .replaceAll(" \\[[^\\]]*(SessionImpl|@)[^\\]]*\\]", "")
                .replaceAll("after exception: java\\.lang\\.(\\w+):.*", "after exception: $1");
    }

    @Test
    @DisplayName("@Transactional 빈은 CGLIB 프록시이고, 트랜잭션 어드바이저(포인트컷 + TransactionInterceptor)가 걸린다. 어노테이션이 있는 메서드만 트랜잭션 속성이 있다")
    void whoOpens() throws Exception {
        Advisor[] advisors = ((Advised) selfOrderService).getAdvisors();
        String advisorList = Arrays.stream(advisors)
                .map(a -> "  " + a.getClass().getSimpleName() + " → 어드바이스 " + a.getAdvice().getClass().getSimpleName())
                .collect(Collectors.joining("\n"));
        Method placeOrder = Self.OrderService.class.getMethod("placeOrder", PurchaseOrder.class);
        Method addPoint = Self.OrderService.class.getMethod("addPoint", Long.class, int.class);
        TransactionAttribute onPlace = attributeSource.getTransactionAttribute(placeOrder, Self.OrderService.class);
        TransactionAttribute onAdd = attributeSource.getTransactionAttribute(addPoint, Self.OrderService.class);
        String creator = ctx.getBean("org.springframework.aop.config.internalAutoProxyCreator").getClass().getSimpleName();
        Probe manual = new Probe(jdbc, dataSource, em);

        assertThat(AopUtils.isCglibProxy(selfOrderService)).isTrue();
        assertThat(advisors).anyMatch(a -> a.getAdvice().getClass().getSimpleName().equals("TransactionInterceptor"));
        assertThat(onPlace).isNull();
        assertThat(onAdd).isNotNull();
        assertThat(transactionManager.getClass().getSimpleName()).isEqualTo("JpaTransactionManager");
        assertThat(AopUtils.isAopProxy(manual)).isFalse();
        assertThat(manual.annotated()).isFalse();
        assertThat(probe.annotated()).isTrue();

        CiOutput.record(LESSON, "parts", String.join("\n",
                "주입된 OrderService의 클래스: " + selfOrderService.getClass().getSimpleName().replace("TxProxyLessonTest$Self$", ""),
                "프록시에 걸린 어드바이저:",
                advisorList,
                "트랜잭션 매니저: " + transactionManager.getClass().getSimpleName(),
                "프록시를 만든 처리기: " + creator,
                "",
                "트랜잭션 속성 (@Transactional을 읽은 결과)",
                "  placeOrder → " + (onPlace == null ? "없음" : onPlace),
                "  addPoint → " + onAdd,
                "",
                "new로 만든 Probe: 프록시 " + AopUtils.isAopProxy(manual) + ", annotated() 안의 트랜잭션 " + manual.annotated(),
                "주입받은 Probe: 프록시 " + AopUtils.isAopProxy(probe) + ", annotated() 안의 트랜잭션 " + probe.annotated()));
    }

    @Test
    @DisplayName("프록시가 트랜잭션 매니저로 트랜잭션을 열고, 메서드가 끝나면 커밋한다. 변경 감지의 UPDATE는 커밋할 때 나간다. 예외면 롤백한다")
    void traceOuter() {
        List<String> ok = trace(() -> outerOrderService.placeOrder(new PurchaseOrder(USER_ID)));
        int point = pointRepository.findByUserId(USER_ID).getAmount();
        pointRepository.deleteAll(); // 포인트 계좌가 없어서 point.add()에서 NullPointerException
        List<String> fail = trace(() -> outerOrderService.placeOrder(new PurchaseOrder(USER_ID)));
        long ordersAfterFail = orderRepository.count();

        assertThat(point).isEqualTo(100);
        int getTx = indexOf(ok, "Getting transaction for [OrderService.placeOrder]");
        int create = indexOf(ok, "Creating new transaction with name [OrderService.placeOrder]");
        int insert = indexOf(ok, "[SQL] insert into purchase_order");
        int commit = indexOf(ok, "Committing JPA transaction");
        int update = indexOf(ok, "[SQL] update point_balance");
        // 매니저가 트랜잭션을 만든 뒤에 인터셉터가 "Getting transaction"을 남긴다
        assertThat(create).isNotNegative().isLessThan(getTx);
        assertThat(getTx).isLessThan(insert);
        assertThat(insert).isLessThan(commit);
        assertThat(commit).isLessThan(update);
        assertThat(indexOf(fail, "Rolling back JPA transaction")).isNotNegative();
        assertThat(indexOf(fail, "Committing")).isNegative();
        assertThat(ordersAfterFail).isEqualTo(1); // 앞의 정상 주문 1건만 남는다

        CiOutput.record(LESSON, "trace", String.join("\n", ok));
        // 예외가 나기 전까지는 정상일 때와 같아서, 인터셉터가 예외를 받은 줄부터 남긴다
        int thrown = indexOf(fail, "after exception");
        assertThat(fail.subList(0, thrown)).isEqualTo(ok.subList(0, thrown));
        CiOutput.record(LESSON, "trace-fail", "(앞의 " + thrown + "줄은 정상일 때와 같아요)\n"
                + String.join("\n", fail.subList(thrown, fail.size()))
                + "\n\n끝난 뒤 주문 " + ordersAfterFail + "건 (앞의 정상 주문 1건)");
    }

    @Test
    @DisplayName("내부 호출이면 addPoint의 트랜잭션 로그가 없고, 리포지토리의 save만 스스로 트랜잭션을 연다. UPDATE는 나가지 않는다")
    void traceSelfInvocation() {
        List<String> lines = trace(() -> selfOrderService.placeOrder(new PurchaseOrder(USER_ID)));
        int point = pointRepository.findByUserId(USER_ID).getAmount();

        assertThat(point).isZero();
        assertThat(orderRepository.count()).isEqualTo(1);
        assertThat(lines).noneMatch(l -> l.contains("addPoint"));
        assertThat(lines).noneMatch(l -> l.contains("OrderService.placeOrder"));
        assertThat(lines).anyMatch(l -> l.contains("Creating new transaction with name [SimpleJpaRepository.save]"));
        assertThat(lines).noneMatch(l -> l.startsWith("[SQL] update"));

        CiOutput.record(LESSON, "self-trace", String.join("\n", lines)
                + "\n\n끝난 뒤 주문 " + orderRepository.count() + "건, 포인트 " + point);
    }

    @Test
    @DisplayName("인터셉터는 런타임 예외와 Error에 롤백하고, 체크 예외에는 커밋한다")
    void rollbackRule() {
        List<String> out = new ArrayList<>();
        for (Throwable t : List.of(new IllegalStateException("런타임 예외"), new IOException("체크 예외"),
                new LessonError("Error"))) {
            jdbc.update("delete from tx_proxy_order");
            Throwable thrown = catchThrowable(() -> probe.failWith(t));
            Integer rows = jdbc.queryForObject("select count(*) from tx_proxy_order", Integer.class);
            assertThat(thrown).isSameAs(t);
            out.add(t.getClass().getSimpleName() + " (" + t.getMessage() + ") → 넣은 행 " + rows + "개, "
                    + (rows == 0 ? "롤백" : "커밋"));
            assertThat(rows).isEqualTo(t instanceof IOException ? 1 : 0);
        }
        CiOutput.record(LESSON, "rollback-rule", "@Transactional 메서드가 행을 넣은 뒤 예외를 던짐\n" + String.join("\n", out));
    }

    @Test
    @DisplayName("트랜잭션 매니저는 커넥션을 스레드에 묶는다. JdbcTemplate과 JPA가 같은 커넥션을 쓰고, 다른 스레드에는 트랜잭션이 없다")
    void threadBoundResources() throws Exception {
        List<String> inside = probe.inside();
        Map<Object, Object> after = TransactionSynchronizationManager.getResourceMap();

        assertThat(inside).anyMatch(l -> l.equals("  DataSource → ConnectionHolder"));
        assertThat(inside).anyMatch(l -> l.equals("  EntityManagerFactory → EntityManagerHolder"));
        assertThat(inside).anyMatch(l -> l.equals("묶인 커넥션의 자동 커밋: false"));
        assertThat(inside).anyMatch(l -> l.equals("SQL을 보내기 전 풀에서 빌려 간 커넥션: 1개"));
        String jdbcPid = value(inside, "JdbcTemplate의 연결 번호: ").split(",")[0];
        String jpaPid = value(inside, "JPA(EntityManager)의 연결 번호: ");
        assertThat(jdbcPid).isEqualTo(jpaPid);
        assertThat(value(inside, "JdbcTemplate의 연결 번호: ")).endsWith("한 번 더: " + jdbcPid);
        String other = inside.get(inside.size() - 1);
        assertThat(other).startsWith("트랜잭션 false").doesNotEndWith("연결 번호 " + jdbcPid);
        assertThat(after).isEmpty();

        CiOutput.record(LESSON, "bound", String.join("\n", inside)
                + "\n[메서드가 끝난 뒤]\n스레드에 묶인 것: " + (after.isEmpty() ? "없음" : after.keySet()));
    }

    @Test
    @DisplayName("@Transactional 메서드 안에서 다른 스레드가 넣은 행은 트랜잭션 밖이라, 메서드가 롤백돼도 남는다")
    void otherThreadIsOutside() {
        assertThatThrownBy(() -> probe.insertThenFail()).isInstanceOf(IllegalStateException.class);
        List<String> rows = jdbc.queryForList("select name from tx_proxy_order order by id", String.class);

        assertThat(rows).containsExactly("log");
        CiOutput.record(LESSON, "other-thread", "메서드가 넣은 행: order\n다른 스레드가 넣은 행: log\n"
                + "메서드가 IllegalStateException을 던진 뒤 남은 행: " + rows);
    }

    @Test
    @DisplayName("protected와 패키지 접근 메서드는 밖에서 부르면 트랜잭션이 있고(스프링 6), final과 private 메서드에는 없다")
    void visibility() {
        boolean prot = probe.protectedMethod();
        boolean pkg = probe.packageMethod();
        boolean fin = probe.finalMethod();
        boolean priv = probe.callPrivate();

        assertThat(prot).isTrue();
        assertThat(pkg).isTrue();
        assertThat(fin).isFalse();
        assertThat(priv).isFalse();
        CiOutput.record(LESSON, "visibility", "protected 메서드 → " + prot + "\n패키지 접근 메서드 → " + pkg
                + "\npublic final 메서드 → " + fin + "\nprivate 메서드(같은 클래스에서 부름) → " + priv);
    }

    @Test
    @DisplayName("클래스의 readOnly = true를 메서드의 @Transactional이 덮는다")
    void methodOverridesClass() {
        boolean read = readOnly.read();
        boolean write = readOnly.write();

        assertThat(read).isTrue();
        assertThat(write).isFalse();
        CiOutput.record(LESSON, "read-only", "클래스에 @Transactional(readOnly = true)\nread() (메서드에 표시 없음) → 읽기 전용 " + read
                + "\nwrite() (메서드에 @Transactional) → 읽기 전용 " + write);
    }

    @Test
    @DisplayName("readOnly = true 클래스의 쓰기 메서드에 @Transactional을 빠뜨리면, 변경 감지는 조용히 빠지고 INSERT는 DB가 거절한다")
    void readOnlyClassWriteMethod() {
        pointQueryService.addPoint(USER_ID, 100);
        int afterSilent = pointRepository.findByUserId(USER_ID).getAmount();
        Throwable insert = catchThrowable(() -> pointQueryService.saveOrder(new PurchaseOrder(USER_ID)));
        pointQueryService.addPointFixed(USER_ID, 100);
        int afterFixed = pointRepository.findByUserId(USER_ID).getAmount();

        assertThat(afterSilent).isZero();
        assertThat(insert).isNotNull();
        assertThat(rootMessage(insert)).contains("read-only transaction");
        assertThat(afterFixed).isEqualTo(100);
        CiOutput.record(LESSON, "read-only-write", String.join("\n",
                "클래스에 @Transactional(readOnly = true), 쓰기 메서드에 표시 없음",
                "addPoint(포인트 +100, 변경 감지) → 예외 없음, 포인트 " + afterSilent,
                "saveOrder(주문 save) → " + insert.getClass().getSimpleName() + ": "
                        + insert.getMessage().lines().findFirst().orElse(""),
                "  원인 " + rootMessage(insert).lines().findFirst().orElse(""),
                "고친 addPoint(메서드에 @Transactional) → 포인트 " + afterFixed));
    }

    static String rootMessage(Throwable t) {
        while (t.getCause() != null && t.getCause() != t) {
            t = t.getCause();
        }
        return t.getClass().getSimpleName() + ": " + t.getMessage();
    }

    @Test
    @DisplayName("TransactionTemplate 람다 안에서만 트랜잭션이 열리고, 람다가 끝나면 커밋되어 뒤에서 예외가 나도 남는다")
    void transactionTemplate() {
        assertThatThrownBy(() -> templateService.placeOrder("latte", true)).isInstanceOf(IllegalStateException.class);
        Integer rows = jdbc.queryForObject("select count(*) from tx_proxy_order", Integer.class);

        assertThat(templateService.outsideActive).isFalse();
        assertThat(templateService.insideActive).isTrue();
        assertThat(rows).isEqualTo(1);
        CiOutput.record(LESSON, "template", "람다 밖에서 트랜잭션? " + templateService.outsideActive
                + "\n람다 안에서 트랜잭션? " + templateService.insideActive
                + "\n람다 뒤 notifyUser에서 예외 → 주문 행 " + rows + "개 (이미 커밋됨)");
    }

    @Test
    @DisplayName("트랜잭션 안에서 외부 호출을 기다리는 동안 커넥션을 쥐고 있고, 트랜잭션 밖에서는 쥐지 않는다")
    void connectionHeldDuringExternalCall() throws Exception {
        int inTx = probe.activeDuringExternalCallInTx();
        int inLambda = templateService.approveInsideLambda();
        int between = templateService.approveBetweenLambdas();
        int outside = probe.activeDuringExternalCallOutside();

        assertThat(inTx).isGreaterThanOrEqualTo(1);
        assertThat(inLambda).isGreaterThanOrEqualTo(1);
        assertThat(between).isZero();
        assertThat(outside).isZero();
        CiOutput.record(LESSON, "hold", "외부 호출을 기다리는 동안 풀의 활성 커넥션\n@Transactional 안: " + inTx
                + "개\nTransactionTemplate 람다 안: " + inLambda + "개\n두 람다 사이(트랜잭션 밖): " + between + "개");
    }

    private static int indexOf(List<String> lines, String part) {
        for (int i = 0; i < lines.size(); i++) {
            if (lines.get(i).contains(part)) {
                return i;
            }
        }
        return -1;
    }

    private static String value(List<String> lines, String prefix) {
        return lines.stream().filter(l -> l.startsWith(prefix)).findFirst().orElseThrow().substring(prefix.length());
    }
}
