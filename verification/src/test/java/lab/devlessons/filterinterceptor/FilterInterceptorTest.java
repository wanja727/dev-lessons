package lab.devlessons.filterinterceptor;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import lab.devlessons.support.CiOutput;
import lab.devlessons.support.MiniWeb;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.handler.MappedInterceptor;
import org.springframework.web.util.ContentCachingRequestWrapper;

/** 레슨 "필터와 인터셉터"(S7)의 주장을 작은 웹 앱(MiniWeb)으로 확인한다. 경우마다 앱을 따로 띄운다. */
class FilterInterceptorTest {

    private static final String LESSON = "filter-interceptor";
    static final List<String> LOG = Collections.synchronizedList(new ArrayList<>());

    @Retention(RetentionPolicy.RUNTIME)
    @Target(ElementType.METHOD)
    public @interface LoginRequired {
    }

    public static class NotFoundOrder extends RuntimeException {
    }

    @RestController
    static class OrderController {
        @GetMapping("/orders/1")
        String order() {
            LOG.add("컨트롤러");
            return "order 1";
        }

        @GetMapping("/orders/public")
        String publicOrders() {
            LOG.add("컨트롤러(public)");
            return "public";
        }

        @LoginRequired
        @GetMapping("/orders/mine")
        String mine() {
            LOG.add("컨트롤러(mine)");
            return "my orders";
        }

        @GetMapping("/orders/boom")
        String boom() {
            LOG.add("컨트롤러(예외)");
            throw new IllegalStateException("주문 처리 실패");
        }

        @GetMapping("/orders/missing")
        String missing() {
            LOG.add("컨트롤러(없는 주문)");
            throw new NotFoundOrder();
        }

        @PostMapping("/orders")
        String create(@RequestBody String body) {
            LOG.add("컨트롤러가 받은 본문: " + body);
            return "created";
        }

        @ExceptionHandler(NotFoundOrder.class)
        @ResponseStatus(HttpStatus.NOT_FOUND)
        String notFound() {
            return "없는 주문";
        }
    }

    /** 지금 실행 중인 메서드를 부른 스프링과 톰캣의 메서드를 n개까지 적는다. 예: "HandlerExecutionChain.applyPreHandle ← DispatcherServlet.doDispatch" */
    static String callers(int n) {
        return StackWalker.getInstance().walk(frames -> frames
                .filter(f -> f.getClassName().startsWith("org.springframework.")
                        || f.getClassName().startsWith("org.apache."))
                .limit(n)
                .map(f -> f.getClassName().replaceAll("^.*\\.", "") + "." + f.getMethodName()
                        + (f.getClassName().startsWith("org.apache.") ? " (톰캣)" : " (스프링)"))
                .collect(Collectors.joining(" ← ")));
    }

    /** 이름을 받아 앞뒤를 기록하는 필터. 예외가 올라오면 그것도 기록한다 */
    static Filter loggingFilter(String name) {
        return (req, res, chain) -> {
            LOG.add(name + " 앞");
            try {
                chain.doFilter(req, res);
            } catch (IOException | ServletException | RuntimeException e) {
                LOG.add(name + "가 예외를 봄: " + e.getClass().getSimpleName());
                throw e;
            } finally {
                LOG.add(name + " 뒤");
            }
        };
    }

    static HandlerInterceptor loggingInterceptor(String name) {
        return new HandlerInterceptor() {
            @Override
            public boolean preHandle(HttpServletRequest req, HttpServletResponse res, Object handler) {
                LOG.add(name + " preHandle");
                return true;
            }

            @Override
            public void postHandle(HttpServletRequest req, HttpServletResponse res, Object handler, ModelAndView mv) {
                LOG.add(name + " postHandle");
            }

            @Override
            public void afterCompletion(HttpServletRequest req, HttpServletResponse res, Object handler, Exception ex) {
                LOG.add(name + " afterCompletion" + (ex == null ? "" : " (예외: " + ex.getClass().getSimpleName() + ")"));
            }
        };
    }

