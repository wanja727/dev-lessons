package lab.devlessons.beanlifecycle;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import jakarta.servlet.http.HttpServletRequest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import lab.devlessons.support.ChildJvm;
import lab.devlessons.support.CiOutput;
import lab.devlessons.support.MiniWeb;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.BeanCreationException;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.InitDestroyAnnotationBeanPostProcessor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.beans.factory.support.AbstractBeanFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Scope;
import org.springframework.core.env.MapPropertySource;
import org.springframework.stereotype.Component;
import org.springframework.stereotype.Repository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.AbstractPlatformTransactionManager;
import org.springframework.transaction.support.DefaultTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.annotation.RequestScope;

/**
 * 레슨 "빈의 생명주기와 스코프"(S3)의 주장을 작은 스프링 컨테이너로 확인한다. DB는 쓰지 않는다.
 * 컨테이너 안의 누가 그 일을 하는지는 콜백 안에서 StackWalker로 스프링 코드의 호출 경로를 찾아 확인한다(본보기: SpringBeansLessonTest.whoInjects).
 * 정상 종료와 강제 종료는 JVM을 하나 더 띄워(ChildJvm) 비교한다.
 */
class BeanLifecycleTest {

    private static final String LESSON = "bean-lifecycle-scope";
    static final List<String> LOG = Collections.synchronizedList(new ArrayList<>());

    // ── 생명주기 ──
    record Policy(long id, String name) {}

    @Repository("couponRepository")
    static class CouponRepository {
        CouponRepository() {
            LOG.add("CouponRepository 생성자");
        }

        List<Policy> findAll() {
            return List.of(new Policy(1, "신규 가입 10%"), new Policy(2, "생일 5,000원"));
        }

        @PreDestroy
        void close() {
            LOG.add("CouponRepository @PreDestroy");
        }

        @Override
        public String toString() {
            return "CouponRepository";
        }
    }

    @Component("couponPolicyCache")
    static class CouponPolicyCache {
        @Autowired
        private CouponRepository repository;

        CouponPolicyCache() {
            LOG.add("CouponPolicyCache 생성자 repository=" + repository);
        }

        @PostConstruct
        void init() {
            LOG.add("CouponPolicyCache @PostConstruct repository=" + repository);
        }

        @PreDestroy
        void close() {
            LOG.add("CouponPolicyCache @PreDestroy");
        }
    }

    /**
     * 레슨 질문 2와 실무 구역의 CouponPolicyCache(생성자 주입)와 같다. 스프링 문서의 권고대로 @PostConstruct는 받은 설정을 확인하고
     * 빈 맵을 준비하기만 한다. 리포지토리(다른 빈)를 불러 맵을 채우는 reload()는 모든 빈이 만들어진 뒤 ApplicationRunner가 부른다
     */
    @Component("couponPolicyCache")
    static class CtorCouponPolicyCache {
        private final CouponRepository repository;
        private final int max;
        private Map<Long, Policy> policies;

        CtorCouponPolicyCache(CouponRepository repository, @Value("${coupon.max}") int max) {
            this.repository = repository;
            this.max = max;
        }

        @PostConstruct
        void init() {
            if (max <= 0) {
                throw new IllegalStateException("coupon.max는 1 이상이어야 해요");
            }
            policies = new ConcurrentHashMap<>();
            LOG.add("CouponPolicyCache @PostConstruct max=" + max + ", 정책 " + policies.size() + "개");
        }

        void reload() {
            for (Policy p : repository.findAll()) {
                policies.put(p.id(), p);
            }
            LOG.add("CouponPolicyCache reload() 정책 " + policies.size() + "개");
        }

        int size() {
            return policies.size();
        }
    }

    @Component("valueInConstructor")
    static class ValueInConstructor {
        @Value("${coupon.max}")
        int max;
        int seenInConstructor;
        int seenInPostConstruct;

        ValueInConstructor() {
            seenInConstructor = max;
        }

        @PostConstruct
        void init() {
            seenInPostConstruct = max;
        }
    }

    // ── 싱글톤 상태 ──
    @Service("orderCounter")
    static class OrderCounter {
        private int count = 0;

        void increase() {
            count++;
        }

        int count() {
            return count;
        }
    }

    @Service("atomicOrderCounter")
    static class AtomicOrderCounter {
        private final AtomicLong count = new AtomicLong();

        void increase() {
            count.incrementAndGet();
        }

        long count() {
            return count.get();
        }
    }

    /** 레슨의 코드 stateful과 같다. audit()에서 잠시 멈출 수 있게 걸쇠를 둔다 */
    @Service("greetingService")
    static class GreetingService {
        private String userName;
        CountDownLatch written;
        CountDownLatch overwritten;

        String greet(String name) throws InterruptedException {
            this.userName = name;
            audit(name);
            return "안녕하세요 " + userName;
        }

        private void audit(String name) throws InterruptedException {
            if (name.equals("kim") && written != null) {
                written.countDown();
                overwritten.await(5, TimeUnit.SECONDS);
            }
        }
    }

    @Service("statelessGreetingService")
    static class StatelessGreetingService {
        String greet(String name) {
            String userName = name;
            return "안녕하세요 " + userName;
        }
    }

    // ── 스코프 ──
    @Component("cart")
    @Scope("prototype")
    static class Cart {
        final List<String> items = new ArrayList<>();
    }

    @Service("cartService")
    static class CartService {
        private final Cart cart;

        CartService(Cart cart) {
            this.cart = cart;
        }

