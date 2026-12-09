package lab.devlessons.configprofiles;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import lab.devlessons.configprofiles.scanned.PlainPgSettings;
import lab.devlessons.configprofiles.scanned.ScannedPgProperties;
import lab.devlessons.support.CiOutput;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.config.BeanFactoryPostProcessor;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.context.event.ApplicationEnvironmentPreparedEvent;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.Conditional;
import org.springframework.core.Ordered;
import org.springframework.core.io.DefaultResourceLoader;
import org.springframework.core.io.Resource;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.context.ConfigurationPropertiesAutoConfiguration;
import org.springframework.boot.autoconfigure.context.PropertyPlaceholderAutoConfiguration;
import org.springframework.boot.autoconfigure.validation.ValidationAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertySource;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;
import org.springframework.validation.annotation.Validated;

/**
 * 레슨 "설정과 프로파일"(S5)의 주장을 작은 스프링 부트 앱으로 확인한다.
 * 설정 파일은 이 테스트만의 이름(src/test/resources/s5shop.yml, s5shop-local.yml)을 써서
 * 저장소의 application.yml과 섞이지 않게 한다.
 * 환경 변수는 실제로 바꿀 수 없어서, 운영체제 환경 변수 자리(systemEnvironment)에 맵을 넣은 Environment로 흉내 낸다.
 * 2026-12-09에 안쪽 동작(누가 언제 파일을 읽고, 값을 찾고, 객체에 넣는지)을 보이는 테스트를 더했다.
 * 호출 경로는 StackWalker로 보고, 출처는 감싸거나 엿보기 출처를 끼워 물어본 차례를 남긴다.
 */
@ExtendWith(OutputCaptureExtension.class)
class ConfigProfilesTest {

    private static final String LESSON = "config-profiles";

    /** PgProperties의 생성자가 불릴 때마다 남기는 기록 (누가 불렀는지, 받은 url) */
    static final List<String> CTOR_CALLS = new ArrayList<>();

    /** 레슨의 코드 props. 생성자가 불린 것과 부른 스프링 코드를 기록한다 */
    @ConfigurationProperties("payment.pg")
    @Validated
    public record PgProperties(@NotBlank String url, Duration timeout, String secret) {
        public PgProperties {
            CTOR_CALLS.add("url=" + url + "\n" + springPath(
                    "AbstractAutowireCapableBeanFactory.createBeanInstance", "ConfigurationPropertiesBinder",
                    "Binder", "ValueObjectBinder"));
        }
    }

    /** 레슨의 코드 value를 바르게 적은 모양 */
    static class TimeoutHolder {
        @Value("${payment.pg.timeout}")
        Duration timeout;
    }

    /**
     * 지금 호출 경로에서 고른 스프링 코드만 바깥(먼저 불린 것)부터 차례로 적는다.
     * wanted는 "클래스.메서드"나 "클래스"다
     */
    static String springPath(String... wanted) {
        List<String> frames = StackWalker.getInstance().walk(f -> f
                .map(s -> s.getClassName().replaceAll("^.*\\.", "").replaceAll("\\$.*$", "") + "." + s.getMethodName())
                .collect(Collectors.toList()));
        List<String> found = new ArrayList<>();
        for (int i = frames.size() - 1; i >= 0; i--) {
            for (String w : wanted) {
                if ((frames.get(i).equals(w) || frames.get(i).startsWith(w + ".")) && !found.contains(w)) {
                    found.add(w);
                }
            }
        }
        return String.join("\n→ ", found);
    }

    /** 맨 앞에 두는 엿보기 출처. 값은 없고, payment.pg.timeout을 물으면 물은 길을 남긴다 */
    static class PeekSource extends PropertySource<Object> {
        final List<String> asked = new ArrayList<>();

        PeekSource() {
            super("peek", new Object());
        }

        @Override
        public Object getProperty(String name) {
            if (name.equals("payment.pg.timeout")) {
                asked.add(springPath("AbstractAutowireCapableBeanFactory.populateBean",
                        "AbstractAutowireCapableBeanFactory.createBeanInstance", "AutowiredAnnotationBeanPostProcessor",
                        "PropertySourcesPlaceholderConfigurer", "ConfigurationPropertiesBinder", "Binder.findProperty"));
            }
            return null;
        }
    }

    /** 출처 하나를 감싸서, 물어본 키와 답을 남긴다 */
    static class TracingSource extends PropertySource<PropertySource<?>> {
        final List<String> log;

        TracingSource(PropertySource<?> delegate, List<String> log) {
            super(delegate.getName(), delegate);
            this.log = log;
        }

        @Override
        public Object getProperty(String name) {
            Object v = getSource().getProperty(name);
            log.add(shortName(getName()) + (v == null ? " → 없음" : " → " + v + " (여기서 멈춤)"));
            return v;
        }
    }

    static String shortName(String name) {
        return name.replaceAll("Config resource '.*?\\[(.*?)]' via location .*", "$1").replaceAll("^.*[\\\\/]", "");
    }

    @Configuration(proxyBeanMethods = false)
    @ImportAutoConfiguration({PropertyPlaceholderAutoConfiguration.class, ConfigurationPropertiesAutoConfiguration.class,
            ValidationAutoConfiguration.class})
    @EnableConfigurationProperties(PgProperties.class)
    static class ShopApp {
    }

