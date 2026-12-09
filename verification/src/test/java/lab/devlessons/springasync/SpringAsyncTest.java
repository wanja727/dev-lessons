package lab.devlessons.springasync;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import lab.devlessons.support.CiOutput;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.aop.Advisor;
import org.springframework.aop.framework.Advised;
import org.springframework.aop.interceptor.AsyncUncaughtExceptionHandler;
import org.springframework.batch.support.transaction.ResourcelessTransactionManager;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.task.TaskExecutionAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.task.TaskDecorator;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.scheduling.annotation.Async;
import org.springframework.scheduling.annotation.AsyncConfigurer;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.concurrent.DelegatingSecurityContextRunnable;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.testcontainers.containers.PostgreSQLContainer;

/**
 * 레슨 "@Async"(S14)의 주장을 작은 스프링 부트 앱으로 확인한다. 실행기는 스프링 부트의 자동 설정
 * (TaskExecutionAutoConfiguration)을 그대로 쓴다. 트랜잭션은 DB 없이 ResourcelessTransactionManager로 열고,
 * 커밋 전의 행이 보이는지는 PostgreSQL을 띄워 확인한다.
 */
class SpringAsyncTest {

    private static final String LESSON = "spring-async";
    static final List<String> LOG = Collections.synchronizedList(new ArrayList<>());
    static final List<Throwable> HANDLED = Collections.synchronizedList(new ArrayList<>());

    /** 지금 스레드의 호출 경로에서 @Async에 관계된 줄만 먼저 불린 것부터 적는다. */
    static String path() {
        List<String> frames = StackWalker.getInstance().walk(s -> s
                .filter(f -> {
                    String c = f.getClassName();
                    return c.equals("java.lang.Thread") || c.startsWith("java.util.concurrent.ThreadPoolExecutor")
                            || c.startsWith("java.util.concurrent.FutureTask")
                            || c.startsWith("java.util.concurrent.CompletableFuture")
                            || c.startsWith("org.springframework.aop.interceptor.AsyncExecutionInterceptor")
                            || c.startsWith("org.springframework.transaction.interceptor.TransactionInterceptor")
                            || c.startsWith("org.springframework.aop.framework.CglibAopProxy$DynamicAdvisedInterceptor")
                            || (c.startsWith("lab.devlessons.springasync") && !f.getMethodName().equals("path"));
                })
                .map(f -> {
                    String c = f.getClassName();
                    c = c.substring(c.lastIndexOf('.') + 1).replace("SpringAsyncTest$", "");
                    return c + "." + f.getMethodName();
                })
                .collect(Collectors.toList()));
        Collections.reverse(frames);
        List<String> out = new ArrayList<>();
        for (String f : frames) {
            if (out.isEmpty() || !out.get(out.size() - 1).equals(f)) {
                out.add(f);
            }
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < out.size(); i++) {
            sb.append(i + 1).append(". ").append(out.get(i)).append('\n');
        }
        return sb.toString().strip();
    }

    static String user() {
        Authentication a = SecurityContextHolder.getContext().getAuthentication();
        return a == null ? "null" : a.getName();
    }

    public static class ReceiptMailer {
        // 주입된 것은 프록시라 필드에 넣으면 진짜 객체에 닿지 않는다. 테스트용 걸쇠는 static으로 둔다
        static volatile CountDownLatch done;
        static volatile CountDownLatch release;
        static final AtomicReference<String> PATH = new AtomicReference<>();
        static final AtomicReference<CompletableFuture<String>> MADE = new AtomicReference<>();

        /** 레슨의 처음 예측 코드 */
        @Async
        public void send(String receipt) throws InterruptedException {
            LOG.add("send 스레드: " + Thread.currentThread().getName());
            PATH.set(path());
            Thread.sleep(300);
            if (done != null) {
                done.countDown();
            }
        }

        @Async
        public void block() throws InterruptedException {
            release.await(10, TimeUnit.SECONDS);
        }

        @Async
        public void slowMail(int n) {
            LOG.add("메일 " + n + " 시작");
            try {
                Thread.sleep(500);
                LOG.add("메일 " + n + " 끝");
            } catch (InterruptedException e) {
                LOG.add("메일 " + n + " 중단(interrupt)");
            }
        }

        @Async
        public void failVoid() {
            throw new IllegalStateException("메일 서버 응답 없음");
        }