        Cart cart() {
            return cart;
        }
    }

    @Service("providerCartService")
    static class ProviderCartService {
        private final ObjectProvider<Cart> carts;

        ProviderCartService(ObjectProvider<Cart> carts) {
            this.carts = carts;
        }

        Cart newCart() {
            return carts.getObject();
        }
    }

    @Component("traceContext")
    @RequestScope
    static class TraceContext {
        /** 이 객체를 만들게 한 스프링 코드의 호출 경로(바깥부터) */
        static volatile List<String> createdBy;

        private final String id = Integer.toHexString(System.identityHashCode(this));

        TraceContext() {
            createdBy = springFrames();
        }

        // 주입된 것은 프록시라서 필드를 바로 읽지 않고 메서드를 불러야 그 요청의 객체로 간다
        String id() {
            return id;
        }

        @PreDestroy
        void close() {
            LOG.add("TraceContext @PreDestroy " + id);
        }
    }

    /** 싱글톤 컨트롤러에 들어간 프록시가 요청마다 진짜 객체를 어디서 찾는지 본다 */
    @RestController
    static class InsideTraceController {
        private final TraceContext trace;

        InsideTraceController(TraceContext trace) {
            this.trace = trace;
        }

        @GetMapping("/trace/inside")
        String inside(HttpServletRequest request) {
            String id = trace.id();
            List<String> attrs = Collections.list(request.getAttributeNames()).stream()
                    .filter(n -> n.contains("traceContext")).toList();
            return id + "|" + attrs + "|" + typeName(trace.getClass());
        }

        /** 요청을 받은 스레드가 아닌 새 스레드에서 프록시를 부른다 (@Async에 일을 넘긴 것과 같다) */
        @GetMapping("/trace/other-thread")
        String otherThread() throws InterruptedException {
            String[] result = new String[1];
            Thread worker = new Thread(() -> {
                try {
                    result[0] = "성공 " + trace.id();
                } catch (RuntimeException e) {
                    result[0] = e.getClass().getSimpleName() + ": " + e.getMessage()
                            + "\n원인: " + rootCause(e).getClass().getSimpleName() + ": "
                            + rootCause(e).getMessage().replaceAll("\\s+", " ");
                }
            });
            worker.start();
            worker.join();
            return result[0];
        }

        /** 고친 모양: 요청 스레드에서 id를 꺼내 값으로 넘긴다 */
        @GetMapping("/trace/pass-id")
        String passId() throws InterruptedException {
            String traceId = trace.id();
            String[] result = new String[1];
            Thread worker = new Thread(() -> result[0] = "다른 스레드가 받은 id: " + traceId);
            worker.start();
            worker.join();
            return "요청 스레드의 id: " + traceId + "\n" + result[0];
        }
    }

    /** 프록시 없이 request 스코프 빈을 싱글톤 컨트롤러에 넣은 모양. 앱이 뜨지 않는다 */
    static class NoProxy {
        @Component("traceContext")
        @Scope("request")
        static class TraceContext {
        }

        @RestController("traceController")
        static class TraceController {
            TraceController(TraceContext trace) {
            }
        }
    }

    // ── 누가 부르나: 호출 경로를 남기는 빈 ──
    /** 테스트마다 띄운 컨테이너의 빈 팩토리. 콜백 안에서 보관함과 처리기를 본다 */
    static ConfigurableListableBeanFactory BF;
    static final Map<String, String> CALLERS = new java.util.LinkedHashMap<>();

    /** 레슨 질문 1의 두 빈과 같은 모양. 생성자와 콜백에서 그 일을 부른 스프링 코드의 경로를 남긴다 */
    static class Traced {
        @Repository("couponRepository")
        static class CouponRepository {
            CouponRepository() {
                CALLERS.put("repository 필드를 채우러 간 곳", show(springFrames(),
                        "AbstractAutowireCapableBeanFactory.doCreateBean",
                        "AbstractAutowireCapableBeanFactory.populateBean",
                        "AutowiredAnnotationBeanPostProcessor.postProcessProperties"));
            }
        }

        @Component("couponPolicyCache")
        static class CouponPolicyCache {
            @Autowired
            private CouponRepository repository;

            CouponPolicyCache() {
                CALLERS.put("생성자를 부른 곳", show(springFrames(),
                        "AbstractAutowireCapableBeanFactory.doCreateBean",
                        "AbstractAutowireCapableBeanFactory.createBeanInstance"));
            }

            @PostConstruct
            void init() {
                CALLERS.put("@PostConstruct를 부른 곳", show(springFrames(),
                        "AbstractAutowireCapableBeanFactory.doCreateBean",
                        "AbstractAutowireCapableBeanFactory.initializeBean",
                        "InitDestroyAnnotationBeanPostProcessor.postProcessBeforeInitialization")
                        + "\n  이때 보관함에 couponPolicyCache: "
                        + (BF.containsSingleton("couponPolicyCache") ? "있음" : "없음"));
            }

            @PreDestroy
            void close() {
                CALLERS.put("@PreDestroy를 부른 곳", show(springFrames(),
                        "AbstractApplicationContext.close",
                        "DefaultSingletonBeanRegistry.destroySingletons",
                        "DisposableBeanAdapter.destroy",
                        "InitDestroyAnnotationBeanPostProcessor.postProcessBeforeDestruction"));
            }
        }
    }

    /** 생성자에서 필드 주입한 것을 쓰는 실수. 레슨 질문 2의 에러 */
    static class Npe {
        @Component("couponPolicyCache")
        static class CouponPolicyCache {
            @Autowired
            private CouponRepository repository;
            private final List<Policy> policies;