    /** 코드 props에 timeout의 @NotNull을 더한 것 */
    @ConfigurationProperties("payment.pg")
    @Validated
    public record CheckedPgProperties(@NotBlank String url, @NotNull Duration timeout, String secret) {
    }

    @Configuration(proxyBeanMethods = false)
    @ImportAutoConfiguration({PropertyPlaceholderAutoConfiguration.class, ConfigurationPropertiesAutoConfiguration.class,
            ValidationAutoConfiguration.class})
    @EnableConfigurationProperties(CheckedPgProperties.class)
    static class CheckedShopApp {
    }

    public interface PgClient {
    }

    static class FakePgClient implements PgClient {
    }

    static class RealPgClient implements PgClient {
    }

    @Configuration(proxyBeanMethods = false)
    static class PgClientConfig {
        @Bean
        @Profile("local")
        PgClient fakePgClient() {
            return new FakePgClient();
        }

        @Bean
        @Profile("!local")
        PgClient realPgClient() {
            return new RealPgClient();
        }
    }

    static class TypoValue {
        @Value("${payment.pg.timout:3s}")
        Duration timeout;
    }

    static class MissingValue {
        @Value("${payment.pg.timout}")
        Duration timeout;
    }

    static class RelaxedValue {
        @Value("${mail.retry-count:3}")
        int retry;
    }

    /** @Value만 쓰는 앱 (record 없음). @Value의 결과가 record에 섞이지 않게 한다 */
    @Configuration(proxyBeanMethods = false)
    @ImportAutoConfiguration(PropertyPlaceholderAutoConfiguration.class)
    static class ValueOnlyApp {
    }

    /** 기본값을 붙인 @Value (파일의 키를 틀리게 적었을 때 비교용) */
    static class DefaultTimeoutHolder {
        @Value("${payment.pg.timeout:3s}")
        Duration timeout;
    }

    /** 문제 cp-profile-typo의 메일 발송 빈 */
    public interface MailSender {
    }

    static class SmtpMailSender implements MailSender {
    }

    static class LogMailSender implements MailSender {
    }

    @Configuration(proxyBeanMethods = false)
    static class MailConfig {
        @Bean
        @Profile("prod")
        MailSender smtpMailSender() {
            return new SmtpMailSender();
        }

        @Bean
        @Profile("!prod")
        MailSender logMailSender() {
            return new LogMailSender();
        }
    }

    /** 레슨의 코드 use: PgProperties를 생성자로 받는 서비스 */
    static class PayService {
        final PgProperties props;

        PayService(PgProperties props) {
            this.props = props;
        }
    }

    /** @ConfigurationProperties record를 등록하지 않은 앱 (@EnableConfigurationProperties도 스캔도 없음) */
    @Configuration(proxyBeanMethods = false)
    @ImportAutoConfiguration({PropertyPlaceholderAutoConfiguration.class, ConfigurationPropertiesAutoConfiguration.class})
    static class UnregisteredApp {
    }

    /** 레슨의 코드 enable: @ConfigurationPropertiesScan. scanned 패키지만 스캔한다 */
    @Configuration(proxyBeanMethods = false)
    @ImportAutoConfiguration({PropertyPlaceholderAutoConfiguration.class, ConfigurationPropertiesAutoConfiguration.class})
    @ConfigurationPropertiesScan(basePackageClasses = ScannedPgProperties.class)
    static class ScanApp {
    }

    static class NeedsScanned {
        NeedsScanned(ScannedPgProperties props) {
        }
    }

    static class NeedsPlain {
        NeedsPlain(PlainPgSettings settings) {
        }
    }

    /** 운영체제 환경 변수 자리에 맵을 넣은 Environment */
    static class FakeOsEnvironment extends StandardEnvironment {
        static final Map<String, Object> VARS = new HashMap<>();

        @Override
        protected void customizePropertySources(MutablePropertySources sources) {
            super.customizePropertySources(sources);
            sources.replace(SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME,
                    new SystemEnvironmentPropertySource(SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME, new HashMap<>(VARS)));
        }
    }

    private static ConfigurableApplicationContext run(Map<String, Object> env, List<Class<?>> sources, String... args) {
        return builder(env, sources).run(args);
    }

    private static SpringApplicationBuilder builder(Map<String, Object> env, List<Class<?>> sources) {
        FakeOsEnvironment.VARS.clear();
        FakeOsEnvironment.VARS.putAll(env);
        return new SpringApplicationBuilder(sources.toArray(Class<?>[]::new))
                .environment(new FakeOsEnvironment())
                .web(WebApplicationType.NONE)
                .properties("spring.config.name=s5shop", "spring.main.banner-mode=off", "spring.main.log-startup-info=false");
    }

    /** 앱을 띄워 보고, 뜨지 않으면 가장 안쪽 원인을 한 줄로 돌려준다 */
    private static String startOrFail(Map<String, Object> env, List<Class<?>> sources, String... args) {
        try (var ctx = run(env, sources, args)) {
            return "뜸";
        } catch (RuntimeException e) {
            Throwable t = e;
            while (t.getCause() != null) {
                t = t.getCause();
            }
            String msg = String.valueOf(t.getMessage()).lines().findFirst().orElse("")
                    .replaceAll("lab\\.devlessons\\.configprofiles\\.(scanned\\.)?(ConfigProfilesTest\\$)?", "")
                    .replaceAll("java\\.lang\\.|java\\.time\\.|@org\\.springframework\\.beans\\.factory\\.annotation\\.Value ", "")
                    .replace(" which qualifies as autowire candidate. Dependency annotations: {}", "");
            return "뜨지 않음: " + t.getClass().getSimpleName() + ": " + msg;
        }
    }

