package lab.devlessons.webflux;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import lab.devlessons.support.CiOutput;
import lab.devlessons.support.MiniWeb;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.context.PropertyPlaceholderAutoConfiguration;
import org.springframework.boot.autoconfigure.http.codec.CodecsAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.autoconfigure.web.embedded.EmbeddedWebServerFactoryCustomizerAutoConfiguration;
import org.springframework.boot.autoconfigure.web.reactive.HttpHandlerAutoConfiguration;
import org.springframework.boot.autoconfigure.web.reactive.ReactiveWebServerFactoryAutoConfiguration;
import org.springframework.boot.autoconfigure.web.reactive.WebFluxAutoConfiguration;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.embedded.netty.NettyReactiveWebServerFactory;
import org.springframework.boot.web.reactive.context.ReactiveWebServerApplicationContext;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.http.client.ReactorResourceFactory;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClient;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import reactor.netty.resources.LoopResources;
import reactor.util.context.Context;

/**
 * 레슨 "웹플럭스"(S16)의 주장을 네티 위의 작은 리액티브 앱으로 확인한다.
 * 이벤트 루프 스레드는 2개로 줄인다(ReactorResourceFactory). 서버와 WebClient가 이 2개를 함께 쓴다(스프링 부트의 기본과 같다).
 * 느린 외부 서버는 같은 앱의 /stock(1초, 논블로킹 지연)이다.
 */
class WebFluxLessonTest {

    private static final String LESSON = "webflux";
    static final Set<String> THREADS = ConcurrentHashMap.newKeySet();
    static volatile int port;
    static final AtomicInteger ENTERED = new AtomicInteger();
    static final AtomicInteger AUDITS = new AtomicInteger();
    static final List<String> TRACES = new CopyOnWriteArrayList<>();
    static volatile String lastError;
    static volatile Boolean nonBlockingThread;
    static final Set<Thread> LOOP_THREADS = ConcurrentHashMap.newKeySet();

    public record Product(long id, int stock, String thread) {
    }

    @RestController
    static class ProductController {
        private final WebClient client;

        /** 스프링 부트가 만드는 WebClient.Builder처럼, 서버와 같은 이벤트 루프 자원을 쓰게 한다 */
        ProductController(ReactorResourceFactory resources) {
            this.client = WebClient.builder().clientConnector(new ReactorClientHttpConnector(resources, c -> c)).build();
        }

        /** 느린 외부 재고 서버 흉내: 스레드를 붙잡지 않고 1초 뒤에 답한다 */
        @GetMapping("/stock")
        Mono<Integer> stock() {
            return Mono.delay(Duration.ofSeconds(1)).thenReturn(7);
        }

        private Mono<Integer> callStock() {
            return client.get().uri("http://localhost:" + port + "/stock").retrieve().bodyToMono(Integer.class);
        }

        /** 레슨의 처음 예측 코드 */
        @GetMapping("/products")
        Mono<Product> product(@RequestParam long id) {
            String thread = Thread.currentThread().getName();
            THREADS.add(thread);
            LOOP_THREADS.add(Thread.currentThread());
            ENTERED.incrementAndGet();
            return callStock().map(stock -> new Product(id, stock, thread));
        }

        /** 컨트롤러를 부른 호출 경로 */
        @GetMapping("/call-path")
        Mono<String> callPath() {
            String frames = StackWalker.getInstance().walk(s -> s
                    .map(f -> f.getClassName() + "." + f.getMethodName())
                    .collect(Collectors.joining("\n")));
            return Mono.just(frames);
        }

        /** 요청 id를 MDC(ThreadLocal)에 넣고, 재고 응답 뒤 map에서 다시 읽는다 */
        @GetMapping("/traced")
        Mono<String> traced(@RequestParam long id) {
            String mine = "req-" + id;
            MDC.put("traceId", mine);
            String entry = Thread.currentThread().getName();
            return callStock().map(stock -> {
                String seen = MDC.get("traceId");
                TRACES.add(mine + "|" + seen + "|" + entry + "|" + Thread.currentThread().getName());
                return "ok";
            });
        }

        /** 같은 일을 Reactor Context로: 요청 id가 스레드가 아니라 이 Mono에 붙어 다닌다 */
        @GetMapping("/traced-ctx")
        Mono<String> tracedWithContext(@RequestParam long id) {
            String mine = "req-" + id;
            return callStock()
                    .flatMap(stock -> Mono.deferContextual(ctx -> {
                        TRACES.add(mine + "|" + ctx.get("traceId"));
                        return Mono.just("ok");
                    }))
                    .contextWrite(Context.of("traceId", mine));
        }