        @Async
        public CompletableFuture<Void> failFuture() {
            throw new IllegalStateException("메일 서버 응답 없음");
        }

        @Async
        public CompletableFuture<String> okFuture() {
            CompletableFuture<String> made = CompletableFuture.completedFuture("영수증 메일 보냄");
            MADE.set(made);
            return made;
        }

        /** Future도 void도 아닌 반환 타입 */
        @Async
        public String sendAndReport() {
            LOG.add("sendAndReport 실행");
            return "보냄";
        }

        @Async
        public CompletableFuture<String> where() {
            return CompletableFuture.completedFuture(Thread.currentThread().getName());
        }

        @Async("mailExecutor")
        public CompletableFuture<String> whereMail() {
            return CompletableFuture.completedFuture(Thread.currentThread().getName());
        }

        public void sendAllInside() throws InterruptedException {
            LOG.add("sendAllInside 스레드: " + Thread.currentThread().getName());
            this.send("r1");
        }

        @Async
        @Transactional
        public CompletableFuture<String> inside() {
            PATH.set(path());
            return CompletableFuture.completedFuture(here());
        }

        @Async
        public CompletableFuture<String> insidePlain() {
            return CompletableFuture.completedFuture(
                    "스레드 " + Thread.currentThread().getName() + ", 로그인 사용자 " + user()
                            + ", MDC requestId " + MDC.get("requestId"));
        }
    }

    static String here() {
        return "스레드 " + Thread.currentThread().getName()
                + "\n  트랜잭션 " + (TransactionSynchronizationManager.isActualTransactionActive()
                        ? TransactionSynchronizationManager.getCurrentTransactionName().replace("lab.devlessons.springasync.SpringAsyncTest$", "")
                        : "없음")
                + "\n  로그인 사용자 " + user()
                + "\n  요청(RequestContextHolder) " + (RequestContextHolder.getRequestAttributes() == null ? "null"
                        : ((ServletRequestAttributes) RequestContextHolder.getRequestAttributes()).getRequest().getRequestURI())
                + "\n  MDC requestId " + MDC.get("requestId");
    }

    public static class Caller {
        private final ReceiptMailer mailer;

        public Caller(ReceiptMailer mailer) {
            this.mailer = mailer;
        }