    private static String sourceNames(ConfigurableEnvironment env) {
        List<String> names = new ArrayList<>();
        for (PropertySource<?> ps : env.getPropertySources()) {
            String n = ps.getName();
            if (!n.equals("configurationProperties") && !n.startsWith("random") && !n.equals("defaultProperties")
                    && !n.equals("applicationInfo")) {
                names.add(shortName(n));
            }
        }
        return String.join(", ", names);
    }

    private static Path tempConfig(Map<String, String> files) throws Exception {
        Path dir = Files.createTempDirectory("s5cfg");
        for (var f : files.entrySet()) {
            Files.writeString(dir.resolve(f.getKey()), f.getValue());
        }
        return dir;
    }

    private static String fileLocation(Path dir) {
        return "file:" + dir.toAbsolutePath().toString().replace('\\', '/') + "/";
    }

    private static void deleteAll(Path dir) throws Exception {
        try (var files = Files.list(dir)) {
            for (Path p : files.toList()) {
                Files.deleteIfExists(p);
            }
        }
        Files.deleteIfExists(dir);
    }

    @Test
    @DisplayName("설정 파일은 컨테이너를 만들기 전에 ConfigDataEnvironmentPostProcessor가 읽고, record는 2단계에서 만들어진다")
    void environmentIsReadyBeforeContainer() {
        List<String> lines = new ArrayList<>();
        DefaultResourceLoader loader = new DefaultResourceLoader() {
            @Override
            public Resource getResource(String location) {
                Resource r = super.getResource(location);
                String file = location.replace("classpath:/", "");
                // 프로파일을 정한 뒤 기본 파일을 한 번 더 찾기도 해서, 처음 찾은 때만 적는다
                if (location.startsWith("classpath:/s5shop") && location.endsWith(".yml") && r.exists()
                        && lines.stream().noneMatch(l -> l.startsWith("   " + file + " "))) {
                    String path = springPath("ConfigDataEnvironmentPostProcessor.postProcessEnvironment",
                            "ConfigDataEnvironment.processInitial", "ConfigDataEnvironment.processWithProfiles");
                    lines.add("   " + file + " ← "
                            + path.substring(path.lastIndexOf("ConfigDataEnvironment.") + "ConfigDataEnvironment.".length()));
                }
                return r;
            }
        };
        class Early implements ApplicationListener<ApplicationEnvironmentPreparedEvent>, Ordered {
            @Override
            public void onApplicationEvent(ApplicationEnvironmentPreparedEvent e) {
                lines.add("1. 환경 준비: 설정 파일을 읽기 전\n   " + sourceNames(e.getEnvironment()));
                lines.add("2. ConfigDataEnvironmentPostProcessor가 파일을 읽음");
            }

            @Override
            public int getOrder() {
                return Ordered.HIGHEST_PRECEDENCE;
            }
        }
        ApplicationListener<ApplicationEnvironmentPreparedEvent> late = e ->
                lines.add("3. 환경 준비: 설정 파일을 읽은 뒤\n   " + sourceNames(e.getEnvironment()));
        CTOR_CALLS.clear();
        SpringApplicationBuilder b = builder(Map.of(), List.of(ShopApp.class)).resourceLoader(loader)
                .listeners(new Early(), late)
                .initializers(ctx -> {
                    lines.add("4. 컨테이너를 만듦");
                    ctx.addBeanFactoryPostProcessor((BeanFactoryPostProcessor) bf ->
                            lines.add("5. 빈 정의를 다 모음 (1단계 끝)\n   PgProperties 객체: " + CTOR_CALLS.size() + "개"));
                });
        try (var ctx = b.run("--spring.profiles.active=local")) {
            assertThat(CTOR_CALLS).hasSize(1);
            lines.add("6. PgProperties 생성자 (2단계)\n   " + CTOR_CALLS.get(0).lines().findFirst().orElse(""));
        }
        String out = String.join("\n", lines);
        assertThat(out.indexOf("s5shop.yml ← processInitial")).isPositive();
        assertThat(out.indexOf("s5shop-local.yml ← processWithProfiles")).isPositive();
        assertThat(lines.get(0)).doesNotContain("s5shop");
        assertThat(out).contains("PgProperties 객체: 0개");
        CiOutput.record(LESSON, "timeline", out);
    }