        /** 이벤트 루프에서 block()을 부른다(잘못된 코드) */
        @GetMapping("/blocked")
        Mono<String> blocked() {
            nonBlockingThread = Schedulers.isInNonBlockingThread();
            Integer stock = callStock().block();
            return Mono.just("stock " + stock);
        }

        /** block()을 boundedElastic으로 옮긴다 */
        @GetMapping("/blocked-offloaded")
        Mono<String> blockedOffloaded() {
            return Mono.fromCallable(() -> "stock " + callStock().block())
                    .subscribeOn(Schedulers.boundedElastic());
        }

        @ExceptionHandler(IllegalStateException.class)
        ResponseEntity<String> onIllegalState(IllegalStateException e) {
            lastError = e.getClass().getSimpleName() + ": " + e.getMessage();
            return ResponseEntity.internalServerError().body(lastError);
        }

        /** 주문 내역을 받는 외부 서버 흉내 */
        @PostMapping("/audit")
        Mono<Void> audit() {
            AUDITS.incrementAndGet();
            return Mono.empty();
        }

        private Mono<Void> sendAudit() {
            return client.post().uri("http://localhost:" + port + "/audit").retrieve().bodyToMono(Void.class);
        }

        /** 주문 내역 전송을 만들기만 하고 돌려주지 않는다(잘못된 코드) */
        @PostMapping("/orders-forgot")
        Mono<String> orderForgot() {
            sendAudit();
            return Mono.just("ok");
        }

        /** 전송을 돌려줄 Mono에 이어 붙인다 */
        @PostMapping("/orders-fixed")
        Mono<String> orderFixed() {
            return sendAudit().then(Mono.just("ok"));
        }

        /** 이벤트 루프에서 블로킹한다(잘못된 코드) */
        @GetMapping("/blocking")
        Mono<String> blocking() throws InterruptedException {
            Thread.sleep(1000);
            return Mono.just("done on " + Thread.currentThread().getName());
        }

        /** 블로킹을 boundedElastic으로 옮긴다 */
        @GetMapping("/offloaded")
        Mono<String> offloaded() {
            return Mono.fromCallable(() -> {
                Thread.sleep(1000);
                return "done on " + Thread.currentThread().getName();
            }).subscribeOn(Schedulers.boundedElastic());
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ImportAutoConfiguration({ReactiveWebServerFactoryAutoConfiguration.class, EmbeddedWebServerFactoryCustomizerAutoConfiguration.class,
            HttpHandlerAutoConfiguration.class, WebFluxAutoConfiguration.class, CodecsAutoConfiguration.class,
            JacksonAutoConfiguration.class, PropertyPlaceholderAutoConfiguration.class})
    @Import(ProductController.class)
    static class ReactiveApp {
        @Bean
        ReactorResourceFactory reactorResourceFactory() {
            ReactorResourceFactory f = new ReactorResourceFactory();
            f.setUseGlobalResources(false);
            f.setLoopResources(LoopResources.create("reactor-http", 2, true));
            return f;
        }

        /**
         * 이 저장소에는 톰캣도 있어서, 그대로 두면 스프링 부트가 리액티브 앱을 톰캣 위에 띄운다(요청 스레드 http-nio-exec).
         * 네티 서버를 직접 고른다. 실제 웹플럭스 프로젝트는 톰캣이 없어서 네티가 기본이다
         */
        @Bean
        NettyReactiveWebServerFactory nettyReactiveWebServerFactory(ReactorResourceFactory resources) {
            NettyReactiveWebServerFactory f = new NettyReactiveWebServerFactory();
            f.setResourceFactory(resources);
            return f;
        }
    }

    /** 같은 일을 MVC로: 톰캣 스레드 2개, 블로킹 RestClient */
    @RestController
    static class MvcProductController {
        static volatile int stockPort;
        static final AtomicInteger MVC_ENTERED = new AtomicInteger();
        /** 웹 스타터만 쓰는 MVC 앱처럼 자바의 HttpClient로 보낸다(이 저장소에는 리액터 네티도 있어서 직접 고른다) */
        private final RestClient client = RestClient.builder().requestFactory(new JdkClientHttpRequestFactory()).build();

        @GetMapping("/products")
        Product product(@RequestParam long id) {
            MVC_ENTERED.incrementAndGet();
            Integer stock = client.get().uri("http://localhost:" + stockPort + "/stock").retrieve().body(Integer.class);
            return new Product(id, stock, Thread.currentThread().getName());
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ImportAutoConfiguration(EmbeddedWebServerFactoryCustomizerAutoConfiguration.class)
    static class TomcatSettings {
    }

    private static ConfigurableApplicationContext startReactive() {
        ConfigurableApplicationContext ctx = new SpringApplicationBuilder(ReactiveApp.class)
                .web(WebApplicationType.REACTIVE)
                .properties("server.port=0", "spring.main.banner-mode=off", "spring.main.log-startup-info=false")
                .run();
        port = ((ReactiveWebServerApplicationContext) ctx).getWebServer().getPort();
        return ctx;
    }

    private static final HttpClient HTTP = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build();

    private static List<CompletableFuture<HttpResponse<String>>> sendAll(int port, String method, String path, int n) {
        List<CompletableFuture<HttpResponse<String>>> all = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            HttpRequest.Builder b = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path.replace("{i}", String.valueOf(i))))
                    .timeout(Duration.ofSeconds(60));
            b = "POST".equals(method) ? b.POST(HttpRequest.BodyPublishers.noBody()) : b.GET();
            all.add(HTTP.sendAsync(b.build(), HttpResponse.BodyHandlers.ofString()));
        }
        return all;
    }

