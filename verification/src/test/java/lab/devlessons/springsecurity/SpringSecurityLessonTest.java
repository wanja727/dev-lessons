package lab.devlessons.springsecurity;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.CookieManager;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import lab.devlessons.support.CiOutput;
import lab.devlessons.support.MiniWeb;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.context.PropertyPlaceholderAutoConfiguration;
import org.springframework.boot.autoconfigure.security.SecurityProperties;
import org.springframework.boot.web.servlet.DelegatingFilterProxyRegistrationBean;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.FilterChainProxy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.access.AccessDeniedHandlerImpl;
import org.springframework.security.web.access.ExceptionTranslationFilter;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.authentication.www.BasicAuthenticationEntryPoint;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.filter.DelegatingFilterProxy;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * 레슨 "인증과 인가"(S12)의 주장을 작은 웹 앱(MiniWeb)에 스프링 시큐리티를 직접 켜서 확인한다.
 * 저장소의 application.yml은 시큐리티 자동 설정을 끄므로, 여기서는 @EnableWebSecurity로 체인을 만든다.
 * 톰캣에 시큐리티 필터를 등록하는 모양을 볼 때는 스프링 부트의 SecurityFilterAutoConfiguration이 하는 등록을
 * 그대로 옮긴 BootLikeRegistration을 함께 넣는다.
 */
class SpringSecurityLessonTest {

    private static final String LESSON = "spring-security";
    static final AtomicInteger ORDERS_CALLS = new AtomicInteger();
    static final AtomicInteger ADVICE_CALLS = new AtomicInteger();
    /** 401과 403을 쓴 객체와 그것을 부른 필터 */
    static final List<String> HANDLED = new CopyOnWriteArrayList<>();
    /** ExceptionTranslationFilter 바로 안쪽에서 본, 뒤에서 올라온 예외 */
    static final List<String> THROWN = new CopyOnWriteArrayList<>();
    /** UserDetailsService와 PasswordEncoder를 부른 길 */
    static final List<String> AUTH_LOG = new CopyOnWriteArrayList<>();
    /** 시큐리티 필터 바깥에서 본 SecurityContextHolder */
    static final List<String> OUTER = new CopyOnWriteArrayList<>();

    @RestController
    static class ShopController {
        @GetMapping("/products")
        String products() {
            return "상품 목록";
        }

        @GetMapping("/orders")
        String orders(@AuthenticationPrincipal UserDetails user) {
            ORDERS_CALLS.incrementAndGet();
            String fromHolder = SecurityContextHolder.getContext().getAuthentication().getName();
            return user.getUsername() + "의 주문 (SecurityContextHolder: " + fromHolder + ")";
        }

        @PostMapping("/orders")
        String create() {
            return "주문 생성";
        }

        @GetMapping("/admin/stats")
        String stats() {
            return "관리자 통계";
        }

        @GetMapping("/orders/async")
        String async() throws InterruptedException {
            AtomicReference<String> seen = new AtomicReference<>();
            Thread t = new Thread(() -> seen.set(String.valueOf(SecurityContextHolder.getContext().getAuthentication())));
            t.start();
            t.join();
            return "요청 스레드: " + SecurityContextHolder.getContext().getAuthentication().getName() + ", 새 스레드: " + seen.get();
        }

        /** SecurityContextHolder에 든 Authentication의 내용 */
        @GetMapping("/me")
        String me() {
            Authentication a = SecurityContextHolder.getContext().getAuthentication();
            return a.getClass().getSimpleName() + "\n  이름 " + a.getName() + ", 권한 " + a.getAuthorities()
                    + ", 비밀번호 " + a.getCredentials();
        }

        /** 톰캣부터 이 메서드까지 온 길 */
        @GetMapping("/path")
        String path() {
            return pathFromTomcat();
        }
    }

    /** 메서드 보안(@PreAuthorize)이 걸린 서비스와 그것을 부르는 컨트롤러 */
    static class ReportService {
        @PreAuthorize("hasRole('ADMIN')")
        public String monthly() {
            return "월간 매출";
        }
    }

    @RestController
    static class ReportController {
        private final ReportService reports;

        ReportController(ReportService reports) {
            this.reports = reports;
        }