    @Test
    @DisplayName("Environment는 출처를 위에서부터 물어 처음 나온 값에서 멈춘다")
    void lookupStopsAtFirstHit() {
        try (var ctx = run(Map.of("PAYMENT_PG_URL", "https://env.example.com"), List.of(ShopApp.class),
                "--spring.profiles.active=local", "--payment.pg.url=https://arg.example.com")) {
            ConfigurableEnvironment env = ctx.getEnvironment();
            MutablePropertySources sources = env.getPropertySources();
            List<String> log = new ArrayList<>();
            for (PropertySource<?> ps : sources.stream().toList()) {
                if (!ps.getName().equals("configurationProperties")) {
                    sources.replace(ps.getName(), new TracingSource(ps, log));
                }
            }
            List<String> lines = new ArrayList<>();
            for (String key : List.of("payment.pg.url", "payment.pg.timeout")) {
                log.clear();
                env.getProperty(key);
                lines.add((lines.isEmpty() ? "" : "\n") + "getProperty(\"" + key + "\")");
                log.stream().filter(l -> !l.startsWith("random")).distinct().forEach(l -> lines.add("  " + l));
            }
            String out = String.join("\n", lines);
            assertThat(out).contains("commandLineArgs → https://arg.example.com (여기서 멈춤)");
            assertThat(out.split("\n\n")[0]).doesNotContain("systemEnvironment").doesNotContain("s5shop");
            assertThat(out.split("\n\n")[1]).contains("systemEnvironment → 없음", "s5shop-local.yml → 없음",
                    "s5shop.yml → 2s (여기서 멈춤)").doesNotContain("defaultProperties");
            CiOutput.record(LESSON, "lookup", out);
        }
    }

    @Test
    @DisplayName("jar 밖의 application.yml은 jar 안의 프로파일 파일을 이긴다")
    void outsideJarFileBeatsProfileFileInJar() throws Exception {
        Path outside = tempConfig(Map.of("s5shop.yml", "payment:\n  pg:\n    url: https://outside.example.com\n"));
        // 기본 위치(classpath, 그다음 file:./)와 같은 차례로, jar 밖 자리에 임시 폴더를 둔다
        String location = "--spring.config.location=optional:classpath:/,optional:" + fileLocation(outside);
        try (var ctx = run(Map.of(), List.of(ShopApp.class), "--spring.profiles.active=local", location)) {
            assertThat(url(ctx)).isEqualTo("https://outside.example.com");
            CiOutput.record(LESSON, "outside-jar", "jar 안 s5shop.yml → https://pg.example.com\n"
                    + "jar 안 s5shop-local.yml → http://localhost:9000\n"
                    + "jar 밖 s5shop.yml → https://outside.example.com\n"
                    + "\nlocal을 켜고 띄우면 → " + url(ctx)
                    + "\n출처 목록: " + sourceNames(ctx.getEnvironment()).replace("s5shop.yml, s5shop-local.yml, s5shop.yml",
                            "s5shop.yml(jar 밖), s5shop-local.yml, s5shop.yml(jar 안)"));
        } finally {
            deleteAll(outside);
        }
    }

    @Test
    @DisplayName("켤 프로파일은 기본 파일까지 읽고 정한다. 프로파일 파일 안의 spring.profiles.active는 에러다")
    void profilesAreDecidedBeforeProfileFiles() throws Exception {
        List<String> lines = new ArrayList<>();
        Path ok = tempConfig(Map.of(
                "s5shop.yml", "spring.profiles.active: local\npayment.pg.url: https://pg.example.com\n",
                "s5shop-local.yml", "payment.pg.url: http://localhost:9000\n"));
        try (var ctx = run(Map.of(), List.of(ShopApp.class), "--spring.config.location=" + fileLocation(ok))) {
            assertThat(url(ctx)).isEqualTo("http://localhost:9000");
            lines.add("s5shop.yml에 spring.profiles.active: local\n→ 뜸, url=" + url(ctx));
        } finally {
            deleteAll(ok);
        }
        Path bad = tempConfig(Map.of(
                "s5shop.yml", "payment.pg.url: https://pg.example.com\n",
                "s5shop-local.yml", "spring.profiles.active: debug\n"));
        try {
            String why = startOrFail(Map.of(), List.of(ShopApp.class), "--spring.profiles.active=local",
                    "--spring.config.location=" + fileLocation(bad));
            assertThat(why).contains("InvalidConfigDataPropertyException", "is invalid in a profile specific resource");
            lines.add("\ns5shop-local.yml에 spring.profiles.active: debug\n→ "
                    + why.replaceAll("'file \\[.*?([^\\\\/]+)]'", "'$1'").replaceAll(" \\[origin: .*$", ""));
        } finally {
            deleteAll(bad);
        }
        CiOutput.record(LESSON, "profile-phases", String.join("\n", lines));
    }

    @Test
    @DisplayName("@Profile은 조건(ProfileCondition)이라, 꺼진 프로파일의 빈은 빈 정의부터 올라가지 않는다")
    void profileIsDecidedOnBeanDefinitions() {
        Class<?>[] conditions = Profile.class.getAnnotation(Conditional.class).value();
        List<String> lines = new ArrayList<>();
        lines.add("@Profile에 붙은 것: @Conditional(" + conditions[0].getSimpleName() + ")");
        for (String profile : List.of("", "local")) {
            SpringApplicationBuilder b = builder(Map.of(), List.of(ShopApp.class, PgClientConfig.class))
                    .initializers(ctx -> ctx.addBeanFactoryPostProcessor((BeanFactoryPostProcessor) bf -> lines.add(
                            (profile.isEmpty() ? "프로파일 없음" : profile) + ", 1단계 끝의 빈 정의\n"
                                    + "   fakePgClient: " + (bf.containsBeanDefinition("fakePgClient") ? "있음" : "없음")
                                    + ", realPgClient: " + (bf.containsBeanDefinition("realPgClient") ? "있음" : "없음"))));
            String[] args = profile.isEmpty() ? new String[0] : new String[] {"--spring.profiles.active=" + profile};
            try (var ctx = b.run(args)) {
                assertThat(ctx.containsBeanDefinition("fakePgClient")).isEqualTo(!profile.isEmpty());
                assertThat(ctx.containsBeanDefinition("realPgClient")).isEqualTo(profile.isEmpty());
            }
        }
        assertThat(conditions[0].getSimpleName()).isEqualTo("ProfileCondition");
        CiOutput.record(LESSON, "profile-condition", String.join("\n", lines));
    }