    private static double fire(int port, String path, int n) throws Exception {
        long start = System.nanoTime();
        for (CompletableFuture<HttpResponse<String>> f : sendAll(port, "GET", path, n)) {
            assertThat(f.get(90, TimeUnit.SECONDS).statusCode()).isEqualTo(200);
        }
        return (System.nanoTime() - start) / 1e9;
    }

    private static HttpResponse<String> call(int port, String method, String path) throws Exception {
        return sendAll(port, method, path, 1).get(0).get(30, TimeUnit.SECONDS);
    }

    @Test
    @DisplayName("이벤트 루프 2개로 1초 걸리는 외부 호출 요청 100개가 약 1초에 끝나고, 처리한 스레드는 reactor-http 이벤트 루프 둘이다")
    void manyRequestsFewThreads() throws Exception {
        THREADS.clear();
        try (var ctx = startReactive()) {
            fire(port, "/products?id={i}", 5); // 연결과 클래스를 미리 데운다
            THREADS.clear();
            double seconds = fire(port, "/products?id={i}", 100);

            assertThat(seconds).isLessThan(3.5);
            assertThat(THREADS).allMatch(t -> t.startsWith("reactor-http-"));
            // 리눅스(CI)는 네이티브 전송을 써서 reactor-http-epoll-N, 맥과 윈도는 reactor-http-nio-N
            assertThat(THREADS.size()).isLessThanOrEqualTo(2);
            CiOutput.record(LESSON, "many", String.format("이벤트 루프 스레드 2개, 외부 재고 서버 1초\n요청 100개를 동시에 보냄\n"
                    + "모두 끝난 시간: %.1f초\n요청을 처리한 스레드: %s", seconds, new TreeSet<>(THREADS)));
        }
    }