        @Transactional
        public String callFromTransaction() throws Exception {
            String mine = "부른 쪽: " + here();
            return mine + "\n@Async 메서드: " + mailer.inside().get(5, TimeUnit.SECONDS);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAsync
    @EnableTransactionManagement
    @ImportAutoConfiguration(TaskExecutionAutoConfiguration.class)
    static class App implements AsyncConfigurer {
        @Bean
        ReceiptMailer receiptMailer() {
            return new ReceiptMailer();
        }

        @Bean
        Caller caller(ReceiptMailer mailer) {
            return new Caller(mailer);
        }

        @Bean
        PlatformTransactionManager transactionManager() {
            return new ResourcelessTransactionManager();
        }

        /** 레슨의 핸들러 코드 */
        @Override
        public AsyncUncaughtExceptionHandler getAsyncUncaughtExceptionHandler() {
            return (Throwable e, Method m, Object... params) -> HANDLED.add(e);
        }
    }

    /** 핸들러를 바꾸지 않은 앱 */
    @Configuration(proxyBeanMethods = false)
    @EnableAsync
    @ImportAutoConfiguration(TaskExecutionAutoConfiguration.class)
    static class DefaultHandlerApp {
        @Bean
        ReceiptMailer receiptMailer() {
            return new ReceiptMailer();
        }
    }

    /** @EnableAsync를 빠뜨린 앱. 실행기 자동 설정은 켜져 있다 */
    @Configuration(proxyBeanMethods = false)
    @ImportAutoConfiguration(TaskExecutionAutoConfiguration.class)
    static class NoEnableApp {
        @Bean
        ReceiptMailer receiptMailer() {
            return new ReceiptMailer();
        }
    }

    /** 실행기 빈을 하나 직접 만든 앱 */
    @Configuration(proxyBeanMethods = false)
    @EnableAsync
    @ImportAutoConfiguration(TaskExecutionAutoConfiguration.class)
    static class OneExecutorApp {
        @Bean
        ReceiptMailer receiptMailer() {
            return new ReceiptMailer();
        }

        @Bean
        ThreadPoolTaskExecutor mailExecutor() {
            var e = new ThreadPoolTaskExecutor();
            e.setCorePoolSize(2);
            e.setQueueCapacity(100);
            e.setThreadNamePrefix("mail-");
            return e;
        }
    }

    /** 실행기 빈을 둘 직접 만든 앱 */
    @Configuration(proxyBeanMethods = false)
    @EnableAsync
    @ImportAutoConfiguration(TaskExecutionAutoConfiguration.class)
    static class TwoExecutorsApp {
        @Bean
        ReceiptMailer receiptMailer() {
            return new ReceiptMailer();
        }

        @Bean
        ThreadPoolTaskExecutor mailExecutor() {
            var e = new ThreadPoolTaskExecutor();
            e.setCorePoolSize(2);
            e.setQueueCapacity(100);
            e.setThreadNamePrefix("mail-");
            return e;
        }

        @Bean
        ThreadPoolTaskExecutor reportExecutor() {
            var e = new ThreadPoolTaskExecutor();
            e.setCorePoolSize(2);
            e.setQueueCapacity(100);
            e.setThreadNamePrefix("report-");
            return e;
        }
    }

    /** 레슨의 TaskDecorator 코드: 일을 넘길 때 MDC와 로그인 정보를 함께 넘긴다 */
    @Configuration(proxyBeanMethods = false)
    static class DecoratorConfig {
        @Bean
        TaskDecorator contextCopier() {
            return task -> {
                Map<String, String> mdc = MDC.getCopyOfContextMap();
                Runnable withMdc = () -> {
                    if (mdc != null) {
                        MDC.setContextMap(mdc);
                    }
                    try {
                        task.run();
                    } finally {
                        MDC.clear();
                    }
                };
                return new DelegatingSecurityContextRunnable(withMdc);
            };
        }
    }

    public static class OrderMailer {
        private final JdbcTemplate jdbc;

        public OrderMailer(JdbcTemplate jdbc) {
            this.jdbc = jdbc;
        }

        @Async
        @Transactional(readOnly = true)
        public CompletableFuture<String> find(long id) {
            Integer n = jdbc.queryForObject("select count(*) from async_orders where id = ?", Integer.class, id);
            return CompletableFuture.completedFuture(Thread.currentThread().getName() + "에서 조회: " + (n == 1 ? "있음" : "없음"));
        }
    }

    public static class OrderService {
        private final JdbcTemplate jdbc;
        private final OrderMailer mailer;

        public OrderService(JdbcTemplate jdbc, OrderMailer mailer) {
            this.jdbc = jdbc;
            this.mailer = mailer;
        }

        @Transactional
        public String place(long id) throws Exception {
            jdbc.update("insert into async_orders (id) values (?)", id);
            // 커밋 전에 @Async 메서드의 결과를 기다린다. 기다리는 동안에는 이 트랜잭션이 커밋되지 않는다
            return mailer.find(id).get(5, TimeUnit.SECONDS);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAsync
    @EnableTransactionManagement
    @ImportAutoConfiguration(TaskExecutionAutoConfiguration.class)
    static class PgApp {
        @Bean
        DataSource dataSource(Environment env) {
            return new DriverManagerDataSource(env.getProperty("pg.url"), env.getProperty("pg.user"), env.getProperty("pg.password"));
        }

        @Bean
        PlatformTransactionManager transactionManager(DataSource ds) {
            return new DataSourceTransactionManager(ds);
        }

        @Bean
        JdbcTemplate jdbcTemplate(DataSource ds) {
            return new JdbcTemplate(ds);
        }

        @Bean
        OrderMailer orderMailer(JdbcTemplate jdbc) {
            return new OrderMailer(jdbc);
        }

        @Bean
        OrderService orderService(JdbcTemplate jdbc, OrderMailer mailer) {
            return new OrderService(jdbc, mailer);
        }
    }

    private static ConfigurableApplicationContext run(String... props) {
        return run(new Class<?>[] {App.class}, props);
    }

    private static ConfigurableApplicationContext run(Class<?>[] sources, String... props) {
        String[] all = new String[props.length + 2];
        all[0] = "spring.main.banner-mode=off";
        all[1] = "spring.main.log-startup-info=false";
        System.arraycopy(props, 0, all, 2, props.length);
        return new SpringApplicationBuilder(sources).web(WebApplicationType.NONE).properties(all).run();
    }

    @Test
    @DisplayName("@Async 메서드는 task-N 스레드에서 돌고, 부른 쪽은 끝나길 기다리지 않는다. 내부 호출은 같은 스레드다")
    void runsOnTaskThread() throws Exception {
        try (var ctx = run()) {
            ReceiptMailer mailer = ctx.getBean(ReceiptMailer.class);
            LOG.clear();
            ReceiptMailer.done = new CountDownLatch(1);
            long start = System.nanoTime();
            mailer.send("r1");
            long returnedMs = (System.nanoTime() - start) / 1_000_000;
            ReceiptMailer.done.await(5, TimeUnit.SECONDS);
            String thread = LOG.get(0);

            assertThat(thread).matches("send 스레드: task-\\d+");
            assertThat(returnedMs).isLessThan(200);

            LOG.clear();
            ReceiptMailer.done = null;
            mailer.sendAllInside();
            List<String> inside = new ArrayList<>(LOG);
            assertThat(inside.get(1)).isEqualTo(inside.get(0).replace("sendAllInside", "send"));
            CiOutput.record(LESSON, "thread", "부른 쪽 스레드: " + Thread.currentThread().getName().replace("Test worker", "main")
                    + "\n" + thread + "\nsend는 300ms 걸리지만 부른 쪽은 " + returnedMs + "ms 만에 돌아옴"
                    + "\n\n같은 클래스 안에서 this.send(...)로 부름\n" + String.join("\n", inside).replace("Test worker", "main"));
        }
    }

    @Test
    @DisplayName("@EnableAsync의 처리기가 빈을 프록시로 바꾸고, 그 프록시의 AsyncExecutionInterceptor가 일을 실행기에 넘긴다")
    void proxyHandsOffToExecutor() throws Exception {
        try (var ctx = run()) {
            ReceiptMailer mailer = ctx.getBean(ReceiptMailer.class);
            Object processor = ctx.getBean("org.springframework.context.annotation.internalAsyncAnnotationProcessor");
            String advisors = Arrays.stream(((Advised) mailer).getAdvisors())
                    .map((Advisor a) -> a.getClass().getSimpleName() + " → " + a.getAdvice().getClass().getSimpleName())
                    .collect(Collectors.joining("\n  "));

            ReceiptMailer.done = new CountDownLatch(1);
            mailer.send("r1");
            ReceiptMailer.done.await(5, TimeUnit.SECONDS);
            String sendPath = ReceiptMailer.PATH.get();

            assertThat(processor.getClass().getSimpleName()).isEqualTo("AsyncAnnotationBeanPostProcessor");
            assertThat(mailer.getClass().getName()).contains("$$SpringCGLIB$$");
            assertThat(advisors).startsWith("AsyncAnnotationAdvisor → AnnotationAsyncExecutionInterceptor");
            assertThat(sendPath).contains("AsyncExecutionInterceptor.lambda$invoke").contains("ReceiptMailer.send")
                    .contains("ThreadPoolExecutor$Worker.run");
            CiOutput.record(LESSON, "chain", "@EnableAsync가 넣은 처리기: " + processor.getClass().getSimpleName()
                    + "\n받은 빈의 클래스: " + mailer.getClass().getSimpleName().replace("SpringAsyncTest$", "")
                    + "\n프록시의 체인(앞 칸부터):\n  " + advisors
                    + "\n\ntask-1 스레드에서 send까지 온 길(먼저 불린 것부터):\n" + sendPath);
            ReceiptMailer.done = null;
        }
    }

    @Test
    @DisplayName("@EnableAsync가 없으면 실행기가 있어도 프록시가 없어 @Async는 부른 스레드에서 그대로 돈다")
    void withoutEnableAsync() throws Exception {
        try (var ctx = run(new Class<?>[] {NoEnableApp.class})) {
            ReceiptMailer mailer = ctx.getBean(ReceiptMailer.class);
            String where = mailer.where().get(5, TimeUnit.SECONDS).replace("Test worker", "main");

            assertThat(ctx.containsBean("applicationTaskExecutor")).isTrue();
            assertThat(mailer.getClass()).isEqualTo(ReceiptMailer.class);
            assertThat(where).isEqualTo("main");
            CiOutput.record(LESSON, "no-enable", "@EnableAsync를 빠뜨린 앱\n  applicationTaskExecutor 빈: 있음\n  받은 빈의 클래스: "
                    + mailer.getClass().getSimpleName() + "\n  @Async 메서드가 돈 스레드: " + where);
        }
    }

    @Test
    @DisplayName("Future도 void도 아닌 반환 타입의 @Async 메서드는 부르는 순간 IllegalArgumentException")
    void otherReturnTypeFails() throws Exception {
        try (var ctx = run()) {
            ReceiptMailer mailer = ctx.getBean(ReceiptMailer.class);
            LOG.clear();
            Throwable thrown = null;
            try {
                mailer.sendAndReport();
            } catch (Throwable t) {
                thrown = t;
            }
            Thread.sleep(300);
            boolean ran = LOG.contains("sendAndReport 실행");

            assertThat(thrown).isInstanceOf(IllegalArgumentException.class);
            assertThat(ran).isFalse();
            CiOutput.record(LESSON, "return-type", "String sendAndReport() 호출 → 부른 쪽에서\n"
                    + thrown.getClass().getSimpleName() + ": " + thrown.getMessage()
                    + "\n메서드 본문은 실행되지 않음");
        }
    }

    @Test
    @DisplayName("자동 설정 실행기는 코어 8, 큐 무제한이라 작업 1,000개를 넣어도 스레드는 8개다")
    void defaultExecutor() throws Exception {
        try (var ctx = run()) {
            ThreadPoolTaskExecutor exec = ctx.getBean("applicationTaskExecutor", ThreadPoolTaskExecutor.class);
            ReceiptMailer mailer = ctx.getBean(ReceiptMailer.class);
            ReceiptMailer.release = new CountDownLatch(1);
            for (int i = 0; i < 1000; i++) {
                mailer.block();
            }
            Thread.sleep(300);
            int pool = exec.getPoolSize();
            int queued = exec.getQueueSize();
            var tpe = exec.getThreadPoolExecutor();
            ReceiptMailer.release.countDown();

            assertThat(exec.getCorePoolSize()).isEqualTo(8);
            assertThat(exec.getMaxPoolSize()).isEqualTo(Integer.MAX_VALUE);
            assertThat(exec.getQueueCapacity()).isEqualTo(Integer.MAX_VALUE);
            assertThat(pool).isEqualTo(8);
            assertThat(tpe.getQueue()).isInstanceOf(java.util.concurrent.LinkedBlockingQueue.class);
            CiOutput.record(LESSON, "defaults", "applicationTaskExecutor (" + exec.getClass().getSimpleName() + ")"
                    + "\n코어 스레드: " + exec.getCorePoolSize()
                    + "\n최대 스레드: " + exec.getMaxPoolSize() + "\n큐 크기: " + exec.getQueueCapacity()
                    + "\n스레드 이름 앞머리: " + exec.getThreadNamePrefix()
                    + "\n안에서 일하는 풀: " + tpe.getClass().getSuperclass().getName()
                    + "\n  큐: " + tpe.getQueue().getClass().getSimpleName()
                    + "\n  넘칠 때: " + tpe.getRejectedExecutionHandler().getClass().getSimpleName()
                    + "\n\n멈춰 있는 작업 1,000개를 넣은 뒤\n스레드: " + pool + "개\n큐에서 기다리는 작업: " + queued + "개");
        }
    }

    @Test
    @DisplayName("코어 2, 최대 4, 큐 10이면 작업 20개 가운데 14개를 받고 나머지는 부른 쪽에서 TaskRejectedException")
    void boundedExecutorRejects() throws Exception {
        try (var ctx = run("spring.task.execution.pool.core-size=2", "spring.task.execution.pool.max-size=4",
                "spring.task.execution.pool.queue-capacity=10")) {
            ReceiptMailer mailer = ctx.getBean(ReceiptMailer.class);
            ThreadPoolTaskExecutor exec = ctx.getBean("applicationTaskExecutor", ThreadPoolTaskExecutor.class);
            ReceiptMailer.release = new CountDownLatch(1);
            int accepted = 0;
            int rejected = 0;
            TaskRejectedException firstRejection = null;
            for (int i = 0; i < 20; i++) {
                try {
                    mailer.block();
                    accepted++;
                } catch (TaskRejectedException e) {
                    rejected++;
                    if (firstRejection == null) {
                        firstRejection = e;
                    }
                }
            }
            int pool = exec.getPoolSize();
            ReceiptMailer.release.countDown();

            assertThat(accepted).isEqualTo(14);
            assertThat(rejected).isEqualTo(6);
            assertThat(firstRejection.getCause()).isInstanceOf(java.util.concurrent.RejectedExecutionException.class);
            String msg = firstRejection.getMessage();
            CiOutput.record(LESSON, "bounded", "core-size=2, max-size=4, queue-capacity=10\n멈춰 있는 작업 20개를 넣음\n받음: "
                    + accepted + "개 (스레드 " + pool + "개 + 큐 10개)\n거절: " + rejected + "개 (부른 쪽에서 TaskRejectedException)"
                    + "\n\n첫 거절의 메시지:\n" + msg.replaceAll("org\\.springframework\\.aop\\.interceptor\\.(AsyncExecutionInterceptor\\$\\$Lambda)\\S*", "$1...")
                    + "\n원인: " + firstRejection.getCause().getClass().getSimpleName());
        }
    }

    @Test
    @DisplayName("실행기 빈을 하나 만들면 자동 설정 실행기가 빠지고 이름 없는 @Async도 그 실행기에서 돈다. 둘이면 SimpleAsyncTaskExecutor로 간다")
    void customExecutorBeans() throws Exception {
        String one;
        try (var ctx = run(new Class<?>[] {OneExecutorApp.class})) {
            ReceiptMailer mailer = ctx.getBean(ReceiptMailer.class);
            String plain = mailer.where().get(5, TimeUnit.SECONDS);
            assertThat(ctx.containsBean("applicationTaskExecutor")).isFalse();
            assertThat(plain).startsWith("mail-");
            one = "실행기 빈 mailExecutor 하나를 만든 앱\n  applicationTaskExecutor 빈: " + (ctx.containsBean("applicationTaskExecutor") ? "있음" : "없음")
                    + "\n  @Async: " + plain;
        }
        String two;
        Logger logger = (Logger) LoggerFactory.getLogger("org.springframework.scheduling.annotation.AnnotationAsyncExecutionInterceptor");
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        try (var ctx = run(new Class<?>[] {TwoExecutorsApp.class})) {
            // 스프링 부트가 뜨면서 로그 설정을 다시 읽으므로 앱이 뜬 뒤에 붙인다. 기본 실행기는 처음 부를 때 찾는다
            logger.addAppender(appender);
            ReceiptMailer mailer = ctx.getBean(ReceiptMailer.class);
            String plain = mailer.where().get(5, TimeUnit.SECONDS);
            String named = mailer.whereMail().get(5, TimeUnit.SECONDS);
            String plain2 = mailer.where().get(5, TimeUnit.SECONDS);
            String info = appender.list.stream().map(ILoggingEvent::getFormattedMessage)
                    .filter(m -> m.startsWith("More than one TaskExecutor")).findFirst().orElse("(없음)");
            assertThat(plain).startsWith("SimpleAsyncTaskExecutor-");
            assertThat(named).startsWith("mail-");
            assertThat(info).startsWith("More than one TaskExecutor");
            two = "실행기 빈 mailExecutor, reportExecutor 둘을 만든 앱\n  @Async(\"mailExecutor\"): " + named
                    + "\n  @Async: " + plain + "\n  @Async 한 번 더: " + plain2
                    + "\n  처음 부를 때 남은 INFO 로그:\n  " + info;
        } finally {
            logger.detachAppender(appender);
        }
        String forced;
        try (var ctx = run(new Class<?>[] {TwoExecutorsApp.class}, "spring.task.execution.mode=force")) {
            ReceiptMailer mailer = ctx.getBean(ReceiptMailer.class);
            String plain = mailer.where().get(5, TimeUnit.SECONDS);
            String named = mailer.whereMail().get(5, TimeUnit.SECONDS);
            assertThat(ctx.containsBean("applicationTaskExecutor")).isTrue();
            assertThat(plain).startsWith("task-");
            assertThat(named).startsWith("mail-");
            forced = "같은 앱에 spring.task.execution.mode=force\n  applicationTaskExecutor 빈: 있음\n  @Async(\"mailExecutor\"): " + named
                    + "\n  @Async: " + plain;
        }
        CiOutput.record(LESSON, "custom", one + "\n\n" + two + "\n\n" + forced);
    }

    @Test
    @DisplayName("void @Async의 예외는 부른 쪽에 오지 않고 AsyncUncaughtExceptionHandler로 가고, CompletableFuture면 join에서 받는다")
    void exceptions() throws Exception {
        try (var ctx = run()) {
            ReceiptMailer mailer = ctx.getBean(ReceiptMailer.class);
            HANDLED.clear();
            mailer.failVoid();
            long deadline = System.nanoTime() + 5_000_000_000L;
            while (HANDLED.isEmpty() && System.nanoTime() < deadline) {
                Thread.sleep(10);
            }
            AtomicReference<Throwable> joined = new AtomicReference<>();
            CompletableFuture<Void> f = mailer.failFuture();
            try {
                f.join();
            } catch (CompletionException e) {
                joined.set(e);
            }
            CompletableFuture<String> ok = mailer.okFuture();
            String okValue = ok.join();
            boolean same = ok == ReceiptMailer.MADE.get();

            assertThat(HANDLED).hasSize(1);
            assertThat(joined.get()).isInstanceOf(CompletionException.class).hasCauseInstanceOf(IllegalStateException.class);
            assertThat(same).isFalse();
            CiOutput.record(LESSON, "exceptions", "void failVoid() 호출 → 부른 쪽: 예외 없음\n  핸들러가 받음: "
                    + HANDLED.get(0).getClass().getSimpleName() + ": " + HANDLED.get(0).getMessage()
                    + "\nCompletableFuture failFuture() 호출 → join(): " + joined.get().getClass().getSimpleName()
                    + " (원인 " + joined.get().getCause().getClass().getSimpleName() + ")"
                    + "\nCompletableFuture okFuture() 호출 → join(): " + okValue
                    + "\n  부른 쪽이 받은 future가 메서드가 만든 future와 같은 객체인가: " + same);
        }
    }

    @Test
    @DisplayName("핸들러를 바꾸지 않으면 void @Async의 예외는 SimpleAsyncUncaughtExceptionHandler가 ERROR 로그 한 줄로 남긴다")
    void defaultHandlerOnlyLogs() throws Exception {
        Logger logger = (Logger) LoggerFactory.getLogger("org.springframework.aop.interceptor.SimpleAsyncUncaughtExceptionHandler");
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        try (var ctx = run(new Class<?>[] {DefaultHandlerApp.class})) {
            // 스프링 부트가 뜨면서 로그 설정을 다시 읽으므로 앱이 뜬 뒤에 붙인다
            logger.addAppender(appender);
            ReceiptMailer mailer = ctx.getBean(ReceiptMailer.class);
            Throwable atCaller = null;
            try {
                mailer.failVoid();
            } catch (Throwable t) {
                atCaller = t;
            }
            long deadline = System.nanoTime() + 5_000_000_000L;
            while (appender.list.isEmpty() && System.nanoTime() < deadline) {
                Thread.sleep(10);
            }
            ILoggingEvent e = appender.list.get(0);

            assertThat(atCaller).isNull();
            assertThat(e.getLevel().toString()).isEqualTo("ERROR");
            CiOutput.record(LESSON, "default-handler", "부른 쪽: " + (atCaller == null ? "예외 없음" : atCaller.toString())
                    + "\n로그(" + e.getThreadName() + " 스레드):\n" + e.getLevel() + " " + e.getLoggerName().replace("org.springframework.aop.interceptor.", "o.s.a.i.")
                    + " : " + e.getFormattedMessage().replace("lab.devlessons.springasync.SpringAsyncTest$", "")
                    + "\njava.lang.IllegalStateException: " + e.getThrowableProxy().getMessage());
        } finally {
            logger.detachAppender(appender);
        }
    }

    @Test
    @DisplayName("@Async 메서드에는 부른 쪽의 트랜잭션, SecurityContextHolder, RequestContextHolder, MDC가 따라가지 않는다")
    void contextDoesNotFollow() throws Exception {
        try (var ctx = run()) {
            SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("kim", null, List.of()));
            RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(new MockHttpServletRequest("POST", "/orders")));
            MDC.put("requestId", "r-42");
            try {
                String out = ctx.getBean(Caller.class).callFromTransaction().replace("Test worker", "main");
                String insidePath = ReceiptMailer.PATH.get();

                assertThat(out).contains("트랜잭션 Caller.callFromTransaction").contains("로그인 사용자 kim").contains("/orders");
                assertThat(out).contains("트랜잭션 ReceiptMailer.inside").contains("로그인 사용자 null")
                        .contains("요청(RequestContextHolder) null").contains("MDC requestId null");
                assertThat(insidePath.indexOf("AsyncExecutionInterceptor")).isLessThan(insidePath.indexOf("TransactionInterceptor"));
                CiOutput.record(LESSON, "context", out + "\n\n@Async 메서드가 task 스레드에서 불린 길:\n" + insidePath);
            } finally {
                SecurityContextHolder.clearContext();
                RequestContextHolder.resetRequestAttributes();
                MDC.clear();
            }
        }
    }

    @Test
    @DisplayName("TaskDecorator 빈을 두면 스프링 부트가 실행기에 달고, 일을 넘길 때 MDC와 로그인 정보를 함께 넘긴다")
    void decoratorCopiesContext() throws Exception {
        try (var ctx = run(new Class<?>[] {App.class, DecoratorConfig.class})) {
            ReceiptMailer mailer = ctx.getBean(ReceiptMailer.class);
            SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("kim", null, List.of()));
            MDC.put("requestId", "r-42");
            try {
                String out = mailer.insidePlain().get(5, TimeUnit.SECONDS);
                assertThat(out).contains("로그인 사용자 kim").contains("MDC requestId r-42");
                CiOutput.record(LESSON, "decorator", "TaskDecorator 빈을 둔 앱\n부른 쪽: 로그인 사용자 kim, MDC requestId r-42\n@Async 메서드: " + out);
            } finally {
                SecurityContextHolder.clearContext();
                MDC.clear();
            }
        }
    }