    @Test
    @DisplayName("프로파일 이름을 틀리게 적어도 앱은 뜬다. 시작 로그에 켜진 프로파일이 나오고 @Profile(\"!prod\") 빈이 들어간다")
    void profileNameTypoStartsSilently(CapturedOutput output) {
        try (var ctx = run(Map.of("SPRING_PROFILES_ACTIVE", "prd"), List.of(ShopApp.class, MailConfig.class),
                "--spring.main.log-startup-info=true")) {
            String logLine = output.getAll().lines().filter(l -> l.contains("profile is active")).findFirst().orElse("");
            assertThat(logLine).contains("The following 1 profile is active: \"prd\"");
            assertThat(ctx.getBean(MailSender.class)).isInstanceOf(LogMailSender.class);
            assertThat(ctx.containsBeanDefinition("smtpMailSender")).isFalse();
            CiOutput.record(LESSON, "profile-typo", "환경 변수 SPRING_PROFILES_ACTIVE=prd (prod의 오타)\n→ 앱은 뜸\n"
                    + "→ 시작 로그: " + logLine.replaceAll("^.*: (The following)", "$1") + "\n"
                    + "→ MailSender 빈: " + ctx.getBean(MailSender.class).getClass().getSimpleName() + "\n"
                    + "→ payment.pg.url=" + url(ctx) + " (기본 파일)");
        }
    }

    @Test
    @DisplayName("@Value는 AutowiredAnnotationBeanPostProcessor가, record는 ConfigurationPropertiesBinder가 값을 넣는다. 검증은 생성자 뒤다")
    void whoPutsTheValue() {
        PeekSource peek = new PeekSource();
        CTOR_CALLS.clear();
        List<String> lines = new ArrayList<>();
        SpringApplicationBuilder b = builder(Map.of(), List.of(ShopApp.class, TimeoutHolder.class))
                .listeners((ApplicationListener<ApplicationEnvironmentPreparedEvent>) e ->
                        e.getEnvironment().getPropertySources().addFirst(peek));
        try (var ctx = b.run()) {
            assertThat(ctx.getBean(TimeoutHolder.class).timeout).isEqualTo(Duration.ofSeconds(2));
            String valuePath = peek.asked.stream().filter(p -> p.contains("AutowiredAnnotationBeanPostProcessor"))
                    .findFirst().orElseThrow();
            assertThat(valuePath).contains("populateBean", "PropertySourcesPlaceholderConfigurer");
            assertThat(CTOR_CALLS.get(0)).contains("createBeanInstance", "ConfigurationPropertiesBinder", "ValueObjectBinder");
            lines.add("@Value(\"${payment.pg.timeout}\") 필드에 넣은 길\n" + valuePath);
            lines.add("\n@ConfigurationProperties record를 만든 길\n"
                    + CTOR_CALLS.get(0).lines().skip(1).collect(Collectors.joining("\n")) + "\n→ PgProperties 생성자");
        }
        CTOR_CALLS.clear();
        assertThatThrownBy(() -> run(Map.of(), List.of(ShopApp.class), "--payment.pg.url="))
                .satisfies(e -> {
                    assertThat(CTOR_CALLS).hasSize(1);
                    Throwable t = e;
                    while (!(t instanceof org.springframework.boot.context.properties.bind.validation.BindValidationException)) {
                        t = t.getCause();
                    }
                    var err = ((org.springframework.boot.context.properties.bind.validation.BindValidationException) t)
                            .getValidationErrors().getAllErrors().get(0);
                    lines.add("\npayment.pg.url= (빈 값)으로 띄우면\n→ PgProperties 생성자: 불림 (url=\"\")\n→ 그 뒤 검증에 걸림: "
                            + bindFailure(e) + "\n→ 값이 온 곳: " + org.springframework.boot.origin.Origin.from(err));
                });
        CiOutput.record(LESSON, "binding-path", String.join("\n", lines));
    }

    @Test
    @DisplayName("Duration에 단위 없이 숫자만 적으면 밀리초다")
    void durationWithoutUnitIsMillis() {
        List<String> lines = new ArrayList<>();
        for (String v : List.of("30", "30s")) {
            try (var ctx = run(Map.of(), List.of(ShopApp.class, TimeoutHolder.class), "--payment.pg.timeout=" + v)) {
                Duration record = ctx.getBean(PgProperties.class).timeout();
                Duration value = ctx.getBean(TimeoutHolder.class).timeout;
                assertThat(record).isEqualTo(value);
                lines.add("payment.pg.timeout=" + v + " → " + record + " (" + record.toMillis() + "밀리초)");
            }
        }
        assertThat(lines.get(0)).contains("PT0.03S");
        CiOutput.record(LESSON, "no-unit", String.join("\n", lines));
    }