    @Test
    @DisplayName("컨트롤러는 이벤트 루프 스레드에서, 리액터 네티가 처리 계획(Mono)을 구독한 뒤 리액터 연산자의 신호 안에서 불린다. 어댑터와 DispatcherHandler는 호출 경로에 없다")
    void callPathOnEventLoop() throws Exception {
        try (var ctx = startReactive()) {
            HttpResponse<String> r = call(port, "GET", "/call-path");
            assertThat(r.statusCode()).isEqualTo(200);
            List<String> frames = new ArrayList<>(List.of(r.body().split("\n")));
            java.util.Collections.reverse(frames); // 먼저 불린 것부터

            assertThat(frames).anyMatch(f -> f.endsWith("HttpServer$HttpServerHandle.onStateChange"));
            assertThat(frames).anyMatch(f -> f.startsWith("reactor.core.publisher.") && f.endsWith(".subscribe"));
            assertThat(frames).noneMatch(f -> f.contains("DispatcherHandler") || f.contains("HttpWebHandlerAdapter")
                    || f.contains("ReactorHttpHandlerAdapter") || f.contains("DispatcherServlet"));

            List<String> shown = new ArrayList<>();
            List<String> reactor = new ArrayList<>();
            boolean selectShown = false;
            for (String f : frames) {
                String simple = f.substring(f.lastIndexOf('.', f.lastIndexOf('.') - 1) + 1);
                if (f.startsWith("reactor.core.publisher.")) {
                    reactor.add(simple);
                    continue;
                }
                if (!reactor.isEmpty()) {
                    shown.addAll(squeeze(reactor));
                    reactor.clear();
                }
                boolean loop = f.startsWith("io.netty.channel.") && simple.contains("EventLoop.");
                if (loop && simple.endsWith(".run")) {
                    shown.add(simple);
                } else if (loop && !selectShown && (simple.contains("processSelectedKeys") || simple.contains("processReady"))) {
                    shown.add(simple);
                    selectShown = true;
                } else if (f.endsWith("HttpServerOperations.onInboundNext") || f.endsWith("HttpServerHandle.onStateChange")
                        || f.contains("InvocableHandlerMethod") || f.contains("ProductController")) {
                    shown.add(simple.replace("WebFluxLessonTest$", ""));
                }
            }
            CiOutput.record(LESSON, "call-path", "GET /call-path, 호출 경로(먼저 불린 것부터, 줄임)\n" + String.join("\n", shown)
                    + "\n\n경로에 ReactorHttpHandlerAdapter: 없음\n경로에 HttpWebHandlerAdapter: 없음"
                    + "\n경로에 DispatcherHandler: 없음\n경로에 DispatcherServlet: 없음");
        }
    }

    @Test
    @DisplayName("요청 10개가 재고 응답을 기다리는 동안 MVC의 톰캣 스레드 2개는 WAITING으로 묶이고, 이벤트 루프는 준비된 연결을 기다린다")
    void threadDumpWhileWaiting() throws Exception {
        try (var reactive = startReactive();
                MiniWeb mvc = MiniWeb.startWith(new String[] {"server.tomcat.threads.max=2", "server.tomcat.threads.min-spare=2"},
                        MvcProductController.class, TomcatSettings.class)) {
            MvcProductController.stockPort = port;
            mvc.get("/products?id=0");
            LOOP_THREADS.clear();
            fire(port, "/products?id={i}", 20); // 두 이벤트 루프를 모두 거치게 데운다

            MvcProductController.MVC_ENTERED.set(0);
            var mvcCalls = sendAll(mvc.port(), "GET", "/products?id={i}", 10);
            Thread.sleep(500);
            Map<String, String> mvcThreads = new TreeMap<>();
            Thread.getAllStackTraces().forEach((t, stack) -> {
                if (t.getName().startsWith("http-nio-") && t.getName().contains("-exec-")) {
                    mvcThreads.put(t.getName().replaceAll("http-nio-[^-]+-[0-9]+-exec", "http-nio-8080-exec"),
                            t.getState() + " (" + frame(stack, "org.springframework.http.client.") + ")");
                }
            });
            int mvcEntered = MvcProductController.MVC_ENTERED.get();
            for (var f : mvcCalls) {
                f.get(30, TimeUnit.SECONDS);
            }

            ENTERED.set(0);
            var fluxCalls = sendAll(port, "GET", "/products?id={i}", 10);
            Thread.sleep(500);
            Map<String, String> loops = new TreeMap<>();
            for (Thread t : LOOP_THREADS) {
                loops.put(t.getName(), t.getState() + " (" + frame(t.getStackTrace(), "EventLoop") + ")");
            }
            int fluxEntered = ENTERED.get();
            for (var f : fluxCalls) {
                f.get(30, TimeUnit.SECONDS);
            }

            assertThat(mvcEntered).isEqualTo(2);
            assertThat(mvcThreads.values()).allMatch(v -> v.startsWith("WAITING"));
            assertThat(fluxEntered).isEqualTo(10);
            assertThat(loops).hasSize(2);
            assertThat(loops.values()).anyMatch(v -> v.startsWith("RUNNABLE") && v.toLowerCase().matches(".*(select|epoll).*"));
            StringBuilder out = new StringBuilder("외부 재고 서버 1초, 요청 10개를 보내고 0.5초 뒤\n\n[MVC, 톰캣 스레드 2개]\n");
            mvcThreads.forEach((k, v) -> out.append(k).append(": ").append(v).append('\n'));
            out.append("컨트롤러에 들어간 요청: ").append(mvcEntered).append("개\n\n[웹플럭스, 이벤트 루프 2개]\n");
            loops.forEach((k, v) -> out.append(k).append(": ").append(v).append('\n'));
            out.append("컨트롤러에 들어간 요청: ").append(fluxEntered).append("개");
            CiOutput.record(LESSON, "dump", out.toString());
        }
    }