            CouponPolicyCache() {
                policies = repository.findAll();
            }
        }
    }

    /** 문제 bl-ctor-npe의 예: 생성자의 한 줄에서 NullPointerException이 난다 */
    static class Banned {
        @Repository("wordRepository")
        static class WordRepository {
            List<String> findAll() {
                return List.of("바보");
            }
        }

        @Component("bannedWords")
        static class BannedWords {
            @Autowired
            WordRepository repository;
            @Value("${words.max}")
            int max;
            Set<String> words;

            BannedWords() {
                words = new HashSet<>();
                words.addAll(repository.findAll());
            }

            @PostConstruct
            void check() {
                if (words.size() > max) {
                    throw new IllegalStateException("too many");
                }
            }
        }
    }

    // ── 콜백 셋의 순서와 destroyMethod 짐작 ──
    static class MailClient implements InitializingBean, DisposableBean {
        @PostConstruct
        void postConstruct() {
            LOG.add("@PostConstruct");
        }

        @Override
        public void afterPropertiesSet() {
            LOG.add("afterPropertiesSet() (InitializingBean)");
        }

        void start() {
            LOG.add("start() (@Bean의 initMethod)");
        }

        @PreDestroy
        void preDestroy() {
            LOG.add("@PreDestroy");
        }

        @Override
        public void destroy() {
            LOG.add("destroy() (DisposableBean)");
        }