    /** 받는 쪽 넷: @Value 둘(기본값 있음, 없음)과 record 둘(검증 없음, @NotNull) */
    private static String receive(String who, String... args) {
        List<Class<?>> app = switch (who) {
            case "value-default" -> List.of(ValueOnlyApp.class, DefaultTimeoutHolder.class);
            case "value" -> List.of(ValueOnlyApp.class, TimeoutHolder.class);
            case "record" -> List.of(ShopApp.class);
            default -> List.of(CheckedShopApp.class);
        };
        try (var ctx = run(Map.of(), app, args)) {
            Duration t = switch (who) {
                case "value-default" -> ctx.getBean(DefaultTimeoutHolder.class).timeout;
                case "value" -> ctx.getBean(TimeoutHolder.class).timeout;
                case "record" -> ctx.getBean(PgProperties.class).timeout();
                default -> ctx.getBean(CheckedPgProperties.class).timeout();
            };
            return "뜸, timeout=" + t;
        } catch (RuntimeException e) {
            Throwable t = e;
            while (t.getCause() != null) {
                t = t.getCause();
            }
            return "뜨지 않음 (" + t.getClass().getSimpleName() + ")";
        }
    }

    @Test
    @DisplayName("같은 실수를 @Value와 @ConfigurationProperties record에 넣으면")
    void valueVersusProperties() throws Exception {
        Path typo = tempConfig(Map.of("s5shop.yml", "payment:\n  pg:\n    url: https://pg.example.com\n    timout: 2s\n"));
        Map<String, String[]> mistakes = new java.util.LinkedHashMap<>();
        mistakes.put("파일에 timout: 2s로 틀리게 적음", new String[] {"--spring.config.location=" + fileLocation(typo)});
        mistakes.put("timeout: 2초", new String[] {"--payment.pg.timeout=2초"});
        mistakes.put("timeout: 30 (단위 없음)", new String[] {"--payment.pg.timeout=30"});
        Map<String, String> labels = new java.util.LinkedHashMap<>();
        labels.put("value-default", "@Value(\"${payment.pg.timeout:3s}\")");
        labels.put("value", "@Value(\"${payment.pg.timeout}\")");
        labels.put("record", "record, timeout에 검증 없음");
        labels.put("checked", "record, @NotNull Duration timeout");
        List<String> lines = new ArrayList<>();
        Map<String, String> results = new HashMap<>();
        try {
            for (var m : mistakes.entrySet()) {
                lines.add((lines.isEmpty() ? "" : "\n") + "[" + m.getKey() + "]");
                for (var l : labels.entrySet()) {
                    String r = receive(l.getKey(), m.getValue());
                    results.put(m.getKey() + "/" + l.getKey(), r);
                    lines.add(l.getValue() + "\n→ " + r);
                }
            }
        } finally {
            deleteAll(typo);
        }
        assertThat(results.get("파일에 timout: 2s로 틀리게 적음/value-default")).isEqualTo("뜸, timeout=PT3S");
        assertThat(results.get("파일에 timout: 2s로 틀리게 적음/value")).contains("PlaceholderResolutionException");
        assertThat(results.get("파일에 timout: 2s로 틀리게 적음/record")).isEqualTo("뜸, timeout=null");
        assertThat(results.get("파일에 timout: 2s로 틀리게 적음/checked")).startsWith("뜨지 않음");
        for (String who : labels.keySet()) {
            assertThat(results.get("timeout: 2초/" + who)).startsWith("뜨지 않음");
            assertThat(results.get("timeout: 30 (단위 없음)/" + who)).isEqualTo("뜸, timeout=PT0.03S");
        }
        CiOutput.record(LESSON, "value-vs-props", String.join("\n", lines));
    }

    @Test
    @DisplayName("@ConfigurationProperties record는 등록해야 빈이 된다. @ConfigurationPropertiesScan은 붙은 record만 찾는다")
    void propertiesMustBeRegistered() {
        List<String> lines = new ArrayList<>();
        String none = startOrFail(Map.of(), List.of(UnregisteredApp.class, PayService.class));
        assertThat(none).contains("No qualifying bean of type 'PgProperties'");
        lines.add("등록하지 않음 (스캔도 @EnableConfigurationProperties도 없음)\n→ " + none);
        try (var ctx = run(Map.of(), List.of(ScanApp.class, NeedsScanned.class))) {
            String name = ctx.getBeanNamesForType(ScannedPgProperties.class)[0];
            assertThat(name).isEqualTo("payment.pg-lab.devlessons.configprofiles.scanned.ScannedPgProperties");
            lines.add("\n@ConfigurationPropertiesScan\n→ 뜸, 빈 이름: " + name + "\n→ " + ctx.getBean(ScannedPgProperties.class));
        }
        String plain = startOrFail(Map.of(), List.of(ScanApp.class, NeedsPlain.class));
        assertThat(plain).contains("No qualifying bean of type 'PlainPgSettings'");
        lines.add("\n@ConfigurationProperties를 빠뜨린 record를 스캔\n→ " + plain);
        CiOutput.record(LESSON, "register", String.join("\n", lines));
    }

    private static String url(ConfigurableApplicationContext ctx) {
        return ctx.getBean(PgProperties.class).url();
    }

