package lab.devlessons.aoplesson;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import jakarta.annotation.PostConstruct;
import lab.devlessons.support.CiOutput;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.After;
import org.aspectj.lang.annotation.AfterReturning;
import org.aspectj.lang.annotation.AfterThrowing;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.annotation.Before;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.aop.Advisor;
import org.springframework.aop.aspectj.AbstractAspectJAdvice;
import org.springframework.aop.framework.Advised;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.BeansException;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.beans.factory.support.AbstractBeanFactory;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.aop.AopAutoConfiguration;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.PriorityOrdered;
import org.springframework.core.env.MapPropertySource;
import org.springframework.stereotype.Component;
import org.springframework.beans.factory.NoSuchBeanDefinitionException;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.EnableAspectJAutoProxy;
import org.springframework.core.annotation.Order;

/**
 * 레슨 "AOP"(S9)의 주장을 작은 스프링 컨테이너로 확인한다. 감사 로그는 DB가 아니라 메모리 리스트에 남긴다.
 * 예전 레슨 "AOP와 감사 로그"의 DB를 쓰는 검증은 audit/AuditAspectTest에 그대로 있다.
 */
class AopLessonTest {

    private static final String LESSON = "aop-audit";
    static final List<String> LOG = Collections.synchronizedList(new ArrayList<>());

    @Target(ElementType.METHOD)
    @Retention(RetentionPolicy.RUNTIME)
    public @interface Audited {
        String value();
    }

    @Target(ElementType.METHOD)
    @Retention(RetentionPolicy.RUNTIME)
    public @interface Timed {
    }

    public static class LimitRepository {
        final Map<Long, Integer> limits = new HashMap<>(Map.of(1L, 100, 2L, 100));

        public void save(long id, int limit) {
            limits.put(id, limit);
        }
    }

    /** 호출 경로를 남길 때만 켠다 */
    static volatile boolean trace;
    static final List<String> PATHS = Collections.synchronizedList(new ArrayList<>());
    /** @PostConstruct 안에서 본 this의 클래스 */
    static volatile String seenInPostConstruct;

