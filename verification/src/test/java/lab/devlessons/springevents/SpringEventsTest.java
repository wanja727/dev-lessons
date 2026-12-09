package lab.devlessons.springevents;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.AppenderBase;
import jakarta.annotation.PostConstruct;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import lab.devlessons.propagation.PropRecord;
import lab.devlessons.propagation.PropRecordRepository;
import lab.devlessons.support.CiOutput;
import lab.devlessons.support.PostgresContainerConfig;
import lab.devlessons.support.SqlCapture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.context.event.ApplicationListenerMethodAdapter;
import org.springframework.context.event.ContextRefreshedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.context.event.SimpleApplicationEventMulticaster;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.interceptor.TransactionAspectSupport;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 레슨 "스프링 이벤트"(S13)의 주장을 PostgreSQL 컨테이너로 확인한다. 테스트에는 트랜잭션이 없다.
 * 레슨용 빈은 테스트의 중첩 클래스로 두고 @Import로만 넣는다.
 * 리스너를 등록하는 순서와 앱이 뜨지 않는 설정은 공유하는 컨텍스트를 건드리지 않게 작은 AnnotationConfigApplicationContext를 따로 띄워 본다.
 */
@SpringBootTest
@Import({PostgresContainerConfig.class, SpringEventsTest.MemberService.class, SpringEventsTest.Listeners.class,
        SpringEventsTest.Plain.WelcomeMail.class, SpringEventsTest.AfterCommit.WelcomeMail.class,
        SpringEventsTest.CouponService.class, SpringEventsTest.CouponWriter.class, SpringEventsTest.WriteProbe.class,
        SpringEventsTest.PhaseListeners.class, SpringEventsTest.NewTxListener.class})
class SpringEventsTest {

    private static final String LESSON = "spring-events";
    static final List<String> LOG = Collections.synchronizedList(new ArrayList<>());

    /** 이벤트. mode로 어느 리스너가 반응할지 고른다 */
    public record MemberJoined(String email, String mode) {
    }

    /** 단계 테스트용 가입 이벤트. 이 타입을 듣는 것은 PhaseListeners의 네 리스너뿐이라, 걸린 동기화가 그 넷만 남는다 */
    public record PhaseJoined(String email) {
    }

    static String where() {
        return Thread.currentThread().getName().replaceAll("Test worker", "main")
                + ", 트랜잭션 " + (TransactionSynchronizationManager.isActualTransactionActive() ? "있음" : "없음");
    }

    /** 리스너를 부른 호출 경로. 위가 먼저 불린 쪽이다. 레슨에서 보일 스프링 클래스와 이 테스트의 클래스만 남긴다 */
    static List<String> callPath() {
        List<String> frames = StackWalker.getInstance().walk(s -> s
                .filter(f -> shown(f.getClassName()))
                .map(f -> simpleName(f.getClassName()) + "." + f.getMethodName())
                .collect(Collectors.toCollection(ArrayList::new)));
        Collections.reverse(frames);
        // 같은 메서드가 잇달아 나오면(다리 메서드 등) 하나만 남긴다
        List<String> out = new ArrayList<>();
        for (String f : frames) {
            if (out.isEmpty() || !out.get(out.size() - 1).equals(f)) {
                out.add(f);
            }
        }
        return out;
    }

    static final List<String> SPRING_CLASSES = List.of(
            "AbstractApplicationContext", "SimpleApplicationEventMulticaster",
            "ApplicationListenerMethodAdapter", "TransactionalApplicationListenerMethodAdapter",
            "TransactionalApplicationListenerSynchronization", "TransactionalApplicationListenerSynchronization$PlatformSynchronization",
            "TransactionSynchronizationUtils", "AbstractPlatformTransactionManager", "TransactionAspectSupport");

    /** 레슨에서 보일 프레임: 위의 스프링 클래스, 이 테스트의 중첩 클래스(테스트 메서드와 람다는 뺀다) */
    static boolean shown(String cls) {
        if (cls.startsWith("lab.devlessons.springevents.SpringEventsTest$")) {
            return !cls.contains("$$Lambda");
        }
        return SPRING_CLASSES.stream().anyMatch(c -> cls.endsWith("." + c));
    }

    /** 패키지와 바깥 클래스를 떼고, CGLIB 프록시는 (프록시)로 적는다 */
    static String simpleName(String cls) {
        String s = cls.replaceAll("^.*\\.", "");
        boolean proxy = s.contains("$$SpringCGLIB$$");
        s = s.replaceAll("\\$\\$SpringCGLIB\\$\\$\\d+$", "");
        s = s.substring(s.lastIndexOf('$') + 1);
        return proxy ? s + "(프록시)" : s;
    }

    /** 리스너 id와 예외 메시지에서 패키지와 바깥 클래스를 뗀다 */
    static String shortNames(String text) {
        return text.replaceAll("[\\w.]*SpringEventsTest\\$((Plain|AfterCommit|Bad|Good)\\$)?", "");
    }

    static final List<String> PATH = Collections.synchronizedList(new ArrayList<>());

    public static class MemberService {
        private final JdbcTemplate jdbc;
        private final ApplicationEventPublisher events;

        public MemberService(JdbcTemplate jdbc, ApplicationEventPublisher events) {
            this.jdbc = jdbc;
            this.events = events;
        }

        ApplicationEventPublisher publisher() {
            return events;
        }