        @GetMapping("/reports")
        String reports() {
            return reports.monthly();
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableMethodSecurity
    static class MethodSecurity {
    }

    /** 모든 예외를 500으로 바꾸는 그물만 든 어드바이스 (예외 처리와 검증 레슨의 그물) */
    @RestControllerAdvice
    static class CatchAllAdvice {
        @ExceptionHandler(Exception.class)
        ResponseEntity<String> all(Exception e) {
            ADVICE_CALLS.incrementAndGet();
            return ResponseEntity.status(500).body("서버 오류: " + e.getClass().getSimpleName());
        }
    }

    /** 그물 앞에 AccessDeniedException 핸들러를 더한 어드바이스 */
    @RestControllerAdvice
    static class DeniedAwareAdvice {
        @ExceptionHandler(AccessDeniedException.class)
        ResponseEntity<String> denied(AccessDeniedException e) {
            ADVICE_CALLS.incrementAndGet();
            return ResponseEntity.status(403).body("권한이 없어요");
        }

        @ExceptionHandler(Exception.class)
        ResponseEntity<String> all(Exception e) {
            ADVICE_CALLS.incrementAndGet();
            return ResponseEntity.status(500).body("서버 오류: " + e.getClass().getSimpleName());
        }
    }

    /**
     * 시큐리티 필터는 톰캣을 띄울 때 만들어져 요청 매핑을 일찍 읽는다. 그때 @RequestMapping의 ${...}를 풀 수 있게
     * 자리 표시자 설정을 켠다(보통 앱에서는 @SpringBootApplication이 켠다)
     */
    @Configuration(proxyBeanMethods = false)
    @ImportAutoConfiguration(PropertyPlaceholderAutoConfiguration.class)
    static class Users {
        @Bean
        PasswordEncoder passwordEncoder() {
            return PasswordEncoderFactories.createDelegatingPasswordEncoder();
        }

        @Bean
        InMemoryUserDetailsManager users(PasswordEncoder encoder) {
            return new InMemoryUserDetailsManager(
                    User.withUsername("kim").password(encoder.encode("kim-pw")).roles("USER").build(),
                    User.withUsername("admin").password(encoder.encode("admin-pw")).roles("ADMIN").build());
        }
    }

    /** 흔한 실수: 권한 이름을 ROLE_ 없이 "ADMIN"으로 저장했다 */
    @Configuration(proxyBeanMethods = false)
    @ImportAutoConfiguration(PropertyPlaceholderAutoConfiguration.class)
    static class PrefixlessUsers {
        @Bean
        PasswordEncoder passwordEncoder() {
            return PasswordEncoderFactories.createDelegatingPasswordEncoder();
        }

        @Bean
        InMemoryUserDetailsManager users(PasswordEncoder encoder) {
            return new InMemoryUserDetailsManager(
                    User.withUsername("admin").password(encoder.encode("admin-pw")).authorities("ADMIN").build());
        }
    }

    /** 흔한 실수: 비밀번호를 해시하지 않고 그대로 저장했다(앞에 {id}가 없다) */
    @Configuration(proxyBeanMethods = false)
    @ImportAutoConfiguration(PropertyPlaceholderAutoConfiguration.class)
    static class NoIdUsers {
        @Bean
        PasswordEncoder passwordEncoder() {
            return PasswordEncoderFactories.createDelegatingPasswordEncoder();
        }

        @Bean
        InMemoryUserDetailsManager users() {
            return new InMemoryUserDetailsManager(User.withUsername("kim").password("kim-pw").roles("USER").build());
        }
    }

    /** UserDetailsService와 PasswordEncoder.matches를 부른 길을 남긴다. 회원은 Users와 같다 */
    @Configuration(proxyBeanMethods = false)
    @ImportAutoConfiguration(PropertyPlaceholderAutoConfiguration.class)
    static class RecordingUsers {
        @Bean
        PasswordEncoder passwordEncoder() {
            PasswordEncoder real = PasswordEncoderFactories.createDelegatingPasswordEncoder();
            return new PasswordEncoder() {
                @Override
                public String encode(CharSequence raw) {
                    return real.encode(raw);
                }

                @Override
                public boolean matches(CharSequence raw, String encoded) {
                    AUTH_LOG.add("matches(보낸 비밀번호, 저장된 해시)를 부른 곳\n" + callersUpToFilter());
                    return real.matches(raw, encoded);
                }
            };
        }

        @Bean
        UserDetailsService users(PasswordEncoder encoder) {
            InMemoryUserDetailsManager store = new InMemoryUserDetailsManager(
                    User.withUsername("kim").password(encoder.encode("kim-pw")).roles("USER").build(),
                    User.withUsername("admin").password(encoder.encode("admin-pw")).roles("ADMIN").build());
            return username -> {
                AUTH_LOG.add("loadUserByUsername(\"" + username + "\")을 부른 곳\n" + callersUpToFilter());
                return store.loadUserByUsername(username);
            };
        }
    }

    /** 스프링 부트의 SecurityFilterAutoConfiguration이 하는 등록과 같다: 이름 springSecurityFilterChain의 DelegatingFilterProxy */
    @Configuration(proxyBeanMethods = false)
    static class BootLikeRegistration {
        @Bean
        DelegatingFilterProxyRegistrationBean securityFilterChainRegistration() {
            SecurityProperties props = new SecurityProperties();
            DelegatingFilterProxyRegistrationBean registration = new DelegatingFilterProxyRegistrationBean("springSecurityFilterChain");
            registration.setOrder(props.getFilter().getOrder());
            registration.setDispatcherTypes(props.getFilter().getDispatcherTypes().stream()
                    .map(t -> jakarta.servlet.DispatcherType.valueOf(t.name()))
                    .collect(Collectors.toCollection(() -> EnumSet.noneOf(jakarta.servlet.DispatcherType.class))));
            return registration;
        }
    }

    /** 바깥 필터의 기록이 size개가 될 때까지 5초까지 기다린다. 모자라면 그대로 두어 뒤의 단언이 실패를 보여 준다 */
    private static void awaitOuterSize(int size) {
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (OUTER.size() < size && System.nanoTime() < deadline) {
            try {
                Thread.sleep(10);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    /** 시큐리티 필터보다 바깥(가장 먼저)에 둔 필터. 들어갈 때와 나올 때의 SecurityContextHolder와 올라온 예외를 남긴다 */
    @Configuration(proxyBeanMethods = false)
    static class OuterFilter {
        @Bean
        FilterRegistrationBean<Filter> outerFilter() {
            Filter f = (req, res, chain) -> {
                OUTER.add("시큐리티 필터 바깥, 들어갈 때 → " + currentUser());
                try {
                    chain.doFilter(req, res);
                } catch (IOException | ServletException | RuntimeException e) {
                    Throwable root = e;
                    while (root.getCause() != null) {
                        root = root.getCause();
                    }
                    OUTER.add("올라온 예외 → " + root.getClass().getSimpleName() + ": " + root.getMessage());
                    throw e;
                } finally {
                    OUTER.add("시큐리티 필터 바깥, 나올 때 → " + currentUser());
                }
            };
            FilterRegistrationBean<Filter> b = new FilterRegistrationBean<>(f);
            b.setOrder(Ordered.HIGHEST_PRECEDENCE);
            return b;
        }
    }

    /** 레슨의 코드 predict: HTTP 기본 인증 */
    @Configuration(proxyBeanMethods = false)
    @EnableWebSecurity
    static class BasicSecurity {
        @Bean
        SecurityFilterChain api(HttpSecurity http) throws Exception {
            http.authorizeHttpRequests(a -> a
                            .requestMatchers("/products/**").permitAll()
                            .requestMatchers("/admin/**").hasRole("ADMIN")
                            .anyRequest().authenticated())
                    .httpBasic(Customizer.withDefaults())
                    .csrf(c -> c.disable());
            return http.build();
        }
    }

    /**
     * BasicSecurity와 규칙이 같다. 401을 쓰는 AuthenticationEntryPoint와 403을 쓰는 AccessDeniedHandler를 감싸
     * 누가 불렀는지 남기고, ExceptionTranslationFilter 바로 안쪽에 뒤에서 올라온 예외를 지켜보는 필터를 끼운다
     */
    @Configuration(proxyBeanMethods = false)
    @EnableWebSecurity
    static class RecordingSecurity {
        @Bean
        SecurityFilterChain api(HttpSecurity http) throws Exception {
            BasicAuthenticationEntryPoint basic = new BasicAuthenticationEntryPoint();
            basic.setRealmName("Realm");
            AuthenticationEntryPoint entry = (req, res, ex) -> {
                HANDLED.add(securityFilterCaller() + " → AuthenticationEntryPoint\n  (넘긴 예외: " + ex.getClass().getSimpleName() + ")");
                basic.commence(req, res, ex);
            };
            AccessDeniedHandler denied = (req, res, ex) -> {
                HANDLED.add(securityFilterCaller() + " → AccessDeniedHandler\n  (넘긴 예외: " + ex.getClass().getSimpleName() + ")");
                new AccessDeniedHandlerImpl().handle(req, res, ex);
            };
            Filter probe = (req, res, chain) -> {
                try {
                    chain.doFilter(req, res);
                } catch (IOException | ServletException | RuntimeException e) {
                    Throwable t = e;
                    while (t != null && !(t instanceof AccessDeniedException)) {
                        t = t.getCause();
                    }
                    if (t != null) {
                        String thrower = java.util.Arrays.stream(t.getStackTrace())
                                .map(el -> el.getClassName().replaceAll("^.*\\.", ""))
                                .filter(n -> n.endsWith("Filter") || n.endsWith("Interceptor"))
                                .findFirst().orElse("?");
                        THROWN.add(thrower + "가 던짐: " + t.getClass().getSimpleName());
                    }
                    throw e;
                }
            };
            http.authorizeHttpRequests(a -> a
                            .requestMatchers("/products/**").permitAll()
                            .requestMatchers("/admin/**").hasRole("ADMIN")
                            .anyRequest().authenticated())
                    .httpBasic(b -> b.authenticationEntryPoint(entry))
                    .exceptionHandling(e -> e.authenticationEntryPoint(entry).accessDeniedHandler(denied))
                    .addFilterAfter(probe, ExceptionTranslationFilter.class)
                    .csrf(c -> c.disable());
            return http.build();
        }
    }

    /** 흔한 실수: anyRequest() 뒤에 규칙을 더 적었다 */
    @Configuration(proxyBeanMethods = false)
    @EnableWebSecurity
    static class AnyRequestFirstSecurity {
        @Bean
        SecurityFilterChain api(HttpSecurity http) throws Exception {
            http.authorizeHttpRequests(a -> a
                            .anyRequest().authenticated()
                            .requestMatchers("/products/**").permitAll())
                    .httpBasic(Customizer.withDefaults());
            return http.build();
        }
    }

    /** 레슨의 코드 session: 폼 로그인과 세션 */
    @Configuration(proxyBeanMethods = false)
    @EnableWebSecurity
    static class SessionSecurity {
        @Bean
        SecurityFilterChain web(HttpSecurity http) throws Exception {
            http.authorizeHttpRequests(a -> a.anyRequest().authenticated())
                    .formLogin(f -> f.successHandler((req, res, auth) -> res.setStatus(200))
                            .failureHandler((req, res, e) -> res.setStatus(401)))
                    .exceptionHandling(e -> e.authenticationEntryPoint((req, res, ex) -> res.sendError(401)))
                    .csrf(c -> c.ignoringRequestMatchers("/login"));
            return http.build();
        }
    }

    /** 레슨의 코드 tokenFilter: 요청마다 헤더의 토큰을 검증한다. 예제라 토큰은 "token-사용자이름" 모양이다 */
    static class TokenFilter extends OncePerRequestFilter {
        @Override
        protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
                throws ServletException, IOException {
            String h = req.getHeader("Authorization");
            if (h != null && h.startsWith("Bearer token-")) {
                String name = h.substring("Bearer token-".length());
                User user = new User(name, "", AuthorityUtils.createAuthorityList("ROLE_USER"));
                SecurityContextHolder.getContext().setAuthentication(
                        new UsernamePasswordAuthenticationToken(user, null, user.getAuthorities()));
            }
            chain.doFilter(req, res);
        }
    }

    /** 흔한 실수: 토큰을 검증하고 SecurityContextHolder에 넣는 줄을 빠뜨렸다 */
    static class ForgetfulTokenFilter extends OncePerRequestFilter {
        @Override
        protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
                throws ServletException, IOException {
            String h = req.getHeader("Authorization");
            if (h != null && h.startsWith("Bearer token-")) {
                String name = h.substring("Bearer token-".length());
                User user = new User(name, "", AuthorityUtils.createAuthorityList("ROLE_USER"));
                new UsernamePasswordAuthenticationToken(user, null, user.getAuthorities());
            }
            chain.doFilter(req, res);
        }
    }

    /** 레슨의 코드 stateless */
    @Configuration(proxyBeanMethods = false)
    @EnableWebSecurity
    static class TokenSecurity {
        @Bean
        SecurityFilterChain api(HttpSecurity http) throws Exception {
            http.authorizeHttpRequests(a -> a.anyRequest().authenticated())
                    .csrf(c -> c.disable())
                    .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                    .exceptionHandling(e -> e.authenticationEntryPoint((req, res, ex) -> res.sendError(401)))
                    .addFilterBefore(new TokenFilter(), UsernamePasswordAuthenticationFilter.class);
            return http.build();
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableWebSecurity
    static class ForgetfulTokenSecurity {
        @Bean
        SecurityFilterChain api(HttpSecurity http) throws Exception {
            http.authorizeHttpRequests(a -> a.anyRequest().authenticated())
                    .csrf(c -> c.disable())
                    .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                    .exceptionHandling(e -> e.authenticationEntryPoint((req, res, ex) -> res.sendError(401)))
                    .addFilterBefore(new ForgetfulTokenFilter(), UsernamePasswordAuthenticationFilter.class);
            return http.build();
        }
    }

    private static String basic(String user, String pw) {
        return "Basic " + Base64.getEncoder().encodeToString((user + ":" + pw).getBytes(StandardCharsets.UTF_8));
    }

    private static int status(MiniWeb web, String path, String auth) {
        var b = web.request(path).GET();
        if (auth != null) {
            b.header("Authorization", auth);
        }
        return web.exchange(b).statusCode();
    }

    private static String currentUser() {
        Authentication a = SecurityContextHolder.getContext().getAuthentication();
        return a == null ? "null" : a.getName();
    }

    /** 지금 실행 중인 코드를 부른 시큐리티 필터 가운데 가장 가까운 것 */
    static String securityFilterCaller() {
        return StackWalker.getInstance().walk(frames -> frames
                .filter(f -> f.getClassName().startsWith("org.springframework.security.web."))
                .map(f -> f.getClassName().replaceAll("^.*\\.", ""))
                .filter(n -> n.endsWith("Filter"))
                .findFirst().orElse("?"));
    }

    /** 지금 실행 중인 코드를 부른 스프링 시큐리티의 메서드들. 처음 만나는 BasicAuthenticationFilter까지 */
    static String callersUpToFilter() {
        List<String> names = StackWalker.getInstance().walk(frames -> frames
                .filter(f -> f.getClassName().startsWith("org.springframework.security."))
                .map(f -> f.getClassName().replaceAll("^.*\\.", "") + "." + f.getMethodName())
                .toList());
        List<String> out = new ArrayList<>();
        for (String n : names) {
            if (out.isEmpty() || !out.get(out.size() - 1).equals(n)) {
                out.add(n);
            }
            if (n.startsWith("BasicAuthenticationFilter.")) {
                break;
            }
        }
        return out.stream().map(s -> "  ← " + s).collect(Collectors.joining("\n"));
    }

    private static final Set<String> PATH_KEEP = Set.of(
            "ApplicationFilterChain", "DelegatingFilterProxy", "FilterChainProxy", "DispatcherServlet");

    /** 톰캣부터 컨트롤러까지의 호출 경로에서 주요 자리만 바깥부터 적고, FilterChainProxy 안의 시큐리티 필터는 수만 센다 */
    static String pathFromTomcat() {
        List<StackWalker.StackFrame> frames = new ArrayList<>(StackWalker.getInstance().walk(s -> s.toList()));
        Collections.reverse(frames);
        List<String> lines = new ArrayList<>();
        Set<String> securityFilters = new LinkedHashSet<>();
        String last = "";
        boolean inSecurity = false;
        for (StackWalker.StackFrame f : frames) {
            String cls = f.getClassName();
            String simple = cls.replaceAll("^.*\\.", "");
            boolean controller = cls.endsWith("$ShopController");
            if (PATH_KEEP.contains(simple) || controller) {
                if (inSecurity && !simple.equals("FilterChainProxy")) {
                    lines.add("  (시큐리티 필터 " + securityFilters.size() + "개를 차례로 지남)");
                    inSecurity = false;
                }
                String name = controller ? "ShopController" : simple;
                if (!name.equals(last)) {
                    lines.add(name + "." + f.getMethodName() + (cls.startsWith("org.apache.") ? " (톰캣)" : ""));
                    last = name;
                }
                if (simple.equals("FilterChainProxy")) {
                    inSecurity = true;
                }
            } else if (inSecurity && cls.startsWith("org.springframework.security.web.") && simple.endsWith("Filter")) {
                securityFilters.add(simple);
            }
        }
        SECURITY_FILTERS_ON_PATH.set(securityFilters.size());
        return String.join("\n", lines);
    }

    static final AtomicInteger SECURITY_FILTERS_ON_PATH = new AtomicInteger();

    @Test
    @DisplayName("로그인 없이 /products는 200, /orders는 401, USER로 /orders는 200, USER로 /admin은 403, 비밀번호가 틀리면 401")
    void authenticationVersusAuthorization() {
        try (MiniWeb web = MiniWeb.start(ShopController.class, Users.class, BasicSecurity.class)) {
            int products = status(web, "/products", null);
            int orders = status(web, "/orders", null);
            int kimOrders = status(web, "/orders", basic("kim", "kim-pw"));
            int kimAdmin = status(web, "/admin/stats", basic("kim", "kim-pw"));
            int wrongPw = status(web, "/admin/stats", basic("admin", "wrong"));
            int admin = status(web, "/admin/stats", basic("admin", "admin-pw"));

            assertThat(List.of(products, orders, kimOrders, kimAdmin, wrongPw, admin)).containsExactly(200, 401, 200, 403, 401, 200);
            CiOutput.record(LESSON, "status", "로그인 없이 GET /products → " + products
                    + "\n로그인 없이 GET /orders → " + orders
                    + "\nkim(USER)로 GET /orders → " + kimOrders
                    + "\nkim(USER)로 GET /admin/stats → " + kimAdmin
                    + "\nadmin, 틀린 비밀번호로 GET /admin/stats → " + wrongPw
                    + "\nadmin(ADMIN)로 GET /admin/stats → " + admin);
        }
    }

    @Test
    @DisplayName("hasRole(\"ADMIN\")은 권한 ROLE_ADMIN을 찾는다. 권한을 ADMIN으로만 저장한 관리자는 403이다")
    void roleNeedsPrefix() {
        String withRoles;
        String withAuthorities;
        int okStatus;
        int deniedStatus;
        try (MiniWeb web = MiniWeb.start(ShopController.class, Users.class, BasicSecurity.class)) {
            withRoles = web.context().getBean(UserDetailsService.class).loadUserByUsername("admin").getAuthorities().toString();
            okStatus = status(web, "/admin/stats", basic("admin", "admin-pw"));
        }
        try (MiniWeb web = MiniWeb.start(ShopController.class, PrefixlessUsers.class, BasicSecurity.class)) {
            withAuthorities = web.context().getBean(UserDetailsService.class).loadUserByUsername("admin").getAuthorities().toString();
            deniedStatus = status(web, "/admin/stats", basic("admin", "admin-pw"));
        }

        assertThat(withRoles).isEqualTo("[ROLE_ADMIN]");
        assertThat(withAuthorities).isEqualTo("[ADMIN]");
        assertThat(okStatus).isEqualTo(200);
        assertThat(deniedStatus).isEqualTo(403);
        CiOutput.record(LESSON, "role-prefix", ".roles(\"ADMIN\")로 등록 → 권한 " + withRoles
                + "\n  admin으로 GET /admin/stats → " + okStatus
                + "\n.authorities(\"ADMIN\")로 등록 → 권한 " + withAuthorities
                + "\n  admin으로 GET /admin/stats → " + deniedStatus);
    }

    @Test
    @DisplayName("anyRequest() 뒤에 requestMatchers를 더 적으면 앱이 뜨지 않는다")
    void ruleAfterAnyRequestFails() {
        Throwable failure = null;
        try (MiniWeb web = MiniWeb.start(ShopController.class, Users.class, AnyRequestFirstSecurity.class)) {
            // 뜨면 안 된다
        } catch (Throwable t) {
            failure = t;
        }

        assertThat(failure).isNotNull();
        Throwable root = failure;
        while (root.getCause() != null) {
            root = root.getCause();
        }
        assertThat(root).isInstanceOf(IllegalStateException.class).hasMessageContaining("anyRequest");
        CiOutput.record(LESSON, "any-request-first", root.getClass().getName() + ":\n" + root.getMessage());
    }

    @Test
    @DisplayName("체인의 필터에 SecurityContextHolderFilter, BasicAuthenticationFilter, ExceptionTranslationFilter, AuthorizationFilter가 이 순서로 있다. 401 요청에 컨트롤러는 불리지 않는다")
    void filterChain() {
        try (MiniWeb web = MiniWeb.start(ShopController.class, Users.class, BasicSecurity.class)) {
            FilterChainProxy proxy = web.context().getBean(FilterChainProxy.class);
            List<String> names = proxy.getFilterChains().get(0).getFilters().stream().map(f -> f.getClass().getSimpleName()).toList();
            ORDERS_CALLS.set(0);
            int s = status(web, "/orders", null);

            assertThat(names.indexOf("SecurityContextHolderFilter")).isLessThan(names.indexOf("BasicAuthenticationFilter"));
            assertThat(names.indexOf("BasicAuthenticationFilter")).isLessThan(names.indexOf("ExceptionTranslationFilter"));
            assertThat(names.indexOf("ExceptionTranslationFilter")).isLessThan(names.indexOf("AuthorizationFilter"));
            assertThat(s).isEqualTo(401);
            assertThat(ORDERS_CALLS.get()).isZero();
            CiOutput.record(LESSON, "filters", names.stream().collect(Collectors.joining("\n"))
                    + "\n\n로그인 없이 GET /orders → " + s + ", 컨트롤러 실행 " + ORDERS_CALLS.get() + "번");
        }
    }

    @Test
    @DisplayName("톰캣에는 DelegatingFilterProxy 하나가 springSecurityFilterChain으로 등록되고, 요청은 그것과 FilterChainProxy, 시큐리티 필터들을 지나 DispatcherServlet에 닿는다")
    void tomcatToController() throws Exception {
        try (MiniWeb web = MiniWeb.start(ShopController.class, Users.class, BasicSecurity.class, BootLikeRegistration.class)) {
            var servletContext = ((WebApplicationContext) web.context()).getServletContext();
            Class<?> registered = Class.forName(servletContext.getFilterRegistration("springSecurityFilterChain").getClassName());
            Object bean = web.context().getBean("springSecurityFilterChain");
            int chainSize = ((FilterChainProxy) bean).getFilterChains().get(0).getFilters().size();
            String path = web.exchange(web.request("/path").header("Authorization", basic("kim", "kim-pw")).GET()).body();

            assertThat(DelegatingFilterProxy.class).isAssignableFrom(registered);
            assertThat(bean).isInstanceOf(FilterChainProxy.class);
            assertThat(SECURITY_FILTERS_ON_PATH.get()).isEqualTo(chainSize);
            assertThat(path).containsSubsequence("ApplicationFilterChain", "DelegatingFilterProxy", "FilterChainProxy",
                    "시큐리티 필터", "ApplicationFilterChain", "DispatcherServlet", "ShopController.path");
            CiOutput.record(LESSON, "path", "톰캣에 등록된 필터 springSecurityFilterChain\n  클래스 → "
                    + DelegatingFilterProxy.class.getSimpleName()
                    + "\n같은 이름의 스프링 빈\n  타입 → " + FilterChainProxy.class.getSimpleName()
                    + "\n\n컨트롤러까지 온 길 (바깥 → 안)\n" + path);
        }
    }

    @Test
    @DisplayName("401은 AuthenticationEntryPoint, 403은 AccessDeniedHandler가 쓴다. 로그인 없는 거절과 kim의 거절은 ExceptionTranslationFilter가, 틀린 비밀번호는 BasicAuthenticationFilter가 부른다")
    void whoWrites401And403() {
        try (MiniWeb web = MiniWeb.start(ShopController.class, Users.class, RecordingSecurity.class)) {
            StringBuilder out = new StringBuilder();
            record(web, out, "로그인 없이 GET /orders", "/orders", null, 401);
            record(web, out, "admin, 틀린 비밀번호로 GET /admin/stats", "/admin/stats", basic("admin", "wrong"), 401);
            record(web, out, "kim(USER)로 GET /admin/stats", "/admin/stats", basic("kim", "kim-pw"), 403);
            CiOutput.record(LESSON, "translate", out.toString().strip());
        }
    }

    private static void record(MiniWeb web, StringBuilder out, String label, String path, String auth, int expected) {
        HANDLED.clear();
        THROWN.clear();
        var b = web.request(path).GET();
        if (auth != null) {
            b.header("Authorization", auth);
        }
        HttpResponse<String> r = web.exchange(b);
        assertThat(r.statusCode()).isEqualTo(expected);
        assertThat(HANDLED).hasSize(1);
        out.append(label).append(" → ").append(r.statusCode()).append('\n');
        THROWN.forEach(t -> out.append("  ").append(t).append('\n'));
        HANDLED.forEach(h -> out.append("  ").append(h).append('\n'));
        r.headers().firstValue("WWW-Authenticate").ifPresent(h -> out.append("  응답 헤더 WWW-Authenticate: ").append(h).append('\n'));
        out.append('\n');
    }

    @Test
    @DisplayName("인증 필터가 AuthenticationManager(ProviderManager)를 부르고, 그 안의 DaoAuthenticationProvider가 UserDetailsService와 PasswordEncoder.matches를 부른다. 인증된 Authentication의 비밀번호는 지워진다. 없는 회원도 BadCredentialsException이다")
    void whoAuthenticates() {
        try (MiniWeb web = MiniWeb.start(ShopController.class, RecordingUsers.class, RecordingSecurity.class)) {
            AUTH_LOG.clear();
            String me = web.exchange(web.request("/me").header("Authorization", basic("kim", "kim-pw")).GET()).body();
            List<String> success = List.copyOf(AUTH_LOG);

            HANDLED.clear();
            int wrong = status(web, "/me", basic("kim", "wrong"));
            String wrongHandled = HANDLED.get(0);
            HANDLED.clear();
            int unknown = status(web, "/me", basic("lee", "lee-pw"));
            String unknownHandled = HANDLED.get(0);

            assertThat(success).hasSize(2);
            assertThat(success.get(0)).startsWith("loadUserByUsername").contains("DaoAuthenticationProvider.retrieveUser",
                    "ProviderManager.authenticate", "BasicAuthenticationFilter.doFilterInternal");
            assertThat(success.get(1)).startsWith("matches").contains("DaoAuthenticationProvider.additionalAuthenticationChecks",
                    "ProviderManager.authenticate", "BasicAuthenticationFilter.doFilterInternal");
            assertThat(me).startsWith("UsernamePasswordAuthenticationToken").contains("이름 kim", "[ROLE_USER]", "비밀번호 null");
            assertThat(wrong).isEqualTo(401);
            assertThat(unknown).isEqualTo(401);
            assertThat(wrongHandled).contains("BadCredentialsException");
            assertThat(unknownHandled).contains("BadCredentialsException");
            CiOutput.record(LESSON, "authenticate", String.join("\n", success)
                    + "\n\nSecurityContextHolder에 들어간 것\n  " + me
                    + "\n\nkim, 틀린 비밀번호 → " + wrong + "\n  " + wrongHandled
                    + "\n없는 회원 lee → " + unknown + "\n  " + unknownHandled);
        }
    }

    @Test
    @DisplayName("저장된 비밀번호 앞에 {id}가 없으면 DelegatingPasswordEncoder가 IllegalArgumentException을 던져 500이다")
    void passwordWithoutId() {
        try (MiniWeb web = MiniWeb.start(ShopController.class, NoIdUsers.class, BasicSecurity.class, OuterFilter.class)) {
            OUTER.clear();
            int s = status(web, "/orders", basic("kim", "kim-pw"));
            String thrown = OUTER.stream().filter(l -> l.startsWith("올라온 예외")).findFirst().orElse("없음");

            assertThat(s).isEqualTo(500);
            assertThat(thrown).contains("IllegalArgumentException", "password encoding prefix");
            CiOutput.record(LESSON, "no-id", "저장된 비밀번호: kim-pw\nkim으로 GET /orders → " + s + "\n" + thrown);
        }
    }

    @Test
    @DisplayName("컨트롤러의 @AuthenticationPrincipal과 SecurityContextHolder가 같은 사용자를 보고, 새 스레드에서는 비어 있다")
    void securityContextHolder() {
        try (MiniWeb web = MiniWeb.start(ShopController.class, Users.class, BasicSecurity.class)) {
            String body = web.exchange(web.request("/orders").header("Authorization", basic("kim", "kim-pw")).GET()).body();
            String async = web.exchange(web.request("/orders/async").header("Authorization", basic("kim", "kim-pw")).GET()).body();

            assertThat(body).isEqualTo("kim의 주문 (SecurityContextHolder: kim)");
            assertThat(async).endsWith("새 스레드: null");
            CiOutput.record(LESSON, "holder", "GET /orders (kim) → " + body + "\nGET /orders/async (kim) → " + async);
        }
    }

    @Test
    @DisplayName("SecurityContextHolder는 시큐리티 필터 안에서만 채워지고, 시큐리티 필터를 나오면 비어 있다")
    void holderIsClearedAfterSecurityFilters() {
        try (MiniWeb web = MiniWeb.start(ShopController.class, Users.class, BasicSecurity.class, OuterFilter.class)) {
            OUTER.clear();
            String body = web.exchange(web.request("/orders").header("Authorization", basic("kim", "kim-pw")).GET()).body();
            // 응답 본문은 바깥 필터의 finally보다 먼저 클라이언트에 닿을 수 있다 (CI에서 "나올 때"가 빠진 채 비교한 적이 있다)
            awaitOuterSize(2);

            assertThat(body).isEqualTo("kim의 주문 (SecurityContextHolder: kim)");
            assertThat(OUTER).containsExactly("시큐리티 필터 바깥, 들어갈 때 → null", "시큐리티 필터 바깥, 나올 때 → null");
            CiOutput.record(LESSON, "lifetime", OUTER.get(0) + "\n컨트롤러 → " + body + "\n" + OUTER.get(1));
        }
    }

    @Test
    @DisplayName("@PreAuthorize의 거절은 DispatcherServlet 안에서 나서 어드바이스를 먼저 만난다. 어드바이스가 없으면 ExceptionTranslationFilter가 403으로, Exception 그물만 있으면 500으로, AccessDeniedException 핸들러가 있으면 그 응답으로 끝난다")
    void methodSecurityMeetsAdvice() {
        StringBuilder out = new StringBuilder();
        try (MiniWeb web = MiniWeb.start(ShopController.class, ReportController.class, ReportService.class,
                MethodSecurity.class, Users.class, RecordingSecurity.class)) {
            HANDLED.clear();
            THROWN.clear();
            HttpResponse<String> r = web.exchange(web.request("/reports").header("Authorization", basic("kim", "kim-pw")).GET());
            int admin = status(web, "/reports", basic("admin", "admin-pw"));

            assertThat(r.statusCode()).isEqualTo(403);
            assertThat(admin).isEqualTo(200);
            assertThat(HANDLED).singleElement().asString().startsWith("ExceptionTranslationFilter → AccessDeniedHandler");
            out.append("어드바이스 없음\n  kim(USER)로 GET /reports → ").append(r.statusCode())
                    .append("\n  ").append(THROWN.get(0))
                    .append("\n  ").append(HANDLED.get(0)).append('\n');
        }
        try (MiniWeb web = MiniWeb.start(ShopController.class, ReportController.class, ReportService.class,
                MethodSecurity.class, Users.class, RecordingSecurity.class, CatchAllAdvice.class)) {
            ADVICE_CALLS.set(0);
            HANDLED.clear();
            HttpResponse<String> r = web.exchange(web.request("/reports").header("Authorization", basic("kim", "kim-pw")).GET());
            int adviceAfterReports = ADVICE_CALLS.get();
            int noLogin = status(web, "/orders", null);

            assertThat(r.statusCode()).isEqualTo(500);
            assertThat(r.body()).isEqualTo("서버 오류: AuthorizationDeniedException");
            assertThat(adviceAfterReports).isEqualTo(1);
            assertThat(noLogin).isEqualTo(401);
            assertThat(ADVICE_CALLS.get()).isEqualTo(1);
            assertThat(HANDLED).hasSize(1);
            assertThat(HANDLED.get(0)).startsWith("ExceptionTranslationFilter → AuthenticationEntryPoint");
            out.append("\nException 그물만 든 어드바이스\n  kim(USER)로 GET /reports → ").append(r.statusCode()).append(' ').append(r.body())
                    .append("\n  로그인 없이 GET /orders → ").append(noLogin)
                    .append(" (어드바이스 실행 ").append(ADVICE_CALLS.get() - adviceAfterReports).append("번)\n");
        }
        try (MiniWeb web = MiniWeb.start(ShopController.class, ReportController.class, ReportService.class,
                MethodSecurity.class, Users.class, RecordingSecurity.class, DeniedAwareAdvice.class)) {
            HttpResponse<String> r = web.exchange(web.request("/reports").header("Authorization", basic("kim", "kim-pw")).GET());

            assertThat(r.statusCode()).isEqualTo(403);
            assertThat(r.body()).isEqualTo("권한이 없어요");
            out.append("\nAccessDeniedException 핸들러를 더한 어드바이스\n  kim(USER)로 GET /reports → ").append(r.statusCode())
                    .append(' ').append(r.body());
        }
        CiOutput.record(LESSON, "advice", out.toString());
    }

    @Test
    @DisplayName("세션 방식: 로그인 뒤 쿠키만으로 200, 쿠키 없으면 401, 로그인 전후 세션 id가 바뀐다. CSRF 토큰 없는 POST는 403")
    void sessionLogin() throws Exception {
        try (MiniWeb web = MiniWeb.start(ShopController.class, Users.class, SessionSecurity.class)) {
            CookieManager cookies = new CookieManager();
            HttpClient browser = HttpClient.newBuilder().cookieHandler(cookies).build();
            String base = "http://localhost:" + web.port();

            browser.send(HttpRequest.newBuilder(URI.create(base + "/orders")).GET().build(), HttpResponse.BodyHandlers.ofString());
            String before = cookies.getCookieStore().getCookies().stream().filter(c -> c.getName().equals("JSESSIONID"))
                    .map(c -> c.getValue()).findFirst().orElse("(없음)");
            HttpResponse<String> login = browser.send(HttpRequest.newBuilder(URI.create(base + "/login"))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString("username=kim&password=kim-pw")).build(), HttpResponse.BodyHandlers.ofString());
            String after = cookies.getCookieStore().getCookies().stream().filter(c -> c.getName().equals("JSESSIONID"))
                    .map(c -> c.getValue()).findFirst().orElse("(없음)");
            HttpResponse<String> withCookie = browser.send(HttpRequest.newBuilder(URI.create(base + "/orders")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            HttpResponse<String> post = browser.send(HttpRequest.newBuilder(URI.create(base + "/orders"))
                    .POST(HttpRequest.BodyPublishers.noBody()).build(), HttpResponse.BodyHandlers.ofString());
            int noCookie = status(web, "/orders", null);

            assertThat(login.statusCode()).isEqualTo(200);
            assertThat(withCookie.statusCode()).isEqualTo(200);
            assertThat(noCookie).isEqualTo(401);
            assertThat(after).isNotEqualTo(before);
            assertThat(post.statusCode()).isEqualTo(403);
            CiOutput.record(LESSON, "session", "POST /login (kim) → " + login.statusCode()
                    + "\n로그인 전후 JSESSIONID가 바뀜? " + !after.equals(before)
                    + "\n쿠키만 보내고 GET /orders → " + withCookie.statusCode() + " " + withCookie.body()
                    + "\n쿠키 없이 GET /orders → " + noCookie
                    + "\n쿠키는 있고 CSRF 토큰 없이 POST /orders → " + post.statusCode());
        }
    }

    @Test
    @DisplayName("토큰 방식: 토큰이 맞으면 200, 없거나 틀리면 401, 응답에 JSESSIONID 쿠키가 없다")
    void tokenStateless() {
        try (MiniWeb web = MiniWeb.start(ShopController.class, Users.class, TokenSecurity.class)) {
            HttpResponse<String> ok = web.exchange(web.request("/orders").header("Authorization", "Bearer token-kim").GET());
            int none = status(web, "/orders", null);
            int wrong = status(web, "/orders", "Bearer nope");
            HttpResponse<String> post = web.exchange(web.request("/orders").header("Authorization", "Bearer token-kim")
                    .POST(HttpRequest.BodyPublishers.noBody()));

            assertThat(ok.statusCode()).isEqualTo(200);
            assertThat(none).isEqualTo(401);
            assertThat(wrong).isEqualTo(401);
            assertThat(ok.headers().firstValue("Set-Cookie")).isEmpty();
            assertThat(post.statusCode()).isEqualTo(200);
            CiOutput.record(LESSON, "token", "Authorization: Bearer token-kim로 GET /orders → " + ok.statusCode() + " " + ok.body()
                    + "\nSet-Cookie 헤더: " + ok.headers().firstValue("Set-Cookie").orElse("없음")
                    + "\n토큰 없이 → " + none + "\n틀린 토큰 → " + wrong
                    + "\n토큰으로 POST /orders (CSRF 끔) → " + post.statusCode());
        }
    }

    @Test
    @DisplayName("토큰 필터가 SecurityContextHolder에 넣는 줄을 빠뜨리면 맞는 토큰도 401이다")
    void tokenFilterThatForgetsToSet() {
        try (MiniWeb web = MiniWeb.start(ShopController.class, Users.class, ForgetfulTokenSecurity.class)) {
            assertThat(status(web, "/orders", "Bearer token-kim")).isEqualTo(401);
        }
    }

    @Test
    @DisplayName("같은 비밀번호를 두 번 인코딩하면 다르고 둘 다 matches가 true이며 {bcrypt}로 시작한다")
    void passwordEncoder() {
        PasswordEncoder encoder = PasswordEncoderFactories.createDelegatingPasswordEncoder();
        String a = encoder.encode("kim-pw");
        String b = encoder.encode("kim-pw");

        assertThat(a).isNotEqualTo(b).startsWith("{bcrypt}");
        assertThat(encoder.matches("kim-pw", a)).isTrue();
        assertThat(encoder.matches("kim-pw", b)).isTrue();
        assertThat(encoder.matches("wrong", a)).isFalse();
        CiOutput.record(LESSON, "bcrypt", "encode(\"kim-pw\") 첫째: " + a + "\nencode(\"kim-pw\") 둘째: " + b
                + "\nmatches(\"kim-pw\", 첫째) → true\nmatches(\"kim-pw\", 둘째) → true\nmatches(\"wrong\", 첫째) → false");
    }
}
