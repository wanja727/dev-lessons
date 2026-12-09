package lab.devlessons.servlettomcat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletContext;
import jakarta.servlet.ServletRegistration;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;
import lab.devlessons.support.CiOutput;
import lab.devlessons.support.MiniWeb;
import org.apache.catalina.Container;
import org.apache.catalina.connector.Connector;
import org.apache.coyote.AbstractProtocol;
import org.apache.tomcat.util.threads.ThreadPoolExecutor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.web.embedded.EmbeddedWebServerFactoryCustomizerAutoConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.web.embedded.tomcat.TomcatWebServer;
import org.springframework.boot.web.servlet.ServletContextInitializer;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.boot.web.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.servlet.DispatcherServlet;

/** 레슨 "서블릿과 톰캣"(S1)의 주장을 내장 톰캣으로 띄운 작은 앱으로 확인한다. DB 설정은 켜지 않는다. */
class ServletTomcatTest {

    private static final String LESSON = "servlet-tomcat";

    /** 필터가 요청마다 넣는 값. 레슨 질문 2의 "필터에서 ThreadLocal에 요청 id를 넣었어요" */
    static final ThreadLocal<String> REQUEST_ID = new ThreadLocal<>();

    /** 레슨 실무에서는의 "흔한 실수 2": 필터가 넣는 로그인 사용자 */
    static final ThreadLocal<String> CURRENT_USER = new ThreadLocal<>();

    /** 레슨의 코드 thread와 같다 */
    @RestController
    static class OrderController {

        static final Map<String, CountDownLatch> GATES = new ConcurrentHashMap<>();

        @GetMapping("/orders/{id}")
        String order(@PathVariable long id) {
            return "order " + id + " on " + Thread.currentThread().getName();
        }

        /** 이 메서드를 실행하는 스레드가 어느 코드를 거쳐 여기까지 왔는지 돌려준다 (안쪽이 먼저) */
        @GetMapping("/orders/{id}/call-path")
        String callPath(@PathVariable long id) {
            return StackWalker.getInstance().walk(s -> s
                    .map(f -> simple(f.getClassName()) + "." + f.getMethodName())
                    .collect(Collectors.joining("\n")));
        }

        /** 두 요청이 서로를 기다리게 해서 동시에 처리 중인 것을 보장한다 */
        @GetMapping("/together/{gate}")
        String together(@PathVariable String gate) throws InterruptedException {
            CountDownLatch latch = GATES.computeIfAbsent(gate, g -> new CountDownLatch(2));
            latch.countDown();
            latch.await(5, TimeUnit.SECONDS);
            return Thread.currentThread().getName();
        }

        /** 레슨의 코드 predict와 같다 */
        @GetMapping("/slow/{id}")
        String slow(@PathVariable long id) throws InterruptedException {
            long entered = System.nanoTime();
            Thread.sleep(1000);
            return entered + " " + Thread.currentThread().getName();
        }

        @GetMapping("/very-slow")
        String verySlow() throws InterruptedException {
            Thread.sleep(3000);
            return "late";
        }

        @GetMapping("/same-thread")
        String sameThread(@RequestAttribute("filterThread") String filterThread) {
            return "필터: " + filterThread + "\n컨트롤러: " + Thread.currentThread().getName();
        }

        /** 같은 요청의 컨트롤러와, 컨트롤러가 만든 새 스레드에서 ThreadLocal 값을 읽는다 */
        @GetMapping("/thread-bound")
        String threadBound() throws InterruptedException {
            String here = "컨트롤러의 스레드\n"
                    + "  필터가 넣은 요청 id: " + REQUEST_ID.get() + "\n"
                    + "  RequestContextHolder의 요청: "
                    + (RequestContextHolder.getRequestAttributes() != null ? "있음" : "없음");
            String[] there = new String[2];
            Thread worker = new Thread(() -> {
                there[0] = String.valueOf(REQUEST_ID.get());
                try {
                    RequestContextHolder.currentRequestAttributes();
                    there[1] = "있음";
                } catch (IllegalStateException e) {
                    there[1] = e.getClass().getSimpleName() + ": " + e.getMessage();
                }
            });
            worker.start();
            worker.join();
            return here + "\nnew Thread로 만든 스레드\n"
                    + "  필터가 넣은 요청 id: " + there[0] + "\n"
                    + "  RequestContextHolder.currentRequestAttributes()\n"
                    + "  → " + there[1];
        }

        @GetMapping("/me")
        String me() {
            return CURRENT_USER.get() + " " + Thread.currentThread().getName();
        }
    }

    /** 외부 결제 서버를 타임아웃 없이 부르는 컨트롤러. 레슨 실무에서는의 코드 noTimeout과 같은 처지다 */
    @RestController
    static class PayController {
        static volatile String pgUrl;

        @GetMapping("/pay")
        String pay() {
            // 스프링 부트 웹 스타터만 쓰는 앱의 RestClient.create()와 같은 요청 팩토리. 타임아웃은 정하지 않는다
            RestClient client = RestClient.builder()
                    .baseUrl(pgUrl)
                    .requestFactory(new JdkClientHttpRequestFactory())
                    .build();
            return client.get().uri("/approve").retrieve().body(String.class);
        }
    }

    /** 3초 걸리는 결제 서버 */
    @RestController
    static class SlowPgController {
        static final AtomicInteger CALLS = new AtomicInteger();

        @GetMapping("/approve")
        String approve() throws InterruptedException {
            CALLS.incrementAndGet();
            Thread.sleep(3000);
            return "approved";
        }
    }

    /** 필터에서 본 스레드 이름을 요청에 담아 컨트롤러로 넘긴다 */
    @Configuration(proxyBeanMethods = false)
    static class ThreadFilterConfig {
        @Bean
        Filter threadFilter() {
            return (ServletRequest req, ServletResponse res, FilterChain chain) -> {
                req.setAttribute("filterThread", Thread.currentThread().getName());
                chain.doFilter(req, res);
            };
        }
    }