        /** 레슨의 코드 predict */
        @Transactional
        public void join(String email, String mode) {
            jdbc.update("insert into ev_member(email) values (?)", email);
            LOG.add("join: publishEvent 앞 (" + where() + ")");
            events.publishEvent(new MemberJoined(email, mode));
            LOG.add("join: publishEvent 뒤");
        }

        @Transactional
        public void joinThenFail(String email, String mode) {
            join(email, mode);
            throw new IllegalStateException("가입 검증 실패");
        }

        /** 이벤트를 낸 뒤 이 스레드에 걸린 트랜잭션 동기화를 남긴다. fail이면 그 뒤에 런타임 예외로 롤백한다 */
        @Transactional
        public void joinTraced(String email, boolean fail) {
            jdbc.update("insert into ev_member(email) values (?)", email);
            events.publishEvent(new PhaseJoined(email));
            LOG.add("join: publishEvent 뒤, 이 스레드에 걸린 동기화 "
                    + TransactionSynchronizationManager.getSynchronizations().stream()
                            .map(s -> s.getClass().getSimpleName()).collect(Collectors.groupingBy(n -> n, LinkedHashMap::new, Collectors.counting()))
                            .entrySet().stream().map(en -> en.getKey() + " " + en.getValue() + "개").collect(Collectors.joining(", ")));
            if (fail) {
                throw new IllegalStateException("가입 검증 실패");
            }
            LOG.add("join: 끝");
        }

        /** 트랜잭션 없이 이벤트를 낸다 */
        public void publishOutside(String email, String mode) {
            events.publishEvent(new MemberJoined(email, mode));
        }
    }

    public static class CouponService {
        private final JdbcTemplate jdbc;

        public CouponService(JdbcTemplate jdbc) {
            this.jdbc = jdbc;
        }

        public void issuePlain(String email) {
            jdbc.update("insert into ev_coupon(email) values (?)", email);
        }

        @Transactional(propagation = Propagation.REQUIRES_NEW)
        public void issueNew(String email) {
            jdbc.update("insert into ev_coupon(email) values (?)", email);
        }
    }

    /** 커밋 뒤 리스너에서 쿠폰을 쓰는 여러 방법. JdbcTemplate은 ev_coupon, JPA는 다른 레슨의 엔티티 PropRecord(prop_record)에 쓴다 */
    public static class CouponWriter {
        private final JdbcTemplate jdbc;
        private final PropRecordRepository repository;
        @PersistenceContext
        EntityManager em;

        public CouponWriter(JdbcTemplate jdbc, PropRecordRepository repository) {
            this.jdbc = jdbc;
            this.repository = repository;
        }

        public void jdbcPlain(String tag) {
            jdbc.update("insert into ev_coupon(email) values (?)", tag);
        }

        @Transactional
        public void jdbcRequired(String tag) {
            noteNew(tag);
            jdbc.update("insert into ev_coupon(email) values (?)", tag);
        }

        @Transactional(propagation = Propagation.REQUIRES_NEW)
        public void jdbcNew(String tag) {
            noteNew(tag);
            jdbc.update("insert into ev_coupon(email) values (?)", tag);
        }

        /** 이 메서드의 트랜잭션이 새로 연 것인지, 열린 것에 합류한 것인지 남긴다 */
        static void noteNew(String tag) {
            WriteProbe.SEEN.add(tag + " 메서드의 트랜잭션: "
                    + (TransactionAspectSupport.currentTransactionStatus().isNewTransaction() ? "새로 엶" : "열린 것에 합류"));
        }

        public void jpaPersistPlain(String tag) {
            em.persist(new PropRecord(tag));
        }

        public void jpaSavePlain(String tag) {
            repository.save(new PropRecord(tag));
        }

        @Transactional
        public void jpaRequired(String tag) {
            noteNew(tag);
            em.persist(new PropRecord(tag));
        }

        @Transactional(propagation = Propagation.REQUIRES_NEW)
        public void jpaNew(String tag) {
            noteNew(tag);
            em.persist(new PropRecord(tag));
        }
    }

    /** mode가 probe-로 시작하면, 커밋 뒤 리스너 안의 상태를 기록하고 CouponWriter로 쓴다 */
    public static class WriteProbe {
        static final List<String> SEEN = Collections.synchronizedList(new ArrayList<>());
        private final CouponWriter writer;
        private final DataSource dataSource;
        private final ApplicationContext context;

        public WriteProbe(CouponWriter writer, DataSource dataSource, ApplicationContext context) {
            this.writer = writer;
            this.dataSource = dataSource;
            this.context = context;
        }

