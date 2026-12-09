package lab.devlessons.mvcflow;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.lang.reflect.Method;
import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import lab.devlessons.support.CiOutput;
import lab.devlessons.support.JavaSource;
import lab.devlessons.support.MiniWeb;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.core.MethodParameter;
import org.springframework.core.Ordered;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.method.support.HandlerMethodReturnValueHandler;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.HandlerAdapter;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.handler.SimpleUrlHandlerMapping;
import org.springframework.web.servlet.mvc.HttpRequestHandlerAdapter;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerAdapter;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import org.springframework.web.servlet.resource.ResourceHttpRequestHandler;

/** 레슨 "스프링 MVC 요청 흐름"(S6)의 주장을 컨트롤러 하나를 띄운 작은 웹 앱(MiniWeb)으로 확인한다. */
class MvcFlowTest {

    private static final String LESSON = "spring-mvc-flow";

    public enum OrderStatus { CREATED, PAID, CANCELED }

    public record Order(long id, String menu, int quantity, OrderStatus status) {
        /** 잭슨이 응답을 쓰며 이 접근자를 부를 때의 호출 경로를 남긴다 (TRACE가 켜졌을 때만) */
        @Override
        public String menu() {
            if (TRACE.get()) {
                TRACES.put("write", callPath());
            }
            return menu;
        }
    }

    public record CreateOrder(String menu, int quantity) {
        /** 잭슨이 본문 JSON으로 이 객체를 만들 때의 호출 경로를 남긴다 (TRACE가 켜졌을 때만) */
        public CreateOrder {
            if (TRACE.get()) {
                TRACES.put("read", callPath());
            }
        }
    }

    // ── 호출 경로 기록 ──
    static final AtomicBoolean TRACE = new AtomicBoolean();
    /** 기록한 순서를 지키려고 LinkedHashMap. 키: read(인자 채우기), invoke(컨트롤러), write(반환 값 쓰기) */
    static final Map<String, List<String>> TRACES = Collections.synchronizedMap(new LinkedHashMap<>());

    /**
     * 지금 스레드의 호출 경로를 부른 쪽부터 적는다. DispatcherServlet.doDispatch부터 시작하고,
     * 스프링 MVC의 프레임과 잭슨의 입구(readValue, writeValue), 이 테스트의 프레임만 남긴다
     */
    static List<String> callPath() {
        List<String> frames = StackWalker.getInstance().walk(s -> s
                .skip(1)
                .map(f -> f.getClassName() + "." + f.getMethodName())
                .toList());
        List<String> out = new ArrayList<>();
        boolean started = false;
        for (int i = frames.size() - 1; i >= 0; i--) {
            String f = frames.get(i);
            started |= f.equals("org.springframework.web.servlet.DispatcherServlet.doDispatch");
            boolean keep = f.startsWith("org.springframework.web.") || f.contains("MvcFlowTest$")
                    || f.equals("com.fasterxml.jackson.databind.ObjectReader.readValue")
                    || f.equals("com.fasterxml.jackson.databind.ObjectWriter.writeValue");
            if (started && keep) {
                String simple = f.replaceAll("^.*[.$]([A-Za-z0-9_]+\\.[^.]+)$", "$1");
                if (out.isEmpty() || !out.get(out.size() - 1).equals(simple)) {
                    out.add(simple);
                }
            }
        }
        return out;
    }

    /** 요청 본문을 엔티티처럼 받는 흔한 실수를 보이려는 클래스. 모든 필드에 세터가 있다 */
    public static class OrderEntity {
        private Long id;
        private String menu;
        private int quantity;
        private OrderStatus status = OrderStatus.CREATED;

        public Long getId() { return id; }
        public void setId(Long id) { this.id = id; }
        public String getMenu() { return menu; }
        public void setMenu(String menu) { this.menu = menu; }
        public int getQuantity() { return quantity; }
        public void setQuantity(int quantity) { this.quantity = quantity; }
        public OrderStatus getStatus() { return status; }
        public void setStatus(OrderStatus status) { this.status = status; }
    }

    static final AtomicInteger FIND_CALLS = new AtomicInteger();
    static final AtomicInteger CREATE_CALLS = new AtomicInteger();

    @RestController
    @RequestMapping("/orders")
    static class OrderController {

        @GetMapping("/{id}")
        Order find(@PathVariable long id) {
            FIND_CALLS.incrementAndGet();
            return new Order(id, "latte", 2, OrderStatus.PAID);
        }

        @GetMapping
        List<Order> list(@RequestParam OrderStatus status) {
            return List.of(new Order(1, "latte", 2, status));
        }

