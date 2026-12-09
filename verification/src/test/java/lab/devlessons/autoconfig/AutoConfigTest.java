package lab.devlessons.autoconfig;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import lab.devlessons.support.CiOutput;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurationImportSelector;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.autoconfigure.batch.BatchAutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionEvaluationReport;
import org.springframework.boot.autoconfigure.data.jpa.JpaRepositoriesAutoConfiguration;
import org.springframework.boot.autoconfigure.data.redis.RedisAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.Jackson2ObjectMapperBuilderCustomizer;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceTransactionManagerAutoConfiguration;
import org.springframework.boot.autoconfigure.orm.jpa.HibernateJpaAutoConfiguration;
import org.springframework.boot.autoconfigure.sql.init.SqlInitializationAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.annotation.ImportCandidates;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.ConfigurationCondition;
import org.springframework.context.annotation.DeferredImportSelector;
import org.springframework.core.type.AnnotatedTypeMetadata;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.MergedAnnotations;
import org.springframework.core.type.AnnotationMetadata;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 레슨 "스프링 부트의 자동 설정"(S4)의 주장을 자동 설정을 켠 작은 웹 앱으로 확인한다.
 * 이 저장소에는 JPA와 배치 스타터가 있어서, DB가 필요한 자동 설정은 exclude로 끄고 그렇다고 레슨에 적었다.
 * 컴포넌트 스캔은 켜지 않고 컨트롤러만 직접 넣는다.
 */
class AutoConfigTest {

    private static final String LESSON = "spring-boot-auto-config";

    public record Order(long orderId, String menuName, int quantity, LocalDate orderedOn) {
    }

    public record OrderSummary(long orderId, String menuName, int quantity) {
    }

    @RestController
    static class OrderController {
        @GetMapping("/orders/1")
        Order order() {
            return new Order(1, "latte", 2, LocalDate.of(2026, 11, 25));
        }

        @GetMapping("/orders/1/summary")
        OrderSummary summary() {
            return new OrderSummary(1, "latte", 2);
        }
    }

    /** DB가 필요한 자동 설정만 끈 앱. 나머지 자동 설정은 모두 켠다 */
    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration(exclude = {
            DataSourceAutoConfiguration.class, DataSourceTransactionManagerAutoConfiguration.class,
            HibernateJpaAutoConfiguration.class, JpaRepositoriesAutoConfiguration.class,
            BatchAutoConfiguration.class, SqlInitializationAutoConfiguration.class})
    @Import(OrderController.class)
    static class ShopApp {
    }

    /** 레슨의 코드 predict. 내 ObjectMapper 빈 */
    @Configuration(proxyBeanMethods = false)
    static class JsonConfig {
        @Bean
        ObjectMapper objectMapper() {
            return new ObjectMapper();
        }
    }