        @TransactionalEventListener
        public void after(MemberJoined e) throws Exception {
            if (!e.mode().startsWith("probe-")) {
                return;
            }
            String tag = e.email();
            Connection c = DataSourceUtils.getConnection(dataSource);
            try {
                SEEN.add(tag + " 리스너 안: 트랜잭션 " + (TransactionSynchronizationManager.isActualTransactionActive() ? "있음" : "없음")
                        + ", 가입 트랜잭션의 커넥션이 아직 묶여 있음: " + TransactionSynchronizationManager.hasResource(dataSource)
                        + ", 그 커넥션의 autoCommit: " + c.getAutoCommit());
            } finally {
                DataSourceUtils.releaseConnection(c, dataSource);
            }
            SqlCapture.clear();
            try {
                switch (e.mode()) {
                    case "probe-jdbc-plain" -> writer.jdbcPlain(e.email());
                    case "probe-jdbc-required" -> writer.jdbcRequired(e.email());
                    case "probe-jdbc-new" -> writer.jdbcNew(e.email());
                    case "probe-jpa-persist" -> writer.jpaPersistPlain(e.email());
                    case "probe-jpa-save" -> writer.jpaSavePlain(e.email());
                    case "probe-jpa-required" -> writer.jpaRequired(e.email());
                    case "probe-jpa-new" -> writer.jpaNew(e.email());
                    default -> throw new IllegalArgumentException(e.mode());
                }
            } catch (RuntimeException ex) {
                SEEN.add(tag + " 예외: " + ex.getClass().getSimpleName());
            }
            boolean jpa = e.mode().contains("jpa");
            if (jpa) {
                SEEN.add(tag + " Hibernate가 보낸 insert: "
                        + SqlCapture.sqls().stream().filter(q -> q.contains("insert into prop_record")).count() + "개");
            }
            // 리스너가 끝나기 전에, 풀에서 따로 빌린 다른 커넥션으로 본다
            try (Connection other = dataSource.getConnection();
                    var ps = other.prepareStatement(jpa ? "select count(*) from prop_record where name = ?"
                            : "select count(*) from ev_coupon where email = ?")) {
                ps.setString(1, tag);
                try (var rs = ps.executeQuery()) {
                    rs.next();
                    SEEN.add(tag + " 쓴 직후 다른 커넥션에서 보이는 행: " + rs.getInt(1));
                }
            }
        }

        String transactionManagers() {
            return context.getBeansOfType(PlatformTransactionManager.class).entrySet().stream()
                    .map(en -> en.getKey() + "=" + en.getValue().getClass().getSimpleName()).sorted().toList().toString();
        }
    }

    /** 레슨의 WelcomeMail. @EventListener로 듣는다 */
    public static class Plain {
        public static class WelcomeMail {
            static int received;

            @EventListener
            public void send(MemberJoined e) {
                switch (e.mode()) {
                    case "plain", "plain-fail" -> {
                        LOG.add("@EventListener 실행 (" + where() + ")");
                        if (e.mode().equals("plain-fail")) {
                            throw new IllegalStateException("메일 서버 응답 없음");
                        }
                    }
                    case "path" -> PATH.addAll(callPath());
                    case "PostConstruct", "ContextRefreshedEvent" -> {
                        received++;
                        REG.add("WelcomeMail.send 실행 (" + e.mode() + ")");
                    }
                    default -> {
                    }
                }
            }
        }
    }

    /** 레슨의 WelcomeMail을 @TransactionalEventListener로 바꾼 것 */
    public static class AfterCommit {
        public static class WelcomeMail {
            @TransactionalEventListener
            public void send(MemberJoined e) {
                switch (e.mode()) {
                    case "after", "after-fail" -> {
                        LOG.add("@TransactionalEventListener 실행 (" + where() + ")");
                        if (e.mode().equals("after-fail")) {
                            throw new IllegalStateException("메일 서버 응답 없음");
                        }
                    }
                    case "path-after" -> PATH.addAll(callPath());
                    default -> {
                    }
                }
            }
        }
    }

    public static class Listeners {
        private final CouponService coupons;

        public Listeners(CouponService coupons) {
            this.coupons = coupons;
        }

        /** 리스너 둘이 차례로 불릴 때 앞의 것이 예외를 던지면 */
        @EventListener
        @Order(1)
        public void sendMail(MemberJoined e) {
            if (e.mode().equals("order-fail")) {
                LOG.add("@Order(1) 메일 리스너 실행 → 예외");
                throw new IllegalStateException("메일 서버 응답 없음");
            }
        }

        @EventListener
        @Order(2)
        public void givePoint(MemberJoined e) {
            if (e.mode().equals("order-fail")) {
                LOG.add("@Order(2) 포인트 리스너 실행");
            }
        }

        @TransactionalEventListener
        public void giveCoupon(MemberJoined e) {
            switch (e.mode()) {
                case "after-coupon-plain" -> coupons.issuePlain(e.email());
                case "after-coupon-new" -> coupons.issueNew(e.email());
                default -> {
                }
            }
        }
    }

    /** 네 단계의 리스너. 같은 때 불리는 둘(AFTER_COMMIT과 AFTER_COMPLETION)의 순서가 실행마다 바뀌지 않게 @Order를 준다 */
    public static class PhaseListeners {
        @TransactionalEventListener(phase = TransactionPhase.BEFORE_COMMIT)
        @Order(1)
        public void beforeCommit(PhaseJoined e) {
            LOG.add("BEFORE_COMMIT 리스너 실행");
        }

        @TransactionalEventListener
        @Order(2)
        public void afterCommit(PhaseJoined e) {
            LOG.add("AFTER_COMMIT 리스너 실행");
        }

        @TransactionalEventListener(phase = TransactionPhase.AFTER_ROLLBACK)
        @Order(3)
        public void afterRollback(PhaseJoined e) {
            LOG.add("AFTER_ROLLBACK 리스너 실행");
        }

        @TransactionalEventListener(phase = TransactionPhase.AFTER_COMPLETION)
        @Order(4)
        public void afterCompletion(PhaseJoined e) {
            LOG.add("AFTER_COMPLETION 리스너 실행");
        }
    }