        @PostMapping
        ResponseEntity<Order> create(@RequestBody CreateOrder req) {
            CREATE_CALLS.incrementAndGet();
            if (TRACE.get()) {
                TRACES.put("invoke", callPath());
            }
            Order o = new Order(42, req.menu(), req.quantity(), OrderStatus.CREATED);
            return ResponseEntity.created(URI.create("/orders/" + o.id())).body(o);
        }

        @PostMapping("/echo")
        CreateOrder echo(@RequestBody CreateOrder req) {
            return req;
        }

        @PostMapping("/entity")
        OrderEntity entity(@RequestBody OrderEntity req) {
            return req;
        }
    }

    @RestController
    static class PingController {
        @GetMapping("/ping")
        String ping() {
            return "pong";
        }
    }

    /** 표의 두 줄에 다 맞는 경로를 보이려는 컨트롤러. GET /orders/new는 /orders/{id}에도 맞는다 */
    @RestController
    static class OrderFormController {
        @GetMapping("/orders/new")
        String form() {
            return "new-order-form";
        }
    }

    /**
     * DispatcherServlet이 예외를 응답으로 바꾸려고 부르는 처리기들 가운데 맨 앞에 서서,
     * 어느 핸들러에서 어떤 예외가 왔는지만 적고 다음 처리기에 넘긴다(null을 돌려준다).
     * @Component를 붙이지 않는다: MiniWeb이 클래스를 직접 등록한다
     */
    static class ExceptionRecorder implements HandlerExceptionResolver, Ordered {
        /** 키: "메서드 경로?쿼리" */
        static final Map<String, Seen> SEEN = new ConcurrentHashMap<>();

        record Seen(String handler, String exception, Object uriVariables) {
            String lines() {
                boolean noVars = uriVariables == null || (uriVariables instanceof Map<?, ?> m && m.isEmpty());
                return "  핸들러: " + handler + (noVars ? "" : "\n  경로 변수: " + uriVariables)
                        + "\n  예외: " + exception;
            }
        }

        @Override
        public ModelAndView resolveException(HttpServletRequest request, HttpServletResponse response,
                Object handler, Exception ex) {
            String handlerName = handler == null ? "없음"
                    : handler instanceof HandlerMethod hm
                            ? hm.getBeanType().getSimpleName() + "." + hm.getMethod().getName()
                            : handler.getClass().getSimpleName();
            Object vars = request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE);
            String query = request.getQueryString() == null ? "" : "?" + request.getQueryString();
            SEEN.putIfAbsent(request.getMethod() + " " + request.getRequestURI() + query,
                    new Seen(handlerName, ex.getClass().getSimpleName(), vars));
            return null;
        }