    @Test
    @DisplayName("같은 키는 실행 인자, 환경 변수, 프로파일 파일, 기본 파일 순으로 이긴다")
    void precedence() {
        Map<String, Object> env = Map.of("PAYMENT_PG_URL", "https://env.example.com");
        List<Class<?>> app = List.of(ShopApp.class);
        List<String> lines = new ArrayList<>();
        try (var ctx = run(env, app, "--spring.profiles.active=local", "--payment.pg.url=https://arg.example.com")) {
            assertThat(url(ctx)).isEqualTo("https://arg.example.com");
            lines.add("네 곳 모두 → " + url(ctx));
        }
        try (var ctx = run(env, app, "--spring.profiles.active=local")) {
            assertThat(url(ctx)).isEqualTo("https://env.example.com");
            lines.add("실행 인자를 빼면 → " + url(ctx));
        }
        try (var ctx = run(Map.of(), app, "--spring.profiles.active=local")) {
            assertThat(url(ctx)).isEqualTo("http://localhost:9000");
            lines.add("환경 변수도 빼면 → " + url(ctx));
        }
        try (var ctx = run(Map.of(), app)) {
            assertThat(url(ctx)).isEqualTo("https://pg.example.com");
            lines.add("프로파일도 끄면 → " + url(ctx));
        }
        CiOutput.record(LESSON, "precedence", String.join("\n", lines));
    }

    @Test
    @DisplayName("이기는 곳에 없는 키는 아래쪽 값이 남는다. 환경 변수 PAYMENT_PG_URL은 payment.pg.url로 읽힌다")
    void perKeyAndRelaxedEnv() {
        try (var ctx = run(Map.of("PAYMENT_PG_TIMEOUT", "5s"), List.of(ShopApp.class), "--payment.pg.url=https://arg.example.com")) {
            PgProperties p = ctx.getBean(PgProperties.class);

            assertThat(p.url()).isEqualTo("https://arg.example.com");
            assertThat(p.timeout()).isEqualTo(Duration.ofSeconds(5));
            assertThat(p.secret()).isEqualTo("none");
            CiOutput.record(LESSON, "per-key", "실행 인자: --payment.pg.url=https://arg.example.com\n환경 변수: PAYMENT_PG_TIMEOUT=5s\n"
                    + "→ url=" + p.url() + "\n→ timeout=" + p.timeout() + " (환경 변수)\n→ secret=" + p.secret() + " (파일의 기본값)");
        }
    }

    @Test
    @DisplayName("Environment의 출처 목록은 실행 인자, 시스템 속성, 환경 변수, 설정 파일 순이다")
    void propertySourceOrder() {
        try (var ctx = run(Map.of(), List.of(ShopApp.class), "--spring.profiles.active=local", "--x=1")) {
            List<String> names = new ArrayList<>();
            for (PropertySource<?> ps : ((ConfigurableEnvironment) ctx.getEnvironment()).getPropertySources()) {
                names.add(ps.getName());
            }
            int args = names.indexOf("commandLineArgs");
            int sys = names.indexOf("systemProperties");
            int envIdx = names.indexOf("systemEnvironment");
            int profileFile = indexContaining(names, "s5shop-local.yml");
            int baseFile = indexContaining(names, "s5shop.yml");

            assertThat(args).isLessThan(sys);
            assertThat(sys).isLessThan(envIdx);
            assertThat(envIdx).isLessThan(profileFile);
            assertThat(profileFile).isLessThan(baseFile);
            List<String> shown = names.stream()
                    .filter(n -> !n.equals("configurationProperties") && !n.startsWith("random") && !n.equals("defaultProperties")
                            && !n.equals("servletConfigInitParams") && !n.equals("servletContextInitParams"))
                    .map(n -> n.replaceAll("Config resource 'class path resource \\[(.*)]' via location 'optional:classpath:/'", "$1"))
                    .toList();
            CiOutput.record(LESSON, "sources", String.join("\n", shown));
        }
    }

    private static int indexContaining(List<String> names, String part) {
        for (int i = 0; i < names.size(); i++) {
            if (names.get(i).contains(part)) {
                return i;
            }
        }
        return -1;
    }

    @Test
    @DisplayName("@Profile(\"local\") 빈은 local일 때만, @Profile(\"!local\") 빈은 그 밖일 때 만들어진다")
    void profileBeans() {
        try (var local = run(Map.of(), List.of(ShopApp.class, PgClientConfig.class), "--spring.profiles.active=local");
                var none = run(Map.of(), List.of(ShopApp.class, PgClientConfig.class))) {
            assertThat(local.getBean(PgClient.class)).isInstanceOf(FakePgClient.class);
            assertThat(none.getBean(PgClient.class)).isInstanceOf(RealPgClient.class);
            CiOutput.record(LESSON, "profile-bean", "spring.profiles.active=local → " + local.getBean(PgClient.class).getClass().getSimpleName()
                    + "\n프로파일 없음 → " + none.getBean(PgClient.class).getClass().getSimpleName());
        }
    }