    /** 리스너 메서드 자신에 REQUIRES_NEW를 붙이고 JPA로 저장한다. 다른 테스트에서 새 트랜잭션을 열지 않게 condition으로 거른다 */
    public static class NewTxListener {
        @PersistenceContext
        EntityManager em;

        @TransactionalEventListener(condition = "#p0.mode() == 'listener-new'")
        @Transactional(propagation = Propagation.REQUIRES_NEW)
        public void save(MemberJoined e) {
            LOG.add("리스너 메서드의 트랜잭션: "
                    + (TransactionAspectSupport.currentTransactionStatus().isNewTransaction() ? "새로 엶" : "열린 것에 합류"));
            SqlCapture.clear();
            em.persist(new PropRecord(e.email()));
        }
    }

    /** 로그 한 줄을 LOG에 바로 더해서, 리스너가 남긴 줄과 순서대로 섞이게 한다 */
    static class ToLog extends AppenderBase<ILoggingEvent> {
        private final Function<ILoggingEvent, String> format;

        ToLog(Function<ILoggingEvent, String> format) {
            this.format = format;
        }

        @Override
        protected void append(ILoggingEvent e) {
            String line = format.apply(e);
            if (line != null) {
                LOG.add(line);
            }
        }
    }

    /** name 로거를 level로 열고 run 하는 동안 format이 돌려준 줄을 LOG에 더한다 */
    static void withLog(String name, Level level, Function<ILoggingEvent, String> format, Runnable run) {
        Logger logger = (Logger) LoggerFactory.getLogger(name);
        Level before = logger.getLevel();
        ToLog appender = new ToLog(format);
        appender.start();
        logger.addAppender(appender);
        logger.setLevel(level);
        try {
            run.run();
        } finally {
            logger.detachAppender(appender);
            logger.setLevel(before);
        }
    }

    @Autowired MemberService members;
    @Autowired JdbcTemplate jdbc;
    @Autowired WriteProbe probe;
    @Autowired ApplicationContext context;

    @BeforeEach
    void tables() {
        jdbc.execute("create table if not exists ev_member(id serial primary key, email text not null)");
        jdbc.execute("create table if not exists ev_coupon(id serial primary key, email text not null)");
        jdbc.update("delete from ev_member");
        jdbc.update("delete from ev_coupon");
        LOG.clear();
        PATH.clear();
    }

    private int count(String table) {
        return jdbc.queryForObject("select count(*) from " + table, Integer.class);
    }

    @Test
    @DisplayName("@EventListener는 publishEvent를 부른 스레드에서 그 자리에서 바로 돌고, 같은 트랜잭션 안에 있다")
    void plainListenerRunsInline() {
        members.join("kim@a.com", "plain");

        assertThat(LOG).containsExactly(
                "join: publishEvent 앞 (main, 트랜잭션 있음)",
                "@EventListener 실행 (main, 트랜잭션 있음)",
                "join: publishEvent 뒤");
        CiOutput.record(LESSON, "inline", String.join("\n", LOG));
    }

    @Test
    @DisplayName("주입받은 ApplicationEventPublisher는 컨텍스트 자신이고, 멀티캐스터가 어댑터를 거쳐 리스너 메서드를 그 자리에서 부른다")
    void publishPath() {
        members.join("kim@a.com", "path");

        Object multicaster = context.getBean("applicationEventMulticaster");
        Object executor = ReflectionTestUtils.getField(multicaster, "taskExecutor");
        Object errorHandler = ReflectionTestUtils.getField(multicaster, "errorHandler");
        boolean same = members.publisher() == context;

        assertThat(same).isTrue();
        assertThat(multicaster).isExactlyInstanceOf(SimpleApplicationEventMulticaster.class);
        assertThat(executor).isNull();
        assertThat(errorHandler).isNull();
        assertThat(PATH).containsSubsequence("MemberService.join", "AbstractApplicationContext.publishEvent",
                "SimpleApplicationEventMulticaster.multicastEvent", "SimpleApplicationEventMulticaster.invokeListener",
                "ApplicationListenerMethodAdapter.processEvent", "ApplicationListenerMethodAdapter.doInvoke", "WelcomeMail.send");
        CiOutput.record(LESSON, "publish-path", "MemberService가 받은 ApplicationEventPublisher가 컨텍스트 자신 → " + same + "\n"
                + "멀티캐스터: " + multicaster.getClass().getSimpleName() + "\n"
                + "  taskExecutor: " + executor + ", errorHandler: " + errorHandler + "\n"
                + "리스너 메서드까지 온 호출 (위가 먼저):\n"
                + PATH.stream().map(p -> "  " + p).collect(Collectors.joining("\n")));
    }

    // ── 작은 컨텍스트: 리스너를 등록하는 때 ──
    static final List<String> REG = Collections.synchronizedList(new ArrayList<>());
    static final Set<String> TRACED_BEANS = Set.of("memberJoinedPublisher", "welcomeMail", "couponListener");