    /** 레슨의 코드 annotation */
    static class LoginInterceptor implements HandlerInterceptor {
        @Override
        public boolean preHandle(HttpServletRequest req, HttpServletResponse res, Object handler) {
            if (handler instanceof HandlerMethod m && m.hasMethodAnnotation(LoginRequired.class)
                    && req.getHeader("X-User") == null) {
                LOG.add("로그인 검사: 막음");
                res.setStatus(401);
                return false;
            }
            return true;
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class OneOfEach implements WebMvcConfigurer {
        @Bean
        FilterRegistrationBean<Filter> filter() {
            FilterRegistrationBean<Filter> b = new FilterRegistrationBean<>(loggingFilter("필터"));
            b.addUrlPatterns("/*");
            return b;
        }

        @Override
        public void addInterceptors(InterceptorRegistry r) {
            r.addInterceptor(loggingInterceptor("인터셉터")).addPathPatterns("/orders/**");
        }
    }

    /** OneOfEach와 같고, 인터셉터가 받은 handler의 종류를 함께 기록한다 */
    @Configuration(proxyBeanMethods = false)
    static class OneOfEachShowingHandler implements WebMvcConfigurer {
        @Bean
        FilterRegistrationBean<Filter> filter() {
            FilterRegistrationBean<Filter> b = new FilterRegistrationBean<>(loggingFilter("필터"));
            b.addUrlPatterns("/*");
            return b;
        }

        @Override
        public void addInterceptors(InterceptorRegistry r) {
            HandlerInterceptor logging = loggingInterceptor("인터셉터");
            r.addInterceptor(new HandlerInterceptor() {
                @Override
                public boolean preHandle(HttpServletRequest req, HttpServletResponse res, Object handler) {
                    LOG.add("인터셉터 preHandle (handler: " + handler.getClass().getSimpleName() + ")");
                    return true;
                }

                @Override
                public void postHandle(HttpServletRequest req, HttpServletResponse res, Object handler, ModelAndView mv)
                        throws Exception {
                    logging.postHandle(req, res, handler, mv);
                }

                @Override
                public void afterCompletion(HttpServletRequest req, HttpServletResponse res, Object handler, Exception ex)
                        throws Exception {
                    logging.afterCompletion(req, res, handler, ex);
                }
            }).addPathPatterns("/orders/**");
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class TwoOfEach implements WebMvcConfigurer {
        @Bean
        FilterRegistrationBean<Filter> filterA() {
            FilterRegistrationBean<Filter> b = new FilterRegistrationBean<>(loggingFilter("필터A"));
            b.addUrlPatterns("/*");
            b.setOrder(1);
            return b;
        }

        @Bean
        FilterRegistrationBean<Filter> filterB() {
            FilterRegistrationBean<Filter> b = new FilterRegistrationBean<>(loggingFilter("필터B"));
            b.addUrlPatterns("/*");
            b.setOrder(2);
            return b;
        }

        @Override
        public void addInterceptors(InterceptorRegistry r) {
            r.addInterceptor(loggingInterceptor("X")).addPathPatterns("/orders/**");
            r.addInterceptor(loggingInterceptor("Y")).addPathPatterns("/orders/**");
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class LoginConfig implements WebMvcConfigurer {
        @Bean
        FilterRegistrationBean<Filter> filter() {
            FilterRegistrationBean<Filter> b = new FilterRegistrationBean<>(loggingFilter("필터"));
            b.addUrlPatterns("/*");
            return b;
        }

        @Override
        public void addInterceptors(InterceptorRegistry r) {
            r.addInterceptor(new LoginInterceptor()).addPathPatterns("/orders/**").excludePathPatterns("/orders/public");
            r.addInterceptor(loggingInterceptor("X")).addPathPatterns("/orders/**").excludePathPatterns("/orders/public");
        }
    }

    /** @Component만 붙이고 addInterceptors에 등록하지 않은 인터셉터 */
    @Component
    static class ForgottenInterceptor implements HandlerInterceptor {
        static final AtomicInteger CALLS = new AtomicInteger();

        @Override
        public boolean preHandle(HttpServletRequest req, HttpServletResponse res, Object handler) {
            CALLS.incrementAndGet();
            return true;
        }
    }

    /** 필터와 인터셉터가 불릴 때 자기를 부른 메서드를 함께 기록한다 */
    @Configuration(proxyBeanMethods = false)
    static class WhoCallsConfig implements WebMvcConfigurer {
        @Bean
        FilterRegistrationBean<Filter> filter() {
            FilterRegistrationBean<Filter> b = new FilterRegistrationBean<>((req, res, chain) -> {
                LOG.add("필터 앞 ← " + callers(1));
                chain.doFilter(req, res);
                LOG.add("필터 뒤");
            });
            b.addUrlPatterns("/*");
            return b;
        }

        @Override
        public void addInterceptors(InterceptorRegistry r) {
            r.addInterceptor(new HandlerInterceptor() {
                @Override
                public boolean preHandle(HttpServletRequest req, HttpServletResponse res, Object handler) {
                    LOG.add("preHandle ← " + callers(2));
                    return true;
                }

                @Override
                public void postHandle(HttpServletRequest req, HttpServletResponse res, Object handler, ModelAndView mv) {
                    LOG.add("postHandle ← " + callers(2));
                }

                @Override
                public void afterCompletion(HttpServletRequest req, HttpServletResponse res, Object handler, Exception ex) {
                    LOG.add("afterCompletion ← " + callers(2));
                }
            }).addPathPatterns("/orders/**");
        }
    }

    /** 인터셉터 X는 통과시키고 Y는 preHandle에서 false를 돌려준다 */
    @Configuration(proxyBeanMethods = false)
    static class SecondStopsConfig implements WebMvcConfigurer {
        @Bean
        FilterRegistrationBean<Filter> filter() {
            FilterRegistrationBean<Filter> b = new FilterRegistrationBean<>(loggingFilter("필터"));
            b.addUrlPatterns("/*");
            return b;
        }

        @Override
        public void addInterceptors(InterceptorRegistry r) {
            r.addInterceptor(loggingInterceptor("X")).addPathPatterns("/orders/**");
            HandlerInterceptor y = loggingInterceptor("Y");
            r.addInterceptor(new HandlerInterceptor() {
                @Override
                public boolean preHandle(HttpServletRequest req, HttpServletResponse res, Object handler) {
                    LOG.add("Y preHandle → false");
                    return false;
                }

                @Override
                public void postHandle(HttpServletRequest req, HttpServletResponse res, Object handler, ModelAndView mv)
                        throws Exception {
                    y.postHandle(req, res, handler, mv);
                }

                @Override
                public void afterCompletion(HttpServletRequest req, HttpServletResponse res, Object handler, Exception ex)
                        throws Exception {
                    y.afterCompletion(req, res, handler, ex);
                }
            }).addPathPatterns("/orders/**");
        }
    }

    /** 문제 fi-second-false: 인터셉터 A, B, C 가운데 가운데의 B가 false를 돌려준다 */
    @Configuration(proxyBeanMethods = false)
    static class MiddleStopsConfig implements WebMvcConfigurer {
        @Override
        public void addInterceptors(InterceptorRegistry r) {
            r.addInterceptor(loggingInterceptor("A")).addPathPatterns("/orders/**");
            r.addInterceptor(new HandlerInterceptor() {
                @Override
                public boolean preHandle(HttpServletRequest req, HttpServletResponse res, Object handler) {
                    LOG.add("B preHandle");
                    return false;
                }

                @Override
                public void afterCompletion(HttpServletRequest req, HttpServletResponse res, Object handler, Exception ex) {
                    LOG.add("B afterCompletion");
                }
            }).addPathPatterns("/orders/**");
            r.addInterceptor(loggingInterceptor("C")).addPathPatterns("/orders/**");
        }
    }

    /** chain.doFilter를 부르지 않는 필터 */
    @Configuration(proxyBeanMethods = false)
    static class NoChainConfig {
        @Bean
        FilterRegistrationBean<Filter> filter() {
            FilterRegistrationBean<Filter> b = new FilterRegistrationBean<>((req, res, chain) -> {
                LOG.add("필터 앞");
                LOG.add("필터 뒤");
            });
            b.addUrlPatterns("/*");
            return b;
        }
    }

    /** 본문을 기록하려고 필터에서 먼저 읽어 버리는 필터 (흔한 실수) */
    @Configuration(proxyBeanMethods = false)
    static class BodyReadConfig {
        @Bean
        FilterRegistrationBean<Filter> filter() {
            FilterRegistrationBean<Filter> b = new FilterRegistrationBean<>((req, res, chain) -> {
                String body = new String(req.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                LOG.add("필터가 읽은 본문: " + body);
                chain.doFilter(req, res);
                LOG.add("필터 뒤");
            });
            b.addUrlPatterns("/*");
            return b;
        }
    }

    /** 요청을 ContentCachingRequestWrapper로 감싸 넘기고, 컨트롤러가 읽은 본문을 뒤에서 기록한다 (고친 코드) */
    @Configuration(proxyBeanMethods = false)
    static class BodyCacheConfig {
        @Bean
        FilterRegistrationBean<Filter> filter() {
            FilterRegistrationBean<Filter> b = new FilterRegistrationBean<>((req, res, chain) -> {
                var wrapped = new ContentCachingRequestWrapper((HttpServletRequest) req, 10_000);
                try {
                    chain.doFilter(wrapped, res);
                } finally {
                    LOG.add("필터가 뒤에서 남긴 본문: "
                            + new String(wrapped.getContentAsByteArray(), StandardCharsets.UTF_8));
                    LOG.add("필터 뒤");
                }
            });
            b.addUrlPatterns("/*");
            return b;
        }
    }

    /** 처리하지 않은 예외가 필터에 올라올 때의 예외 메시지와, finally에서 본 응답 상태를 기록한다 */
    @Configuration(proxyBeanMethods = false)
    static class StatusInFinallyConfig {
        @Bean
        FilterRegistrationBean<Filter> filter() {
            FilterRegistrationBean<Filter> b = new FilterRegistrationBean<>((req, res, chain) -> {
                LOG.add("필터 앞");
                try {
                    chain.doFilter(req, res);
                } catch (ServletException e) {
                    LOG.add("필터가 본 예외: " + e.getClass().getSimpleName() + ": " + e.getMessage());
                    throw e;
                } finally {
                    LOG.add("필터 뒤 (finally에서 본 상태: " + ((HttpServletResponse) res).getStatus() + ")");
                }
            });
            b.addUrlPatterns("/*");
            return b;
        }
    }

    /** 처리 시간 필터를 두 가지로: 일반 Filter를 에러 디스패치까지 걸어 둔 것, 기본 설정의 OncePerRequestFilter */
    @Configuration(proxyBeanMethods = false)
    static class TimingTwiceConfig {
        @Bean
        FilterRegistrationBean<Filter> plainTiming() {
            FilterRegistrationBean<Filter> b = new FilterRegistrationBean<>((req, res, chain) -> {
                try {
                    chain.doFilter(req, res);
                } finally {
                    HttpServletRequest r = (HttpServletRequest) req;
                    LOG.add("일반 Filter: " + r.getMethod() + " " + r.getRequestURI() + " "
                            + ((HttpServletResponse) res).getStatus() + " (" + r.getDispatcherType() + ")");
                }
            });
            b.addUrlPatterns("/*");
            b.setDispatcherTypes(DispatcherType.REQUEST, DispatcherType.ERROR);
            return b;
        }

        @Bean
        FilterRegistrationBean<OncePerRequestFilter> onceTiming() {
            // 디스패치 종류를 정하지 않았다. 스프링 부트는 OncePerRequestFilter를 모든 디스패치에 건다
            return new FilterRegistrationBean<>(new OncePerRequestFilter() {
                @Override
                protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
                        throws ServletException, IOException {
                    try {
                        chain.doFilter(req, res);
                    } finally {
                        LOG.add("OncePerRequestFilter: " + req.getMethod() + " " + req.getRequestURI() + " "
                                + res.getStatus() + " (" + req.getDispatcherType() + ")");
                    }
                }
            });
        }

        @Bean
        FilterRegistrationBean<OncePerRequestFilter> onceButErrorToo() {
            // 에러 디스패치를 건너뛰지 않게 한 OncePerRequestFilter. 에러 디스패치에도 불리면 등록이 모든 디스패치라는 뜻이다
            return new FilterRegistrationBean<>(new OncePerRequestFilter() {
                @Override
                protected boolean shouldNotFilterErrorDispatch() {
                    return false;
                }

                @Override
                protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
                        throws ServletException, IOException {
                    LOG.add("에러 디스패치를 건너뛰지 않게 한 OncePerRequestFilter: " + req.getDispatcherType());
                    chain.doFilter(req, res);
                }
            });
        }
    }

    /** 레슨 "실무에서는"의 처리 시간 필터. failed로 예외가 올라왔는지 본다 (고친 코드) */
    @Component
    static class TimingFilter extends OncePerRequestFilter {
        @Override
        protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
                throws ServletException, IOException {
            // 걸린 시간은 실행마다 달라서 기록에서 뺐다
            boolean failed = true;
            try {
                chain.doFilter(req, res);
                failed = false;
            } finally {
                int status = failed ? 500 : res.getStatus();
                LOG.add("TimingFilter: " + req.getMethod() + " " + req.getRequestURI() + " " + status);
            }
        }
    }

    /** finally에서 res.getStatus()를 그대로 읽는 처리 시간 필터 (흔한 실수) */
    @Component
    static class NaiveTimingFilter extends OncePerRequestFilter {
        @Override
        protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
                throws ServletException, IOException {
            try {
                chain.doFilter(req, res);
            } finally {
                LOG.add("NaiveTimingFilter: " + req.getMethod() + " " + req.getRequestURI() + " " + res.getStatus());
            }
        }
    }

    /** @Component를 붙인 Filter. 스프링 부트가 알아서 톰캣에 등록한다 */
    @Component
    static class ComponentLogFilter implements Filter {
        static final AtomicInteger CALLS = new AtomicInteger();

        @Override
        public void doFilter(ServletRequest req, ServletResponse res, FilterChain chain)
                throws IOException, ServletException {
            CALLS.incrementAndGet();
            chain.doFilter(req, res);
        }
    }

    /** 인터셉터를 MappedInterceptor로 감싸 빈으로 둔 설정. 핸들러 매핑은 이 타입의 빈은 찾아 쓴다 */
    @Configuration(proxyBeanMethods = false)
    static class MappedInterceptorBeanConfig {
        static final AtomicInteger CALLS = new AtomicInteger();

        @Bean
        MappedInterceptor mappedLogInterceptor() {
            return new MappedInterceptor(new String[] {"/orders/**"}, new HandlerInterceptor() {
                @Override
                public boolean preHandle(HttpServletRequest req, HttpServletResponse res, Object handler) {
                    CALLS.incrementAndGet();
                    return true;
                }
            });
        }
    }

    private static List<String> call(MiniWeb web, String path, String user) {
        var b = web.request(path).GET();
        if (user != null) {
            b.header("X-User", user);
        }
        return call(web, b);
    }

    private static List<String> call(MiniWeb web, java.net.http.HttpRequest.Builder b) {
        LOG.clear();
        int status = web.exchange(b).statusCode();
        // 응답 바이트는 afterCompletion과 필터 뒤보다 먼저 클라이언트에 닿을 수 있다.
        // 서버 스레드가 가장 바깥 필터의 뒤를 기록할 때까지 기다린 뒤 읽는다(CI에서 가끔 끝이 잘렸다)
        waitFor(l -> l.startsWith("필터 뒤") || l.equals("필터A 뒤"));
        List<String> copy = new ArrayList<>(LOG);
        copy.add("→ 응답 " + status);
        return copy;
    }

    /** 서버 스레드가 조건에 맞는 줄을 기록할 때까지 5초까지 기다린다 */
    private static void waitFor(java.util.function.Predicate<String> line) {
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (System.nanoTime() < deadline) {
            synchronized (LOG) {
                if (LOG.stream().anyMatch(line)) {
                    return;
                }
            }
            Thread.onSpinWait();
        }
    }

    @Test
    @DisplayName("정상 요청: 필터 앞, preHandle, 컨트롤러, postHandle, afterCompletion, 필터 뒤")
    void normalOrder() {
        try (MiniWeb web = MiniWeb.start(OrderController.class, OneOfEach.class)) {
            List<String> log = call(web, "/orders/1", null);

            assertThat(log).containsExactly("필터 앞", "인터셉터 preHandle", "컨트롤러", "인터셉터 postHandle",
                    "인터셉터 afterCompletion", "필터 뒤", "→ 응답 200");
            CiOutput.record(LESSON, "normal", "GET /orders/1\n" + String.join("\n", log));
        }
    }

    @Test
    @DisplayName("인터셉터를 건 경로 밖의 없는 경로에는 필터만 불리고 인터셉터는 불리지 않는다")
    void notFoundOnlyFilter() {
        try (MiniWeb web = MiniWeb.start(OrderController.class, OneOfEach.class)) {
            List<String> log = call(web, "/no-such-path", null);

            assertThat(log).doesNotContain("인터셉터 preHandle");
            assertThat(log).contains("필터 앞", "필터 뒤", "→ 응답 404");
            CiOutput.record(LESSON, "not-found", "GET /no-such-path\n" + String.join("\n", log));
        }
    }

    @Test
    @DisplayName("인터셉터 경로 안의 없는 주소(404)에는 정적 자원 핸들러가 잡혀 preHandle이 불린다. 메서드가 안 맞는 주소(405)에는 불리지 않는다")
    void unmappedInsideInterceptorPath() {
        try (MiniWeb web = MiniWeb.start(OrderController.class, OneOfEachShowingHandler.class)) {
            List<String> notFound = call(web, "/orders/nope/nope", null);
            List<String> wrongMethod = call(web, web.request("/orders/1")
                    .POST(java.net.http.HttpRequest.BodyPublishers.noBody()));

            assertThat(notFound).containsExactly("필터 앞", "인터셉터 preHandle (handler: ResourceHttpRequestHandler)",
                    "인터셉터 afterCompletion", "필터 뒤", "→ 응답 404");
            assertThat(wrongMethod).containsExactly("필터 앞", "필터 뒤", "→ 응답 405");
            CiOutput.record(LESSON, "not-found-inside", "GET /orders/nope/nope (인터셉터는 /orders/**)\n"
                    + String.join("\n", notFound)
                    + "\n\nPOST /orders/1 (GET만 받는 주소)\n" + String.join("\n", wrongMethod));
        }
    }

    @Test
    @DisplayName("필터 둘과 인터셉터 둘: 앞쪽은 정한 순서, 뒤쪽은 반대 순서")
    void twoOfEachOrder() {
        try (MiniWeb web = MiniWeb.start(OrderController.class, TwoOfEach.class)) {
            List<String> log = call(web, "/orders/1", null);

            assertThat(log).containsExactly("필터A 앞", "필터B 앞", "X preHandle", "Y preHandle", "컨트롤러",
                    "Y postHandle", "X postHandle", "Y afterCompletion", "X afterCompletion", "필터B 뒤", "필터A 뒤", "→ 응답 200");
            CiOutput.record(LESSON, "two-of-each", String.join("\n", log));
        }
    }

    @Test
    @DisplayName("@Component만 붙이고 등록하지 않은 인터셉터는 불리지 않는다")
    void forgottenInterceptor() {
        ForgottenInterceptor.CALLS.set(0);
        try (MiniWeb web = MiniWeb.start(OrderController.class, ForgottenInterceptor.class)) {
            // 필터가 없는 앱이라 call의 기다림을 쓰지 않는다
            web.exchange(web.request("/orders/1").GET());

            assertThat(web.context().getBeansOfType(ForgottenInterceptor.class)).hasSize(1);
            assertThat(ForgottenInterceptor.CALLS.get()).isZero();
            CiOutput.record(LESSON, "forgotten", "ForgottenInterceptor 빈: " + web.context().getBeansOfType(ForgottenInterceptor.class).size()
                    + "개\nGET /orders/1 뒤 preHandle 호출: " + ForgottenInterceptor.CALLS.get() + "번");
        }
        // 핸들러 매핑이 빈에서 찾아 담는 것은 MappedInterceptor 타입뿐이다
        MappedInterceptorBeanConfig.CALLS.set(0);
        try (MiniWeb web = MiniWeb.start(OrderController.class, MappedInterceptorBeanConfig.class)) {
            web.exchange(web.request("/orders/1").GET());

            assertThat(MappedInterceptorBeanConfig.CALLS.get()).isEqualTo(1);
            CiOutput.record(LESSON, "mapped-bean", "MappedInterceptor로 감싼 빈\nGET /orders/1 뒤 preHandle 호출: "
                    + MappedInterceptorBeanConfig.CALLS.get() + "번");
        }
    }

    @Test
    @DisplayName("@LoginRequired 메서드에 X-User가 없으면 preHandle이 false: 401, 컨트롤러와 postHandle은 없고 필터 뒤는 있다. exclude 경로에는 안 걸린다")
    void loginInterceptor() {
        try (MiniWeb web = MiniWeb.start(OrderController.class, LoginConfig.class)) {
            List<String> blocked = call(web, "/orders/mine", null);
            List<String> allowed = call(web, "/orders/mine", "kim");
            List<String> plain = call(web, "/orders/1", null);
            List<String> excluded = call(web, "/orders/public", null);

            assertThat(blocked).containsExactly("필터 앞", "로그인 검사: 막음", "필터 뒤", "→ 응답 401");
            assertThat(allowed).contains("컨트롤러(mine)", "→ 응답 200");
            assertThat(plain).contains("컨트롤러", "→ 응답 200");
            assertThat(excluded).doesNotContain("X preHandle");
            CiOutput.record(LESSON, "login", "GET /orders/mine (X-User 없음)\n" + String.join("\n", blocked)
                    + "\n\nGET /orders/mine (X-User: kim)\n" + String.join("\n", allowed)
                    + "\n\nGET /orders/1 (@LoginRequired 없음, X-User 없음)\n" + String.join("\n", plain));
            CiOutput.record(LESSON, "exclude", "GET /orders/public (excludePathPatterns)\n" + String.join("\n", excluded));
        }
    }

    @Test
    @DisplayName("컨트롤러 예외: postHandle은 없고 afterCompletion은 예외를 받는다. 처리하지 않은 예외는 필터까지 올라오고, @ExceptionHandler가 처리한 예외는 올라오지 않는다")
    void exceptionPath() {
        try (MiniWeb web = MiniWeb.start(OrderController.class, OneOfEach.class)) {
            List<String> unhandled = call(web, "/orders/boom", null);
            List<String> handled = call(web, "/orders/missing", null);

            assertThat(unhandled).doesNotContain("인터셉터 postHandle");
            assertThat(unhandled).contains("인터셉터 afterCompletion (예외: IllegalStateException)");
            assertThat(unhandled).anyMatch(l -> l.startsWith("필터가 예외를 봄"));
            assertThat(handled).noneMatch(l -> l.startsWith("필터가 예외를 봄"));
            assertThat(handled).contains("→ 응답 404");
            CiOutput.record(LESSON, "exception", "GET /orders/boom (처리하지 않은 예외)\n" + String.join("\n", unhandled)
                    + "\n\nGET /orders/missing (@ExceptionHandler가 404로 바꿈)\n" + String.join("\n", handled));
        }
    }

    @Test
    @DisplayName("필터는 톰캣의 ApplicationFilterChain이, 인터셉터는 DispatcherServlet이 HandlerExecutionChain으로 부른다")
    void whoCalls() {
        try (MiniWeb web = MiniWeb.start(OrderController.class, WhoCallsConfig.class)) {
            List<String> log = call(web, "/orders/1", null);

            assertThat(log.get(0)).contains("ApplicationFilterChain.internalDoFilter (톰캣)");
            assertThat(log).anyMatch(l -> l.startsWith("preHandle ← HandlerExecutionChain.applyPreHandle (스프링)"
                    + " ← DispatcherServlet.doDispatch"));
            assertThat(log).anyMatch(l -> l.startsWith("postHandle ← HandlerExecutionChain.applyPostHandle"));
            assertThat(log).anyMatch(l -> l.startsWith("afterCompletion ← HandlerExecutionChain.triggerAfterCompletion"));
            CiOutput.record(LESSON, "who-calls", "GET /orders/1\n" + String.join("\n", log));
        }
    }

    @Test
    @DisplayName("둘째 인터셉터의 preHandle이 false면 컨트롤러와 postHandle은 없고, 앞에서 통과한 인터셉터의 afterCompletion만 불린다")
    void secondInterceptorStops() {
        try (MiniWeb web = MiniWeb.start(OrderController.class, SecondStopsConfig.class)) {
            List<String> log = call(web, "/orders/1", null);

            assertThat(log).containsExactly("필터 앞", "X preHandle", "Y preHandle → false", "X afterCompletion",
                    "필터 뒤", "→ 응답 200");
            CiOutput.record(LESSON, "second-false", "GET /orders/1 (X, Y 순서로 등록. Y가 false)\n" + String.join("\n", log));
        }
    }

    @Test
    @DisplayName("인터셉터 A, B, C에서 B가 false면 C와 컨트롤러는 불리지 않고 A의 afterCompletion만 불린다")
    void middleInterceptorStops() {
        try (MiniWeb web = MiniWeb.start(OrderController.class, MiddleStopsConfig.class)) {
            LOG.clear();
            web.exchange(web.request("/orders/1").GET());
            waitFor(l -> l.equals("A afterCompletion"));

            assertThat(LOG).containsExactly("A preHandle", "B preHandle", "A afterCompletion");
        }
    }

    @Test
    @DisplayName("chain.doFilter를 부르지 않는 필터 뒤로는 아무것도 불리지 않는다. 응답은 빈 200이다")
    void filterWithoutChain() {
        try (MiniWeb web = MiniWeb.start(OrderController.class, NoChainConfig.class)) {
            LOG.clear();
            var res = web.exchange(web.request("/orders/1").GET());
            waitFor(l -> l.equals("필터 뒤"));

            assertThat(LOG).containsExactly("필터 앞", "필터 뒤");
            assertThat(res.statusCode()).isEqualTo(200);
            assertThat(res.body()).isEmpty();
            CiOutput.record(LESSON, "no-chain", "GET /orders/1\n" + String.join("\n", LOG)
                    + "\n→ 응답 " + res.statusCode() + ", 본문 길이 " + res.body().length());
        }
    }

    @Test
    @DisplayName("필터가 본문을 먼저 읽으면 @RequestBody는 400. ContentCachingRequestWrapper로 감싸 넘기면 컨트롤러가 읽고 필터는 뒤에서 남긴다")
    void bodyReadInFilter() {
        String json = "{\"item\":\"latte\"}";
        try (MiniWeb web = MiniWeb.start(OrderController.class, BodyReadConfig.class)) {
            LOG.clear();
            var res = web.exchange(web.request("/orders")
                    .header("Content-Type", "application/json")
                    .POST(java.net.http.HttpRequest.BodyPublishers.ofString(json)));
            waitFor(l -> l.equals("필터 뒤"));

            assertThat(res.statusCode()).isEqualTo(400);
            assertThat(LOG).noneMatch(l -> l.startsWith("컨트롤러"));
            assertThat(res.body()).contains("Required request body is missing");
            String message = res.body().replaceAll("^.*\"message\":\"([^\"]*)\".*$", "$1")
                    .replace("lab.devlessons.filterinterceptor.FilterInterceptorTest$", "");
            CiOutput.record(LESSON, "body-read", "POST /orders " + json + "\n" + String.join("\n", LOG)
                    + "\n→ 응답 " + res.statusCode() + "\nmessage: " + message);
        }
        try (MiniWeb web = MiniWeb.start(OrderController.class, BodyCacheConfig.class)) {
            LOG.clear();
            var res = web.exchange(web.request("/orders")
                    .header("Content-Type", "application/json")
                    .POST(java.net.http.HttpRequest.BodyPublishers.ofString(json)));
            waitFor(l -> l.equals("필터 뒤"));

            assertThat(res.statusCode()).isEqualTo(200);
            assertThat(LOG).containsExactly("컨트롤러가 받은 본문: " + json, "필터가 뒤에서 남긴 본문: " + json, "필터 뒤");
            CiOutput.record(LESSON, "body-cached", "POST /orders " + json + "\n" + String.join("\n", LOG)
                    + "\n→ 응답 " + res.statusCode());
        }
    }

    @Test
    @DisplayName("처리하지 않은 예외는 필터에 ServletException(Request processing failed)으로 오고, 그때 필터가 보는 응답 상태는 아직 500이 아니다")
    void unhandledExceptionInFilter() {
        try (MiniWeb web = MiniWeb.start(OrderController.class, StatusInFinallyConfig.class)) {
            List<String> log = call(web, "/orders/boom", null);

            assertThat(log).anyMatch(l -> l.contains(
                    "ServletException: Request processing failed: java.lang.IllegalStateException: 주문 처리 실패"));
            assertThat(log).contains("필터 뒤 (finally에서 본 상태: 200)", "→ 응답 500");
            CiOutput.record(LESSON, "servlet-exception", "GET /orders/boom\n" + String.join("\n", log));
        }
    }

    @Test
    @DisplayName("에러 디스패치에도 건 일반 필터는 /error로 한 번 더 불려 기록이 두 줄이다. OncePerRequestFilter는 스프링 부트가 모든 디스패치에 걸어도 한 번만 남긴다")
    void timingTwice() {
        try (MiniWeb web = MiniWeb.start(OrderController.class, TimingTwiceConfig.class)) {
            LOG.clear();
            int status = web.exchange(web.request("/orders/boom").GET()).statusCode();
            // 에러 디스패치는 처음 요청의 필터 줄이 다 끝난 뒤 같은 스레드에서 일어난다
            waitFor(l -> l.startsWith("일반 Filter") && l.endsWith("(ERROR)"));

            List<String> log = new ArrayList<>(LOG);
            assertThat(status).isEqualTo(500);
            assertThat(log).filteredOn(l -> l.startsWith("일반 Filter")).hasSize(2);
            assertThat(log).filteredOn(l -> l.startsWith("OncePerRequestFilter")).hasSize(1);
            assertThat(log).contains("에러 디스패치를 건너뛰지 않게 한 OncePerRequestFilter: ERROR");
            CiOutput.record(LESSON, "once", "GET /orders/boom → " + status + "\n"
                    + log.stream().filter(l -> !l.startsWith("에러 디스패치를")).collect(Collectors.joining("\n")));
            CiOutput.record(LESSON, "once-registration", String.join("\n",
                    log.stream().filter(l -> l.startsWith("에러 디스패치를")).toList()));
        }
    }

    @Test
    @DisplayName("처리하지 않은 예외가 지나갈 때 필터의 finally에서 본 상태는 200이다. 예외가 올라왔는지 따로 보면 500을 남긴다")
    void timingFilterStatus() {
        try (MiniWeb web = MiniWeb.start(OrderController.class, NaiveTimingFilter.class, TimingFilter.class)) {
            List<String> out = new ArrayList<>();
            for (String[] req : new String[][] {{"GET", "/orders/1"}, {"GET", "/orders/boom"},
                    {"GET", "/no-such-path"}, {"POST", "/orders/1"}}) {
                LOG.clear();
                var b = web.request(req[1]);
                b = req[0].equals("GET") ? b.GET() : b.POST(java.net.http.HttpRequest.BodyPublishers.noBody());
                int status = web.exchange(b).statusCode();
                waitFor(l -> l.startsWith("NaiveTimingFilter"));
                waitFor(l -> l.startsWith("TimingFilter"));
                List<String> lines = new ArrayList<>(LOG);
                out.add(req[0] + " " + req[1] + " → 실제 응답 " + status);
                lines.stream().filter(l -> l.contains("TimingFilter")).sorted().forEach(l -> out.add("  " + l));
                if (req[1].equals("/orders/boom")) {
                    assertThat(lines).contains("NaiveTimingFilter: GET /orders/boom 200", "TimingFilter: GET /orders/boom 500");
                }
            }
            assertThat(out).contains("  TimingFilter: GET /no-such-path 404", "  TimingFilter: POST /orders/1 405");
            CiOutput.record(LESSON, "timing-status", String.join("\n", out));
        }
    }

    @Test
    @DisplayName("@Component를 붙인 Filter는 스프링 부트가 /*에 등록한다")
    void componentFilterIsRegistered() {
        ComponentLogFilter.CALLS.set(0);
        try (MiniWeb web = MiniWeb.start(OrderController.class, ComponentLogFilter.class)) {
            web.exchange(web.request("/orders/1").GET());
            web.exchange(web.request("/no-such-path").GET());
            var ctx = (org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext) web.context();
            var registration = ctx.getServletContext().getFilterRegistrations().values().stream()
                    .filter(r -> r.getClassName().endsWith("ComponentLogFilter"))
                    .findFirst().orElseThrow();

            assertThat(registration.getUrlPatternMappings()).containsExactly("/*");
            assertThat(ComponentLogFilter.CALLS.get()).isEqualTo(2);
            CiOutput.record(LESSON, "component-filter", "톰캣에 등록된 ComponentLogFilter의 경로: "
                    + registration.getUrlPatternMappings() + "\nGET /orders/1, GET /no-such-path 뒤 호출: "
                    + ComponentLogFilter.CALLS.get() + "번");
        }
    }
}