    /** 리액터 연산자 줄들을 첫 줄, 마지막 onNext 줄과 생략한 줄 수로 줄인다 */
    private static List<String> squeeze(List<String> reactor) {
        int lastOnNext = -1;
        for (int i = 0; i < reactor.size(); i++) {
            if (reactor.get(i).endsWith(".onNext")) {
                lastOnNext = i;
            }
        }
        List<String> out = new ArrayList<>();
        out.add(reactor.get(0));
        if (lastOnNext > 0) {
            if (lastOnNext > 1) {
                out.add("  … 리액터 연산자 " + (lastOnNext - 1) + "줄 …");
            }
            out.add(reactor.get(lastOnNext));
        }
        int rest = reactor.size() - 1 - Math.max(lastOnNext, 0);
        if (rest > 0) {
            out.add("  … 리액터 연산자 " + rest + "줄 …");
        }
        return out;
    }

    /** 스택에서 처음 만나는, 그 패키지로 시작하거나 그 이름으로 끝나는 클래스의 줄을 "클래스.메서드"로 */
    private static String frame(StackTraceElement[] stack, String pkg) {
        for (StackTraceElement e : stack) {
            if (e.getClassName().startsWith(pkg) || e.getClassName().endsWith(pkg)) {
                String c = e.getClassName();
                return c.substring(c.lastIndexOf('.') + 1) + "." + e.getMethodName();
            }
        }
        return stack.length > 0 ? stack[0].getMethodName() : "";
    }

    @Test
    @DisplayName("이벤트 루프 하나가 여러 요청을 번갈아 처리해서 MDC(ThreadLocal)에 넣은 요청 id는 재고 응답 뒤 다른 요청의 것으로 바뀐다. Reactor Context는 요청마다 따로다")
    void threadLocalDoesNotFollowTheRequest() throws Exception {
        try (var ctx = startReactive()) {
            fire(port, "/products?id={i}", 5);
            TRACES.clear();
            fire(port, "/traced?id={i}", 100);
            List<String[]> mdc = TRACES.stream().map(x -> x.split("\\|")).toList();
            TRACES.clear();
            fire(port, "/traced-ctx?id={i}", 100);
            List<String[]> context = TRACES.stream().map(x -> x.split("\\|")).toList();

            long own = mdc.stream().filter(x -> x[0].equals(x[1])).count();
            long other = mdc.stream().filter(x -> !"null".equals(x[1]) && !x[0].equals(x[1])).count();
            long none = mdc.stream().filter(x -> "null".equals(x[1])).count();
            String[] example = mdc.stream().filter(x -> !x[0].equals(x[1])).findFirst().orElseThrow();
            long ctxOwn = context.stream().filter(x -> x[0].equals(x[1])).count();

            assertThat(mdc).hasSize(100);
            // 컨트롤러 100개가 재고 응답(1초)보다 먼저 모두 돌아서, 스레드마다 MDC에는 마지막에 넣은 id만 남는다
            assertThat(own).isLessThan(50);
            assertThat(other + none).isGreaterThan(50);
            assertThat(ctxOwn).isEqualTo(100);
            CiOutput.record(LESSON, "mdc", "이벤트 루프 2개, 요청 100개를 동시에 보냄\n컨트롤러에서 MDC에 자기 요청 id를 넣고, 재고 응답 뒤 map에서 읽음\n\n"
                    + "[MDC]\n자기 id를 읽은 요청: " + own + "개\n다른 요청의 id를 읽은 요청: " + other + "개\n비어 있던 요청: " + none + "개\n"
                    + "예: " + example[0] + "이 읽은 값 " + example[1] + "\n\n"
                    + "[Reactor Context]\n자기 id를 읽은 요청: " + ctxOwn + "개");
        }
    }