    /** 리스너 목록에 어댑터가 들어올 때, 누가 넣었는지와 함께 남긴다 */
    public static class TracingMulticaster extends SimpleApplicationEventMulticaster {
        @Override
        public void addApplicationListener(ApplicationListener<?> listener) {
            if (listener instanceof ApplicationListenerMethodAdapter a && a.getListenerId().contains("SpringEventsTest")) {
                String by = StackWalker.getInstance().walk(s -> s
                        .filter(f -> f.getClassName().endsWith("EventListenerMethodProcessor") && f.getMethodName().equals("afterSingletonsInstantiated"))
                        .map(f -> "EventListenerMethodProcessor.afterSingletonsInstantiated").findFirst().orElse("다른 곳"));
                REG.add("리스너 등록: " + shortNames(a.getListenerId()).replaceAll("\\(.*\\)", "")
                        + " → " + a.getClass().getSimpleName() + " (넣은 곳: " + by + ")");
            }
            super.addApplicationListener(listener);
        }
    }

    /** 트랜잭션 관리를 켠다. 스프링 부트에서는 자동 설정이 하는 일이다 */
    @EnableTransactionManagement
    public static class TxOn {
    }

    public static class CouponListener {
        @TransactionalEventListener
        public void giveCoupon(MemberJoined e) {
        }
    }

    /** 앱이 뜨는 중(@PostConstruct)과 다 뜬 뒤(ContextRefreshedEvent)에 이벤트를 낸다 */
    public static class MemberJoinedPublisher {
        private final ApplicationEventPublisher events;

        public MemberJoinedPublisher(ApplicationEventPublisher events) {
            this.events = events;
        }

        @PostConstruct
        void init() {
            REG.add("@PostConstruct에서 publishEvent");
            events.publishEvent(new MemberJoined("early@a.com", "PostConstruct"));
        }

        @EventListener(ContextRefreshedEvent.class)
        public void ready() {
            REG.add("ContextRefreshedEvent를 받고 publishEvent");
            events.publishEvent(new MemberJoined("ready@a.com", "ContextRefreshedEvent"));
        }
    }