    /** 요청 id를 ThreadLocal에 넣고, 요청이 끝나면 지운다 */
    @Configuration(proxyBeanMethods = false)
    static class RequestIdFilterConfig {
        @Bean
        Filter requestIdFilter() {
            return (ServletRequest req, ServletResponse res, FilterChain chain) -> {
                REQUEST_ID.set(((HttpServletRequest) req).getHeader("X-Request-Id"));
                try {
                    chain.doFilter(req, res);
                } finally {
                    REQUEST_ID.remove();
                }
            };
        }
    }

    /** 흔한 실수: 헤더가 있을 때만 넣고 지우지 않는다 */
    @Configuration(proxyBeanMethods = false)
    static class LeakyUserFilterConfig {
        @Bean
        Filter leakyUserFilter() {
            return (ServletRequest req, ServletResponse res, FilterChain chain) -> {
                String user = ((HttpServletRequest) req).getHeader("X-User");
                if (user != null) {
                    CURRENT_USER.set(user);
                }
                chain.doFilter(req, res);
            };
        }
    }

    /** 고친 필터: finally에서 지운다 */
    @Configuration(proxyBeanMethods = false)
    static class CleanUserFilterConfig {
        @Bean
        Filter cleanUserFilter() {
            return (ServletRequest req, ServletResponse res, FilterChain chain) -> {
                String user = ((HttpServletRequest) req).getHeader("X-User");
                if (user != null) {
                    CURRENT_USER.set(user);
                }
                try {
                    chain.doFilter(req, res);
                } finally {
                    CURRENT_USER.remove();
                }
            };
        }
    }

    /** server.tomcat.* 설정을 톰캣에 넣는 자동 설정. 보통 앱에서는 @SpringBootApplication이 켠다 */
    @Configuration(proxyBeanMethods = false)
    @ImportAutoConfiguration(EmbeddedWebServerFactoryCustomizerAutoConfiguration.class)
    static class TomcatSettings {
    }

    /** init과 service와 destroy가 불린 횟수를 센다 */
    static class CountingServlet extends HttpServlet {
        static final AtomicInteger INITS = new AtomicInteger();
        static final AtomicInteger SERVICES = new AtomicInteger();
        static final AtomicInteger DESTROYS = new AtomicInteger();
        static final Set<Integer> INSTANCES = ConcurrentHashMap.newKeySet();

        @Override
        public void init() {
            INITS.incrementAndGet();
        }

        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse res) throws IOException {
            SERVICES.incrementAndGet();
            INSTANCES.add(System.identityHashCode(this));
            res.getWriter().write("hello");
        }

        @Override
        public void destroy() {
            DESTROYS.incrementAndGet();
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class CountingServletConfig {
        @Bean
        ServletRegistrationBean<CountingServlet> counting() {
            return new ServletRegistrationBean<>(new CountingServlet(), "/hello");
        }
    }

    /**
     * 레슨의 코드 stateful과 같은 서블릿. 두 요청이 겹치는 순간을 반드시 만들려고,
     * kim의 audit()은 lee의 요청이 값을 넣을 때까지 기다린다.
     */
    static class GreetingServlet extends HttpServlet {
        static volatile CountDownLatch kimInAudit;
        static volatile CountDownLatch leeWrote;
        private String currentUser;

        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse res) throws IOException {
            currentUser = req.getParameter("user");
            audit(req.getParameter("user"));
            res.setCharacterEncoding("UTF-8");
            res.getWriter().write("안녕하세요 " + currentUser);
        }

        static void audit(String who) {
            if (who.equals("kim")) {
                kimInAudit.countDown();
                await(leeWrote);
            } else {
                leeWrote.countDown();
            }
        }
    }