    /** 지금 스택에서 스프링 AOP와 레슨의 클래스만 골라, 부른 쪽부터 차례로 적는다 */
    static String callPath() {
        List<String> frames = StackWalker.getInstance().walk(st -> st
                .filter(f -> f.getClassName().startsWith("org.springframework.aop")
                        || f.getClassName().startsWith("lab.devlessons.aoplesson"))
                .map(f -> shortName(f.getClassName()) + "." + f.getMethodName())
                .filter(n -> !n.endsWith(".callPath") && !n.endsWith(".lambda$changeLimit$0"))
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
        return sb.toString().stripTrailing();
    }

    static String shortName(String className) {
        return className.replaceAll("^.*\\.", "").replace("AopLessonTest$", "");
    }

    /** 프록시의 어드바이저 목록을 읽기 쉬운 이름으로 */
    static String chainOf(Object proxy) {
        return java.util.Arrays.stream(((Advised) proxy).getAdvisors())
                .map(AopLessonTest::adviceName)
                .collect(Collectors.joining(" → "));
    }

    static String adviceName(Advisor advisor) {
        if (advisor.getAdvice() instanceof AbstractAspectJAdvice a) {
            return shortName(a.getAspectJAdviceMethod().getDeclaringClass().getName()) + "."
                    + a.getAspectJAdviceMethod().getName();
        }
        return shortName(advisor.getAdvice().getClass().getName());
    }

    /** 레슨의 코드 predict와 self */
    public static class LimitService {
        private final LimitRepository repository;

        public LimitService(LimitRepository repository) {
            this.repository = repository;
        }

        @PostConstruct
        void init() {
            seenInPostConstruct = getClass().getSimpleName();
        }

        @Audited("CHANGE_LIMIT")
        public void changeLimit(long id, int limit) {
            if (trace) {
                PATHS.add(callPath());
            }
            if (limit < 0) {
                throw new IllegalArgumentException("한도는 0 이상");
            }
            repository.save(id, limit);
        }

        /** final 메서드에서 주입받은 필드를 바로 쓰는 흔한 모양 */
        @Audited("CHANGE_LIMIT")
        public final void changeLimitFinalSave(long id, int limit) {
            repository.save(id, limit);
        }

        @Audited("CHANGE_LIMIT")
        public final String changeLimitFinal(long id, int limit) {
            if (repository == null) {
                return "repository=null (프록시 객체 위에서 돌았다)";
            }
            repository.limits.put(id, limit);
            return "repository 있음";
        }

        public void resetLimit(long id) {
            this.changeLimit(id, 0);
        }

        public void resetViaPrivate(long id) {
            privateChange(id, 0);
        }

        @Audited("CHANGE_LIMIT")
        private void privateChange(long id, int limit) {
            repository.limits.put(id, limit);
        }
    }

    /** 내부 호출을 고친 모양: 한도를 바꾸는 일을 다른 빈으로 */
    public static class LimitChanger {
        private final LimitRepository repository;

        public LimitChanger(LimitRepository repository) {
            this.repository = repository;
        }

        @Audited("CHANGE_LIMIT")
        public void change(long id, int limit) {
            repository.limits.put(id, limit);
        }
    }

    public static class SplitLimitService {
        private final LimitChanger changer;

        public SplitLimitService(LimitChanger changer) {
            this.changer = changer;
        }

        public void resetLimit(long id) {
            changer.change(id, 0);
        }
    }

    /** 레슨의 코드 aspect */
    @Aspect
    @Order(1)
    public static class AuditAspect {
        @Around("@annotation(audited)")
        public Object audit(ProceedingJoinPoint jp, Audited audited) throws Throwable {
            LOG.add("Audit 시작");
            try {
                Object result = jp.proceed();
                LOG.add("감사 로그: " + audited.value() + " SUCCESS");
                return result;
            } catch (Throwable e) {
                LOG.add("감사 로그: " + audited.value() + " FAILED (" + e.getMessage() + ")");
                throw e;
            } finally {
                LOG.add("Audit 끝");
            }
        }
    }

    @Aspect
    @Order(2)
    public static class TimingAspect {
        @Around("@annotation(lab.devlessons.aoplesson.AopLessonTest.Audited)")
        public Object time(ProceedingJoinPoint jp) throws Throwable {
            LOG.add("Timing 시작");
            try {
                return jp.proceed();
            } finally {
                LOG.add("Timing 끝");
            }
        }
    }

    /** 다섯 가지 어드바이스 */
    @Aspect
    public static class AllAdvice {
        @Before("@annotation(lab.devlessons.aoplesson.AopLessonTest.Timed)")
        public void before() {
            LOG.add("@Before");
        }

        @AfterReturning("@annotation(lab.devlessons.aoplesson.AopLessonTest.Timed)")
        public void afterReturning() {
            LOG.add("@AfterReturning");
        }

        @AfterThrowing("@annotation(lab.devlessons.aoplesson.AopLessonTest.Timed)")
        public void afterThrowing() {
            LOG.add("@AfterThrowing");
        }

        @After("@annotation(lab.devlessons.aoplesson.AopLessonTest.Timed)")
        public void after() {
            LOG.add("@After");
        }

        @Around("@annotation(lab.devlessons.aoplesson.AopLessonTest.Timed)")
        public Object around(ProceedingJoinPoint jp) throws Throwable {
            LOG.add("@Around 앞");
            try {
                return jp.proceed();
            } finally {
                LOG.add("@Around 뒤");
            }
        }
    }

    public static class ReportService {
        @Timed
        public String run(boolean fail) {
            LOG.add("메서드 실행");
            if (fail) {
                throw new IllegalStateException("실패");
            }
            return "ok";
        }
    }

    /** 예외를 삼키는 잘못된 애스펙트 */
    @Aspect
    public static class SwallowingAspect {
        @Around("@annotation(audited)")
        public Object audit(ProceedingJoinPoint jp, Audited audited) {
            try {
                return jp.proceed();
            } catch (Throwable e) {
                LOG.add("기록만 하고 삼킴: " + e.getMessage());
                return null;
            }
        }
    }

    /** proceed()를 부르지 않는 애스펙트 */
    @Aspect
    public static class SkippingAspect {
        @Around("@annotation(audited)")
        public Object audit(ProceedingJoinPoint jp, Audited audited) {
            LOG.add("proceed() 없이 끝냄");
            return null;
        }
    }

    /** 순서를 바꾼 두 애스펙트: Timing이 1, Audit가 2 */
    @Aspect
    @Order(2)
    public static class AuditAspectOrder2 {
        @Around("@annotation(audited)")
        public Object audit(ProceedingJoinPoint jp, Audited audited) throws Throwable {
            LOG.add("Audit 시작");
            try {
                Object result = jp.proceed();
                LOG.add("감사 로그: " + audited.value() + " SUCCESS");
                return result;
            } finally {
                LOG.add("Audit 끝");
            }
        }
    }

    @Aspect
    @Order(1)
    public static class TimingAspectOrder1 {
        @Around("@annotation(lab.devlessons.aoplesson.AopLessonTest.Audited)")
        public Object time(ProceedingJoinPoint jp) throws Throwable {
            LOG.add("Timing 시작");
            try {
                return jp.proceed();
            } finally {
                LOG.add("Timing 끝");
            }
        }
    }

    /** 흔한 실수: 포인트컷을 이름의 모양으로 넓게 잡았다 */
    @Aspect
    public static class WideAspect {
        @Around("execution(* lab.devlessons.aoplesson.AopLessonTest.Limit*.*(..))")
        public Object log(ProceedingJoinPoint jp) throws Throwable {
            LOG.add("걸림: " + jp.getSignature().toShortString().replace("AopLessonTest.", ""));
            return jp.proceed();
        }
    }

    /** 흔한 실수: @Aspect만 붙이고 @Component를 빠뜨렸다 */
    @Aspect
    public static class BareAuditAspect {
        @Around("@annotation(audited)")
        public Object audit(ProceedingJoinPoint jp, Audited audited) throws Throwable {
            return jp.proceed();
        }
    }

    /** 고친 모양: @Component를 함께 붙였다. 다른 레슨의 @SpringBootTest는 테스트 클래스 안의 클래스를 스캔하지 않는다 */
    @Aspect
    @Component
    public static class ScannedAuditAspect {
        @Around("@annotation(audited)")
        public Object audit(ProceedingJoinPoint jp, Audited audited) throws Throwable {
            return jp.proceed();
        }
    }

    /** 자동 프록시 생성기보다 먼저 도는 처리기: 생성기에 들어가기 전의 객체를 본다 */
    public static class BeforeCreatorRecorder implements BeanPostProcessor, PriorityOrdered {
        static final Map<String, String> SEEN = new HashMap<>();

        @Override
        public Object postProcessAfterInitialization(Object bean, String beanName) throws BeansException {
            SEEN.put(bean.getClass().getSimpleName().replaceAll("\\$\\$.*$", ""), shortName(bean.getClass().getName()));
            return bean;
        }

        @Override
        public int getOrder() {
            return LOWEST_PRECEDENCE;
        }
    }

    /** 자동 프록시 생성기보다 뒤에 도는 처리기: 생성기가 돌려준 객체를 본다 */
    public static class AfterCreatorRecorder implements BeanPostProcessor {
        static final Map<String, String> SEEN = new HashMap<>();

        @Override
        public Object postProcessAfterInitialization(Object bean, String beanName) throws BeansException {
            SEEN.put(AopUtils.getTargetClass(bean).getSimpleName(), shortName(bean.getClass().getName()));
            return bean;
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ImportAutoConfiguration(AopAutoConfiguration.class)
    static class BootAopConfig {
    }

    public interface CouponService {
        void issue();
    }

    public static class CouponServiceImpl implements CouponService {
        @Audited("ISSUE_COUPON")
        public void issue() {
        }
    }

    /** 인터페이스가 없는 클래스 (JDK 동적 프록시 설정에서 확인) */
    public static class LimitReport {
        @Audited("LIMIT_REPORT")
        public void run() {
        }
    }

    public static final class FinalService {
        @Audited("FINAL")
        public void run() {
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAspectJAutoProxy(proxyTargetClass = true)
    static class CglibConfig {
    }

    @Configuration(proxyBeanMethods = false)
    @EnableAspectJAutoProxy(proxyTargetClass = false)
    static class JdkConfig {
    }

    private static AnnotationConfigApplicationContext ctx(Class<?>... classes) {
        return new AnnotationConfigApplicationContext(classes);
    }

    @Test
    @DisplayName("@Audited 메서드를 밖에서 부르면 감사 로그가 남고, 주입된 빈은 CGLIB 프록시다")
    void auditedAndProxy() {
        try (var c = ctx(CglibConfig.class, AuditAspect.class, LimitRepository.class, LimitService.class)) {
            LimitService service = c.getBean(LimitService.class);
            LOG.clear();
            service.changeLimit(1, 500);

            assertThat(LOG).contains("감사 로그: CHANGE_LIMIT SUCCESS");
            assertThat(AopUtils.isCglibProxy(service)).isTrue();
            assertThat(c.getBean(LimitRepository.class).limits.get(1L)).isEqualTo(500);
            CiOutput.record(LESSON, "proxy", "주입된 LimitService의 클래스: " + service.getClass().getSimpleName()
                    + "\n원래 클래스: " + AopUtils.getTargetClass(service).getSimpleName()
                    + "\nchangeLimit(1, 500) 뒤 기록:\n" + String.join("\n", LOG));
            LOG.clear();
            assertThatThrownBy(() -> service.changeLimit(1, -1)).isInstanceOf(IllegalArgumentException.class);
            CiOutput.record(LESSON, "failure", "changeLimit(1, -1) 뒤 기록:\n" + String.join("\n", LOG)
                    + "\n호출한 쪽이 받은 예외: IllegalArgumentException");
        }
    }

    @Test
    @DisplayName("final 메서드와 private 메서드에는 어드바이스가 걸리지 않고, final 메서드는 프록시 객체 위에서 돌아 주입 필드가 null이다")
    void finalAndPrivateNotAdvised() {
        try (var c = ctx(CglibConfig.class, AuditAspect.class, LimitRepository.class, LimitService.class)) {
            LimitService service = c.getBean(LimitService.class);
            LOG.clear();
            service.changeLimit(1, 300);
            String finalResult = service.changeLimitFinal(2, 300);
            service.resetViaPrivate(2);
            long audits = LOG.stream().filter(l -> l.startsWith("감사 로그")).count();

            assertThat(audits).isEqualTo(1);
            assertThat(finalResult).contains("repository=null");
            CiOutput.record(LESSON, "final", "changeLimit (public) → 기록됨\nchangeLimitFinal (public final) → 기록 안 됨, "
                    + finalResult + "\nprivateChange (private, 같은 클래스에서 부름) → 기록 안 됨\n감사 로그 수: " + audits);
        }
    }

    @Test
    @DisplayName("final 클래스에 애스펙트가 걸리면 컨텍스트가 뜨지 않는다")
    void finalClassCannotBeProxied() {
        assertThatThrownBy(() -> ctx(CglibConfig.class, AuditAspect.class, FinalService.class))
                .satisfies(e -> {
                    Throwable t = e;
                    StringBuilder chain = new StringBuilder();
                    while (t != null) {
                        chain.append(t.getMessage()).append('\n');
                        t = t.getCause();
                    }
                    assertThat(chain.toString()).containsIgnoringCase("final");
                    String line = chain.toString().lines().filter(l -> l.toLowerCase().contains("final class"))
                            .findFirst().orElse(chain.toString().lines().findFirst().orElse(""));
                    CiOutput.record(LESSON, "final-class", line.replace("lab.devlessons.aoplesson.AopLessonTest$", ""));
                });
    }

    @Test
    @DisplayName("proxyTargetClass=false면 인터페이스가 있는 빈은 JDK 동적 프록시가 되고 구현 클래스 타입으로 꺼낼 수 없다")
    void jdkProxy() {
        try (var c = ctx(JdkConfig.class, AuditAspect.class, CouponServiceImpl.class, LimitReport.class)) {
            CouponService service = c.getBean(CouponService.class);
            assertThat(AopUtils.isCglibProxy(c.getBean(LimitReport.class))).isTrue();

            assertThat(AopUtils.isJdkDynamicProxy(service)).isTrue();
            assertThatThrownBy(() -> c.getBean(CouponServiceImpl.class)).isInstanceOf(NoSuchBeanDefinitionException.class);
            CiOutput.record(LESSON, "jdk", "proxyTargetClass=false\ngetBean(CouponService) → " + service.getClass().getSimpleName()
                    + " (JDK 동적 프록시)\ngetBean(CouponServiceImpl) → NoSuchBeanDefinitionException"
                    + "\n\n인터페이스가 없는 LimitReport\n  → " + shortName(c.getBean(LimitReport.class).getClass().getName()));
        }
    }

    @Test
    @DisplayName("같은 클래스 안의 호출에는 어드바이스가 걸리지 않고, 다른 빈으로 나누면 걸린다")
    void selfInvocation() {
        try (var c = ctx(CglibConfig.class, AuditAspect.class, LimitRepository.class, LimitService.class,
                LimitChanger.class, SplitLimitService.class)) {
            LOG.clear();
            c.getBean(LimitService.class).resetLimit(1);
            List<String> self = new ArrayList<>(LOG);
            LOG.clear();
            c.getBean(SplitLimitService.class).resetLimit(2);
            List<String> split = new ArrayList<>(LOG);

            assertThat(c.getBean(LimitRepository.class).limits.get(1L)).isZero();
            assertThat(self).noneMatch(l -> l.startsWith("감사 로그"));
            assertThat(split).contains("감사 로그: CHANGE_LIMIT SUCCESS");
            CiOutput.record(LESSON, "self", "LimitService.resetLimit → this.changeLimit\n  한도: 0으로 바뀜\n  감사 로그: "
                    + (self.isEmpty() ? "없음" : String.join(", ", self))
                    + "\n\nSplitLimitService.resetLimit → LimitChanger.change (다른 빈)\n  감사 로그: "
                    + split.stream().filter(l -> l.startsWith("감사 로그: "))
                            .map(l -> l.substring("감사 로그: ".length())).findFirst().orElse("없음"));
        }
    }

    @Test
    @DisplayName("한 애스펙트의 다섯 어드바이스 순서: 정상과 예외")
    void adviceKinds() {
        try (var c = ctx(CglibConfig.class, AllAdvice.class, ReportService.class)) {
            ReportService service = c.getBean(ReportService.class);
            LOG.clear();
            service.run(false);
            List<String> ok = new ArrayList<>(LOG);
            LOG.clear();
            assertThatThrownBy(() -> service.run(true)).isInstanceOf(IllegalStateException.class);
            List<String> fail = new ArrayList<>(LOG);

            assertThat(ok).containsExactly("@Around 앞", "@Before", "메서드 실행", "@AfterReturning", "@After", "@Around 뒤");
            assertThat(fail).contains("@AfterThrowing").doesNotContain("@AfterReturning");
            CiOutput.record(LESSON, "kinds", "정상:\n" + String.join("\n", ok) + "\n\n예외:\n" + String.join("\n", fail));
        }
    }

    @Test
    @DisplayName("@Order(1) 애스펙트가 @Order(2)를 감싸고, 체인도 그 차례다. 값을 바꾸면 겹도 바뀐다")
    void aspectOrder() {
        try (var c = ctx(CglibConfig.class, TimingAspect.class, AuditAspect.class, LimitRepository.class, LimitService.class)) {
            LOG.clear();
            c.getBean(LimitService.class).changeLimit(1, 200);

            assertThat(LOG).containsExactly("Audit 시작", "Timing 시작", "Timing 끝", "감사 로그: CHANGE_LIMIT SUCCESS", "Audit 끝");
            String chain = chainOf(c.getBean(LimitService.class));
            assertThat(chain).isEqualTo("ExposeInvocationInterceptor → AuditAspect.audit → TimingAspect.time");
            CiOutput.record(LESSON, "order", "@Order(1) AuditAspect, @Order(2) TimingAspect\n" + String.join("\n", LOG)
                    + "\n\n프록시의 체인:\n  " + chain);
        }
        try (var c = ctx(CglibConfig.class, AuditAspectOrder2.class, TimingAspectOrder1.class, LimitRepository.class,
                LimitService.class)) {
            LOG.clear();
            c.getBean(LimitService.class).changeLimit(1, 200);

            assertThat(LOG).containsExactly("Timing 시작", "Audit 시작", "감사 로그: CHANGE_LIMIT SUCCESS", "Audit 끝", "Timing 끝");
            CiOutput.record(LESSON, "order-swapped", "@Order(2) AuditAspect, @Order(1) TimingAspect\n" + String.join("\n", LOG)
                    + "\n\n프록시의 체인:\n  " + chainOf(c.getBean(LimitService.class)).replaceAll("Order\\d", ""));
        }
    }

    @Test
    @DisplayName("같은 클래스 안의 호출 경로에는 프록시가 없다")
    void selfInvocationPath() {
        try (var c = ctx(CglibConfig.class, AuditAspect.class, LimitRepository.class, LimitService.class)) {
            LimitService service = c.getBean(LimitService.class);
            PATHS.clear();
            trace = true;
            try {
                service.resetLimit(1);
            } finally {
                trace = false;
            }
            String path = PATHS.get(0);
            List<String> lines = path.lines().toList();

            assertThat(lines.get(lines.size() - 1)).endsWith("LimitService.changeLimit");
            assertThat(lines.get(lines.size() - 2)).endsWith("LimitService.resetLimit");
            assertThat(path).doesNotContainPattern("SpringCGLIB\\$\\$\\d+\\.changeLimit").doesNotContain("AuditAspect");
            CiOutput.record(LESSON, "self-path", "resetLimit(1)에서 this.changeLimit\n"
                    + "원래 changeLimit 안에서 본 호출 경로\n(부른 쪽부터):\n" + path);
        }
    }

    @Test
    @DisplayName("애스펙트가 예외를 삼키면 호출한 쪽은 예외를 받지 않는다")
    void swallowingAspect() {
        try (var c = ctx(CglibConfig.class, SwallowingAspect.class, LimitRepository.class, LimitService.class)) {
            LOG.clear();
            c.getBean(LimitService.class).changeLimit(1, -1);

            assertThat(LOG).containsExactly("기록만 하고 삼킴: 한도는 0 이상");
            CiOutput.record(LESSON, "swallow", "changeLimit(1, -1)\n" + String.join("\n", LOG) + "\n호출한 쪽: 예외 없음 (성공한 줄 안다)");
        }
    }
    @Test
    @DisplayName("프록시를 거친 호출은 DynamicAdvisedInterceptor가 체인을 돌려 애스펙트를 부르고, 체인 끝에서 원래 메서드를 부른다")
    void callGoesThroughChain() {
        try (var c = ctx(CglibConfig.class, AuditAspect.class, LimitRepository.class, LimitService.class)) {
            LimitService service = c.getBean(LimitService.class);
            PATHS.clear();
            trace = true;
            try {
                service.changeLimit(1, 500);
            } finally {
                trace = false;
            }
            String path = PATHS.get(0);

            assertThat(path).containsPattern("LimitService\\$\\$SpringCGLIB\\$\\$\\d+\\.changeLimit");
            assertThat(path).contains("CglibAopProxy$DynamicAdvisedInterceptor.intercept",
                    "ExposeInvocationInterceptor.invoke", "AspectJAroundAdvice.invoke", "AuditAspect.audit",
                    "MethodInvocationProceedingJoinPoint.proceed", "LimitService.changeLimit");
            assertThat(path.indexOf("AuditAspect.audit")).isLessThan(path.indexOf("MethodInvocationProceedingJoinPoint.proceed"));
            assertThat(path.lastIndexOf("LimitService.changeLimit")).isGreaterThan(path.indexOf("AuditAspect.audit"));
            CiOutput.record(LESSON, "call-path", "changeLimit(1, 500)의 체인:\n  " + chainOf(service)
                    + "\n\n원래 changeLimit 안에서 본 호출 경로\n(부른 쪽부터):\n" + path);
        }
    }

    @Test
    @DisplayName("proceed()를 부르지 않으면 원래 메서드가 실행되지 않는다")
    void noProceedSkipsTarget() {
        try (var c = ctx(CglibConfig.class, SkippingAspect.class, LimitRepository.class, LimitService.class)) {
            LOG.clear();
            c.getBean(LimitService.class).changeLimit(1, 500);

            assertThat(c.getBean(LimitRepository.class).limits.get(1L)).isEqualTo(100);
            CiOutput.record(LESSON, "no-proceed", "changeLimit(1, 500)\n" + String.join("\n", LOG)
                    + "\n한도: " + c.getBean(LimitRepository.class).limits.get(1L) + " (그대로)");
        }
    }

    @Test
    @DisplayName("AnnotationAwareAspectJAutoProxyCreator가 초기화가 끝난 뒤 포인트컷에 걸리는 빈만 프록시로 바꾼다")
    void creatorWrapsAfterInit() {
        BeforeCreatorRecorder.SEEN.clear();
        AfterCreatorRecorder.SEEN.clear();
        seenInPostConstruct = null;
        try (var c = ctx(CglibConfig.class, BeforeCreatorRecorder.class, AfterCreatorRecorder.class,
                AuditAspect.class, LimitRepository.class, LimitService.class)) {
            List<String> processors = ((AbstractBeanFactory) c.getBeanFactory()).getBeanPostProcessors().stream()
                    .map(p -> shortName(p.getClass().getName())).toList();
            int before = processors.indexOf("BeforeCreatorRecorder");
            int after = processors.indexOf("AfterCreatorRecorder");

            assertThat(processors.subList(before + 1, after)).containsExactly("AnnotationAwareAspectJAutoProxyCreator");
            assertThat(seenInPostConstruct).isEqualTo("LimitService");
            assertThat(BeforeCreatorRecorder.SEEN.get("LimitService")).isEqualTo("LimitService");
            assertThat(AfterCreatorRecorder.SEEN.get("LimitService")).matches("LimitService\\$\\$SpringCGLIB\\$\\$\\d+");
            assertThat(AfterCreatorRecorder.SEEN.get("LimitRepository")).isEqualTo("LimitRepository");
            assertThat(c.getBean(LimitService.class).getClass().getSimpleName()).contains("SpringCGLIB");
            assertThat(AopUtils.isAopProxy(c.getBean(AuditAspect.class))).isFalse();
            CiOutput.record(LESSON, "creator", "처리기 목록의 한 토막 (차례대로):\n  "
                    + String.join("\n  ", processors.subList(before, after + 1))
                    + "\n\nLimitService 빈\n"
                    + "  @PostConstruct 안의 this: " + seenInPostConstruct + "\n"
                    + "  생성기 앞: " + BeforeCreatorRecorder.SEEN.get("LimitService") + "\n"
                    + "  생성기 뒤: " + AfterCreatorRecorder.SEEN.get("LimitService") + "\n"
                    + "LimitRepository 빈 (@Audited 없음)\n"
                    + "  생성기 앞: " + BeforeCreatorRecorder.SEEN.get("LimitRepository") + "\n"
                    + "  생성기 뒤: " + AfterCreatorRecorder.SEEN.get("LimitRepository") + "\n"
                    + "AuditAspect 빈\n"
                    + "  프록시인가: " + AopUtils.isAopProxy(c.getBean(AuditAspect.class)) + "\n\n"
                    + "getBean(LimitService): " + shortName(c.getBean(LimitService.class).getClass().getName())
                    + "\n\n" + withoutEnable());
        }
    }

    /** @EnableAspectJAutoProxy가 없으면 생성기도 없고 프록시도 없다 */
    private static String withoutEnable() {
        try (var c = ctx(AuditAspect.class, LimitRepository.class, LimitService.class)) {
            boolean hasCreator = ((AbstractBeanFactory) c.getBeanFactory()).getBeanPostProcessors().stream()
                    .anyMatch(p -> p.getClass().getSimpleName().equals("AnnotationAwareAspectJAutoProxyCreator"));
            assertThat(hasCreator).isFalse();
            assertThat(AopUtils.isAopProxy(c.getBean(LimitService.class))).isFalse();
            return "@EnableAspectJAutoProxy 없이 띄우면\n  생성기: 없음\n  getBean(LimitService): "
                    + shortName(c.getBean(LimitService.class).getClass().getName());
        }
    }

    @Test
    @DisplayName("포인트컷을 넓게 잡으면 생각지 못한 빈까지 프록시가 되고 그 메서드에도 걸린다")
    void widePointcut() {
        try (var c = ctx(CglibConfig.class, WideAspect.class, LimitRepository.class, LimitService.class)) {
            LOG.clear();
            c.getBean(LimitService.class).changeLimit(1, 500);

            assertThat(AopUtils.isAopProxy(c.getBean(LimitRepository.class))).isTrue();
            assertThat(LOG).containsExactly("걸림: LimitService.changeLimit(..)", "걸림: LimitRepository.save(..)");
            CiOutput.record(LESSON, "wide", "포인트컷: execution(* ..Limit*.*(..))\n"
                    + "프록시가 된 빈: LimitService, LimitRepository\n\n"
                    + "changeLimit(1, 500) 한 번에\n" + String.join("\n", LOG));
        }
    }

    @Test
    @DisplayName("@Aspect만 붙인 클래스는 컴포넌트 스캔이 찾지 않아, 애스펙트 빈이 없으면 프록시도 기록도 없다")
    void aspectNeedsComponent() {
        var scanner = new ClassPathScanningCandidateComponentProvider(true);
        List<String> found = scanner.findCandidateComponents("lab.devlessons.aoplesson").stream()
                .map(d -> shortName(d.getBeanClassName())).sorted().toList();

        assertThat(found).contains("ScannedAuditAspect").doesNotContain("BareAuditAspect");
        try (var c = ctx(CglibConfig.class, LimitRepository.class, LimitService.class)) {
            LimitService service = c.getBean(LimitService.class);
            LOG.clear();
            service.changeLimit(1, 500);

            assertThat(AopUtils.isAopProxy(service)).isFalse();
            assertThat(LOG).isEmpty();
            CiOutput.record(LESSON, "no-component", "패키지를 스캔해 찾은 애스펙트:\n"
                    + "  ScannedAuditAspect (@Aspect, @Component)\n"
                    + "찾지 못한 애스펙트:\n"
                    + "  BareAuditAspect (@Aspect만)\n\n"
                    + "애스펙트 빈 없이 띄운 컨테이너\n"
                    + "  LimitService 빈의 클래스: " + service.getClass().getSimpleName() + "\n"
                    + "  changeLimit(1, 500) 뒤 감사 로그: 없음");
        }
    }

    @Test
    @DisplayName("final 메서드에서 주입받은 필드를 쓰면 NullPointerException이 난다")
    void finalMethodNpe() {
        try (var c = ctx(CglibConfig.class, AuditAspect.class, LimitRepository.class, LimitService.class)) {
            LimitService service = c.getBean(LimitService.class);
            assertThatThrownBy(() -> service.changeLimitFinalSave(1, 300))
                    .isInstanceOf(NullPointerException.class)
                    .satisfies(e -> {
                        String msg = e.getMessage().replace("lab.devlessons.aoplesson.AopLessonTest$", "");
                        assertThat(msg).contains("\"this.repository\" is null");
                        CiOutput.record(LESSON, "final-npe", "changeLimitFinalSave(1, 300)\n"
                                + "NullPointerException:\n" + msg);
                    });
        }
    }

    @Test
    @DisplayName("스프링 부트의 AOP 자동 설정은 인터페이스가 있어도 CGLIB 프록시를 만들고, spring.aop.proxy-target-class=false면 JDK 동적 프록시를 만든다")
    void bootDefaultIsCglib() {
        String byDefault;
        try (var c = ctx(BootAopConfig.class, AuditAspect.class, CouponServiceImpl.class)) {
            Object bean = c.getBean(CouponService.class);
            assertThat(AopUtils.isCglibProxy(bean)).isTrue();
            byDefault = shortName(bean.getClass().getName());
        }
        var c = new AnnotationConfigApplicationContext();
        c.getEnvironment().getPropertySources().addFirst(
                new MapPropertySource("lesson", Map.of("spring.aop.proxy-target-class", "false")));
        c.register(BootAopConfig.class, AuditAspect.class, CouponServiceImpl.class);
        c.refresh();
        try (c) {
            Object bean = c.getBean(CouponService.class);
            assertThat(AopUtils.isJdkDynamicProxy(bean)).isTrue();
            CiOutput.record(LESSON, "boot-default", "스프링 부트 AOP 자동 설정\n"
                    + "CouponServiceImpl implements CouponService\n\n"
                    + "설정 없음 → " + byDefault + "\n"
                    + "spring.aop.proxy-target-class=false\n  → " + bean.getClass().getSimpleName()
                    + " (JDK 동적 프록시)");
        }
    }
}