    static AnnotationConfigApplicationContext tracedContext() {
        AnnotationConfigApplicationContext ctx = new AnnotationConfigApplicationContext();
        ctx.registerBean("applicationEventMulticaster", TracingMulticaster.class);
        ctx.getBeanFactory().addBeanPostProcessor(new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String beanName) {
                if (TRACED_BEANS.contains(beanName)) {
                    REG.add("빈 완성: " + beanName);
                }
                return bean;
            }
        });
        return ctx;
    }

    @Test
    @DisplayName("@EventListener 메서드는 빈을 모두 만든 뒤 EventListenerMethodProcessor가 찾아 어댑터로 감싸 등록한다. 그 전에 낸 이벤트는 받지 못한다")
    void listenerRegistration() {
        REG.clear();
        Plain.WelcomeMail.received = 0;
        try (var ctx = tracedContext()) {
            ctx.register(TxOn.class);
            ctx.registerBean("welcomeMail", Plain.WelcomeMail.class);
            ctx.registerBean("couponListener", CouponListener.class);
            ctx.registerBean("memberJoinedPublisher", MemberJoinedPublisher.class);
            ctx.refresh();
        }
        int welcomeMail = REG.indexOf("빈 완성: welcomeMail");
        int registered = REG.indexOf("리스너 등록: WelcomeMail.send → ApplicationListenerMethodAdapter"
                + " (넣은 곳: EventListenerMethodProcessor.afterSingletonsInstantiated)");
        assertThat(welcomeMail).isNotNegative();
        assertThat(registered).isGreaterThan(REG.indexOf("빈 완성: memberJoinedPublisher"));
        assertThat(REG).contains("리스너 등록: CouponListener.giveCoupon → TransactionalApplicationListenerMethodAdapter"
                + " (넣은 곳: EventListenerMethodProcessor.afterSingletonsInstantiated)");
        assertThat(REG).doesNotContain("WelcomeMail.send 실행 (PostConstruct)");
        assertThat(REG).contains("WelcomeMail.send 실행 (ContextRefreshedEvent)");
        assertThat(Plain.WelcomeMail.received).isEqualTo(1);
        CiOutput.record(LESSON, "register", REG.stream()
                .filter(l -> !l.contains("MemberJoinedPublisher") && !l.contains("실행") && !l.contains("publishEvent"))
                .collect(Collectors.joining("\n")));
        CiOutput.record(LESSON, "early", String.join("\n", REG) + "\nWelcomeMail.send가 받은 이벤트: " + Plain.WelcomeMail.received + "개");
    }

    @Test
    @DisplayName("@EventListener가 예외를 던지면 가입 트랜잭션이 롤백되고 예외가 join을 부른 쪽으로 간다")
    void plainListenerFailureRollsBack() {
        Throwable thrown = null;
        try {
            members.join("kim@a.com", "plain-fail");
        } catch (Throwable t) {
            thrown = t;
        }

        assertThat(thrown).isInstanceOf(IllegalStateException.class);
        assertThat(count("ev_member")).isZero();
        CiOutput.record(LESSON, "plain-fail", String.join("\n", LOG)
                + "\njoin을 부른 쪽이 받은 예외: IllegalStateException\n남은 회원: " + count("ev_member") + "명");
        String trace = thrown + "\n" + java.util.Arrays.stream(thrown.getStackTrace())
                .filter(f -> shown(f.getClassName()) || f.getClassName().endsWith(".TransactionInterceptor"))
                .map(f -> "  at " + f.getClassName().replaceAll("^.*\\.", "").replace("SpringEventsTest$", "")
                        .replaceAll("^(Plain|AfterCommit)\\$", "") + "." + f.getMethodName())
                .collect(Collectors.joining("\n"));
        CiOutput.record(LESSON, "plain-fail-trace", trace);
    }

    @Test
    @DisplayName("리스너가 차례로 불릴 때 앞의 리스너가 예외를 던지면 뒤의 리스너는 불리지 않는다")
    void firstFailureStopsTheRest() {
        assertThatThrownBy(() -> members.join("kim@a.com", "order-fail")).isInstanceOf(IllegalStateException.class);

        assertThat(LOG).contains("@Order(1) 메일 리스너 실행 → 예외").doesNotContain("@Order(2) 포인트 리스너 실행");
        assertThat(count("ev_member")).isZero();
        CiOutput.record(LESSON, "order-fail", String.join("\n", LOG)
                + "\n@Order(2) 포인트 리스너: 실행 안 됨\njoin을 부른 쪽이 받은 예외: IllegalStateException\n남은 회원: "
                + count("ev_member") + "명");
    }

    @Test
    @DisplayName("@TransactionalEventListener는 커밋된 뒤에 돌고, 그 예외는 가입을 되돌리지 않는다. 예외는 로그에만 남는다")
    void afterCommitListener() {
        members.join("kim@a.com", "after");
        List<String> ok = new ArrayList<>(LOG);
        LOG.clear();
        String[] thrown = {"없음"};
        withLog("org.springframework.transaction.support.TransactionSynchronizationUtils", Level.ERROR,
                e -> "[ERROR " + e.getLoggerName().replaceAll("^.*\\.", "") + "] " + e.getFormattedMessage()
                        + (e.getThrowableProxy() != null ? "\n  " + e.getThrowableProxy().getClassName().replaceAll("^.*\\.", "")
                                + ": " + e.getThrowableProxy().getMessage() : ""),
                () -> {
                    try {
                        members.join("lee@a.com", "after-fail");
                    } catch (Exception e) {
                        thrown[0] = e.getClass().getSimpleName() + ": " + e.getMessage();
                    }
                });

        assertThat(ok).containsExactly("join: publishEvent 앞 (main, 트랜잭션 있음)", "join: publishEvent 뒤",
                "@TransactionalEventListener 실행 (main, 트랜잭션 있음)");
        assertThat(thrown[0]).isEqualTo("없음");
        assertThat(LOG).anyMatch(l -> l.contains("TransactionSynchronization.afterCompletion threw exception"));
        assertThat(count("ev_member")).isEqualTo(2);
        CiOutput.record(LESSON, "after-commit", "성공한 가입:\n" + String.join("\n", ok)
                + "\n\n메일이 실패한 가입:\njoin을 부른 쪽이 받은 예외: " + thrown[0] + "\n남은 회원: " + count("ev_member") + "명");
        CiOutput.record(LESSON, "after-fail-log", LOG.stream().filter(l -> l.startsWith("[ERROR")).collect(Collectors.joining("\n"))
                + "\njoin을 부른 쪽이 받은 예외: " + thrown[0]);
    }

    @Test
    @DisplayName("커밋 뒤 리스너는 publishEvent 때 트랜잭션 동기화로 걸리고, 트랜잭션 매니저가 커밋한 뒤 afterCompletion에서 부른다")
    void afterCommitPath() {
        members.join("kim@a.com", "path-after");

        assertThat(PATH).doesNotContain("MemberService.join");
        assertThat(PATH).containsSubsequence("MemberService(프록시).join", "AbstractPlatformTransactionManager.commit",
                "AbstractPlatformTransactionManager.triggerAfterCompletion", "TransactionSynchronizationUtils.invokeAfterCompletion",
                "PlatformSynchronization.afterCompletion", "ApplicationListenerMethodAdapter.doInvoke", "WelcomeMail.send");
        CiOutput.record(LESSON, "after-path", "커밋 뒤 리스너 메서드까지 온 호출 (위가 먼저):\n"
                + PATH.stream().map(p -> "  " + p).collect(Collectors.joining("\n")));
    }

    @Test
    @DisplayName("트랜잭션의 단계마다 리스너가 불리는 순서. 커밋되면 BEFORE_COMMIT, AFTER_COMMIT, AFTER_COMPLETION, 롤백되면 AFTER_ROLLBACK, AFTER_COMPLETION")
    void phases() {
        Function<ILoggingEvent, String> manager = e -> {
            String m = e.getFormattedMessage();
            if (m.startsWith("Creating new transaction")) {
                return "[매니저] " + m.replaceAll("\\[[\\w.$]*SpringEventsTest\\$", "[").replaceAll("]:.*$", "]");
            }
            if (m.startsWith("Initiating transaction") || m.startsWith("Closing JPA EntityManager")) {
                return "[매니저] " + m.replaceAll(" \\[.*]", "");
            }
            return null;
        };
        List<String> commit = new ArrayList<>();
        List<String> rollback = new ArrayList<>();
        withLog("org.springframework.orm.jpa.JpaTransactionManager", Level.DEBUG, manager, () -> {
            members.joinTraced("kim@a.com", false);
            commit.addAll(LOG);
            LOG.clear();
            try {
                members.joinTraced("lee@a.com", true);
            } catch (IllegalStateException ignored) {
                LOG.add("join을 부른 쪽이 받은 예외: IllegalStateException");
            }
            rollback.addAll(LOG);
        });

        assertThat(commit).containsSubsequence("BEFORE_COMMIT 리스너 실행", "[매니저] Initiating transaction commit",
                "AFTER_COMMIT 리스너 실행", "AFTER_COMPLETION 리스너 실행");
        assertThat(commit).doesNotContain("AFTER_ROLLBACK 리스너 실행");
        assertThat(rollback).containsSubsequence("[매니저] Initiating transaction rollback", "AFTER_ROLLBACK 리스너 실행",
                "AFTER_COMPLETION 리스너 실행");
        assertThat(rollback).doesNotContain("AFTER_COMMIT 리스너 실행", "BEFORE_COMMIT 리스너 실행");
        CiOutput.record(LESSON, "phases", "커밋된 가입:\n" + String.join("\n", commit) + "\n\n롤백된 가입:\n" + String.join("\n", rollback));
    }

    @Test
    @DisplayName("가입이 롤백되면 @TransactionalEventListener는 돌지 않는다")
    void rolledBackSkipsListener() {
        assertThatThrownBy(() -> members.joinThenFail("kim@a.com", "after")).isInstanceOf(IllegalStateException.class);

        assertThat(LOG).noneMatch(l -> l.startsWith("@TransactionalEventListener"));
        assertThat(count("ev_member")).isZero();
        CiOutput.record(LESSON, "rollback", String.join("\n", LOG) + "\n(가입 검증 실패로 롤백)\n리스너 실행: 없음\n남은 회원: 0명");
    }

    @Test
    @DisplayName("커밋 뒤 리스너에서 REQUIRES_NEW 없이 쓴 행과 REQUIRES_NEW로 쓴 행")
    void writeAfterCommit() {
        members.join("kim@a.com", "after-coupon-plain");
        int plain = count("ev_coupon");
        members.join("lee@a.com", "after-coupon-new");
        int withNew = count("ev_coupon") - plain;

        assertThat(withNew).isEqualTo(1);
        CiOutput.record(LESSON, "write-after-commit", "커밋 뒤 리스너에서 그냥 insert → 남은 쿠폰 " + plain + "장"
                + "\n커밋 뒤 리스너에서 REQUIRES_NEW로 insert → 남은 쿠폰 " + withNew + "장");
        CiOutput.record(LESSON, "write-after-commit-plain", String.valueOf(plain));
    }

    @Test
    @DisplayName("커밋 뒤 리스너의 쓰기: 그냥, @Transactional(REQUIRED), REQUIRES_NEW를 JdbcTemplate과 JPA로 견준다")
    void writeAfterCommitCases() {
        jdbc.update("delete from prop_record");
        WriteProbe.SEEN.clear();
        String[][] cases = {
                {"probe-jdbc-plain", "JdbcTemplate, 그냥"},
                {"probe-jdbc-required", "JdbcTemplate, @Transactional(REQUIRED)"},
                {"probe-jdbc-new", "JdbcTemplate, REQUIRES_NEW"},
                {"probe-jpa-persist", "JPA persist, 그냥"},
                {"probe-jpa-save", "JPA 리포지토리 save, 그냥"},
                {"probe-jpa-required", "JPA persist, @Transactional(REQUIRED)"},
                {"probe-jpa-new", "JPA persist, REQUIRES_NEW"},
        };
        List<String> lines = new ArrayList<>();
        lines.add("트랜잭션 매니저: " + probe.transactionManagers());
        Map<String, Integer> left = new LinkedHashMap<>();
        for (String[] c : cases) {
            String tag = c[0] + "@a.com";
            members.join(tag, c[0]);
            int n = c[0].contains("jdbc")
                    ? jdbc.queryForObject("select count(*) from ev_coupon where email = ?", Integer.class, tag)
                    : jdbc.queryForObject("select count(*) from prop_record where name = ?", Integer.class, tag);
            left.put(c[0], n);
            lines.add(c[1] + " → 남은 행 " + n);
        }
        List<String> inside = WriteProbe.SEEN.stream().map(l -> l.replace("@a.com", "")).toList();

        assertThat(left).containsExactly(Map.entry("probe-jdbc-plain", 1), Map.entry("probe-jdbc-required", 1),
                Map.entry("probe-jdbc-new", 1), Map.entry("probe-jpa-persist", 0),
                Map.entry("probe-jpa-save", 0), Map.entry("probe-jpa-required", 0),
                Map.entry("probe-jpa-new", 1));
        assertThat(inside).filteredOn(l -> l.contains("리스너 안"))
                .allMatch(l -> l.endsWith("트랜잭션 있음, 가입 트랜잭션의 커넥션이 아직 묶여 있음: true, 그 커넥션의 autoCommit: true"));
        assertThat(inside).contains("probe-jdbc-required 메서드의 트랜잭션: 열린 것에 합류",
                "probe-jdbc-plain 쓴 직후 다른 커넥션에서 보이는 행: 1",
                "probe-jpa-persist Hibernate가 보낸 insert: 0개", "probe-jpa-required 메서드의 트랜잭션: 열린 것에 합류",
                "probe-jpa-new 메서드의 트랜잭션: 새로 엶", "probe-jpa-new Hibernate가 보낸 insert: 1개");
        CiOutput.record(LESSON, "write-cases", String.join("\n", lines));
        CiOutput.record(LESSON, "write-cases-inside", String.join("\n", inside));
    }

    @Test
    @DisplayName("리스너 메서드 자신에 @Transactional(REQUIRES_NEW)를 붙이면 새 트랜잭션에서 JPA 저장이 커밋된다")
    void listenerItselfRequiresNew() {
        jdbc.update("delete from prop_record");
        members.join("listener-new@a.com", "listener-new");

        int left = jdbc.queryForObject("select count(*) from prop_record where name = ?", Integer.class, "listener-new@a.com");
        long inserts = SqlCapture.sqls().stream().filter(q -> q.contains("insert into prop_record")).count();
        assertThat(LOG).contains("리스너 메서드의 트랜잭션: 새로 엶");
        assertThat(left).isEqualTo(1);
        assertThat(inserts).isEqualTo(1);
        CiOutput.record(LESSON, "listener-new", "리스너 메서드의 트랜잭션: 새로 엶\nHibernate가 보낸 insert: " + inserts
                + "개\n남은 쿠폰 행: " + left);
    }

    // ── 작은 컨텍스트: 리스너 메서드에 붙인 @Transactional ──
    /** 리스너 메서드에 기본 @Transactional을 붙인 것 */
    public static class Bad {
        public static class CouponListener {
            @TransactionalEventListener
            @Transactional
            public void giveCoupon(MemberJoined e) {
            }
        }
    }

    /** 리스너 메서드에 REQUIRES_NEW를 붙인 것 */
    public static class Good {
        public static class CouponListener {
            @TransactionalEventListener
            @Transactional(propagation = Propagation.REQUIRES_NEW)
            public void giveCoupon(MemberJoined e) {
            }
        }
    }

    @Test
    @DisplayName("커밋 뒤 리스너 메서드에 REQUIRES_NEW가 아닌 @Transactional을 붙이면 앱이 뜨지 않는다 (스프링 6.1부터)")
    void transactionalOnListenerFailsStartup() {
        String message;
        try (var ctx = new AnnotationConfigApplicationContext()) {
            ctx.register(TxOn.class);
            ctx.registerBean("couponListener", Bad.CouponListener.class);
            assertThatThrownBy(ctx::refresh).isInstanceOf(org.springframework.beans.factory.BeanInitializationException.class)
                    .hasRootCauseInstanceOf(IllegalStateException.class);
        }
        try (var ctx = new AnnotationConfigApplicationContext()) {
            ctx.register(TxOn.class);
            ctx.registerBean("couponListener", Bad.CouponListener.class);
            Throwable e = org.assertj.core.api.Assertions.catchThrowable(ctx::refresh);
            message = e.getClass().getSimpleName() + ": " + shortNames(e.getMessage());
        }
        try (var ctx = new AnnotationConfigApplicationContext()) {
            ctx.register(TxOn.class);
            ctx.registerBean("couponListener", Good.CouponListener.class);
            ctx.refresh();
        }
        CiOutput.record(LESSON, "tx-on-listener", "@TransactionalEventListener + @Transactional (REQUIRED):\n" + message
                + "\n\n@TransactionalEventListener + @Transactional(propagation = REQUIRES_NEW):\n앱이 뜸");
    }

    @Test
    @DisplayName("트랜잭션 밖에서 낸 이벤트는 @TransactionalEventListener가 기본으로 듣지 않는다. DEBUG 로그에 건너뛴다고 남는다")
    void outsideTransaction() {
        withLog("org.springframework.transaction.event.TransactionalApplicationListenerMethodAdapter", Level.DEBUG,
                e -> e.getFormattedMessage().startsWith("No transaction is active") ? "[DEBUG] " + e.getFormattedMessage() : null,
                () -> members.publishOutside("kim@a.com", "after"));

        assertThat(LOG).noneMatch(l -> l.startsWith("@TransactionalEventListener"));
        assertThat(LOG).anyMatch(l -> l.startsWith("[DEBUG] No transaction is active - skipping"));
        String skipped = LOG.get(0);
        CiOutput.record(LESSON, "outside", "트랜잭션 없이 publishEvent → @TransactionalEventListener 실행: 없음");

        // 트랜잭션 안에서 내면 같은 로거가 동기화를 걸었다고 남긴다
        LOG.clear();
        withLog("org.springframework.transaction.event.TransactionalApplicationListenerMethodAdapter", Level.DEBUG,
                e -> e.getFormattedMessage().startsWith("Registered transaction synchronization") ? "[DEBUG] " + e.getFormattedMessage() : null,
                () -> members.join("lee@a.com", "after"));
        assertThat(LOG).anyMatch(l -> l.startsWith("[DEBUG] Registered transaction synchronization for"));
        String registered = LOG.stream().filter(l -> l.startsWith("[DEBUG]")).findFirst().orElseThrow();
        CiOutput.record(LESSON, "outside-log", "트랜잭션 안에서 publishEvent:\n" + shortEvent(registered)
                + "\n\n트랜잭션 없이 publishEvent:\n" + shortEvent(skipped));
    }

    /** 로그의 이벤트 설명에서 컨텍스트의 긴 이름을 줄인다 */
    static String shortEvent(String line) {
        return line.replaceAll("org\\.springframework\\.context\\.", "").replaceAll("\\[source=.*$", "[...]");
    }
}