        void stop() {
            LOG.add("stop() (@Bean의 destroyMethod)");
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class MailConfig {
        @Bean(initMethod = "start", destroyMethod = "stop")
        MailClient mailClient() {
            return new MailClient();
        }

        /** destroyMethod를 적지 않았다. 스프링이 close나 shutdown을 찾아 부르는지 본다 */
        @Bean
        ExecutorService mailExecutor() {
            return Executors.newFixedThreadPool(4);
        }
    }

    // ── 정상 종료와 강제 종료: 자식 JVM에서 띄운다 ──
    @Configuration(proxyBeanMethods = false)
    static class ShutdownApp {
        @Bean
        ShutdownMailClient mailClient() {
            return new ShutdownMailClient();
        }

        /** args[0]이 halt면 main 끝에서 Runtime.halt로 멈춘다 (종료 훅을 돌리지 않는다) */
        public static void main(String[] args) {
            new SpringApplicationBuilder(ShutdownApp.class)
                    .web(org.springframework.boot.WebApplicationType.NONE)
                    .properties("spring.main.banner-mode=off", "spring.main.log-startup-info=false",
                            "logging.level.root=warn")
                    .run();
            System.out.println("LOG|main 끝");
            System.out.flush();
            if (args.length > 0 && args[0].equals("halt")) {
                Runtime.getRuntime().halt(0);
            }
        }
    }

    static class ShutdownMailClient {
        @PreDestroy
        void close() {
            System.out.println("LOG|@PreDestroy (스레드: " + Thread.currentThread().getName() + ")");
            System.out.flush();
        }
    }

    // ── @PostConstruct는 프록시로 감싸기 전에 불린다 ──
    static class Tx {
        /** DB 없이, 트랜잭션을 시작하고 끝내는 일만 하는 트랜잭션 매니저 */
        static class NoopTransactionManager extends AbstractPlatformTransactionManager {
            @Override
            protected Object doGetTransaction() {
                return new Object();
            }

            @Override
            protected void doBegin(Object transaction, TransactionDefinition definition) {
            }

            @Override
            protected void doCommit(DefaultTransactionStatus status) {
            }

            @Override
            protected void doRollback(DefaultTransactionStatus status) {
            }
        }

        @Configuration(proxyBeanMethods = false)
        @EnableTransactionManagement
        static class TxConfig {
            @Bean
            PlatformTransactionManager transactionManager() {
                return new NoopTransactionManager();
            }
        }

        /** 레슨 실무 구역의 흔한 실수: @PostConstruct에서 @Transactional 메서드를 부른다 */
        @Component("couponPolicyCache")
        static class CouponPolicyCache {
            @PostConstruct
            void init() {
                LOG.add("@PostConstruct에서 부른 reload()\n  this의 타입: " + getClass().getSimpleName());
                reload();
            }

            @Transactional(readOnly = true)
            public void reload() {
                LOG.add("  트랜잭션: "
                        + (TransactionSynchronizationManager.isActualTransactionActive() ? "있음" : "없음"));
            }
        }

        @Component("couponCacheLoader")
        static class CouponCacheLoader implements ApplicationRunner {
            private final CouponPolicyCache cache;

            CouponCacheLoader(CouponPolicyCache cache) {
                this.cache = cache;
            }

            @Override
            public void run(ApplicationArguments args) {
                LOG.add("ApplicationRunner에서 부른 reload()\n  받은 객체의 타입: "
                        + typeName(cache.getClass()));
                cache.reload();
            }
        }
    }

    // ── 스코프에 따라 갈라지는 길 ──
    static class Life {
        @Component("cart")
        @Scope("prototype")
        static class Cart {
            static volatile List<String> createdBy;
            static int initialized;
            static int destroyed;

            Cart() {
                createdBy = springFrames();
            }

            @PostConstruct
            void init() {
                initialized++;
            }

            @PreDestroy
            void close() {
                destroyed++;
            }
        }

        @Service("cartService")
        static class CartService {
            static List<String> createdBy;
            static int constructed;
            private final ObjectProvider<Cart> carts;

            CartService(ObjectProvider<Cart> carts) {
                constructed++;
                createdBy = springFrames();
                this.carts = carts;
            }

            Cart newCart() {
                return carts.getObject();
            }
        }
    }

    /** 테스트 안의 클래스 이름을 레슨에 쓰는 이름으로 줄인다 (예: CouponPolicyCache$$SpringCGLIB$$0) */
    static String typeName(Class<?> type) {
        String name = type.getName().replace("lab.devlessons.beanlifecycle.BeanLifecycleTest$", "");
        return name.replaceAll("^(Tx|Life|Traced|Npe|NoProxy|Banned)\\$", "");
    }

    /** 지금 스택에서 스프링 코드의 프레임을 "클래스.메서드"로, 바깥(먼저 불린 것)부터 돌려준다 */
    static List<String> springFrames() {
        List<String> inner = StackWalker.getInstance().walk(s -> s
                .filter(f -> f.getClassName().startsWith("org.springframework."))
                .map(f -> f.getClassName().replaceAll("^.*\\.", "").replaceAll("\\$\\$.*$", "")
                        + "." + f.getMethodName())
                .toList());
        List<String> outer = new ArrayList<>(inner);
        Collections.reverse(outer);
        return outer;
    }

    /**
     * frames에 wanted가 이 순서(바깥 → 안)대로 있는지 확인하고, 클래스마다 묶어 줄로 돌려준다. 없으면 실패한다.
     * 처리기의 메서드가 부모 클래스에 있으면 컨테이너에 등록된 처리기의 이름으로 적는다
     */
    static String show(List<String> frames, String... wanted) {
        int from = 0;
        for (String w : wanted) {
            int i = frames.subList(from, frames.size()).indexOf(w);
            assertThat(i).as(w + " 이(가) 호출 경로에 순서대로 있다: " + frames).isGreaterThanOrEqualTo(0);
            from += i + 1;
        }
        StringBuilder out = new StringBuilder();
        String previous = null;
        for (String w : wanted) {
            String cls = w.substring(0, w.lastIndexOf('.'));
            String method = w.substring(w.lastIndexOf('.') + 1);
            if (cls.equals("InitDestroyAnnotationBeanPostProcessor") && BF instanceof AbstractBeanFactory abf) {
                cls = abf.getBeanPostProcessors().stream()
                        .filter(p -> p instanceof InitDestroyAnnotationBeanPostProcessor)
                        .map(p -> p.getClass().getSimpleName()).findFirst().orElse(cls);
            }
            if (!cls.equals(previous)) {
                out.append("\n  ").append(cls);
                previous = cls;
            }
            out.append("\n    .").append(method);
        }
        return out.substring(1);
    }

    @RestController
    static class TraceController {
        private final TraceContext trace;

        TraceController(TraceContext trace) {
            this.trace = trace;
        }

        @GetMapping("/trace")
        String trace() {
            return trace.id();
        }
    }

    // ── ApplicationRunner ──
    @Configuration(proxyBeanMethods = false)
    static class RunnerApp {}

    /** 레슨 실무 구역의 코드 runner와 같다. 모든 빈이 만들어진 뒤 캐시를 채운다 */
    @Component("couponCacheLoader")
    static class CouponCacheLoader implements ApplicationRunner {
        private final CtorCouponPolicyCache cache;

        CouponCacheLoader(CtorCouponPolicyCache cache) {
            this.cache = cache;
        }

        @Override
        public void run(ApplicationArguments args) {
            LOG.add("CouponCacheLoader ApplicationRunner.run");
            cache.reload();
        }
    }

    private static Throwable rootCause(Throwable t) {
        while (t.getCause() != null && t.getCause() != t) {
            t = t.getCause();
        }
        return t;
    }

    @Test
    @DisplayName("생성자에서는 주입 필드가 null, @PostConstruct에서는 채워져 있다. 소멸은 만든 순서의 반대다")
    void lifecycleOrder() {
        LOG.clear();
        var ctx = new AnnotationConfigApplicationContext(CouponRepository.class, CouponPolicyCache.class);
        LOG.add("(사용 중)");
        ctx.close();

        assertThat(LOG).containsExactly(
                "CouponRepository 생성자",
                "CouponPolicyCache 생성자 repository=null",
                "CouponPolicyCache @PostConstruct repository=CouponRepository",
                "(사용 중)",
                "CouponPolicyCache @PreDestroy",
                "CouponRepository @PreDestroy");
        CiOutput.record(LESSON, "lifecycle", String.join("\n", LOG));
    }

    @Test
    @DisplayName("@PostConstruct의 설정 확인에서 예외가 나면 컨텍스트가 BeanCreationException으로 뜨지 않는다")
    void postConstructFailureStopsStartup() {
        var ctx = new AnnotationConfigApplicationContext();
        ctx.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test", Map.of("coupon.max", "0")));
        ctx.register(CouponRepository.class, CtorCouponPolicyCache.class);

        assertThatThrownBy(ctx::refresh)
                .isInstanceOf(BeanCreationException.class)
                .satisfies(e -> {
                    assertThat(((BeanCreationException) e).getBeanName()).isEqualTo("couponPolicyCache");
                    assertThat(rootCause(e)).isInstanceOf(IllegalStateException.class)
                            .hasMessage("coupon.max는 1 이상이어야 해요");
                    CiOutput.record(LESSON, "post-construct-fail", e.getClass().getSimpleName()
                            + ": Error creating bean with name '" + ((BeanCreationException) e).getBeanName()
                            + "'\n원인: " + rootCause(e).getClass().getSimpleName() + ": " + rootCause(e).getMessage());
                });
    }

    @Test
    @DisplayName("@Value 필드는 생성자에서 아직 기본값 0이고 @PostConstruct에서는 채워져 있다")
    void valueFieldIsLaterThanConstructor() {
        var ctx = new AnnotationConfigApplicationContext();
        ctx.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test", Map.of("coupon.max", "50")));
        ctx.register(ValueInConstructor.class);
        ctx.refresh();
        ValueInConstructor bean = ctx.getBean(ValueInConstructor.class);

        assertThat(bean.seenInConstructor).isZero();
        assertThat(bean.seenInPostConstruct).isEqualTo(50);
        CiOutput.record(LESSON, "value", "설정: coupon.max=50\n생성자에서 읽은 max: " + bean.seenInConstructor
                + "\n@PostConstruct에서 읽은 max: " + bean.seenInPostConstruct);
        ctx.close();
    }

    @Test
    @DisplayName("생성은 createBeanInstance, 필드 주입은 populateBean의 AutowiredAnnotationBeanPostProcessor, "
            + "@PostConstruct는 initializeBean의 CommonAnnotationBeanPostProcessor, @PreDestroy는 close의 destroySingletons가 부른다")
    void whoCallsEachStep() {
        CALLERS.clear();
        var ctx = new AnnotationConfigApplicationContext();
        BF = ctx.getBeanFactory();
        // 캐시를 먼저 등록해서, 캐시의 필드를 채우는 도중에 리포지토리가 만들어지게 한다
        ctx.register(Traced.CouponPolicyCache.class, Traced.CouponRepository.class);
        ctx.refresh();
        boolean storedAfter = BF.containsSingleton("couponPolicyCache");
        List<String> users = List.of(BF.getDependentBeans("couponRepository"));
        ctx.close();

        assertThat(CALLERS).containsOnlyKeys("생성자를 부른 곳", "repository 필드를 채우러 간 곳",
                "@PostConstruct를 부른 곳", "@PreDestroy를 부른 곳");
        assertThat(CALLERS.get("@PostConstruct를 부른 곳")).contains("CommonAnnotationBeanPostProcessor")
                .endsWith("보관함에 couponPolicyCache: 없음");
        assertThat(storedAfter).isTrue();
        assertThat(users).containsExactly("couponPolicyCache");

        StringBuilder out = new StringBuilder();
        for (String key : List.of("생성자를 부른 곳", "repository 필드를 채우러 간 곳", "@PostConstruct를 부른 곳",
                "@PreDestroy를 부른 곳")) {
            out.append(key).append('\n').append(CALLERS.get(key)).append('\n');
        }
        out.append("다 뜬 뒤 보관함에 couponPolicyCache: ").append(storedAfter ? "있음" : "없음").append('\n');
        out.append("couponRepository를 쓰는 빈: ").append(users);
        CiOutput.record(LESSON, "who-calls", out.toString());
    }

    @Test
    @DisplayName("생성자에서 필드 주입한 빈을 쓰면 BeanCreationException과 NullPointerException으로 앱이 뜨지 않는다")
    void constructorUsesFieldInjection() {
        assertThatThrownBy(() -> new AnnotationConfigApplicationContext(CouponRepository.class, Npe.CouponPolicyCache.class))
                .isInstanceOf(BeanCreationException.class)
                .satisfies(e -> {
                    assertThat(rootCause(e)).isInstanceOf(NullPointerException.class)
                            .hasMessageContaining("\"this.repository\" is null");
                    String head = e.getMessage().replace("lab.devlessons.beanlifecycle.BeanLifecycleTest$Npe$", "")
                            .replaceAll(" defined in [^:]*:", ":");
                    String cause = rootCause(e).getMessage().replace("lab.devlessons.beanlifecycle.BeanLifecycleTest$", "");
                    CiOutput.record(LESSON, "ctor-npe", e.getClass().getSimpleName() + ": " + head
                            + "\n원인: NullPointerException: " + cause);
                });

        // 문제 bl-ctor-npe: 예외는 생성자의 words.addAll(repository.findAll()) 줄에서 난다
        var ctx = new AnnotationConfigApplicationContext();
        ctx.getEnvironment().getPropertySources().addFirst(new MapPropertySource("test", Map.of("words.max", "100")));
        ctx.register(Banned.WordRepository.class, Banned.BannedWords.class);
        assertThatThrownBy(ctx::refresh)
                .isInstanceOf(BeanCreationException.class)
                .satisfies(e -> {
                    Throwable npe = rootCause(e);
                    assertThat(npe).isInstanceOf(NullPointerException.class);
                    StackTraceElement top = npe.getStackTrace()[0];
                    assertThat(top.getClassName()).endsWith("BannedWords");
                    assertThat(top.getMethodName()).isEqualTo("<init>");
                });
    }

    @Test
    @DisplayName("한 빈에 콜백 셋을 함께 두면 @PostConstruct, afterPropertiesSet, initMethod 순서다. 소멸도 같은 순서다. "
            + "@Bean은 destroyMethod를 적지 않아도 ExecutorService를 닫는다")
    void combinedCallbacks() {
        LOG.clear();
        var ctx = new AnnotationConfigApplicationContext(MailConfig.class);
        ExecutorService executor = ctx.getBean(ExecutorService.class);
        LOG.add("(사용 중)");
        ctx.close();

        assertThat(LOG).containsSubsequence(
                "@PostConstruct", "afterPropertiesSet() (InitializingBean)", "start() (@Bean의 initMethod)",
                "(사용 중)",
                "@PreDestroy", "destroy() (DisposableBean)", "stop() (@Bean의 destroyMethod)");
        assertThat(executor.isShutdown()).isTrue();
        CiOutput.record(LESSON, "combined", String.join("\n", LOG)
                + "\n\ndestroyMethod를 적지 않은 ExecutorService\n  닫은 뒤 isShutdown(): " + executor.isShutdown());
    }

    @Test
    @DisplayName("main이 끝나 JVM이 정상 종료하면 스프링 부트의 종료 훅이 @PreDestroy를 부른다. Runtime.halt로 멈추면 부르지 않는다")
    void shutdownHookCallsPreDestroy() {
        ChildJvm.Run normal = ChildJvm.run(List.of(), ShutdownApp.class);
        ChildJvm.Run halted = ChildJvm.run(List.of(), ShutdownApp.class, "halt");

        List<String> normalLines = logLines(normal.stdout());
        List<String> haltedLines = logLines(halted.stdout());
        assertThat(normalLines).as(normal.stderr())
                .containsExactly("main 끝", "@PreDestroy (스레드: SpringApplicationShutdownHook)");
        assertThat(haltedLines).as(halted.stderr()).containsExactly("main 끝");
        CiOutput.record(LESSON, "shutdown", "main이 끝나 JVM이 정상 종료할 때\n  " + String.join("\n  ", normalLines)
                + "\nRuntime.halt로 멈출 때 (종료 훅을 돌리지 않음)\n  " + String.join("\n  ", haltedLines)
                + "\n  (@PreDestroy 없음)");
    }

    private static List<String> logLines(String stdout) {
        return stdout.lines().filter(l -> l.startsWith("LOG|")).map(l -> l.substring(4)).toList();
    }

    @Test
    @DisplayName("@PostConstruct는 프록시로 감싸기 전에 불려 그 안에서 부른 @Transactional 메서드에 트랜잭션이 없다. ApplicationRunner가 받은 프록시로 부르면 있다")
    void postConstructRunsBeforeProxy() {
        LOG.clear();
        try (var app = new SpringApplicationBuilder(
                        Tx.TxConfig.class, Tx.CouponPolicyCache.class, Tx.CouponCacheLoader.class)
                .web(org.springframework.boot.WebApplicationType.NONE)
                .properties("spring.main.banner-mode=off", "spring.main.log-startup-info=false")
                .run()) {
            assertThat(LOG).containsExactly(
                    "@PostConstruct에서 부른 reload()\n  this의 타입: CouponPolicyCache",
                    "  트랜잭션: 없음",
                    "ApplicationRunner에서 부른 reload()\n  받은 객체의 타입: CouponPolicyCache$$SpringCGLIB$$0",
                    "  트랜잭션: 있음");
            CiOutput.record(LESSON, "post-construct-tx", String.join("\n", LOG));
        }
    }

    @Test
    @DisplayName("싱글톤은 doGetBean에서 getSingleton(보관함)을 거쳐 한 번 만들고, 프로토타입은 거치지 않고 꺼낼 때마다 만든다. "
            + "컨테이너는 프로토타입의 @PreDestroy를 부르지 않는다")
    void scopeDecidesThePath() {
        Life.Cart.initialized = 0;
        Life.Cart.destroyed = 0;
        Life.CartService.constructed = 0;
        var ctx = new AnnotationConfigApplicationContext();
        BF = ctx.getBeanFactory();
        ctx.register(Life.Cart.class, Life.CartService.class);
        ctx.refresh();

        String singletonPath = show(Life.CartService.createdBy,
                "AbstractBeanFactory.doGetBean",
                "DefaultSingletonBeanRegistry.getSingleton",
                "AbstractAutowireCapableBeanFactory.createBean");
        ctx.getBean(Life.CartService.class);
        ctx.getBean(Life.CartService.class);

        Life.CartService service = ctx.getBean(Life.CartService.class);
        Life.Cart first = service.newCart();
        List<String> cartPath = Life.Cart.createdBy;
        Life.Cart second = service.newCart();
        String prototypePath = show(cartPath,
                "DefaultListableBeanFactory$DependencyObjectProvider.getObject",
                "AbstractBeanFactory.doGetBean",
                "AbstractAutowireCapableBeanFactory.createBean");
        boolean prototypeViaStore = cartPath.contains("DefaultSingletonBeanRegistry.getSingleton");
        boolean cartStored = BF.containsSingleton("cart");
        ctx.close();

        assertThat(Life.CartService.constructed).isEqualTo(1);
        assertThat(first).isNotSameAs(second);
        assertThat(prototypeViaStore).isFalse();
        assertThat(cartStored).isFalse();
        assertThat(Life.Cart.initialized).isEqualTo(2);
        assertThat(Life.Cart.destroyed).isZero();
        CiOutput.record(LESSON, "scope-path", "CartService (singleton), 앱이 뜰 때\n" + singletonPath
                + "\n  getBean 세 번 뒤 생성자를 부른 수: " + Life.CartService.constructed
                + "\nCart (prototype), getObject()를 부를 때\n" + prototypePath
                + "\n  getSingleton(보관함)을 거쳤나: " + prototypeViaStore
                + "\n  두 번 꺼낸 Cart가 같은 객체: " + (first == second)
                + "\n  보관함에 cart: " + (cartStored ? "있음" : "없음")
                + "\n  @PostConstruct를 부른 수: " + Life.Cart.initialized
                + "\n컨테이너를 닫은 뒤\n  Cart의 @PreDestroy를 부른 수: " + Life.Cart.destroyed);
    }

    @Test
    @DisplayName("싱글톤 컨트롤러에는 프록시가 들어가고, 메서드를 부를 때 프록시가 RequestScope에서 그 요청의 객체를 찾는다. "
            + "진짜 객체는 요청 속성 scopedTarget.traceContext에 있고 요청이 끝나면 @PreDestroy가 불린다")
    void scopedProxyFindsTheRequestObject() {
        LOG.clear();
        try (MiniWeb web = MiniWeb.start(TraceContext.class, InsideTraceController.class)) {
            var bf = web.context().getBeanFactory();
            String proxyDef = bf.getBeanDefinition("traceContext").getBeanClassName().replaceAll("^.*\\.", "");
            String proxyScope = bf.getBeanDefinition("traceContext").getScope();
            String targetScope = bf.getBeanDefinition("scopedTarget.traceContext").getScope();

            String[] first = web.get("/trace/inside").body().split("\\|");
            String path = show(TraceContext.createdBy,
                    "CglibAopProxy$DynamicAdvisedInterceptor.intercept",
                    "SimpleBeanTargetSource.getTarget",
                    "AbstractBeanFactory.doGetBean",
                    "AbstractRequestAttributesScope.get",
                    "AbstractAutowireCapableBeanFactory.createBean");
            String[] second = web.get("/trace/inside").body().split("\\|");

            assertThat(proxyDef).isEqualTo("ScopedProxyFactoryBean");
            assertThat(proxyScope).isIn("", "singleton");
            assertThat(targetScope).isEqualTo("request");
            assertThat(first[2]).contains("$$SpringCGLIB$$");
            assertThat(first[1]).isEqualTo("[scopedTarget.traceContext]");
            assertThat(first[0]).isNotEqualTo(second[0]);
            // 요청이 끝날 때 정리된다. 첫 요청의 것은 둘째 요청을 보내기 전에 이미 정리됐다
            assertThat(LOG).contains("TraceContext @PreDestroy " + first[0]);

            String injected = first[2];
            assertThat(injected).startsWith("TraceContext$$SpringCGLIB$$");
            CiOutput.record(LESSON, "scoped-proxy", "빈 정의 둘\n"
                    + "  traceContext → singleton, " + proxyDef + "\n"
                    + "  scopedTarget.traceContext → " + targetScope + ", TraceContext\n"
                    + "컨트롤러가 받은 객체: " + injected + "\n"
                    + "첫 요청\n  id: " + first[0] + "\n  요청 속성: " + first[1] + "\n"
                    + "  TraceContext를 만든 호출 경로\n  " + path.replace("\n", "\n  ") + "\n"
                    + "  요청이 끝난 뒤: @PreDestroy 불림\n"
                    + "둘째 요청\n  id: " + second[0] + "\n  요청 속성: " + second[1]);

            String other = web.get("/trace/other-thread").body();
            assertThat(other).startsWith("ScopeNotActiveException")
                    .contains("Scope 'request' is not active for the current thread")
                    .contains("No thread-bound request found");
            String passed = web.get("/trace/pass-id").body();
            String[] ids = passed.replaceAll("[^\\n]*: ", "").split("\\n");
            assertThat(ids[0]).isEqualTo(ids[1]);
            CiOutput.record(LESSON, "other-thread", "다른 스레드에서 trace.id()\n" + other
                    + "\n\n요청 스레드에서 꺼낸 id를 넘기면\n" + passed);
        }
    }

    @Test
    @DisplayName("프록시 없이(@Scope(\"request\")) 싱글톤 컨트롤러에 넣으면 앱이 뜨지 않는다")
    void requestScopeWithoutProxyFailsAtStartup() {
        assertThatThrownBy(() -> MiniWeb.start(NoProxy.TraceContext.class, NoProxy.TraceController.class))
                .isInstanceOf(BeanCreationException.class)
                .satisfies(e -> {
                    assertThat(e.getMessage()).contains("Scope 'request' is not active for the current thread");
                    CiOutput.record(LESSON, "no-proxy", e.getClass().getSimpleName() + ": "
                            + e.getMessage().replaceAll(" defined in [^:]*:", ":")
                            + "\n원인: " + rootCause(e).getClass().getSimpleName() + ": "
                            + rootCause(e).getMessage().replaceAll("\\s+", " "));
                });
    }

    @Test
    @DisplayName("싱글톤 빈의 int 필드를 두 스레드가 1만 번씩 ++하면 20000보다 작게 나오곤 하고, AtomicLong은 늘 20000이다")
    void singletonStateLosesUpdates() throws Exception {
        // 경쟁 상태는 늘 나타나지 않는다. 다섯 판을 한 묶음으로 돌리고, 20000보다 작은 판이 나올 때까지 묶음을 다시 돌린다(최대 20묶음).
        // 두 스레드는 CountDownLatch로 함께 출발시킨다. 늦게 뜬 스레드가 앞 스레드가 끝난 뒤에 돌아 겹치지 않는 일을 줄인다
        List<Integer> plain = new ArrayList<>();
        List<Long> atomic = new ArrayList<>();
        int batches = 0;
        while (batches < 20 && (plain.isEmpty() || plain.stream().allMatch(n -> n == 20_000))) {
            batches++;
            plain.clear();
            atomic.clear();
            for (int round = 0; round < 5; round++) {
                try (var ctx = new AnnotationConfigApplicationContext(OrderCounter.class, AtomicOrderCounter.class)) {
                    OrderCounter counter = ctx.getBean(OrderCounter.class);
                    AtomicOrderCounter atomicCounter = ctx.getBean(AtomicOrderCounter.class);
                    runTwice(() -> {
                        for (int i = 0; i < 10_000; i++) {
                            counter.increase();
                            atomicCounter.increase();
                        }
                    });
                    plain.add(counter.count());
                    atomic.add(atomicCounter.count());
                }
            }
            assertThat(atomic).containsOnly(20_000L);
        }

        assertThat(plain).anyMatch(n -> n < 20_000);
        CiOutput.record(LESSON, "counter", "int count++ 다섯 번: " + plain + "\nAtomicLong 다섯 번: " + atomic);
    }

    @Test
    @DisplayName("필드에 이름을 두는 싱글톤 서비스는 두 요청이 엇갈리면 다른 사용자의 이름을 돌려준다. 지역 변수면 섞이지 않는다")
    void statefulSingletonMixesUsers() throws Exception {
        try (var ctx = new AnnotationConfigApplicationContext(GreetingService.class, StatelessGreetingService.class)) {
            GreetingService service = ctx.getBean(GreetingService.class);
            service.written = new CountDownLatch(1);
            service.overwritten = new CountDownLatch(1);

            String[] kimResult = new String[1];
            Thread kim = new Thread(() -> {
                try {
                    kimResult[0] = service.greet("kim");
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            kim.start();
            service.written.await(5, TimeUnit.SECONDS);
            String leeResult = service.greet("lee");
            service.overwritten.countDown();
            kim.join();

            assertThat(kimResult[0]).isEqualTo("안녕하세요 lee");
            StatelessGreetingService stateless = ctx.getBean(StatelessGreetingService.class);
            assertThat(stateless.greet("kim")).isEqualTo("안녕하세요 kim");
            CiOutput.record(LESSON, "stateful", "kim의 요청 → " + kimResult[0] + "\nlee의 요청 → " + leeResult);
        }
    }

    @Test
    @DisplayName("프로토타입 빈은 꺼낼 때마다 다르지만, 싱글톤에 생성자로 넣으면 늘 같다. ObjectProvider는 매번 다르다")
    void prototypeInSingleton() {
        try (var ctx = new AnnotationConfigApplicationContext(Cart.class, CartService.class, ProviderCartService.class)) {
            assertThat(ctx.getBean(Cart.class)).isNotSameAs(ctx.getBean(Cart.class));

            CartService service = ctx.getBean(CartService.class);
            service.cart().items.add("latte");
            service.cart().items.add("mocha");
            assertThat(service.cart().items).containsExactly("latte", "mocha");

            ProviderCartService provider = ctx.getBean(ProviderCartService.class);
            Cart a = provider.newCart();
            Cart b = provider.newCart();
            assertThat(a).isNotSameAs(b);
            CiOutput.record(LESSON, "prototype", "getBean(Cart) 두 번 → 같은 객체? "
                    + (ctx.getBean(Cart.class) == ctx.getBean(Cart.class))
                    + "\n생성자로 받은 Cart를 두 번 씀 → 같은 객체? " + (service.cart() == service.cart())
                    + ", 담긴 상품 " + service.cart().items
                    + "\nObjectProvider.getObject() 두 번 → 같은 객체? " + (a == b));
        }
    }

    @Test
    @DisplayName("request 스코프 빈은 요청마다 다른 객체다")
    void requestScopePerRequest() {
        try (MiniWeb web = MiniWeb.start(TraceController.class, TraceContext.class)) {
            String first = web.get("/trace").body();
            String second = web.get("/trace").body();

            assertThat(first).isNotEqualTo(second);
            CiOutput.record(LESSON, "request-scope", "첫 요청의 TraceContext → " + first + "\n둘째 요청의 TraceContext → " + second);
        }
    }

    @Test
    @DisplayName("모든 @PostConstruct가 끝난 뒤에 ApplicationRunner가 돈다. 캐시는 @PostConstruct에서 비어 있고 runner에서 채워진다")
    void runnerAfterPostConstruct() {
        LOG.clear();
        try (var app = new SpringApplicationBuilder(
                        RunnerApp.class, CouponRepository.class, CtorCouponPolicyCache.class, CouponCacheLoader.class)
                .web(org.springframework.boot.WebApplicationType.NONE)
                .properties("spring.main.banner-mode=off", "spring.main.log-startup-info=false", "coupon.max=50")
                .run()) {
            assertThat(LOG).containsExactly(
                    "CouponRepository 생성자",
                    "CouponPolicyCache @PostConstruct max=50, 정책 0개",
                    "CouponCacheLoader ApplicationRunner.run",
                    "CouponPolicyCache reload() 정책 2개");
            assertThat(app.getBean(CtorCouponPolicyCache.class).size()).isEqualTo(2);
            CiOutput.record(LESSON, "runner", String.join("\n", LOG));
        }
    }

    private static void runTwice(Runnable work) throws InterruptedException {
        CountDownLatch go = new CountDownLatch(1);
        Runnable together = () -> {
            try {
                go.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
            work.run();
        };
        Thread a = new Thread(together);
        Thread b = new Thread(together);
        a.start();
        b.start();
        go.countDown();
        a.join();
        b.join();
    }
}