    @Test
    @DisplayName("이벤트 루프에서 block()을 부르면 IllegalStateException으로 500, boundedElastic에서는 된다")
    void blockOnEventLoopFails() throws Exception {
        try (var ctx = startReactive()) {
            lastError = null;
            HttpResponse<String> bad = call(port, "GET", "/blocked");
            HttpResponse<String> ok = call(port, "GET", "/blocked-offloaded");

            assertThat(nonBlockingThread).isTrue();
            assertThat(bad.statusCode()).isEqualTo(500);
            assertThat(lastError).startsWith("IllegalStateException: block()/blockFirst()/blockLast() are blocking")
                    .contains("reactor-http-");
            assertThat(ok.statusCode()).isEqualTo(200);
            CiOutput.record(LESSON, "block", "GET /blocked (이벤트 루프에서 block())\n"
                    + "이 스레드에서 Schedulers.isInNonBlockingThread(): " + nonBlockingThread + "\n"
                    + "응답: " + bad.statusCode() + "\n" + lastError + "\n\n"
                    + "GET /blocked-offloaded (boundedElastic에서 block())\n응답: " + ok.statusCode() + " " + ok.body());
        }
    }

    @Test
    @DisplayName("돌려주지도 구독하지도 않은 WebClient 호출은 나가지 않는다. 돌려줄 Mono에 then으로 이어 붙이면 나간다")
    void forgottenMonoIsNeverSent() throws Exception {
        try (var ctx = startReactive()) {
            AUDITS.set(0);
            HttpResponse<String> forgotReply = call(port, "POST", "/orders-forgot");
            Thread.sleep(1000);
            int forgot = AUDITS.get();
            AUDITS.set(0);
            HttpResponse<String> fixedReply = call(port, "POST", "/orders-fixed");
            int fixed = AUDITS.get();

            assertThat(forgotReply.statusCode()).isEqualTo(200);
            assertThat(forgot).isZero();
            assertThat(fixed).isEqualTo(1);
            CiOutput.record(LESSON, "forgotten", "POST /orders-forgot (전송 Mono를 만들기만 함)\n응답: " + forgotReply.statusCode()
                    + "\n주문 내역 서버가 받은 요청: " + forgot + "번\n\n"
                    + "POST /orders-fixed (돌려줄 Mono에 then으로 이어 붙임)\n응답: " + fixedReply.statusCode()
                    + "\n주문 내역 서버가 받은 요청: " + fixed + "번");
        }
    }

    @Test
    @DisplayName("Mono는 조립할 때 아무것도 실행하지 않는다. 구독하면 요청 신호가 위로 올라간 뒤 값이 onNext로 아래로 흐르고, 예외는 map을 건너뛰고 onError로 간다")
    void assemblyThenSubscription() {
        List<String> log = new ArrayList<>();
        Mono<Product> plan = Mono.fromCallable(() -> {
                    log.add("소스: 재고 조회 → 7");
                    return 7;
                })
                .doOnRequest(n -> log.add("요청 신호: 소스 바로 아래"))
                .map(s -> {
                    log.add("map: 상품 만들기");
                    return new Product(1, s, "");
                })
                .doOnRequest(n -> log.add("요청 신호: 구독자 바로 위"));
        int ranBeforeSubscribe = log.size();
        log.add("조립 끝: 실행된 일 " + ranBeforeSubscribe + "개");
        log.add("subscribe() 호출");
        plan.subscribe(p -> log.add("구독자 onNext: 상품 " + p.id() + ", 재고 " + p.stock()),
                e -> log.add("구독자 onError: " + e.getMessage()),
                () -> log.add("구독자 onComplete"));

        List<String> err = new ArrayList<>();
        Mono.fromCallable(() -> {
                    err.add("소스: 예외를 던짐");
                    if (true) {
                        throw new IllegalStateException("재고 서버 오류");
                    }
                    return 7;
                })
                .map(s -> {
                    err.add("map: 상품 만들기");
                    return s;
                })
                .subscribe(p -> err.add("구독자 onNext"),
                        e -> err.add("구독자 onError: " + e.getMessage()),
                        () -> err.add("구독자 onComplete"));

        assertThat(ranBeforeSubscribe).isZero();
        assertThat(log.indexOf("요청 신호: 구독자 바로 위")).isLessThan(log.indexOf("요청 신호: 소스 바로 아래"));
        assertThat(log.indexOf("요청 신호: 소스 바로 아래")).isLessThan(log.indexOf("소스: 재고 조회 → 7"));
        assertThat(log).endsWith("구독자 onNext: 상품 1, 재고 7", "구독자 onComplete");
        assertThat(err).containsExactly("소스: 예외를 던짐", "구독자 onError: 재고 서버 오류");
        CiOutput.record(LESSON, "signals", String.join("\n", log) + "\n\n소스가 예외를 던지면\n" + String.join("\n", err));
    }