    @Test
    @DisplayName("@ConfigurationProperties record는 2s를 Duration으로 받고, 바꿀 수 없는 값이나 @NotBlank 위반이면 뜨지 않는다")
    void configurationPropertiesFailFast() {
        try (var ctx = run(Map.of(), List.of(ShopApp.class))) {
            assertThat(ctx.getBean(PgProperties.class).timeout()).isEqualTo(Duration.ofSeconds(2));
        }
        List<String> lines = new ArrayList<>();
        assertThatThrownBy(() -> run(Map.of(), List.of(ShopApp.class), "--payment.pg.timeout=2초"))
                .satisfies(e -> lines.add("payment.pg.timeout=2초 → " + reason(e)));
        assertThatThrownBy(() -> run(Map.of(), List.of(ShopApp.class), "--payment.pg.url="))
                .satisfies(e -> lines.add("payment.pg.url= (빈 값) → " + reason(e)));
        assertThat(lines.get(0)).contains("Duration");
        assertThat(lines.get(1)).contains("url");
        CiOutput.record(LESSON, "fail-fast", String.join("\n", lines));
    }

    private static String reason(Throwable e) {
        StringBuilder sb = new StringBuilder();
        Throwable t = e;
        String last = "";
        while (t != null) {
            last = t.getClass().getSimpleName() + ": " + String.valueOf(t.getMessage()).lines().findFirst().orElse("");
            if (t.getMessage() != null && (t.getMessage().contains("Failed to convert") || t.getMessage().contains("must not be blank")
                    || t.getMessage().contains("비어 있을 수 없습니다"))) {
                sb.append(last);
                break;
            }
            t = t.getCause();
        }
        return sb.length() > 0 ? sb.toString() : last;
    }

    @Test
    @DisplayName("파일에서 timeout을 timout으로 틀리게 적으면 앱은 뜨고 timeout은 null이다. @NotNull을 붙이면 뜨지 않는다")
    void fileKeyTypo() throws Exception {
        Path dir = Files.createTempDirectory("s5typo");
        Path file = dir.resolve("typo.yml");
        String yml = "payment:\n  pg:\n    url: https://pg.example.com\n    timout: 2s\n";
        Files.writeString(file, yml);
        String location = "--spring.config.location=file:" + file.toAbsolutePath().toString().replace('\\', '/');
        List<String> lines = new ArrayList<>();
        lines.add("파일 (이 파일만 읽게 함):\n" + yml.stripTrailing());
        try (var ctx = run(Map.of(), List.of(ShopApp.class), location)) {
            PgProperties p = ctx.getBean(PgProperties.class);

            assertThat(p.url()).isEqualTo("https://pg.example.com");
            assertThat(p.timeout()).isNull();
            lines.add("\n@ConfigurationProperties record (timeout에 검증 없음) → 뜸\n→ url=" + p.url() + "\n→ timeout=" + p.timeout());
        }
        assertThatThrownBy(() -> run(Map.of(), List.of(CheckedShopApp.class), location))
                .satisfies(e -> {
                    String why = bindFailure(e);
                    assertThat(why).contains("timeout");
                    lines.add("\ntimeout에 @NotNull을 붙이면 → 뜨지 않음\n→ " + why);
                });
        Files.deleteIfExists(file);
        Files.deleteIfExists(dir);
        CiOutput.record(LESSON, "file-typo", String.join("\n", lines));
    }

    /** 바인딩 검증 실패의 원인 중 필드 오류가 적힌 줄을 찾는다 */
    private static String bindFailure(Throwable e) {
        Throwable t = e;
        while (t != null) {
            if (t instanceof org.springframework.boot.context.properties.bind.validation.BindValidationException bve) {
                return bve.getValidationErrors().getAllErrors().stream()
                        .map(err -> (err instanceof org.springframework.validation.FieldError f ? f.getField() + ": " : "")
                                + err.getDefaultMessage())
                        .sorted().reduce((a, b) -> a + ", " + b).orElse("");
            }
            t = t.getCause();
        }
        return String.valueOf(e.getMessage()).lines().findFirst().orElse("");
    }

    @Test
    @DisplayName("@Value 키 이름이 틀리면 기본값이 있으면 조용히 기본값이, 없으면 Could not resolve placeholder로 뜨지 않는다")
    void valueTypo() {
        try (var ctx = run(Map.of(), List.of(ShopApp.class, TypoValue.class))) {
            assertThat(ctx.getBean(TypoValue.class).timeout).isEqualTo(Duration.ofSeconds(3));
        }
        assertThatThrownBy(() -> run(Map.of(), List.of(ShopApp.class, MissingValue.class)))
                .satisfies(e -> {
                    Throwable t = e;
                    while (t.getCause() != null) {
                        t = t.getCause();
                    }
                    assertThat(t.getMessage()).contains("Could not resolve placeholder 'payment.pg.timout'");
                    CiOutput.record(LESSON, "value-typo", "@Value(\"${payment.pg.timout:3s}\") → 3초 (파일의 2초가 아니라 기본값)\n"
                            + "@Value(\"${payment.pg.timout}\") → " + t.getClass().getSimpleName() + ": "
                            + t.getMessage().lines().findFirst().orElse(""));
                });
    }

    @Test
    @DisplayName("@Value(\"${mail.retry-count:3}\")는 파일의 mail.retryCount: 5를 읽는다")
    void valueRelaxedBinding() {
        try (var ctx = run(Map.of(), List.of(ShopApp.class, RelaxedValue.class))) {
            int retry = ctx.getBean(RelaxedValue.class).retry;

            assertThat(retry).isEqualTo(5);
            CiOutput.record(LESSON, "value-relaxed", "파일: mail.retryCount: 5\n@Value(\"${mail.retry-count:3}\") → " + retry);
        }
    }
}