    @Test
    @DisplayName("부른 쪽이 커밋하기 전에는 @Async 메서드의 새 트랜잭션에서 그 행이 보이지 않는다 (PostgreSQL)")
    void uncommittedRowIsInvisible() throws Exception {
        try (PostgreSQLContainer<?> pg = new PostgreSQLContainer<>("postgres:16-alpine")) {
            pg.start();
            try (var ctx = run(new Class<?>[] {PgApp.class}, "pg.url=" + pg.getJdbcUrl(), "pg.user=" + pg.getUsername(),
                    "pg.password=" + pg.getPassword())) {
                ctx.getBean(JdbcTemplate.class).execute("create table async_orders (id bigint primary key)");
                String before = ctx.getBean(OrderService.class).place(7);
                String after = ctx.getBean(OrderMailer.class).find(7).get(5, TimeUnit.SECONDS);

                assertThat(before).endsWith("없음");
                assertThat(after).endsWith("있음");
                CiOutput.record(LESSON, "uncommitted", "주문 서비스(main): 주문 7 저장, 커밋 전에 @Async 결과를 기다림\n  "
                        + before + "\n주문 서비스가 커밋한 뒤 다시 부름\n  " + after);
            }
        }
    }

    @Test
    @DisplayName("기본 설정으로 앱을 닫으면 큐의 작업은 버려지고, await-termination을 켜면 모두 끝낸 뒤 닫힌다")
    void shutdown() throws Exception {
        String[] base = {"spring.task.execution.pool.core-size=1"};
        String plain = closeWhileBusy(base);
        String awaited = closeWhileBusy(new String[] {"spring.task.execution.pool.core-size=1",
                "spring.task.execution.shutdown.await-termination=true",
                "spring.task.execution.shutdown.await-termination-period=5s"});

        assertThat(plain).contains("메일 1 끝").doesNotContain("메일 2 끝").doesNotContain("메일 3 끝");
        assertThat(awaited).contains("메일 1 끝").contains("메일 2 끝").contains("메일 3 끝");
        CiOutput.record(LESSON, "shutdown", "코어 1, 0.5초 걸리는 메일 3개를 넣고 바로 앱을 닫음\n\n기본 설정\n" + plain
                + "\n\nawait-termination=true, await-termination-period=5s\n" + awaited);
    }

    private static String closeWhileBusy(String[] props) throws Exception {
        var ctx = run(props);
        ReceiptMailer mailer = ctx.getBean(ReceiptMailer.class);
        LOG.clear();
        for (int i = 1; i <= 3; i++) {
            mailer.slowMail(i);
        }
        Thread.sleep(100);
        long start = System.nanoTime();
        ctx.close();
        long closeMs = (System.nanoTime() - start) / 1_000_000;
        Thread.sleep(1500);
        List<String> log = new ArrayList<>(LOG);
        return "  " + String.join("\n  ", log) + "\n  (앱을 닫는 데 " + (closeMs < 100 ? "0.1초 미만" : String.format("약 %.1f초", closeMs / 1000.0)) + ")";
    }
}