        @Override
        public int getOrder() {
            return Ordered.HIGHEST_PRECEDENCE;
        }
    }

    private static MiniWeb web;

    @BeforeAll
    static void start() {
        web = MiniWeb.start(OrderController.class, PingController.class, OrderFormController.class,
                ExceptionRecorder.class);
    }

    @AfterAll
    static void stop() {
        web.close();
    }

    private static HttpResponse<String> send(String method, String path, String json, String accept) {
        HttpRequest.Builder b = web.request(path);
        if (json != null) {
            b.header("Content-Type", "application/json");
        }
        if (accept != null) {
            b.header("Accept", accept);
        }
        b.method(method, json == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(json));
        return web.exchange(b);
    }

    private static String shortBody(String body) {
        return body.replaceAll("\"timestamp\":\"[^\"]*\",", "").replaceAll("\"timestamp\":\\d+,", "");
    }

    @Test
    @DisplayName("RequestMappingHandlerMapping의 표에 컨트롤러의 경로와 메서드가 있다")
    void mappingTable() {
        RequestMappingHandlerMapping mapping = web.context().getBean("requestMappingHandlerMapping", RequestMappingHandlerMapping.class);
        Map<String, String> table = new TreeMap<>();
        mapping.getHandlerMethods().forEach((info, method) -> {
            if (method.getBeanType().getName().contains("MvcFlowTest")
                    && method.getBeanType() != OrderFormController.class) {
                table.put(info.toString(), method.getBeanType().getSimpleName() + "." + method.getMethod().getName());
            }
        });

        assertThat(table.keySet()).anyMatch(k -> k.contains("GET") && k.contains("/orders/{id}"));
        CiOutput.record(LESSON, "mappings", table.entrySet().stream()
                .map(e -> e.getKey() + " → " + e.getValue()).collect(Collectors.joining("\n")));
    }

    private static String message(HttpResponse<String> res) {
        try {
            return new com.fasterxml.jackson.databind.ObjectMapper().readTree(res.body()).path("message").asText();
        } catch (Exception e) {
            return "(본문 없음)";
        }
    }

    @Test
    @DisplayName("없는 경로는 맨 뒤의 정적 파일 핸들러가 맡아 NoResourceFoundException으로 404, "
            + "경로는 있는데 HTTP 메서드가 다르면 핸들러 매핑이 HttpRequestMethodNotSupportedException을 던져 405")
    void notFoundAndMethodNotAllowed() {
        HttpResponse<String> nf = send("GET", "/payments", null, null);
        HttpResponse<String> na = send("PUT", "/orders/1", null, null);

        assertThat(nf.statusCode()).isEqualTo(404);
        assertThat(na.statusCode()).isEqualTo(405);
        ExceptionRecorder.Seen nfSeen = ExceptionRecorder.SEEN.get("GET /payments");
        ExceptionRecorder.Seen naSeen = ExceptionRecorder.SEEN.get("PUT /orders/1");
        assertThat(nfSeen.handler()).isEqualTo("ResourceHttpRequestHandler");
        assertThat(nfSeen.exception()).isEqualTo("NoResourceFoundException");
        assertThat(naSeen.handler()).isEqualTo("없음");
        assertThat(naSeen.exception()).isEqualTo("HttpRequestMethodNotSupportedException");
        assertThat(message(nf)).isEqualTo("No static resource payments.");
        CiOutput.record(LESSON, "404-405", "GET /payments → " + nf.statusCode() + "\n" + nfSeen.lines()
                + "\n  응답 본문의 message: " + message(nf)
                + "\n\nPUT /orders/1 → " + na.statusCode() + "\n" + naSeen.lines()
                + "\n  응답 헤더 Allow: " + na.headers().firstValue("Allow").orElse(""));
    }

    @Test
    @DisplayName("GET /orders/abc는 컨트롤러를 부르지 않고 400이다. 매핑은 {id=abc}를 남겼고, 인자를 채우다 MethodArgumentTypeMismatchException")
    void typeMismatchBeforeController() {
        int before = FIND_CALLS.get();
        HttpResponse<String> res = send("GET", "/orders/abc", null, null);

        assertThat(res.statusCode()).isEqualTo(400);
        assertThat(FIND_CALLS.get()).isEqualTo(before);
        ExceptionRecorder.Seen seen = ExceptionRecorder.SEEN.get("GET /orders/abc");
        assertThat(seen.handler()).isEqualTo("OrderController.find");
        assertThat(seen.exception()).isEqualTo("MethodArgumentTypeMismatchException");
        assertThat(String.valueOf(seen.uriVariables())).isEqualTo("{id=abc}");
        CiOutput.record(LESSON, "type-mismatch", "GET /orders/abc → " + res.statusCode()
                + "\n컨트롤러 실행 횟수: " + (FIND_CALLS.get() - before)
                + "\n" + seen.lines().replace("  ", "")
                + "\n응답 본문: " + shortBody(res.body()));
    }

    @Test
    @DisplayName("enum 쿼리 값은 이름과 대소문자까지 같아야 한다: status=paid는 400, PAID는 200. 빠지면 400")
    void enumParam() {
        HttpResponse<String> lower = send("GET", "/orders?status=paid", null, null);
        HttpResponse<String> upper = send("GET", "/orders?status=PAID", null, null);
        HttpResponse<String> missing = send("GET", "/orders", null, null);

        assertThat(lower.statusCode()).isEqualTo(400);
        assertThat(upper.statusCode()).isEqualTo(200);
        assertThat(missing.statusCode()).isEqualTo(400);
        assertThat(ExceptionRecorder.SEEN.get("GET /orders?status=paid").exception())
                .isEqualTo("MethodArgumentTypeMismatchException");
        assertThat(ExceptionRecorder.SEEN.get("GET /orders").exception())
                .isEqualTo("MissingServletRequestParameterException");
        CiOutput.record(LESSON, "enum-param", "GET /orders?status=paid → " + lower.statusCode()
                + "\nGET /orders?status=PAID → " + upper.statusCode() + "\nGET /orders (status 없음) → " + missing.statusCode());
    }


    @Test
    @DisplayName("본문 JSON에 없는 int 필드는 0, 모르는 필드는 무시하고 200. JSON 문법이 틀리면 HttpMessageNotReadableException으로 400")
    void requestBodyBinding() {
        HttpResponse<String> partial = send("POST", "/orders/echo", "{\"menu\":\"latte\",\"coupon\":\"WELCOME\"}", null);
        HttpResponse<String> broken = send("POST", "/orders/echo", "{\"menu\":\"latte\",", null);

        assertThat(partial.statusCode()).isEqualTo(200);
        assertThat(partial.body()).isEqualTo("{\"menu\":\"latte\",\"quantity\":0}");
        assertThat(broken.statusCode()).isEqualTo(400);
        assertThat(ExceptionRecorder.SEEN.get("POST /orders/echo").exception()).isEqualTo("HttpMessageNotReadableException");
        CiOutput.record(LESSON, "body", "보낸 본문: {\"menu\":\"latte\",\"coupon\":\"WELCOME\"}\n→ " + partial.statusCode()
                + ", 컨트롤러가 받은 것: " + partial.body() + "\n보낸 본문: {\"menu\":\"latte\", (끝이 잘림)\n→ " + broken.statusCode()
                + ", 예외: " + ExceptionRecorder.SEEN.get("POST /orders/echo").exception());
    }

    @Test
    @DisplayName("본문이 JSON이어도 Content-Type이 폼(application/x-www-form-urlencoded)이면 CreateOrder로 읽을 컨버터가 없어 컨트롤러 전에 415")
    void unsupportedMediaType() {
        // curl -d는 Content-Type을 적지 않으면 폼 형식이라고 적어 보낸다. 본문이 JSON이어도 그렇다
        int before = CREATE_CALLS.get();
        HttpResponse<String> res = web.exchange(web.request("/orders")
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(FORM_JSON)));

        assertThat(res.statusCode()).isEqualTo(415);
        assertThat(CREATE_CALLS.get()).isEqualTo(before);
        ExceptionRecorder.Seen seen = ExceptionRecorder.SEEN.get("POST /orders");
        assertThat(seen.handler()).isEqualTo("OrderController.create");
        assertThat(seen.exception()).isEqualTo("HttpMediaTypeNotSupportedException");
        CiOutput.record(LESSON, "415", "curl -d처럼 보낸 요청\nPOST /orders\nContent-Type: application/x-www-form-urlencoded\n\n"
                + FORM_JSON + "\n\n→ "
                + res.statusCode() + "\n컨트롤러 실행 횟수: " + (CREATE_CALLS.get() - before)
                + "\n" + seen.lines().replace("  ", "")
                + "\n응답 본문의 message: " + message(res));
    }

    static final String FORM_JSON = "{\"menu\":\"latte\",\"quantity\":2}";

    @Test
    @DisplayName("메시지 컨버터 목록에서 String은 문자열 컨버터와 잭슨이, Order는 잭슨만 쓸 수 있다")
    void messageConverters() {
        RequestMappingHandlerAdapter adapter = web.context().getBean(RequestMappingHandlerAdapter.class);
        List<HttpMessageConverter<?>> converters = adapter.getMessageConverters();
        List<String> lines = new ArrayList<>();
        for (int i = 0; i < converters.size(); i++) {
            HttpMessageConverter<?> c = converters.get(i);
            List<String> writes = new ArrayList<>();
            if (c.canWrite(String.class, null)) {
                writes.add("String");
            }
            if (c.canWrite(Order.class, null)) {
                writes.add("Order");
            }
            lines.add((i + 1) + ". " + c.getClass().getSimpleName() + (writes.isEmpty() ? "" : " ← " + String.join(", ", writes)));
        }

        List<String> names = converters.stream().map(c -> c.getClass().getSimpleName()).toList();
        assertThat(names).contains("StringHttpMessageConverter", "MappingJackson2HttpMessageConverter");
        assertThat(names.indexOf("StringHttpMessageConverter")).isLessThan(names.indexOf("MappingJackson2HttpMessageConverter"));
        assertThat(converters.stream().filter(c -> c.canWrite(Order.class, null)).map(c -> c.getClass().getSimpleName()))
                .containsOnly("MappingJackson2HttpMessageConverter");
        CiOutput.record(LESSON, "converters", "← 표시는 그 타입을 쓸 수 있다는 뜻\n" + String.join("\n", lines));
    }

    @Test
    @DisplayName("String 반환은 text/plain으로 따옴표 없이, 객체 반환은 application/json. "
            + "String에 Accept: application/json이면 목록에서 앞선 문자열 컨버터가 써서 본문이 JSON이 아니다")
    void stringVersusObject() {
        HttpResponse<String> ping = send("GET", "/ping", null, null);
        HttpResponse<String> order = send("GET", "/orders/7", null, null);
        HttpResponse<String> pingJson = send("GET", "/ping", null, "application/json");

        assertThat(ping.headers().firstValue("Content-Type").orElse("")).startsWith("text/plain");
        assertThat(ping.body()).isEqualTo("pong");
        assertThat(order.headers().firstValue("Content-Type").orElse("")).startsWith("application/json");
        assertThat(pingJson.statusCode()).isEqualTo(200);
        assertThat(pingJson.headers().firstValue("Content-Type").orElse("")).startsWith("application/json");
        assertThat(pingJson.body()).isEqualTo("pong");
        CiOutput.record(LESSON, "string-object", "GET /ping\nContent-Type: " + ping.headers().firstValue("Content-Type").orElse("")
                + "\n" + ping.body() + "\n\nGET /orders/7\nContent-Type: " + order.headers().firstValue("Content-Type").orElse("")
                + "\n" + order.body());
        CiOutput.record(LESSON, "string-json", "GET /ping\nAccept: application/json\n\n→ " + pingJson.statusCode()
                + "\nContent-Type: " + pingJson.headers().firstValue("Content-Type").orElse("") + "\n" + pingJson.body());
    }

    @Test
    @DisplayName("Accept: application/xml이나 text/csv면 쓸 컨버터가 없어 HttpMediaTypeNotAcceptableException으로 406")
    void notAcceptable() {
        int before = FIND_CALLS.get();
        HttpResponse<String> xml = send("GET", "/orders/7", null, "application/xml");
        HttpResponse<String> csv = send("GET", "/orders?status=PAID", null, "text/csv");

        assertThat(xml.statusCode()).isEqualTo(406);
        assertThat(csv.statusCode()).isEqualTo(406);
        assertThat(FIND_CALLS.get() - before).isEqualTo(1);
        assertThat(ExceptionRecorder.SEEN.get("GET /orders/7").exception()).isEqualTo("HttpMediaTypeNotAcceptableException");
        assertThat(ExceptionRecorder.SEEN.get("GET /orders?status=PAID").exception())
                .isEqualTo("HttpMediaTypeNotAcceptableException");
        CiOutput.record(LESSON, "406", "GET /orders/7, Accept: application/xml → " + xml.statusCode()
                + "\nGET /orders?status=PAID, Accept: text/csv → " + csv.statusCode()
                + "\n컨트롤러 find 실행 횟수: " + (FIND_CALLS.get() - before)
                + "\n예외: " + ExceptionRecorder.SEEN.get("GET /orders/7").exception());
    }

    @Test
    @DisplayName("ResponseEntity.created는 201과 Location 헤더")
    void created() {
        HttpResponse<String> res = send("POST", "/orders", "{\"menu\":\"latte\",\"quantity\":2}", null);

        assertThat(res.statusCode()).isEqualTo(201);
        assertThat(res.headers().firstValue("Location").orElse("")).isEqualTo("/orders/42");
        assertThat(res.body()).contains("\"status\":\"CREATED\"");
        CiOutput.record(LESSON, "created", "POST /orders\n→ " + res.statusCode() + "\nLocation: "
                + res.headers().firstValue("Location").orElse("") + "\n" + res.body());
    }

    @Test
    @DisplayName("엔티티를 @RequestBody로 받으면 클라이언트가 보낸 id와 status가 들어가고, 요청 record에는 들어가지 않는다")
    void entityAsRequestBody() {
        String json = "{\"id\":999,\"menu\":\"latte\",\"quantity\":2,\"status\":\"PAID\"}";
        HttpResponse<String> entity = send("POST", "/orders/entity", json, null);
        HttpResponse<String> record = send("POST", "/orders/echo", json, null);

        assertThat(entity.body()).contains("\"id\":999").contains("\"status\":\"PAID\"");
        assertThat(record.body()).isEqualTo("{\"menu\":\"latte\",\"quantity\":2}");
        CiOutput.record(LESSON, "entity", "보낸 본문: " + json + "\n엔티티로 받음 → " + entity.body() + "\n요청 record로 받음 → " + record.body());
    }

    // ── 안쪽 동작: 누가 어떤 순서로 ──

    @Test
    @DisplayName("POST /orders 하나에서 인자 채우기, 컨트롤러 실행, 반환 값 쓰기가 차례로 일어나고, 셋 다 핸들러 어댑터 안이다")
    void callPathInsideAdapter() {
        TRACES.clear();
        TRACE.set(true);
        HttpResponse<String> res;
        try {
            res = send("POST", "/orders", "{\"menu\":\"latte\",\"quantity\":2}", null);
        } finally {
            TRACE.set(false);
        }
        assertThat(res.statusCode()).isEqualTo(201);
        assertThat(TRACES.keySet()).containsExactly("read", "invoke", "write");

        List<String> read = TRACES.get("read");
        List<String> invoke = TRACES.get("invoke");
        List<String> write = TRACES.get("write");
        // 셋이 함께 지나온 길: 요청을 받아 어댑터에 맡기기까지
        int common = 0;
        while (common < read.size() && common < invoke.size() && common < write.size()
                && read.get(common).equals(invoke.get(common)) && read.get(common).equals(write.get(common))) {
            common++;
        }
        List<String> trunk = read.subList(0, common);
        assertThat(trunk).startsWith("DispatcherServlet.doDispatch").contains("RequestMappingHandlerAdapter.invokeHandlerMethod");
        assertThat(read).contains("InvocableHandlerMethod.getMethodArgumentValues", "RequestResponseBodyMethodProcessor.resolveArgument")
                .endsWith("CreateOrder.<init>");
        assertThat(invoke).contains("InvocableHandlerMethod.doInvoke").endsWith("OrderController.create");
        assertThat(write).contains("HandlerMethodReturnValueHandlerComposite.handleReturnValue",
                "AbstractMessageConverterMethodProcessor.writeWithMessageConverters").endsWith("Order.menu");

        CiOutput.record(LESSON, "call-path", "POST /orders → " + res.statusCode()
                + "\n\n[셋이 함께 지나온 길]\n  " + String.join("\n  ", trunk)
                + "\n\n[인자 채우기] 잭슨이 CreateOrder를 만들 때\n  " + String.join("\n  ", read.subList(common, read.size()))
                + "\n\n[컨트롤러 부르기]\n  " + String.join("\n  ", invoke.subList(common, invoke.size()))
                + "\n\n[반환 값 쓰기] 잭슨이 Order의 값을 읽을 때\n  " + String.join("\n  ", write.subList(common, write.size())));
    }

    @Test
    @DisplayName("경로의 표는 앱이 뜰 때 만들어진다. DispatcherServlet은 첫 요청 때 핸들러 매핑과 어댑터를 순서대로 모은다. 맨 뒤 매핑은 /**를 정적 파일 핸들러에 맡긴다")
    void handlerMappingsAndAdapters() {
        try (MiniWeb fresh = MiniWeb.start(OrderController.class)) {
            DispatcherServlet ds = fresh.context().getBean(DispatcherServlet.class);
            RequestMappingHandlerMapping mapping = fresh.context().getBean("requestMappingHandlerMapping",
                    RequestMappingHandlerMapping.class);
            long rows = mapping.getHandlerMethods().values().stream()
                    .filter(m -> m.getBeanType() == OrderController.class).count();
            List<HandlerMapping> beforeFirstRequest = ds.getHandlerMappings();
            assertThat(rows).isEqualTo(5);
            assertThat(beforeFirstRequest).isNull();

            fresh.get("/orders/7");
            List<HandlerMapping> mappings = ds.getHandlerMappings();
            assertThat(mappings).isNotNull();
            HandlerMapping last = mappings.get(mappings.size() - 1);
            assertThat(last).isInstanceOf(SimpleUrlHandlerMapping.class);
            Object resourceHandler = ((SimpleUrlHandlerMapping) last).getHandlerMap().get("/**");
            assertThat(resourceHandler).isInstanceOf(ResourceHttpRequestHandler.class);
            assertThat(mappings.get(1)).isInstanceOf(RequestMappingHandlerMapping.class);

            HandlerMethod find = mapping.getHandlerMethods().values().stream()
                    .filter(m -> m.getMethod().getName().equals("find")).findFirst().orElseThrow();
            @SuppressWarnings("unchecked")
            List<HandlerAdapter> adapters = (List<HandlerAdapter>) ReflectionTestUtils.getField(ds, "handlerAdapters");
            assertThat(adapters).anyMatch(a -> a instanceof RequestMappingHandlerAdapter && a.supports(find));
            assertThat(adapters).anyMatch(a -> a instanceof HttpRequestHandlerAdapter && a.supports(resourceHandler));

            StringBuilder out = new StringBuilder();
            out.append("[앱이 뜬 뒤, 첫 요청 전]\n");
            out.append("  RequestMappingHandlerMapping의 표에 든 OrderController의 줄: ").append(rows).append("\n");
            out.append("  DispatcherServlet이 모은 핸들러 매핑: ").append(beforeFirstRequest).append("\n");
            out.append("\n[첫 요청 뒤] DispatcherServlet이 묻는 핸들러 매핑 (묻는 순서)\n");
            for (int i = 0; i < mappings.size(); i++) {
                HandlerMapping m = mappings.get(i);
                out.append("  ").append(i + 1).append(". ").append(m.getClass().getSimpleName());
                if (m == last) {
                    out.append("\n       /** → ").append(resourceHandler.getClass().getSimpleName());
                }
                out.append("\n");
            }
            CiOutput.record(LESSON, "startup-mappings", out.toString().stripTrailing());
            out = new StringBuilder("DispatcherServlet이 묻는 핸들러 어댑터 (묻는 순서)\n");
            for (int i = 0; i < adapters.size(); i++) {
                HandlerAdapter a = adapters.get(i);
                out.append("  ").append(i + 1).append(". ").append(a.getClass().getSimpleName());
                if (a.supports(find)) {
                    out.append("\n       부를 줄 앎: OrderController.find");
                }
                if (a.supports(resourceHandler)) {
                    out.append("\n       부를 줄 앎: ResourceHttpRequestHandler");
                }
                out.append("\n");
            }
            CiOutput.record(LESSON, "adapters", out.toString().stripTrailing());
        }
    }

    /** 리졸버를 보일 인자들. 핸들러로 등록하지 않는다 */
    static class ArgumentSamples {
        void raw(HttpServletRequest request) {
        }
    }

    private static <T> int firstIndex(List<T> list, Predicate<T> test) {
        for (int i = 0; i < list.size(); i++) {
            if (test.test(list.get(i))) {
                return i;
            }
        }
        return -1;
    }

    @Test
    @DisplayName("인자마다 리졸버 목록을 순서대로 물어 처음으로 맡겠다는 리졸버가 채운다. @RequestBody와 @ResponseBody는 같은 클래스가 맡는다")
    void argumentResolvers() throws Exception {
        RequestMappingHandlerAdapter adapter = web.context().getBean(RequestMappingHandlerAdapter.class);
        List<HandlerMethodArgumentResolver> resolvers = adapter.getArgumentResolvers();
        List<HandlerMethodReturnValueHandler> handlers = adapter.getReturnValueHandlers();

        Map<String, MethodParameter> params = new LinkedHashMap<>();
        params.put("find(@PathVariable long id)",
                new MethodParameter(OrderController.class.getDeclaredMethod("find", long.class), 0));
        params.put("list(@RequestParam OrderStatus status)",
                new MethodParameter(OrderController.class.getDeclaredMethod("list", OrderStatus.class), 0));
        params.put("create(@RequestBody CreateOrder req)",
                new MethodParameter(OrderController.class.getDeclaredMethod("create", CreateOrder.class), 0));
        params.put("raw(HttpServletRequest request)",
                new MethodParameter(ArgumentSamples.class.getDeclaredMethod("raw", HttpServletRequest.class), 0));

        StringBuilder out = new StringBuilder("인자 리졸버 " + resolvers.size() + "개를 이 순서로 물어요\n");
        Map<String, String> chosen = new LinkedHashMap<>();
        for (Map.Entry<String, MethodParameter> e : params.entrySet()) {
            int i = firstIndex(resolvers, r -> r.supportsParameter(e.getValue()));
            chosen.put(e.getKey(), resolvers.get(i).getClass().getSimpleName());
            out.append("\n").append(e.getKey()).append("\n  → ").append(i + 1).append("번째 ")
                    .append(resolvers.get(i).getClass().getSimpleName());
        }

        Map<String, MethodParameter> returns = new LinkedHashMap<>();
        Method findMethod = OrderController.class.getDeclaredMethod("find", long.class);
        Method createMethod = OrderController.class.getDeclaredMethod("create", CreateOrder.class);
        returns.put("find의 반환 Order", new MethodParameter(findMethod, -1));
        returns.put("create의 반환 ResponseEntity<Order>", new MethodParameter(createMethod, -1));
        CiOutput.record(LESSON, "resolvers", out.toString());
        out = new StringBuilder("반환 값 처리기 " + handlers.size() + "개를 이 순서로 물어요\n");
        Map<String, String> chosenReturn = new LinkedHashMap<>();
        for (Map.Entry<String, MethodParameter> e : returns.entrySet()) {
            int i = firstIndex(handlers, h -> h.supportsReturnType(e.getValue()));
            chosenReturn.put(e.getKey(), handlers.get(i).getClass().getSimpleName());
            out.append("\n").append(e.getKey()).append("\n  → ").append(i + 1).append("번째 ")
                    .append(handlers.get(i).getClass().getSimpleName());
        }

        assertThat(chosen.values()).containsExactly("PathVariableMethodArgumentResolver",
                "RequestParamMethodArgumentResolver", "RequestResponseBodyMethodProcessor",
                "ServletRequestMethodArgumentResolver");
        assertThat(chosenReturn.get("find의 반환 Order")).isEqualTo("RequestResponseBodyMethodProcessor");
        assertThat(chosen.get("create(@RequestBody CreateOrder req)")).isEqualTo(chosenReturn.get("find의 반환 Order"));
        CiOutput.record(LESSON, "return-handlers", out.toString());
    }

    @Test
    @DisplayName("-parameters 없이 컴파일하면 이름에 기대는 @PathVariable과 @RequestParam이 500. 이름을 적거나 @RequestBody면 된다")
    void parameterNamesNeedCompilerFlag() throws Exception {
        String src = """
                import java.util.Map;
                import org.springframework.web.bind.annotation.*;

                @RestController
                @RequestMapping("/orders")
                public class OrderController {
                  @GetMapping("/{id}")
                  String find(@PathVariable long id) {
                    return "order " + id;
                  }

                  @GetMapping
                  String list(@RequestParam String status) {
                    return "orders " + status;
                  }

                  @PostMapping
                  String create(@RequestBody Map<String, Object> req) {
                    return "created " + req.get("menu");
                  }

                  @GetMapping("/named/{id}")
                  String named(@PathVariable("id") long id) {
                    return "order " + id;
                  }
                }
                """;
        JavaSource.Result compiled = JavaSource.compile("OrderController", src);
        assertThat(compiled.ok()).as(String.valueOf(compiled.errors())).isTrue();
        Class<?> plain = compiled.load("OrderController");
        boolean plainHasNames = plain.getDeclaredMethod("find", long.class).getParameters()[0].isNamePresent();
        boolean gradleHasNames = OrderController.class.getDeclaredMethod("find", long.class).getParameters()[0].isNamePresent();
        assertThat(plainHasNames).isFalse();
        assertThat(gradleHasNames).isTrue();

        try (MiniWeb w = MiniWeb.start(plain)) {
            HttpResponse<String> find = w.exchange(w.request("/orders/7").GET());
            HttpResponse<String> list = w.exchange(w.request("/orders?status=PAID").GET());
            HttpResponse<String> create = w.exchange(w.request("/orders").header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString("{\"menu\":\"latte\"}")));
            HttpResponse<String> named = w.exchange(w.request("/orders/named/7").GET());

            assertThat(find.statusCode()).isEqualTo(500);
            assertThat(message(find)).contains("parameter name information not available via reflection")
                    .contains("-parameters");
            assertThat(list.statusCode()).isEqualTo(500);
            assertThat(create.statusCode()).isEqualTo(200);
            assertThat(named.statusCode()).isEqualTo(200);
            CiOutput.record(LESSON, "param-names", "-parameters 없이 컴파일한 OrderController\n"
                    + "  find의 매개변수 이름이 클래스 파일에 있나 → " + plainHasNames
                    + "\n\nGET /orders/7 → " + find.statusCode() + "\n  " + message(find)
                    + "\nGET /orders?status=PAID → " + list.statusCode() + "\n  " + message(list)
                    + "\nPOST /orders (JSON 본문) → " + create.statusCode()
                    + "\nGET /orders/named/7 (@PathVariable(\"id\")) → " + named.statusCode()
                    + "\n\n비교: Gradle로 컴파일한 이 레슨의 OrderController\n"
                    + "  find의 매개변수 이름이 클래스 파일에 있나 → " + gradleHasNames);
        }
    }

    @Test
    @DisplayName("GET /orders/new는 /orders/{id}와 /orders/new 두 줄에 다 맞고, 변수 자리가 없는 /orders/new가 골라진다")
    void mostSpecificPatternWins() {
        HttpResponse<String> form = send("GET", "/orders/new", null, null);
        HttpResponse<String> order = send("GET", "/orders/8", null, null);

        assertThat(form.body()).isEqualTo("new-order-form");
        assertThat(order.body()).contains("\"id\":8");
        CiOutput.record(LESSON, "specific", "GET /orders/new → " + form.body() + " (OrderFormController.form)"
                + "\nGET /orders/8 → " + order.body() + " (OrderController.find)");
    }
}