    @Test
    @DisplayName("subscribeOn은 소스부터 boundedElastic에서 돌리고, publishOn은 그 아래부터 parallel로 옮긴다")
    void subscribeOnAndPublishOn() {
        List<String> log = new ArrayList<>();
        Mono.fromCallable(() -> {
                    log.add("fromCallable: " + Thread.currentThread().getName());
                    return 1;
                })
                .subscribeOn(Schedulers.boundedElastic())
                .map(v -> {
                    log.add("map 1: " + Thread.currentThread().getName());
                    return v;
                })
                .publishOn(Schedulers.parallel())
                .map(v -> {
                    log.add("map 2: " + Thread.currentThread().getName());
                    return v;
                })
                .block();

        assertThat(log.get(0)).startsWith("fromCallable: boundedElastic-");
        assertThat(log.get(1)).startsWith("map 1: boundedElastic-");
        assertThat(log.get(2)).startsWith("map 2: parallel-");
        CiOutput.record(LESSON, "scheduler-threads", "block()으로 구독한 스레드: " + Thread.currentThread().getName() + "\n" + String.join("\n", log));
    }

    @Test
    @DisplayName("리액터 네티의 기본 이벤트 루프 수는 CPU 수와 4 가운데 큰 값이다")
    void defaultEventLoopCount() {
        int cpus = Runtime.getRuntime().availableProcessors();
        assertThat(LoopResources.DEFAULT_IO_WORKER_COUNT).isEqualTo(Math.max(cpus, 4));
    }

    @Test
    @DisplayName("같은 일을 MVC(톰캣 스레드 2개, 블로킹 RestClient)로 하면 요청 10개에 약 5초 걸린다")
    void mvcComparison() throws Exception {
        try (var reactive = startReactive();
                MiniWeb mvc = MiniWeb.startWith(new String[] {"server.tomcat.threads.max=2", "server.tomcat.threads.min-spare=2"},
                        MvcProductController.class, TomcatSettings.class)) {
            MvcProductController.stockPort = port;
            mvc.get("/products?id=0");
            fire(port, "/products?id={i}", 5);
            double mvcSeconds = fire(mvc.port(), "/products?id={i}", 10);
            double fluxSeconds = fire(port, "/products?id={i}", 10);

            assertThat(mvcSeconds).isGreaterThan(4.0);
            assertThat(fluxSeconds).isLessThan(2.5);
            CiOutput.record(LESSON, "mvc", String.format("외부 재고 서버 1초, 요청 10개를 동시에 보냄\n"
                    + "MVC(톰캣 스레드 2개, RestClient): %.1f초\n웹플럭스(이벤트 루프 2개, WebClient): %.1f초", mvcSeconds, fluxSeconds));
        }
    }

    @Test
    @DisplayName("이벤트 루프에서 Thread.sleep을 하면 요청 10개에 약 5초, boundedElastic으로 옮기면 약 1초")
    void blockingOnEventLoop() throws Exception {
        try (var ctx = startReactive()) {
            fire(port, "/offloaded", 2);
            double blocking = fire(port, "/blocking", 10);
            double offloaded = fire(port, "/offloaded", 10);

            assertThat(blocking).isGreaterThan(4.0);
            assertThat(offloaded).isLessThan(2.5);
            CiOutput.record(LESSON, "blocking", String.format("이벤트 루프 스레드 2개, 요청 10개를 동시에 보냄\n"
                    + "컨트롤러에서 Thread.sleep(1000): %.1f초\nsubscribeOn(Schedulers.boundedElastic())으로 옮김: %.1f초", blocking, offloaded));
        }
    }

    @Test
    @DisplayName("MVC와 웹플럭스 스타터가 함께 있으면 스프링 부트는 서블릿(MVC) 앱으로 띄운다")
    void mvcWinsWhenBothPresent() {
        WebApplicationType type = new SpringApplication(ReactiveApp.class).getWebApplicationType();

        assertThat(type).isEqualTo(WebApplicationType.SERVLET);
        CiOutput.record(LESSON, "both", "클래스패스에 spring-webmvc와 spring-webflux가 함께 있음\n스프링 부트가 고른 웹 앱 종류: " + type);
    }
}