    /** 고친 서블릿: 지역 변수에 둔다. 겹치는 순간은 위와 똑같이 만든다 */
    static class LocalGreetingServlet extends HttpServlet {
        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse res) throws IOException {
            String currentUser = req.getParameter("user");
            GreetingServlet.audit(req.getParameter("user"));
            res.setCharacterEncoding("UTF-8");
            res.getWriter().write("안녕하세요 " + currentUser);
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class GreetingServletConfig {
        @Bean
        ServletRegistrationBean<GreetingServlet> greeting() {
            return new ServletRegistrationBean<>(new GreetingServlet(), "/greet");
        }

        @Bean
        ServletRegistrationBean<LocalGreetingServlet> localGreeting() {
            return new ServletRegistrationBean<>(new LocalGreetingServlet(), "/greet-local");
        }
    }

    /** 앱이 뜨는 순서를 적는다: 톰캣이 서블릿 등록 단계를 부를 때, 다른 빈을 만들 때 */
    @Configuration(proxyBeanMethods = false)
    static class StartupProbeConfig {
        static final List<String> EVENTS = new CopyOnWriteArrayList<>();
        static volatile int port;

        @Bean
        ServletContextInitializer probeInitializer() {
            return servletContext -> EVENTS.add("톰캣이 서블릿 등록 단계를 부름");
        }

        @Bean
        StartupProbe startupProbe(ServletContext servletContext) {
            return new StartupProbe(servletContext);
        }
    }

    /** 컨트롤러 같은 보통의 빈. 만들어지는 순간 톰캣의 상태를 본다 */
    static class StartupProbe {
        StartupProbe(ServletContext servletContext) {
            Map<String, String> servlets = new TreeMap<>();
            servletContext.getServletRegistrations()
                    .forEach((name, reg) -> servlets.put(name, String.valueOf(reg.getMappings())));
            StartupProbeConfig.EVENTS.add("컨트롤러 같은 다른 빈을 만듦");
            StartupProbeConfig.EVENTS.add("  등록된 서블릿: " + servlets.entrySet().stream()
                    .map(e -> e.getKey() + " → " + e.getValue()).collect(Collectors.joining(", ")));
            StartupProbeConfig.EVENTS.add("  포트로 연결 → " + (canConnect(StartupProbeConfig.port) ? "성공" : "거절됨"));
        }
    }

    private final HttpClient http = HttpClient.newHttpClient();

    @Test
    @DisplayName("컨트롤러는 http-nio-포트-exec-번호 이름의 톰캣 스레드에서 돈다")
    void controllerRunsOnTomcatThread() {
        try (MiniWeb web = MiniWeb.start(OrderController.class)) {
            String body = web.get("/orders/7").body();

            assertThat(body).matches("order 7 on http-nio-[\\w-]+-exec-\\d+");
            CiOutput.record(LESSON, "thread", "GET /orders/7\n→ " + port8080(body));
        }
    }

    @Test
    @DisplayName("요청 처리 스레드는 톰캣의 스레드 풀에서 커넥터, 컨테이너(Engine, Host, Context, Wrapper), 필터, DispatcherServlet을 차례로 거쳐 컨트롤러에 닿는다")
    void callPathFromThreadToController() {
        try (MiniWeb web = MiniWeb.start(OrderController.class)) {
            // StackWalker는 안쪽(지금 메서드)부터 준다. 불린 순서로 읽게 뒤집는다
            List<String> frames = new ArrayList<>(web.get("/orders/7/call-path").body().lines().toList());
            java.util.Collections.reverse(frames);

            List<String> milestones = List.of(
                    "ThreadPoolExecutor.runWorker",
                    "NioEndpoint$SocketProcessor.doRun",
                    "Http11Processor.service",
                    "CoyoteAdapter.service",
                    "StandardEngineValve.invoke",
                    "StandardHostValve.invoke",
                    "StandardContextValve.invoke",
                    "StandardWrapperValve.invoke",
                    "ApplicationFilterChain.doFilter",
                    "HttpServlet.service",
                    "DispatcherServlet.doDispatch",
                    "OrderController.callPath");
            int last = -1;
            for (String m : milestones) {
                int at = frames.indexOf(m);
                assertThat(at).as(m).isGreaterThan(last);
                last = at;
            }

            Map<String, String> groups = new java.util.LinkedHashMap<>();
            groups.put("ThreadPoolExecutor.runWorker", "[톰캣의 스레드 풀]");
            groups.put("NioEndpoint$SocketProcessor.doRun", "[커넥터: 바이트를 HTTP로]");
            groups.put("StandardEngineValve.invoke", "[컨테이너: 앱과 서블릿 찾기]");
            groups.put("ApplicationFilterChain.doFilter", "[필터]");
            groups.put("HttpServlet.service", "[서블릿]");
            groups.put("OrderController.callPath", "[컨트롤러]");
            Set<String> shown = Set.of(
                    "ThreadPoolExecutor.runWorker",
                    "NioEndpoint$SocketProcessor.doRun",
                    "Http11Processor.service",
                    "CoyoteAdapter.service",
                    "StandardEngineValve.invoke",
                    "StandardHostValve.invoke",
                    "StandardContextValve.invoke",
                    "StandardWrapperValve.invoke",
                    "ApplicationFilterChain.doFilter",
                    "FormContentFilter.doFilterInternal",
                    "RequestContextFilter.doFilterInternal",
                    "HttpServlet.service",
                    "DispatcherServlet.doDispatch",
                    "OrderController.callPath");
            StringBuilder sb = new StringBuilder("GET /orders/7/call-path\n먼저 불린 것부터 (줄임)\n");
            boolean servletShown = false;
            for (String f : frames) {
                if (!shown.contains(f)) {
                    continue;
                }
                if (f.equals("HttpServlet.service")) {
                    if (servletShown) {
                        continue; // HttpServlet.service는 FrameworkServlet을 거쳐 두 번 나온다. 처음 것만 보인다
                    }
                    servletShown = true;
                }
                if (groups.containsKey(f) && !sb.toString().contains(groups.get(f))) {
                    sb.append(groups.get(f)).append('\n');
                }
                sb.append("  ").append(f).append('\n');
            }
            CiOutput.record(LESSON, "call-path", sb.toString().strip());
        }
    }

    @Test
    @DisplayName("스프링 부트는 톰캣을 만들어 서블릿을 등록한 뒤 컨트롤러 같은 다른 빈을 만들고, 빈을 다 만든 뒤에야 포트를 연다. 컨트롤러가 둘이어도 서블릿은 dispatcherServlet 하나다")
    void portOpensAfterBeansAreReady() throws IOException {
        int port;
        try (ServerSocket free = new ServerSocket(0)) {
            port = free.getLocalPort();
        }
        StartupProbeConfig.EVENTS.clear();
        StartupProbeConfig.port = port;
        try (MiniWeb web = MiniWeb.startWith(new String[] {"server.port=" + port},
                OrderController.class, PayController.class, StartupProbeConfig.class)) {
            boolean afterStart = canConnect(port);
            List<String> events = StartupProbeConfig.EVENTS;

            assertThat(events.indexOf("톰캣이 서블릿 등록 단계를 부름")).isLessThan(events.indexOf("컨트롤러 같은 다른 빈을 만듦"));
            assertThat(events).contains("  등록된 서블릿: dispatcherServlet → [/]", "  포트로 연결 → 거절됨");
            assertThat(afterStart).isTrue();
            StringBuilder sb = new StringBuilder();
            int n = 1;
            for (String e : events) {
                sb.append(e.startsWith("  ") ? e : circled(n++) + " " + e).append('\n');
            }
            sb.append(circled(n)).append(" 앱이 다 뜬 뒤\n  포트로 연결 → ").append(afterStart ? "성공" : "거절됨");
            CiOutput.record(LESSON, "startup", sb.toString());
        }
    }

    @Test
    @DisplayName("앱이 뜬 직후 톰캣에는 연결을 받는 Acceptor 하나, 연결을 지켜보는 Poller 하나, 요청 처리 스레드 10개(min-spare)가 있다")
    void tomcatThreadsAtStartup() {
        try (MiniWeb web = MiniWeb.start(OrderController.class)) {
            String exec = web.get("/orders/7").body().replaceAll(".* on ", "");
            String prefix = exec.substring(0, exec.indexOf("-exec-"));
            List<String> names = Thread.getAllStackTraces().keySet().stream()
                    .map(Thread::getName)
                    .filter(n -> n.startsWith(prefix + "-"))
                    .toList();
            long acceptors = names.stream().filter(n -> n.endsWith("-Acceptor")).count();
            long pollers = names.stream().filter(n -> n.endsWith("-Poller")).count();
            long execs = names.stream().filter(n -> n.contains("-exec-")).count();

            assertThat(acceptors).isEqualTo(1);
            assertThat(pollers).isEqualTo(1);
            assertThat(execs).isEqualTo(10);
            CiOutput.record(LESSON, "tomcat-threads", port8080(
                    "앱이 뜬 직후 톰캣의 스레드\n"
                            + prefix + "-Acceptor  " + acceptors + "개\n"
                            + prefix + "-Poller    " + pollers + "개\n"
                            + prefix + "-exec-번호 " + execs + "개"));
        }
    }

    @Test
    @DisplayName("동시에 처리 중인 두 요청은 서로 다른 스레드에서 돈다")
    void concurrentRequestsUseDifferentThreads() throws Exception {
        try (MiniWeb web = MiniWeb.start(OrderController.class)) {
            CompletableFuture<HttpResponse<String>> a = http.sendAsync(get(web, "/together/g1"), HttpResponse.BodyHandlers.ofString());
            CompletableFuture<HttpResponse<String>> b = http.sendAsync(get(web, "/together/g1"), HttpResponse.BodyHandlers.ofString());
            String ta = a.get(10, TimeUnit.SECONDS).body();
            String tb = b.get(10, TimeUnit.SECONDS).body();

            assertThat(ta).isNotEqualTo(tb);
            CiOutput.record(LESSON, "concurrent", port8080("요청 A → " + ta + "\n요청 B → " + tb));
        }
    }

    @Test
    @DisplayName("한 요청의 필터와 컨트롤러는 같은 스레드에서 돈다")
    void filterAndControllerShareThread() {
        try (MiniWeb web = MiniWeb.start(OrderController.class, ThreadFilterConfig.class)) {
            String body = web.get("/same-thread").body();
            String[] lines = body.split("\n");

            assertThat(lines[0].substring("필터: ".length())).isEqualTo(lines[1].substring("컨트롤러: ".length()));
            CiOutput.record(LESSON, "same-thread", port8080(body));
        }
    }

    @Test
    @DisplayName("필터가 ThreadLocal에 넣은 값과 스프링의 RequestContextHolder는 같은 요청의 컨트롤러에서 보이고, 새 스레드에서는 보이지 않는다")
    void threadLocalStaysOnTheRequestThread() {
        try (MiniWeb web = MiniWeb.start(OrderController.class, RequestIdFilterConfig.class)) {
            HttpResponse<String> res = web.exchange(web.request("/thread-bound").header("X-Request-Id", "a1").GET());
            String body = res.body();

            assertThat(body).contains("컨트롤러의 스레드\n  필터가 넣은 요청 id: a1\n  RequestContextHolder의 요청: 있음");
            assertThat(body).contains("new Thread로 만든 스레드\n  필터가 넣은 요청 id: null");
            assertThat(body).contains("→ IllegalStateException: No thread-bound request found");
            CiOutput.record(LESSON, "thread-bound", body);
        }
    }

    @Test
    @DisplayName("스레드가 하나뿐인 톰캣에서 ThreadLocal을 지우지 않는 필터는 앞 요청의 사용자를 다음 요청에 남긴다. finally에서 지우면 남지 않는다")
    void threadLocalLeaksToNextRequestWithoutRemove() {
        String[] props = {"server.tomcat.threads.max=1", "server.tomcat.threads.min-spare=1"};
        String leakFirst;
        String leakSecond;
        try (MiniWeb web = MiniWeb.startWith(props, OrderController.class, LeakyUserFilterConfig.class, TomcatSettings.class)) {
            leakFirst = web.exchange(web.request("/me").header("X-User", "kim").GET()).body();
            leakSecond = web.get("/me").body();
        }
        String cleanFirst;
        String cleanSecond;
        try (MiniWeb web = MiniWeb.startWith(props, OrderController.class, CleanUserFilterConfig.class, TomcatSettings.class)) {
            cleanFirst = web.exchange(web.request("/me").header("X-User", "kim").GET()).body();
            cleanSecond = web.get("/me").body();
        }

        // 두 요청이 같은 스레드에서 돌았는지
        assertThat(leakFirst.split(" ")[1]).isEqualTo(leakSecond.split(" ")[1]);
        assertThat(leakFirst).startsWith("kim ");
        assertThat(leakSecond).startsWith("kim ");
        assertThat(cleanFirst).startsWith("kim ");
        assertThat(cleanSecond).startsWith("null ");
        CiOutput.record(LESSON, "leak", port8080("server.tomcat.threads.max=1\n"
                + "지우지 않는 필터\n"
                + "  첫 요청(X-User: kim) → " + leakFirst + "\n"
                + "  둘째 요청(헤더 없음) → " + leakSecond + "\n"
                + "finally에서 지우는 필터\n"
                + "  첫 요청(X-User: kim) → " + cleanFirst + "\n"
                + "  둘째 요청(헤더 없음) → " + cleanSecond));
    }

    @Test
    @DisplayName("스레드 2개에 1초 걸리는 요청 3개를 함께 보내면 셋째는 톰캣 스레드 풀의 대기 줄에서 기다렸다가 한 스레드가 풀린 뒤에 처리되고 에러 없이 응답한다")
    void thirdRequestWaitsForThread() throws Exception {
        try (MiniWeb web = MiniWeb.startWith(new String[] {"server.tomcat.threads.max=2", "server.tomcat.threads.min-spare=2"},
                OrderController.class, TomcatSettings.class)) {
            web.get("/orders/0"); // 스레드와 연결을 미리 띄워 둔다
            ThreadPoolExecutor pool = executor(web);

            long start = System.nanoTime();
            List<CompletableFuture<long[]>> calls = new ArrayList<>();
            for (int i = 1; i <= 3; i++) {
                calls.add(http.sendAsync(get(web, "/slow/" + i), HttpResponse.BodyHandlers.ofString())
                        .thenApply(r -> {
                            assertThat(r.statusCode()).isEqualTo(200);
                            long entered = Long.parseLong(r.body().split(" ")[0]);
                            return new long[] {(entered - start) / 1_000_000, (System.nanoTime() - start) / 1_000_000};
                        }));
            }
            // 셋 다 톰캣에 닿은 순간의 풀: 일하는 스레드 둘, 대기 줄 하나
            boolean seen = waitUntil(() -> pool.getActiveCount() == 2 && pool.getQueue().size() == 1, 900);
            long seenAt = (System.nanoTime() - start) / 1_000_000;
            List<long[]> ms = new ArrayList<>();
            for (CompletableFuture<long[]> c : calls) {
                ms.add(c.get(10, TimeUnit.SECONDS));
            }
            ms.sort((x, y) -> Long.compare(x[0], y[0]));

            assertThat(seen).isTrue();
            // 셋째 요청은 앞의 요청 하나가 1초 쉬고 스레드를 돌려준 뒤에야 컨트롤러에 들어간다
            assertThat(ms.get(2)[0] - ms.get(0)[0]).isGreaterThanOrEqualTo(900L);
            assertThat(ms.get(1)[0] - ms.get(0)[0]).isLessThan(500L);
            StringBuilder sb = new StringBuilder("server.tomcat.threads.max=2\n요청 3개를 동시에 보냄\n");
            sb.append(String.format("%.1f초에 본 톰캣의 스레드 풀\n  일하는 스레드 2개, 대기 줄 1개\n", seenAt / 1000.0));
            String[] names = {"첫째", "둘째", "셋째"};
            for (int i = 0; i < 3; i++) {
                sb.append(String.format("%s: 컨트롤러 시작 %.1f초, 응답 %.1f초 (200)",
                        names[i], ms.get(i)[0] / 1000.0, ms.get(i)[1] / 1000.0)).append('\n');
            }
            CiOutput.record(LESSON, "pool-full", sb.toString().strip());
        }
    }

    @Test
    @DisplayName("톰캣의 스레드 풀은 최대 수까지 스레드를 먼저 늘리고, 자바의 ThreadPoolExecutor는 기본 스레드가 바쁘면 먼저 큐에 넣는다")
    void tomcatGrowsThreadsBeforeQueueing() throws Exception {
        int tomcatThreads;
        int tomcatActive;
        int tomcatQueued;
        String tomcatQueue;
        try (MiniWeb web = MiniWeb.startWith(new String[] {"server.tomcat.threads.max=10", "server.tomcat.threads.min-spare=1"},
                OrderController.class, TomcatSettings.class)) {
            ThreadPoolExecutor pool = executor(web);
            List<CompletableFuture<HttpResponse<String>>> calls = new ArrayList<>();
            for (int i = 1; i <= 3; i++) {
                calls.add(http.sendAsync(get(web, "/slow/" + i), HttpResponse.BodyHandlers.ofString()));
            }
            assertThat(waitUntil(() -> pool.getActiveCount() + pool.getQueue().size() == 3, 900)).isTrue();
            tomcatThreads = pool.getPoolSize();
            tomcatActive = pool.getActiveCount();
            tomcatQueued = pool.getQueue().size();
            tomcatQueue = pool.getQueue().getClass().getSimpleName();
            for (var c : calls) {
                c.get(10, TimeUnit.SECONDS);
            }
        }

        var jdk = new java.util.concurrent.ThreadPoolExecutor(1, 10, 60, TimeUnit.SECONDS, new LinkedBlockingQueue<>());
        CountDownLatch release = new CountDownLatch(1);
        for (int i = 0; i < 3; i++) {
            jdk.execute(() -> await(release));
        }
        int jdkThreads = jdk.getPoolSize();
        int jdkActive = jdk.getActiveCount();
        int jdkQueued = jdk.getQueue().size();
        release.countDown();
        jdk.shutdown();

        assertThat(tomcatQueue).isEqualTo("TaskQueue");
        assertThat(tomcatActive).isEqualTo(3);
        assertThat(tomcatQueued).isZero();
        assertThat(jdkActive).isEqualTo(1);
        assertThat(jdkQueued).isEqualTo(2);
        CiOutput.record(LESSON, "grow-first", "최소 1개, 최대 10개인 풀에\n동시에 일 3개를 맡김\n"
                + "톰캣의 스레드 풀 (요청 3개)\n"
                + "  대기 줄: " + tomcatQueue + "\n"
                + "  스레드 " + tomcatThreads + "개, 일하는 스레드 " + tomcatActive + "개, 대기 줄 " + tomcatQueued + "개\n"
                + "자바의 ThreadPoolExecutor (작업 3개)\n"
                + "  스레드 " + jdkThreads + "개, 일하는 스레드 " + jdkActive + "개, 대기 줄 " + jdkQueued + "개");
    }

    @Test
    @DisplayName("아무것도 보내지 않는 연결은 요청 처리 스레드를 잡지 않는다: 스레드 2개인 톰캣에 연결 5개를 열어 둬도 다른 요청이 바로 처리된다")
    void idleConnectionsDoNotHoldThreads() throws Exception {
        try (MiniWeb web = MiniWeb.startWith(new String[] {"server.tomcat.threads.max=2", "server.tomcat.threads.min-spare=2"},
                OrderController.class, TomcatSettings.class)) {
            web.get("/orders/0");
            ThreadPoolExecutor pool = executor(web);
            AbstractProtocol<?> protocol = (AbstractProtocol<?>) connector(web).getProtocolHandler();
            long before = protocol.getConnectionCount();
            List<Socket> idle = new ArrayList<>();
            try {
                for (int i = 0; i < 5; i++) {
                    Socket s = new Socket();
                    s.connect(new InetSocketAddress("localhost", web.port()), 1000);
                    idle.add(s);
                }
                assertThat(waitUntil(() -> protocol.getConnectionCount() - before == 5, 2000)).isTrue();
                long accepted = protocol.getConnectionCount() - before;
                int busy = pool.getActiveCount();

                long start = System.nanoTime();
                String body = web.get("/orders/1").body();
                long ms = (System.nanoTime() - start) / 1_000_000;

                assertThat(busy).isZero();
                assertThat(body).startsWith("order 1");
                assertThat(ms).isLessThan(500L);
                CiOutput.record(LESSON, "idle-connections", String.format("server.tomcat.threads.max=2\n"
                        + "연결 5개를 열고 아무것도 보내지 않음\n"
                        + "  톰캣이 받아 둔 연결: %d개\n"
                        + "  일하는 요청 처리 스레드: %d개\n"
                        + "그 사이 보낸 GET /orders/1\n"
                        + "  응답까지 %.1f초", accepted, busy, ms / 1000.0));
            } finally {
                for (Socket s : idle) {
                    s.close();
                }
            }
        }
    }

    @Test
    @DisplayName("타임아웃 없이 3초 걸리는 결제 서버를 부르는 요청 2개가 스레드 2개를 모두 잡으면, 결제와 상관없는 요청도 그만큼 기다린다. 스레드 덤프에는 두 스레드가 응답을 기다리는 자리가 보인다")
    void slowCallsBlockUnrelatedRequests() throws Exception {
        SlowPgController.CALLS.set(0);
        try (MiniWeb pg = MiniWeb.start(SlowPgController.class);
                MiniWeb web = MiniWeb.startWith(new String[] {"server.tomcat.threads.max=2", "server.tomcat.threads.min-spare=2"},
                        OrderController.class, PayController.class, TomcatSettings.class)) {
            PayController.pgUrl = "http://localhost:" + pg.port();
            String prefix = web.get("/orders/0").body().replaceAll(".* on ", "").replaceAll("-exec-\\d+$", "");

            List<CompletableFuture<HttpResponse<String>>> pays = List.of(
                    http.sendAsync(get(web, "/pay"), HttpResponse.BodyHandlers.ofString()),
                    http.sendAsync(get(web, "/pay"), HttpResponse.BodyHandlers.ofString()));
            assertThat(waitUntil(() -> SlowPgController.CALLS.get() == 2, 2000)).isTrue();

            // 요청 처리 스레드 가운데 결제를 처리 중인 것의 스택
            StringBuilder dump = new StringBuilder();
            Thread.getAllStackTraces().entrySet().stream()
                    .filter(e -> e.getKey().getName().startsWith(prefix + "-exec-"))
                    .filter(e -> Arrays.stream(e.getValue()).anyMatch(f -> f.getClassName().endsWith("PayController")))
                    .sorted(Map.Entry.comparingByKey(java.util.Comparator.comparing(Thread::getName)))
                    .forEach(e -> {
                        dump.append('"').append(e.getKey().getName()).append("\" ").append(e.getKey().getState()).append('\n');
                        for (StackTraceElement f : e.getValue()) {
                            String name = simple(f.getClassName()) + "." + f.getMethodName();
                            if (DUMP_SHOWN.contains(name)) {
                                dump.append("  at ").append(name).append('\n');
                            }
                        }
                    });

            long fastStart = System.nanoTime();
            String body = web.get("/orders/1").body();
            long fastMs = (System.nanoTime() - fastStart) / 1_000_000;
            for (var p : pays) {
                assertThat(p.get(10, TimeUnit.SECONDS).body()).isEqualTo("approved");
            }

            assertThat(body).startsWith("order 1");
            assertThat(fastMs).isGreaterThan(1500L);
            assertThat(dump.toString()).contains("PayController.pay");
            CiOutput.record(LESSON, "thread-dump", port8080(String.format("server.tomcat.threads.max=2\n"
                    + "결제 요청 2개가 결제 서버(3초 걸림)를 부르는 중\n"
                    + "요청 처리 스레드의 덤프 (줄임)\n%s"
                    + "그 사이 보낸 GET /orders/1\n"
                    + "  응답까지 %.1f초",
                    dump, fastMs / 1000.0)));
        }
    }

    private static final Set<String> DUMP_SHOWN = Set.of(
            "Unsafe.park",
            "CompletableFuture.get",
            "JdkClientHttpRequest.executeInternal",
            "PayController.pay",
            "DispatcherServlet.doDispatch",
            "ThreadPoolExecutor.runWorker");

    @Test
    @DisplayName("서블릿 객체는 하나다: 앱이 뜬 직후 init 0번, 요청 5개에 init 1번과 service 5번, 앱을 끄면 destroy 1번")
    void servletIsSingleInstance() {
        CountingServlet.INITS.set(0);
        CountingServlet.SERVICES.set(0);
        CountingServlet.DESTROYS.set(0);
        CountingServlet.INSTANCES.clear();
        int initsAtStartup;
        try (MiniWeb web = MiniWeb.start(CountingServletConfig.class)) {
            initsAtStartup = CountingServlet.INITS.get();
            for (int i = 0; i < 5; i++) {
                assertThat(web.get("/hello").body()).isEqualTo("hello");
            }

            assertThat(CountingServlet.INITS.get()).isEqualTo(1);
            assertThat(CountingServlet.SERVICES.get()).isEqualTo(5);
            assertThat(CountingServlet.INSTANCES).hasSize(1);
            assertThat(CountingServlet.DESTROYS.get()).isZero();
        }
        assertThat(initsAtStartup).isZero();
        assertThat(CountingServlet.DESTROYS.get()).isEqualTo(1);
        CiOutput.record(LESSON, "lifecycle", "앱이 뜬 직후 init 호출: " + initsAtStartup + "번\n"
                + "요청 5개를 보냄\n"
                + "init 호출: " + CountingServlet.INITS.get() + "번\n"
                + "service 호출: " + CountingServlet.SERVICES.get() + "번\n"
                + "서블릿 객체: " + CountingServlet.INSTANCES.size() + "개\n"
                + "앱을 끈 뒤 destroy 호출: " + CountingServlet.DESTROYS.get() + "번");
    }

    @Test
    @DisplayName("톰캣은 서블릿마다 Wrapper 하나를 두고, 앱(Context) 아래에 둔다")
    void tomcatKeepsOneWrapperPerServlet() {
        try (MiniWeb web = MiniWeb.start(OrderController.class, CountingServletConfig.class)) {
            var tomcat = ((TomcatWebServer) ((ServletWebServerApplicationContext) web.context()).getWebServer()).getTomcat();
            StringBuilder sb = new StringBuilder();
            sb.append("Engine: ").append(tomcat.getEngine().getName()).append('\n');
            sb.append("  Host: ").append(tomcat.getHost().getName()).append('\n');
            for (Container context : tomcat.getHost().findChildren()) {
                sb.append("    Context: '").append(context.getName()).append("'\n");
                Arrays.stream(context.findChildren())
                        .map(Container::getName)
                        .sorted()
                        .forEach(w -> sb.append("      Wrapper: ").append(w).append('\n'));
            }

            assertThat(sb.toString()).contains("Wrapper: dispatcherServlet", "Wrapper: counting");
            CiOutput.record(LESSON, "tomcat-tree", sb.toString().strip());
        }
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    @DisplayName("DispatcherServlet도 첫 요청이 올 때 init된다. spring.mvc.servlet.load-on-startup=1이면 앱이 뜰 때 init된다")
    void dispatcherServletInitsOnFirstRequest(CapturedOutput output) {
        boolean readyAtStartup;
        boolean readyAfterFirst;
        String logs;
        try (MiniWeb web = MiniWeb.start(OrderController.class)) {
            DispatcherServlet servlet = web.context().getBean(DispatcherServlet.class);
            readyAtStartup = servlet.getHandlerMappings() != null;
            int mark = output.getAll().length();
            web.get("/orders/7");
            readyAfterFirst = servlet.getHandlerMappings() != null;
            logs = output.getAll().substring(mark).lines()
                    .filter(l -> l.contains("Initializing") || l.contains("Completed initialization"))
                    .map(l -> l.replaceAll("^.*\\[\\s*[\\w-]*?exec-(\\d+)\\]\\s*", "[nio-8080-exec-$1] ")
                            .replaceAll("\\s+:\\s", "\n  : "))
                    .collect(Collectors.joining("\n"));
        }
        boolean readyWithLoadOnStartup;
        try (MiniWeb web = MiniWeb.startWith(new String[] {"spring.mvc.servlet.load-on-startup=1"}, OrderController.class)) {
            readyWithLoadOnStartup = web.context().getBean(DispatcherServlet.class).getHandlerMappings() != null;
        }

        assertThat(readyAtStartup).isFalse();
        assertThat(readyAfterFirst).isTrue();
        assertThat(readyWithLoadOnStartup).isTrue();
        assertThat(logs).contains("Initializing Servlet 'dispatcherServlet'");
        CiOutput.record(LESSON, "first-request", "앱이 뜬 직후 DispatcherServlet의 init: "
                + (readyAtStartup ? "됨" : "아직") + "\n"
                + "첫 요청 GET /orders/7에 찍힌 로그\n" + logs + "\n"
                + "load-on-startup=1로 띄우면\n"
                + "앱이 뜬 직후 DispatcherServlet의 init: " + (readyWithLoadOnStartup ? "됨" : "아직"));
    }

    @Test
    @DisplayName("서블릿 필드에 요청의 값을 두면 두 요청이 겹칠 때 kim이 lee의 인사를 받는다. 지역 변수면 섞이지 않는다")
    void servletFieldIsSharedBetweenRequests() throws Exception {
        try (MiniWeb web = MiniWeb.start(GreetingServletConfig.class)) {
            String[] field = greetBoth(web, "/greet");
            String[] local = greetBoth(web, "/greet-local");

            assertThat(field[0]).isEqualTo("안녕하세요 lee");
            assertThat(field[1]).isEqualTo("안녕하세요 lee");
            assertThat(local[0]).isEqualTo("안녕하세요 kim");
            assertThat(local[1]).isEqualTo("안녕하세요 lee");
            CiOutput.record(LESSON, "race", "kim이 audit() 하는 사이 lee가 요청함\n"
                    + "필드에 둔 서블릿\n"
                    + "  kim이 받은 응답: " + field[0] + "\n"
                    + "  lee가 받은 응답: " + field[1] + "\n"
                    + "지역 변수에 둔 서블릿\n"
                    + "  kim이 받은 응답: " + local[0] + "\n"
                    + "  lee가 받은 응답: " + local[1]);
        }
    }

    private String[] greetBoth(MiniWeb web, String path) throws Exception {
        GreetingServlet.kimInAudit = new CountDownLatch(1);
        GreetingServlet.leeWrote = new CountDownLatch(1);
        var kim = http.sendAsync(get(web, path + "?user=kim"), HttpResponse.BodyHandlers.ofString());
        assertThat(GreetingServlet.kimInAudit.await(5, TimeUnit.SECONDS)).isTrue();
        var lee = http.sendAsync(get(web, path + "?user=lee"), HttpResponse.BodyHandlers.ofString());
        return new String[] {kim.get(10, TimeUnit.SECONDS).body(), lee.get(10, TimeUnit.SECONDS).body()};
    }

    @Test
    @DisplayName("읽기 타임아웃 1초를 준 RestClient는 3초 걸리는 서버를 부르면 약 1초에 예외를 던진다")
    void readTimeoutReleasesThread() {
        try (MiniWeb web = MiniWeb.start(OrderController.class)) {
            JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(
                    HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build());
            factory.setReadTimeout(Duration.ofSeconds(1));
            RestClient client = RestClient.builder()
                    .baseUrl("http://localhost:" + web.port())
                    .requestFactory(factory)
                    .build();

            long start = System.nanoTime();
            assertThatThrownBy(() -> client.get().uri("/very-slow").retrieve().body(String.class))
                    .isInstanceOf(ResourceAccessException.class);
            long ms = (System.nanoTime() - start) / 1_000_000;

            assertThat(ms).isBetween(900L, 2500L);
            CiOutput.record(LESSON, "timeout", String.format(
                    "서버 응답: 3초 걸림\n읽기 타임아웃: 1초\n"
                            + "예외까지 걸린 시간: %.1f초\n예외: ResourceAccessException", ms / 1000.0));
        }
    }

    @Test
    @DisplayName("server.tomcat.connection-timeout을 적지 않으면 내장 톰캣의 커넥터는 connectionTimeout 60000ms(60초)를 쓴다")
    void defaultConnectionTimeout() {
        // server.tomcat.* 설정을 넣는 자동 설정(TomcatSettings)까지 켜서 보통의 스프링 부트 앱과 같게 띄우고, 값은 적지 않는다
        Object timeout;
        try (MiniWeb web = MiniWeb.start(OrderController.class, TomcatSettings.class)) {
            timeout = connector(web).getProperty("connectionTimeout");
        }
        // 같은 방법으로 읽은 값이 설정을 따르는지: 레슨의 코드 yml처럼 20s를 적으면 20000ms가 된다
        Object configured;
        try (MiniWeb web = MiniWeb.startWith(new String[] {"server.tomcat.connection-timeout=20s"},
                OrderController.class, TomcatSettings.class)) {
            configured = connector(web).getProperty("connectionTimeout");
        }

        assertThat(timeout).isEqualTo(60000);
        assertThat(configured).isEqualTo(20000);
        CiOutput.record(LESSON, "connection-timeout", "connection-timeout을 적지 않음\n→ 커넥터의 connectionTimeout: "
                + timeout + "ms\nconnection-timeout: 20s로 적음\n→ 커넥터의 connectionTimeout: " + configured + "ms");
    }

    @Test
    @DisplayName("컨트롤러가 둘이어도 톰캣에 등록된 스프링 MVC의 서블릿은 dispatcherServlet 하나이고 /에 걸려 있다")
    void dispatcherServletIsTheOnlyServlet() {
        try (MiniWeb web = MiniWeb.start(OrderController.class, PayController.class)) {
            var ctx = (ServletWebServerApplicationContext) web.context();
            Map<String, ? extends ServletRegistration> regs = ctx.getServletContext().getServletRegistrations();
            Map<String, String> shown = new TreeMap<>();
            regs.forEach((name, reg) -> shown.put(name, String.valueOf(reg.getMappings())));

            assertThat(regs.get("dispatcherServlet").getMappings()).containsExactly("/");
            StringBuilder sb = new StringBuilder();
            shown.forEach((name, mappings) -> sb.append(name).append(" → ").append(mappings).append('\n'));
            CiOutput.record(LESSON, "servlets", sb.toString().strip());
        }
    }

    private static Connector connector(MiniWeb web) {
        var ctx = (ServletWebServerApplicationContext) web.context();
        return ((TomcatWebServer) ctx.getWebServer()).getTomcat().getConnector();
    }

    private static ThreadPoolExecutor executor(MiniWeb web) {
        return (ThreadPoolExecutor) connector(web).getProtocolHandler().getExecutor();
    }

    private static HttpRequest get(MiniWeb web, String path) {
        return HttpRequest.newBuilder(URI.create("http://localhost:" + web.port() + path)).GET().build();
    }

    /** 테스트는 빈 포트(auto-번호)로 띄운다. 레슨에서 보기 쉽게 8080으로 바꾼다 */
    private static String port8080(String text) {
        return text.replaceAll("nio-auto-\\d+", "nio-8080");
    }

    private static String simple(String className) {
        return className.substring(className.lastIndexOf('.') + 1).replaceAll("^ServletTomcatTest\\$", "");
    }

    private static String circled(int n) {
        return String.valueOf((char) ('①' + n - 1));
    }

    private static boolean canConnect(int port) {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("localhost", port), 500);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private static boolean waitUntil(BooleanSupplier condition, long millis) throws InterruptedException {
        long deadline = System.nanoTime() + millis * 1_000_000;
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return true;
            }
            Thread.sleep(10);
        }
        return condition.getAsBoolean();
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