    /** 레슨의 코드 customizer */
    @Configuration(proxyBeanMethods = false)
    static class CustomizerConfig {
        @Bean
        Jackson2ObjectMapperBuilderCustomizer snakeCase() {
            return b -> b.propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE);
        }
    }

    /** 실무에서는: 내 빈을 꼭 만들어야 할 때. 자동 설정의 빌더를 받아 만든다 */
    @Configuration(proxyBeanMethods = false)
    static class BuilderMapperConfig {
        @Bean
        @Primary
        ObjectMapper objectMapper(Jackson2ObjectMapperBuilder b) {
            return b.build();
        }
    }

    /** 문제의 코드: 빌더를 받아 놓고 쓰지 않는다 */
    @Configuration(proxyBeanMethods = false)
    static class IgnoredBuilderConfig {
        @Bean
        @Primary
        ObjectMapper objectMapper(Jackson2ObjectMapperBuilder b) {
            return new ObjectMapper();
        }
    }

    /** 흔한 실수 2: 내 설정 클래스에 @ConditionalOnBean */
    public static class JsonAuditLogger {
        final ObjectMapper mapper;

        JsonAuditLogger(ObjectMapper mapper) {
            this.mapper = mapper;
        }
    }

    public static class AuditService {
        AuditService(JsonAuditLogger logger) {
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class AuditConfig {
        @Bean
        @ConditionalOnBean(ObjectMapper.class)
        JsonAuditLogger jsonAuditLogger(ObjectMapper m) {
            return new JsonAuditLogger(m);
        }
    }

    /** 고친 코드: 조건을 지운다 */
    @Configuration(proxyBeanMethods = false)
    static class FixedAuditConfig {
        @Bean
        JsonAuditLogger jsonAuditLogger(ObjectMapper m) {
            return new JsonAuditLogger(m);
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class AuditServiceConfig {
        @Bean
        AuditService auditService(JsonAuditLogger logger) {
            return new AuditService(logger);
        }
    }

    /** 자동 설정의 빈 조건이 따져지는 순간에 무엇이 있는지 적어 두는 조건 */
    static class ProbeCondition implements ConfigurationCondition {
        static String seen;

        @Override
        public ConfigurationPhase getConfigurationPhase() {
            return ConfigurationPhase.REGISTER_BEAN;
        }

        @Override
        public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
            var bf = context.getBeanFactory();
            seen = "objectMapper(내 것) 빈 정의 있음? " + bf.containsBeanDefinition("objectMapper")
                    + "\nobjectMapper(내 것) 객체 있음? " + bf.containsSingleton("objectMapper")
                    + "\n지금까지 만든 싱글톤 가운데 내 빈과 자동 설정의 빈: "
                    + Arrays.stream(bf.getSingletonNames())
                            .filter(n -> n.equals("objectMapper") || n.equals("jacksonObjectMapper")
                                    || n.startsWith("lab.devlessons"))
                            .count() + "개";
            return true;
        }
    }

    @AutoConfiguration
    @Conditional(ProbeCondition.class)
    static class ProbeAutoConfiguration {
    }

    @Configuration(proxyBeanMethods = false)
    @ImportAutoConfiguration(ProbeAutoConfiguration.class)
    static class ProbeApp {
    }

    /** 자동 설정 목록을 거르는 일을 앱 밖에서 한 번 더 시켜 본다(getAutoConfigurationEntry는 protected) */
    static class PeekSelector extends AutoConfigurationImportSelector {
        List<String> filtered(Class<?> app) {
            return getAutoConfigurationEntry(AnnotationMetadata.introspect(app)).getConfigurations();
        }
    }

    /** DataSource 자동 설정을 켜 둔 앱 */
    @Configuration(proxyBeanMethods = false)
    @EnableAutoConfiguration(exclude = {
            HibernateJpaAutoConfiguration.class, JpaRepositoriesAutoConfiguration.class,
            BatchAutoConfiguration.class})
    static class DbApp {
    }

    private static ConfigurableApplicationContext run(Class<?>[] sources, String... props) {
        String[] all = new String[props.length + 3];
        all[0] = "server.port=0";
        all[1] = "spring.main.banner-mode=off";
        all[2] = "spring.main.log-startup-info=false";
        System.arraycopy(props, 0, all, 3, props.length);
        return new SpringApplicationBuilder(sources).properties(all).run();
    }

    private static String get(ConfigurableApplicationContext ctx, String path) throws Exception {
        int port = ((ServletWebServerApplicationContext) ctx).getWebServer().getPort();
        HttpResponse<String> res = HttpClient.newHttpClient().send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).build(),
                HttpResponse.BodyHandlers.ofString());
        return res.body();
    }

    @Test
    @DisplayName("스프링 부트 3.5의 AutoConfiguration.imports에는 자동 설정 클래스가 백 개 넘게 적혀 있다")
    void importsFileListsManyClasses() {
        List<String> names = ImportCandidates.load(AutoConfiguration.class, getClass().getClassLoader()).getCandidates();

        assertThat(names).hasSizeGreaterThan(100);
        assertThat(names).contains("org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration");
        CiOutput.record(LESSON, "imports", "AutoConfiguration.imports에 적힌 자동 설정 클래스: " + names.size() + "개\n(앞의 다섯 개)\n"
                + names.stream().limit(5).map(n -> n.replace("org.springframework.boot.autoconfigure.", "…"))
                        .collect(Collectors.joining("\n")));
    }

    @Test
    @DisplayName("컨트롤러만 둔 앱에서도 자동 설정이 만든 빈이 훨씬 많고, 그 안에 ObjectMapper와 dispatcherServlet이 있다")
    void autoConfiguredBeansOutnumberMine() {
        try (var ctx = run(new Class<?>[] {ShopApp.class})) {
            String[] all = ctx.getBeanDefinitionNames();
            long mine = Arrays.stream(all)
                    .filter(n -> ctx.getType(n) != null && ctx.getType(n).getName().startsWith("lab.devlessons"))
                    .count();

            assertThat(ctx.getBeansOfType(ObjectMapper.class)).containsKey("jacksonObjectMapper");
            assertThat(ctx.containsBean("dispatcherServlet")).isTrue();
            assertThat(all.length - mine).isGreaterThan(100);
            CiOutput.record(LESSON, "bean-count", "전체 빈: " + all.length + "개\n내가 만든 것(lab.devlessons 패키지): " + mine
                    + "개\n그 밖(자동 설정과 스프링 내부): " + (all.length - mine) + "개\n"
                    + "jacksonObjectMapper 있음? " + ctx.containsBean("jacksonObjectMapper")
                    + "\ndispatcherServlet 있음? " + ctx.containsBean("dispatcherServlet"));
        }
    }

    @Test
    @DisplayName("조건 평가 보고서: Redis 자동 설정은 클래스가 없어 빠지고 Jackson 자동 설정은 켜진다. exclude한 것은 exclusions에 나온다")
    void conditionReport() {
        try (var ctx = run(new Class<?>[] {ShopApp.class})) {
            ConditionEvaluationReport report = ConditionEvaluationReport.get(ctx.getBeanFactory());
            Map<String, ConditionEvaluationReport.ConditionAndOutcomes> byClass = report.getConditionAndOutcomesBySource();

            String redis = byClass.get(RedisAutoConfiguration.class.getName()).iterator().next().getOutcome().getMessage();
            String jackson = byClass.get("org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration")
                    .iterator().next().getOutcome().getMessage();
            assertThat(byClass.get(RedisAutoConfiguration.class.getName()).isFullMatch()).isFalse();
            assertThat(byClass.get("org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration").isFullMatch()).isTrue();
            assertThat(report.getExclusions()).contains(DataSourceAutoConfiguration.class.getName());
            CiOutput.record(LESSON, "report", "RedisAutoConfiguration (빠짐):\n  " + redis
                    + "\nJacksonAutoConfiguration (켜짐):\n  " + jackson
                    + "\nexclusions에 DataSourceAutoConfiguration 있음? "
                    + report.getExclusions().contains(DataSourceAutoConfiguration.class.getName()));
        }
    }

    @Test
    @DisplayName("내 ObjectMapper가 있으면 하나만 있고 그것이 쓰이며, spring.jackson 설정은 응답에 적용되지 않는다")
    void myObjectMapperWins() throws Exception {
        try (var ctx = run(new Class<?>[] {ShopApp.class, JsonConfig.class},
                "spring.jackson.property-naming-strategy=SNAKE_CASE")) {
            assertThat(ctx.getBeansOfType(ObjectMapper.class)).containsOnlyKeys("objectMapper");
            String body = get(ctx, "/orders/1/summary");
            String withDate = get(ctx, "/orders/1");

            assertThat(body).contains("\"orderId\"").doesNotContain("order_id");
            assertThat(withDate).contains("\"status\":500");
            CiOutput.record(LESSON, "my-mapper", "ObjectMapper 빈: " + ctx.getBeansOfType(ObjectMapper.class).keySet()
                    + "\nspring.jackson.property-naming-strategy=SNAKE_CASE\nGET /orders/1/summary → " + body);
            CiOutput.record(LESSON, "my-mapper-date", "내 new ObjectMapper()로 LocalDate가 든 Order를 돌려줌\nGET /orders/1 → "
                    + withDate.replaceAll("\"timestamp\":\\d+,", ""));
        }
    }

    @Test
    @DisplayName("설정 값만 적으면 자동 설정의 ObjectMapper가 order_id로 쓰고 날짜는 문자열이다")
    void propertyChangesAutoMapper() throws Exception {
        try (var ctx = run(new Class<?>[] {ShopApp.class}, "spring.jackson.property-naming-strategy=SNAKE_CASE")) {
            String body = get(ctx, "/orders/1");

            assertThat(body).contains("\"order_id\"").contains("\"ordered_on\":\"2026-11-25\"");
            CiOutput.record(LESSON, "property", "spring.jackson.property-naming-strategy=SNAKE_CASE (내 빈 없음)\nGET /orders/1 → " + body);
        }
    }

    @Test
    @DisplayName("커스터마이저를 쓰면 자동 설정이 물러나지 않아 날짜 모듈이 남는다")
    void customizerKeepsAutoConfig() throws Exception {
        try (var ctx = run(new Class<?>[] {ShopApp.class, CustomizerConfig.class})) {
            String body = get(ctx, "/orders/1");

            assertThat(ctx.getBeansOfType(ObjectMapper.class)).containsOnlyKeys("jacksonObjectMapper");
            assertThat(body).contains("\"order_id\"").contains("\"2026-11-25\"");
            CiOutput.record(LESSON, "customizer", "Jackson2ObjectMapperBuilderCustomizer로 SNAKE_CASE\nGET /orders/1 → " + body);
        }
    }

    @Test
    @DisplayName("내가 만든 new ObjectMapper()는 LocalDate를 쓰지 못하고, 자동 설정의 것은 문자열로 쓴다")
    void plainMapperLosesJavaTime() throws Exception {
        Order order = new Order(1, "latte", 2, LocalDate.of(2026, 11, 25));
        String plainError;
        try {
            new ObjectMapper().writeValueAsString(order);
            plainError = "(예외 없음)";
        } catch (Exception e) {
            plainError = e.getClass().getSimpleName() + ": " + e.getMessage().lines().findFirst().orElse("");
        }
        assertThat(plainError).contains("InvalidDefinitionException");
        try (var ctx = run(new Class<?>[] {ShopApp.class})) {
            String auto = ctx.getBean(ObjectMapper.class).writeValueAsString(order);
            assertThat(auto).contains("\"orderedOn\":\"2026-11-25\"");
            CiOutput.record(LESSON, "java-time", "new ObjectMapper() →\n  " + plainError + "\n자동 설정의 ObjectMapper →\n  " + auto);
        }
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    @DisplayName("DB 주소 없이 DataSource 자동 설정을 켜면 뜨지 않고, 시작 로그에 'Failed to configure a DataSource'가 나온다")
    void dataSourceWithoutUrlFails(CapturedOutput output) {
        // 테스트 클래스패스에 내장 DB(H2)가 생겨도 레슨의 상황(내장 DB 없음)과 같게 둔다
        assertThatThrownBy(() -> run(new Class<?>[] {DbApp.class}, "spring.main.web-application-type=none",
                "spring.datasource.embedded-database-connection=none"))
                .satisfies(e -> {
                    Throwable t = e;
                    StringBuilder chain = new StringBuilder();
                    while (t != null) {
                        chain.append(t.getMessage()).append('\n');
                        t = t.getCause();
                    }
                    assertThat(chain.toString()).contains("Failed to determine a suitable driver class");
                });
        String log = output.getAll();
        assertThat(log).contains("Failed to configure a DataSource");
        String report = log.substring(log.indexOf("Failed to configure a DataSource"));
        report = report.lines().limit(8).collect(Collectors.joining("\n"));
        CiOutput.record(LESSON, "datasource", report.strip());
    }

    private static String jarOf(Class<?> type) {
        String path = type.getProtectionDomain().getCodeSource().getLocation().getPath();
        return path.substring(path.lastIndexOf('/') + 1);
    }

    @Test
    @DisplayName("스타터 jar에는 클래스가 하나도 없다. 쓰이는 클래스는 스타터가 끌어온 다른 jar에 있다")
    void starterJarHasNoClasses() throws Exception {
        String starter = Arrays.stream(System.getProperty("java.class.path").split(java.io.File.pathSeparator))
                .filter(p -> p.replace('\\', '/').matches(".*/spring-boot-starter-web-[0-9.]+\\.jar"))
                .findFirst().orElseThrow();
        List<String> entries;
        try (var jar = new java.util.jar.JarFile(starter)) {
            entries = jar.stream().map(java.util.jar.JarEntry::getName).filter(n -> !n.endsWith("/")).toList();
        }
        long classes = entries.stream().filter(n -> n.endsWith(".class")).count();
        assertThat(classes).isZero();
        assertThat(jarOf(JacksonAutoConfiguration.class)).startsWith("spring-boot-autoconfigure-");
        String name = starter.replace('\\', '/');
        CiOutput.record(LESSON, "starter", name.substring(name.lastIndexOf('/') + 1) + " 안의 파일: " + entries.size() + "개\n"
                + entries.stream().map(e -> "  " + e).collect(Collectors.joining("\n"))
                + "\n.class 파일: " + classes + "개\n"
                + "\n클래스가 실제로 든 jar\n"
                + "  ObjectMapper → " + jarOf(ObjectMapper.class) + "\n"
                + "  JavaTimeModule → " + jarOf(com.fasterxml.jackson.datatype.jsr310.JavaTimeModule.class) + "\n"
                + "  Tomcat → " + jarOf(org.apache.catalina.startup.Tomcat.class) + "\n"
                + "  DispatcherServlet → " + jarOf(org.springframework.web.servlet.DispatcherServlet.class) + "\n"
                + "  JacksonAutoConfiguration → " + jarOf(JacksonAutoConfiguration.class));
    }

    @Test
    @DisplayName("@EnableAutoConfiguration은 AutoConfigurationImportSelector를 @Import하고, 그 선택기는 내 설정을 다 처리한 뒤에 도는 DeferredImportSelector다")
    void enableAutoConfigurationImportsSelector() {
        Class<?>[] imported = MergedAnnotations.from(EnableAutoConfiguration.class).get(Import.class).getClassArray("value");
        boolean deferred = DeferredImportSelector.class.isAssignableFrom(AutoConfigurationImportSelector.class);

        assertThat(imported).containsExactly(AutoConfigurationImportSelector.class);
        assertThat(deferred).isTrue();
        CiOutput.record(LESSON, "selector", "@EnableAutoConfiguration에 붙은 @Import → "
                + Arrays.stream(imported).map(Class::getSimpleName).collect(Collectors.joining(", "))
                + "\nAutoConfigurationImportSelector는 DeferredImportSelector인가? " + deferred);
    }

    @Test
    @DisplayName("자동 설정 후보는 목록, exclude, 빠른 거르기, 조건을 거쳐 줄어든다. 빈 정의는 내 것이 자동 설정의 것보다 먼저 올라간다")
    void autoConfigFunnel() {
        try (var ctx = run(new Class<?>[] {ShopApp.class})) {
            List<String> candidates = ImportCandidates.load(AutoConfiguration.class, getClass().getClassLoader()).getCandidates();
            ConditionEvaluationReport report = ConditionEvaluationReport.get(ctx.getBeanFactory());
            int excluded = report.getExclusions().size();

            PeekSelector selector = new PeekSelector();
            selector.setBeanClassLoader(getClass().getClassLoader());
            selector.setResourceLoader(ctx);
            selector.setBeanFactory(ctx.getBeanFactory());
            selector.setEnvironment(ctx.getEnvironment());
            List<String> filtered = selector.filtered(ShopApp.class);
            long registered = filtered.stream().filter(ctx::containsBeanDefinition).count();

            String redis = RedisAutoConfiguration.class.getName();
            String jackson = JacksonAutoConfiguration.class.getName();
            assertThat(filtered).doesNotContain(redis).contains(jackson);
            assertThat(filtered.size()).isLessThan(candidates.size() - excluded);
            assertThat(registered).isLessThan(filtered.size());
            assertThat(ctx.containsBeanDefinition(redis)).isFalse();
            assertThat(ctx.containsBeanDefinition(jackson)).isTrue();

            // 빈 정의 목록은 올라간 순서대로 나온다
            List<String> names = Arrays.asList(ctx.getBeanDefinitionNames());
            String controller = OrderController.class.getName();
            int mine = names.indexOf(controller);
            int firstAutoBean = names.stream().filter(n -> filtered.stream().anyMatch(n::equals)).mapToInt(names::indexOf)
                    .min().orElseThrow();
            assertThat(mine).isLessThan(firstAutoBean);
            assertThat(mine).isLessThan(names.indexOf("jacksonObjectMapper"));

            CiOutput.record(LESSON, "funnel", "① imports 파일의 후보: " + candidates.size() + "개\n"
                    + "② exclude로 뺀 것: " + excluded + "개 → 남은 것 " + (candidates.size() - excluded) + "개\n"
                    + "③ 빠른 거르기 뒤 남은 것: " + filtered.size() + "개\n"
                    + "   RedisAutoConfiguration 남았나? " + filtered.contains(redis) + "\n"
                    + "   JacksonAutoConfiguration 남았나? " + filtered.contains(jackson) + "\n"
                    + "④ 읽은 뒤 조건까지 맞아 등록된 것: " + registered + "개\n"
                    + "\n빈 정의 목록에 올라간 차례 (전체 " + names.size() + "개)\n"
                    + java.util.stream.IntStream.range(0, firstAutoBean + 1)
                            .mapToObj(i -> "  " + (i + 1) + ". " + describe(ctx, names.get(i), filtered))
                            .collect(Collectors.joining("\n"))
                    + "\n  ...\n  " + (names.indexOf("jacksonObjectMapper") + 1) + ". jacksonObjectMapper (자동 설정이 만든 빈)");
        }
    }

    private static String describe(ConfigurableApplicationContext ctx, String name, List<String> autoConfigs) {
        String type = ctx.getBeanFactory().getBeanDefinition(name).getBeanClassName();
        String simple = (type == null ? name : type).replaceAll("^.*[.$]", "");
        if (name.startsWith("org.springframework.context.annotation.internal")
                || name.startsWith("org.springframework.context.event.internal")
                || name.startsWith("org.springframework.boot.autoconfigure.internal")
                || name.equals("org.springframework.boot.autoconfigure.AutoConfigurationPackages")) {
            return "(스프링이 넣은 것) " + simple;
        }
        if (autoConfigs.contains(name)) {
            return simple + " (첫 자동 설정)";
        }
        return simple + " (내 것)";
    }

    @Test
    @DisplayName("자동 설정의 빈 조건을 따질 때 내 빈은 정의만 있고 객체는 아직 없다")
    void beanConditionSeesDefinitionsNotObjects() {
        ProbeCondition.seen = null;
        try (var ctx = run(new Class<?>[] {ShopApp.class, JsonConfig.class, ProbeApp.class},
                "spring.main.web-application-type=none")) {
            assertThat(ctx.containsBean(ProbeAutoConfiguration.class.getName())).isTrue();
        }
        assertThat(ProbeCondition.seen).contains("빈 정의 있음? true", "객체 있음? false", ": 0개");
        CiOutput.record(LESSON, "probe", "자동 설정의 빈 조건을 따지는 순간\n" + ProbeCondition.seen);
    }

    @Test
    @DisplayName("내 ObjectMapper가 있으면 보고서에 자동 설정이 물러난 이유가 남고, 응답을 쓰는 컨버터가 내 빈을 받는다")
    void whyAutoConfigBacksOff() {
        String method = JacksonAutoConfiguration.class.getName() + "$JacksonObjectMapperConfiguration#jacksonObjectMapper";
        String withMine;
        boolean converterGotMine;
        try (var ctx = run(new Class<?>[] {ShopApp.class, JsonConfig.class})) {
            var outcomes = ConditionEvaluationReport.get(ctx.getBeanFactory()).getConditionAndOutcomesBySource().get(method);
            assertThat(outcomes.isFullMatch()).isFalse();
            withMine = outcomes.iterator().next().getOutcome().getMessage();
            converterGotMine = ctx.getBean(MappingJackson2HttpMessageConverter.class).getObjectMapper()
                    == ctx.getBean("objectMapper");
        }
        String withoutMine;
        boolean converterGotAuto;
        try (var ctx = run(new Class<?>[] {ShopApp.class})) {
            var outcomes = ConditionEvaluationReport.get(ctx.getBeanFactory()).getConditionAndOutcomesBySource().get(method);
            assertThat(outcomes.isFullMatch()).isTrue();
            withoutMine = outcomes.iterator().next().getOutcome().getMessage();
            converterGotAuto = ctx.getBean(MappingJackson2HttpMessageConverter.class).getObjectMapper()
                    == ctx.getBean("jacksonObjectMapper");
        }
        assertThat(withMine).contains("found beans of type", "objectMapper");
        assertThat(converterGotMine).isTrue();
        assertThat(converterGotAuto).isTrue();
        CiOutput.record(LESSON, "backoff", "보고서의 jacksonObjectMapper 줄\n"
                + "내 빈 없음 (만듦):\n  " + withoutMine + "\n"
                + "내 빈 있음 (물러남):\n  " + withMine + "\n"
                + "\n응답을 JSON으로 쓰는 MappingJackson2HttpMessageConverter가 받은 ObjectMapper\n"
                + "  내 빈 없음 → jacksonObjectMapper? " + converterGotAuto + "\n"
                + "  내 빈 있음 → objectMapper(내 것)? " + converterGotMine);
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    @DisplayName("내 설정 클래스의 @ConditionalOnBean은 자동 설정의 빈을 보지 못한다. 그 빈을 받는 쪽이 있으면 앱이 뜨지 않는다")
    void conditionalOnBeanInMyConfigSeesNothing(CapturedOutput output) {
        String reportLine;
        try (var ctx = run(new Class<?>[] {ShopApp.class, AuditConfig.class}, "spring.main.web-application-type=none")) {
            assertThat(ctx.containsBean("jacksonObjectMapper")).isTrue();
            assertThat(ctx.containsBean("jsonAuditLogger")).isFalse();
            reportLine = ConditionEvaluationReport.get(ctx.getBeanFactory()).getConditionAndOutcomesBySource()
                    .get(AuditConfig.class.getName() + "#jsonAuditLogger").iterator().next().getOutcome().getMessage();
        }
        assertThat(reportLine).contains("did not find any beans");

        assertThatThrownBy(() -> run(new Class<?>[] {ShopApp.class, AuditConfig.class, AuditServiceConfig.class},
                "spring.main.web-application-type=none"))
                .hasMessageContaining("No qualifying bean of type");
        String log = output.getAll();
        String failure = log.substring(log.indexOf("Description:"));
        failure = failure.lines().limit(9).collect(Collectors.joining("\n")).strip();
        assertThat(failure).contains("could not be found");

        boolean fixed;
        try (var ctx = run(new Class<?>[] {ShopApp.class, FixedAuditConfig.class, AuditServiceConfig.class},
                "spring.main.web-application-type=none")) {
            fixed = ctx.getBean(JsonAuditLogger.class).mapper == ctx.getBean("jacksonObjectMapper");
        }
        assertThat(fixed).isTrue();

        CiOutput.record(LESSON, "my-condition", "jacksonObjectMapper 빈이 있는데도 내 설정의 조건은:\n  "
                + reportLine + "\njsonAuditLogger 빈 있음? false");
        CiOutput.record(LESSON, "my-condition-fail", failure);
        CiOutput.record(LESSON, "my-condition-fixed", "조건을 지운 뒤\njsonAuditLogger가 받은 ObjectMapper가 jacksonObjectMapper인가? " + fixed);
    }

    @Test
    @DisplayName("자동 설정의 ObjectMapper는 프로토타입 빌더에 커스터마이저를 순서대로 적용해 만든다")
    void jacksonPipeline() {
        try (var ctx = run(new Class<?>[] {ShopApp.class, CustomizerConfig.class})) {
            String scope = ctx.getBeanFactory().getBeanDefinition("jacksonObjectMapperBuilder").getScope();
            List<String> customizers = ctx.getBeanProvider(Jackson2ObjectMapperBuilderCustomizer.class).orderedStream()
                    .map(c -> {
                        String name = ctx.getBeansOfType(Jackson2ObjectMapperBuilderCustomizer.class).entrySet().stream()
                                .filter(e -> e.getValue() == c).map(Map.Entry::getKey).findFirst().orElse("?");
                        String order = c instanceof Ordered o
                                ? String.valueOf(o.getOrder())
                                : "없음(맨 뒤)";
                        return name + " (order " + order + ")";
                    })
                    .toList();
            Object first = ctx.getBean(Jackson2ObjectMapperBuilder.class);
            Object second = ctx.getBean(Jackson2ObjectMapperBuilder.class);

            assertThat(scope).isEqualTo("prototype");
            assertThat(first).isNotSameAs(second);
            assertThat(customizers.get(0)).startsWith("standardJacksonObjectMapperBuilderCustomizer");
            assertThat(customizers.get(1)).startsWith("snakeCase");
            CiOutput.record(LESSON, "pipeline", "jacksonObjectMapperBuilder의 스코프: " + scope
                    + "\n꺼낼 때마다 새 빌더인가? " + (first != second)
                    + "\n빌더에 적용하는 커스터마이저 (적용 순서)\n"
                    + java.util.stream.IntStream.range(0, customizers.size())
                            .mapToObj(i -> "  " + (i + 1) + ". " + customizers.get(i)).collect(Collectors.joining("\n")));
        }
    }

    @Test
    @DisplayName("날짜 모듈은 스프링의 빌더가 등록하고, 날짜를 문자열로 쓰는 것은 스프링 부트의 기본값이다")
    void whereDateSupportComesFrom() throws Exception {
        Order order = new Order(1, "latte", 2, LocalDate.of(2026, 11, 25));
        ObjectMapper plain = new ObjectMapper();
        ObjectMapper builderOnly = Jackson2ObjectMapperBuilder.json().build();
        String builderJson = builderOnly.writeValueAsString(order);
        try (var ctx = run(new Class<?>[] {ShopApp.class}, "spring.main.web-application-type=none")) {
            ObjectMapper auto = ctx.getBean(ObjectMapper.class);
            String autoJson = auto.writeValueAsString(order);

            assertThat(plain.getRegisteredModuleIds()).isEmpty();
            assertThat(builderOnly.getRegisteredModuleIds()).contains("jackson-datatype-jsr310");
            assertThat(builderJson).contains("\"orderedOn\":[2026,11,25]");
            assertThat(autoJson).contains("\"orderedOn\":\"2026-11-25\"");
            String plainError;
            try {
                plain.writeValueAsString(order);
                plainError = "(예외 없음)";
            } catch (Exception e) {
                plainError = e.getClass().getSimpleName() + ": " + e.getMessage().replaceAll(" \\(or disable.*", "");
            }
            assertThat(plainError).startsWith("InvalidDefinitionException");
            CiOutput.record(LESSON, "date-module", "new ObjectMapper()\n  모듈: " + plain.getRegisteredModuleIds().size() + "개\n"
                    + "  → " + plainError + "\n"
                    + "Jackson2ObjectMapperBuilder만 쓴 것\n  모듈: " + moduleNames(builderOnly) + "\n  → " + builderJson + "\n"
                    + "자동 설정의 jacksonObjectMapper\n  모듈: " + moduleNames(auto) + "\n  → " + autoJson);
        }
    }

    private static String moduleNames(ObjectMapper m) {
        return m.getRegisteredModuleIds().stream().map(String::valueOf)
                .map(s -> s.replaceAll("^.*\\.", "").replace("jackson-datatype-", "").replace("jackson-module-", "")
                        .replace("Jdk8Module", "jdk8"))
                .sorted().collect(Collectors.joining(", "));
    }

    @Test
    @DisplayName("내 ObjectMapper를 자동 설정의 빌더로 만들면 설정 값과 날짜 모듈이 남고, 빌더를 받고도 new로 만들면 남지 않는다")
    void builderBasedMapperKeepsSettings() throws Exception {
        String good;
        try (var ctx = run(new Class<?>[] {ShopApp.class, BuilderMapperConfig.class},
                "spring.jackson.property-naming-strategy=SNAKE_CASE")) {
            assertThat(ctx.getBeansOfType(ObjectMapper.class)).containsOnlyKeys("objectMapper");
            good = get(ctx, "/orders/1");
        }
        String bad;
        try (var ctx = run(new Class<?>[] {ShopApp.class, IgnoredBuilderConfig.class},
                "spring.jackson.property-naming-strategy=SNAKE_CASE")) {
            bad = get(ctx, "/orders/1/summary");
        }
        assertThat(good).contains("\"order_id\"").contains("\"ordered_on\":\"2026-11-25\"");
        assertThat(bad).contains("\"orderId\"");
        CiOutput.record(LESSON, "builder-mapper", "내 objectMapper(빌더로 build) + SNAKE_CASE\nGET /orders/1 → " + good);
        CiOutput.record(LESSON, "ignored-builder", "빌더를 받고 new ObjectMapper()를 돌려줌 + SNAKE_CASE\nGET /orders/1/summary → " + bad);
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    @DisplayName("debug=true로 띄우면 시작 로그에 조건 평가 보고서가 나온다")
    void debugPrintsConditionReport(CapturedOutput output) {
        try (var ctx = run(new Class<?>[] {ShopApp.class}, "debug=true", "spring.main.web-application-type=none")) {
            assertThat(ctx).isNotNull();
        }
        String log = output.getAll();
        int start = log.indexOf("CONDITIONS EVALUATION REPORT");
        assertThat(start).isPositive();
        List<String> lines = log.substring(start).lines().toList();
        StringBuilder out = new StringBuilder("CONDITIONS EVALUATION REPORT\n\n");
        out.append(block(lines, "Positive matches:", 1)).append("\n   ...\n");
        out.append(blockOf(lines, "   JacksonAutoConfiguration matched:")).append("   ...\n\n");
        out.append(block(lines, "Negative matches:", 1)).append("\n   ...\n");
        out.append(blockOf(lines, "   RedisAutoConfiguration:")).append("   ...\n\n");
        int ex = lines.indexOf("Exclusions:");
        out.append(block(lines, "Exclusions:", 1)).append("\n");
        lines.subList(ex + 2, lines.size()).stream().filter(l -> !l.isBlank()).limit(3)
                .forEach(l -> out.append(l.replace("org.springframework.boot.autoconfigure.", "…")).append('\n'));
        out.append("    ...");
        String text = out.toString();
        assertThat(text).contains("JacksonAutoConfiguration matched", "RedisAutoConfiguration");
        CiOutput.record(LESSON, "debug-log", text);
    }

    /** 제목 줄과 그 밑줄 */
    private static String block(List<String> lines, String title, int extra) {
        int i = lines.indexOf(title);
        return String.join("\n", lines.subList(i, i + 1 + extra));
    }

    /** 제목 줄부터 빈 줄 앞까지 */
    private static String blockOf(List<String> lines, String title) {
        int i = lines.indexOf(title);
        StringBuilder b = new StringBuilder();
        for (int j = i; j < lines.size() && !lines.get(j).isBlank(); j++) {
            b.append(lines.get(j)).append('\n');
        }
        return b.toString();
    }
}
