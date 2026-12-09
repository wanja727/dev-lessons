package lab.devlessons.exceptionvalidation;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.Filter;
import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Constraint;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import jakarta.validation.Payload;
import jakarta.validation.Valid;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import lab.devlessons.support.CiOutput;
import lab.devlessons.support.MiniWeb;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.web.ErrorProperties;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.boot.web.servlet.error.DefaultErrorAttributes;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.DispatcherServlet;
import org.springframework.web.servlet.HandlerExceptionResolver;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.ModelAndView;
import org.springframework.web.servlet.handler.HandlerExceptionResolverComposite;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/** 레슨 "예외 처리와 검증"(S8)의 주장을 작은 웹 앱(MiniWeb)으로 확인한다. 검증은 spring-boot-starter-validation(Hibernate Validator)을 쓴다. */
class ExceptionValidationTest {

    private static final String LESSON = "exception-validation";

    public enum Grade { BASIC, VIP }

    public record Member(long id, String email) {
    }

    /** 레슨의 코드 request */
    public record SignUp(@NotBlank @Email String email, @NotNull @Min(0) Integer age, Grade grade) {
    }

    public static class MemberNotFoundException extends RuntimeException {
        public MemberNotFoundException(long id) {
            super("회원 " + id + "를 찾을 수 없어요");
        }
    }

    static final AtomicInteger CREATE_CALLS = new AtomicInteger();

    @RestController
    static class MemberController {
        @GetMapping("/members/{id}")
        Member find(@PathVariable long id) {
            if (id == 1) {
                return new Member(1, "kim@a.com");
            }
            throw new MemberNotFoundException(id);
        }

        @PostMapping("/members")
        Member create(@RequestBody @Valid SignUp req) {
            CREATE_CALLS.incrementAndGet();
            return new Member(2, req.email());
        }

        @PostMapping("/members/no-valid")
        SignUp createWithoutValid(@RequestBody SignUp req) {
            return req;
        }

        @GetMapping("/members")
        List<Member> page(@RequestParam @Min(1) int page) {
            return List.of();
        }

        @GetMapping("/boom")
        String boom() {
            throw new IllegalStateException("DB 연결 실패: select * from member");
        }

        @GetMapping("/coupons/{id}")
        String coupon(@PathVariable long id) {
            throw new CouponNotFoundException();
        }

        @PostMapping("/members/traced")
        Member createTraced(@RequestBody @Valid TracedSignUp req) {
            CREATE_CALLS.incrementAndGet();
            return new Member(3, req.email());
        }

        /** 다른 인자에 검증 어노테이션(@Min)이 바로 붙어 있어 메서드 검증이 걸리는 메서드 */
        @PostMapping("/members/limited")
        Member createLimited(@RequestBody @Valid SignUp req, @RequestParam @Min(1) int limit) {
            return new Member(4, req.email());
        }
    }

    /** 질문 1의 더 알아보기: @ResponseStatus를 붙인 예외 */
    @ResponseStatus(HttpStatus.NOT_FOUND)
    public static class CouponNotFoundException extends RuntimeException {
    }

    // ── 검증이 언제 일어나는지 보는 장치 ──
    static final List<String> STEPS = Collections.synchronizedList(new ArrayList<>());
    static volatile List<String> validatorPath = List.of();
    static volatile List<String> readerPath = List.of();

    /** 검사는 하지 않고, 자기를 부른 스프링 코드만 남기는 검증 어노테이션 */
    @Target(ElementType.FIELD)
    @Retention(RetentionPolicy.RUNTIME)
    @Constraint(validatedBy = TracingValidator.class)
    public @interface Traced {
        String message() default "검사함";

        Class<?>[] groups() default {};

        Class<? extends Payload>[] payload() default {};
    }

    public static class TracingValidator implements ConstraintValidator<Traced, Object> {
        @Override
        public boolean isValid(Object value, ConstraintValidatorContext context) {
            STEPS.add(springCaller() + ": 검증기가 email을 검사함");
            validatorPath = springPath();
            return true;
        }
    }

    /** 레슨의 코드 request와 같은 검증에 @Traced만 더한 요청 */
    public record TracedSignUp(@Traced @NotBlank @Email String email, @NotNull @Min(0) Integer age) {
        public TracedSignUp {
            STEPS.add(springCaller() + ": 잭슨이 본문으로 TracedSignUp을 만듦");
            readerPath = springPath();
        }
    }

    /** 호출 경로에서 가장 가까운 스프링 MVC의 인자 처리 메서드 이름 */
    static String springCaller() {
        return StackWalker.getInstance().walk(frames -> frames
                .filter(f -> f.getClassName().startsWith("org.springframework.web.servlet.mvc.method.annotation."))
                .map(f -> f.getMethodName())
                .findFirst().orElse("없음"));
    }

    /** 검증기를 부른 스프링 코드 전체 (바깥 → 안) */
    static List<String> springPath() {
        List<String> path = new ArrayList<>(StackWalker.getInstance().walk(frames -> frames
                .filter(f -> f.getClassName().startsWith("org.springframework."))
                .map(f -> f.getClassName().replaceAll("^.*\\.", "") + "." + f.getMethodName())
                .toList()));
        Collections.reverse(path);
        return path;
    }

    /** 레슨의 코드 advice + invalid + 본문을 읽지 못함 + fallback */
    @RestControllerAdvice
    static class ApiExceptionHandler {
        @ExceptionHandler(MemberNotFoundException.class)
        ProblemDetail notFound(MemberNotFoundException e) {
            return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, e.getMessage());
        }

        @ExceptionHandler(Exception.class)
        ProblemDetail unknown(Exception e) {
            return ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR, "잠시 후 다시 시도해 주세요");
        }

        @ExceptionHandler(MethodArgumentNotValidException.class)
        ProblemDetail invalid(MethodArgumentNotValidException e) {
            ProblemDetail p = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "입력 값이 올바르지 않아요");
            p.setProperty("errors", e.getBindingResult().getFieldErrors().stream()
                    .map(f -> f.getField() + ": " + f.getDefaultMessage()).sorted().toList());
            return p;
        }

        @ExceptionHandler(HttpMessageNotReadableException.class)
        ProblemDetail unreadable(HttpMessageNotReadableException e) {
            return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "요청 본문을 읽을 수 없어요. 값의 형식을 확인해 주세요");
        }
    }

    /** 컨트롤러 안의 핸들러가 어드바이스보다 먼저인지 보는 컨트롤러 */
    @RestController
    static class OrderController {
        @GetMapping("/orders/conflict")
        String conflict() {
            throw new IllegalStateException("이미 결제된 주문");
        }

        @ExceptionHandler(IllegalStateException.class)
        ProblemDetail local(IllegalStateException e) {
            return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
        }
    }

    /** 실무 구역: ResponseEntityExceptionHandler를 상속한 어드바이스 */
    @RestControllerAdvice
    static class StandardAdvice extends ResponseEntityExceptionHandler {
    }

    /** Exception 그물만 두고 ResponseEntityExceptionHandler를 상속하지 않은 어드바이스. 받은 예외의 클래스 이름을 응답에 남긴다 */
    @RestControllerAdvice
    static class NetOnlyAdvice {
        @ExceptionHandler(Exception.class)
        ProblemDetail unknown(Exception e) {
            ProblemDetail p = ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR, "잠시 후 다시 시도해 주세요");
            p.setProperty("caught", e.getClass().getSimpleName());
            return p;
        }
    }

    /** 없는 회원 핸들러 하나만 둔 어드바이스(레슨 질문 4 위젯의 둘째 단계) */
    @RestControllerAdvice
    static class MemberOnlyAdvice {
        @ExceptionHandler(MemberNotFoundException.class)
        ProblemDetail notFound(MemberNotFoundException e) {
            return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, e.getMessage());
        }
    }

    /** ResponseEntityExceptionHandler를 상속하고 Exception 그물을 더한 어드바이스(레슨의 코드 standard) */
    @RestControllerAdvice
    static class StandardWithNetAdvice extends ResponseEntityExceptionHandler {
        @ExceptionHandler(Exception.class)
        ProblemDetail unknown(Exception e) {
            ProblemDetail p = ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR, "잠시 후 다시 시도해 주세요");
            p.setProperty("caught", e.getClass().getSimpleName());
            return p;
        }
    }

    /** 실무 구역의 어드바이스: ResponseEntityExceptionHandler를 상속하고, 내 예외 핸들러와 그물을 더하고, 검증 실패 응답에 errors를 담는다 */
    @RestControllerAdvice
    static class ProductionAdvice extends ResponseEntityExceptionHandler {
        @ExceptionHandler(MemberNotFoundException.class)
        ProblemDetail notFound(MemberNotFoundException e) {
            return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, e.getMessage());
        }

        @ExceptionHandler(Exception.class)
        ProblemDetail unknown(Exception e) {
            return ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR, "잠시 후 다시 시도해 주세요");
        }

        @Override
        protected ResponseEntity<Object> handleMethodArgumentNotValid(MethodArgumentNotValidException e,
                HttpHeaders headers, HttpStatusCode status, WebRequest request) {
            ProblemDetail p = e.getBody();
            p.setDetail("입력 값이 올바르지 않아요");
            p.setProperty("errors", e.getBindingResult().getFieldErrors().stream()
                    .map(f -> f.getField() + ": " + f.getDefaultMessage()).sorted().toList());
            return handleExceptionInternal(e, p, headers, status, request);
        }
    }

    /** 컨트롤러 안에 Exception 핸들러를 둔 컨트롤러. 어드바이스에 더 가까운 핸들러가 있어도 이것이 먼저인지 본다 */
    @RestController
    static class LegacyMemberController {
        @GetMapping("/legacy/members/{id}")
        Member find(@PathVariable long id) {
            throw new MemberNotFoundException(id);
        }

        @ExceptionHandler(Exception.class)
        ProblemDetail any(Exception e) {
            return ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR, "컨트롤러 안의 Exception 핸들러");
        }
    }

    /** 공통 모듈에 있을 법한, 순서가 앞선 그물 어드바이스 */
    @RestControllerAdvice
    @Order(1)
    static class CommonNetAdvice {
        @ExceptionHandler(Exception.class)
        ProblemDetail unknown(Exception e) {
            return ProblemDetail.forStatusAndDetail(HttpStatus.INTERNAL_SERVER_ERROR, "공통 어드바이스의 그물");
        }
    }

    /** 없는 회원 핸들러를 그물보다 앞 순서로 둔 어드바이스 */
    @RestControllerAdvice
    @Order(0)
    static class FirstMemberAdvice {
        @ExceptionHandler(MemberNotFoundException.class)
        ProblemDetail notFound(MemberNotFoundException e) {
            return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, e.getMessage());
        }
    }

    /** 에러 디스패치(/error)에만 거는 필터. 몇 번 상태로 다시 왔는지와 /error를 맡은 핸들러를 남긴다 */
    @Configuration(proxyBeanMethods = false)
    static class ErrorDispatchLog {
        @Bean
        FilterRegistrationBean<Filter> errorDispatchFilter() {
            FilterRegistrationBean<Filter> reg = new FilterRegistrationBean<>((req, res, chain) -> {
                HttpServletRequest r = (HttpServletRequest) req;
                chain.doFilter(req, res);
                Object h = r.getAttribute(HandlerMapping.BEST_MATCHING_HANDLER_ATTRIBUTE);
                String handler = h instanceof HandlerMethod m
                        ? m.getBeanType().getSimpleName() + "." + m.getMethod().getName() : String.valueOf(h);
                TRACE.add("톰캣이 " + r.getRequestURI() + "로 다시 보냄 (상태 "
                        + r.getAttribute(RequestDispatcher.ERROR_STATUS_CODE) + ") → " + handler + "가 본문을 씀");
                Object stored = r.getAttribute(DefaultErrorAttributes.class.getName() + ".ERROR");
                storedByErrorAttributes = stored == null ? "없음" : stored.getClass().getSimpleName();
            });
            reg.setDispatcherTypes(DispatcherType.ERROR);
            return reg;
        }
    }

    static volatile String storedByErrorAttributes = "없음";

    /** 질문 2의 더 알아보기: /guarded/ 아래 요청에서 예외를 던지는 필터 */
    @Configuration(proxyBeanMethods = false)
    static class ThrowingFilterConfig {
        @Bean
        FilterRegistrationBean<Filter> throwingFilter() {
            FilterRegistrationBean<Filter> reg = new FilterRegistrationBean<>((req, res, chain) -> {
                throw new IllegalStateException("토큰이 없어요");
            });
            reg.addUrlPatterns("/guarded/*");
            return reg;
        }
    }

    static final List<String> TRACE = Collections.synchronizedList(new ArrayList<>());

    /** DispatcherServlet이 묻는 처리기 묶음(HandlerExceptionResolverComposite)의 처리기마다 결과를 TRACE에 남기게 감싼다 */
    private static void traceResolvers(MiniWeb web) {
        HandlerExceptionResolverComposite composite = web.context()
                .getBean("handlerExceptionResolver", HandlerExceptionResolverComposite.class);
        List<HandlerExceptionResolver> wrapped = composite.getExceptionResolvers().stream()
                .map(r -> (HandlerExceptionResolver) (req, res, handler, ex) -> {
                    ModelAndView mv = r.resolveException(req, res, handler, ex);
                    TRACE.add(r.getClass().getSimpleName() + " → " + (mv == null ? "못 바꿈" : "바꿈 (" + res.getStatus() + ")"));
                    return mv;
                })
                .toList();
        composite.setExceptionResolvers(wrapped);
    }

    private static HttpResponse<String> post(MiniWeb web, String path, String json) {
        return web.exchange(web.request(path).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json)));
    }

    private static HttpResponse<String> get(MiniWeb web, String path) {
        return web.exchange(web.request(path).GET());
    }

    private static String clean(String body) {
        return body.replaceAll("\"timestamp\":\"[^\"]*\",", "").replaceAll("\"timestamp\":\\d+,", "");
    }

    @Test
    @DisplayName("처리하지 않은 내 예외는 500이고, 기본 본문은 status, error, path를 가진다. 타입 변환 실패는 400이다")
    void defaultErrorResponse() {
        try (MiniWeb web = MiniWeb.startWith(new String[] {"server.error.include-message=never"}, MemberController.class)) {
            HttpResponse<String> notFound = get(web, "/members/999");
            HttpResponse<String> typo = get(web, "/members/abc");

            assertThat(notFound.statusCode()).isEqualTo(500);
            assertThat(notFound.body()).contains("\"status\":500", "\"error\":\"Internal Server Error\"", "\"path\":\"/members/999\"")
                    .doesNotContain("찾을 수 없어요");
            assertThat(typo.statusCode()).isEqualTo(400);
            CiOutput.record(LESSON, "default", "GET /members/999 → " + notFound.statusCode() + "\n" + notFound.body()
                    + "\n\nGET /members/abc → " + typo.statusCode() + "\n" + typo.body());
        }
    }

    @Test
    @DisplayName("DispatcherServlet은 예외를 처리기에 차례로 묻는다. 아무도 바꾸지 못하면 톰캣이 500으로 정하고 /error로 다시 보낸다. 스프링 MVC의 예외는 DefaultHandlerExceptionResolver가 400으로 정하고 역시 /error가 본문을 쓴다")
    void resolverChain() {
        assertThat(new ErrorProperties().getIncludeMessage()).isEqualTo(ErrorProperties.IncludeAttribute.NEVER);
        try (MiniWeb web = MiniWeb.startWith(new String[] {"server.error.include-message=never"},
                MemberController.class, ErrorDispatchLog.class)) {
            get(web, "/members/1");
            @SuppressWarnings("unchecked")
            List<HandlerExceptionResolver> resolvers = (List<HandlerExceptionResolver>) ReflectionTestUtils
                    .getField(web.context().getBean(DispatcherServlet.class), "handlerExceptionResolvers");
            List<String> lines = new ArrayList<>();
            lines.add("DispatcherServlet이 묻는 처리기 (묻는 순서)");
            int i = 1;
            for (HandlerExceptionResolver r : resolvers) {
                if (r instanceof HandlerExceptionResolverComposite c) {
                    for (HandlerExceptionResolver inner : c.getExceptionResolvers()) {
                        lines.add("  " + i++ + ". " + inner.getClass().getSimpleName());
                    }
                } else {
                    lines.add("  " + i++ + ". " + r.getClass().getSimpleName());
                }
            }
            CiOutput.record(LESSON, "resolvers", String.join("\n", lines));
            assertThat(lines).anyMatch(l -> l.endsWith("ExceptionHandlerExceptionResolver"));

            traceResolvers(web);
            List<String> out = new ArrayList<>();
            for (String path : List.of("/members/999", "/coupons/7", "/members/abc")) {
                TRACE.clear();
                HttpResponse<String> res = get(web, path);
                out.add("GET " + path + " → " + res.statusCode());
                TRACE.forEach(t -> out.add("  " + t));
                out.add("");
            }
            String text = String.join("\n", out).strip();
            CiOutput.record(LESSON, "resolve-trace", text);
            assertThat(text).contains("DefaultHandlerExceptionResolver → 바꿈 (400)")
                    .contains("ResponseStatusExceptionResolver → 바꿈 (404)")
                    .contains("(상태 500) → BasicErrorController");
            // 마지막 요청(/members/abc)의 예외를 DefaultErrorAttributes가 적어 두었다가 /error에서 읽는다
            assertThat(storedByErrorAttributes).isEqualTo("MethodArgumentTypeMismatchException");
        }
        // 어드바이스의 핸들러가 바꾸면 뒤의 처리기에 묻지 않고 /error로도 가지 않는다
        try (MiniWeb web = MiniWeb.start(MemberController.class, ApiExceptionHandler.class, ErrorDispatchLog.class)) {
            traceResolvers(web);
            TRACE.clear();
            HttpResponse<String> res = get(web, "/members/999");
            List<String> out = new ArrayList<>();
            out.add("GET /members/999 → " + res.statusCode() + " (어드바이스 있음)");
            TRACE.forEach(t -> out.add("  " + t));
            assertThat(TRACE).containsExactly("ExceptionHandlerExceptionResolver → 바꿈 (404)");
            CiOutput.record(LESSON, "resolve-advice", String.join("\n", out));
        }
    }

    @Test
    @DisplayName("ResponseEntityExceptionHandler를 상속한 어드바이스 하나로 내 예외, 검증 실패, 본문을 읽지 못함, 타입 변환 실패, 405, 예상하지 못한 예외가 모두 ProblemDetail이 되고 상태 코드는 제자리에 남는다")
    void productionAdvice() {
        try (MiniWeb web = MiniWeb.start(MemberController.class, ProductionAdvice.class)) {
            List<HttpResponse<String>> res = List.of(
                    get(web, "/members/999"),
                    web.exchange(web.request("/members").header("Content-Type", "application/json")
                            .header("Accept-Language", "ko")
                            .POST(HttpRequest.BodyPublishers.ofString("{\"email\":\" \",\"age\":20}"))),
                    post(web, "/members", "{\"email\":\"a@b.com\",\"age\":20,\"grade\":\"VIPP\"}"),
                    get(web, "/members/abc"),
                    web.exchange(web.request("/boom").POST(HttpRequest.BodyPublishers.noBody())),
                    get(web, "/boom"));
            String[] names = {"GET /members/999", "POST /members email=\" \"", "POST /members grade=VIPP",
                    "GET /members/abc", "POST /boom", "GET /boom"};
            List<String> out = new ArrayList<>();
            for (int i = 0; i < names.length; i++) {
                HttpResponse<String> r = res.get(i);
                assertThat(r.headers().firstValue("Content-Type").orElse("")).startsWith("application/problem+json");
                out.add(names[i] + " → " + r.statusCode() + "\n" + r.body());
            }
            assertThat(res).extracting(HttpResponse::statusCode).containsExactly(404, 400, 400, 400, 405, 500);
            assertThat(res.get(1).body()).contains("\"errors\":[\"email: 공백일 수 없습니다\"");
            assertThat(res.get(5).body()).doesNotContain("select");
            CiOutput.record(LESSON, "production", String.join("\n\n", out));
        }
    }

    @Test
    @DisplayName("필터에서 난 예외는 처리기에 닿지 않아 어드바이스가 받지 못하고, 톰캣이 /error로 보낸다")
    void filterExceptionSkipsAdvice() {
        try (MiniWeb web = MiniWeb.startWith(new String[] {"server.error.include-message=never"},
                MemberController.class, ApiExceptionHandler.class, ErrorDispatchLog.class, ThrowingFilterConfig.class)) {
            traceResolvers(web);
            TRACE.clear();
            HttpResponse<String> res = get(web, "/guarded/members/1");
            List<String> out = new ArrayList<>();
            out.add("GET /guarded/members/1 (필터가 예외를 던짐) → " + res.statusCode());
            TRACE.forEach(t -> out.add("  " + t));
            out.add(clean(res.body()));
            assertThat(res.statusCode()).isEqualTo(500);
            assertThat(TRACE).noneMatch(t -> t.contains("ExceptionHandlerExceptionResolver"));
            assertThat(res.body()).doesNotContain("잠시 후 다시 시도해 주세요").contains("\"error\":\"Internal Server Error\"");
            CiOutput.record(LESSON, "filter-exception", String.join("\n", out));
        }
    }

    @Test
    @DisplayName("어드바이스의 핸들러가 404와 ProblemDetail 본문을 만들고 Content-Type은 application/problem+json이다. 더 가까운 타입의 핸들러가 골라진다")
    void adviceTurnsExceptionIntoProblem() {
        try (MiniWeb web = MiniWeb.start(MemberController.class, ApiExceptionHandler.class)) {
            HttpResponse<String> res = get(web, "/members/999");

            assertThat(res.statusCode()).isEqualTo(404);
            assertThat(res.headers().firstValue("Content-Type").orElse("")).startsWith("application/problem+json");
            assertThat(res.body()).contains("\"detail\":\"회원 999를 찾을 수 없어요\"");
            CiOutput.record(LESSON, "advice", "GET /members/999 → " + res.statusCode() + "\nContent-Type: "
                    + res.headers().firstValue("Content-Type").orElse("") + "\n" + res.body());
        }
    }

    @Test
    @DisplayName("컨트롤러 안의 @ExceptionHandler가 어드바이스보다 먼저다")
    void localHandlerFirst() {
        try (MiniWeb web = MiniWeb.start(OrderController.class, MemberController.class, ApiExceptionHandler.class)) {
            HttpResponse<String> local = get(web, "/orders/conflict");
            HttpResponse<String> other = get(web, "/boom");

            assertThat(local.statusCode()).isEqualTo(409);
            assertThat(other.statusCode()).isEqualTo(500);
            CiOutput.record(LESSON, "local-first", "GET /orders/conflict (컨트롤러 안에 핸들러) → " + local.statusCode()
                    + "\nGET /boom (어드바이스의 Exception 핸들러) → " + other.statusCode() + "\n" + other.body());
        }
    }

    @Test
    @DisplayName("컨트롤러 안의 Exception 핸들러가 어드바이스의 더 가까운 핸들러보다 먼저다. 어드바이스가 둘이면 순서가 앞선 어드바이스에 맞는 핸들러가 있으면 그것이 골라진다")
    void whereHandlersAreSearched() {
        List<String> out = new ArrayList<>();
        try (MiniWeb web = MiniWeb.start(LegacyMemberController.class, MemberController.class, ApiExceptionHandler.class)) {
            HttpResponse<String> legacy = get(web, "/legacy/members/999");
            HttpResponse<String> normal = get(web, "/members/999");
            assertThat(legacy.statusCode()).isEqualTo(500);
            assertThat(normal.statusCode()).isEqualTo(404);
            out.add("[컨트롤러 안: Exception 핸들러 / 어드바이스: MemberNotFoundException 핸들러]");
            out.add("GET /legacy/members/999 → " + legacy.statusCode() + " " + detail(legacy.body()));
            out.add("GET /members/999 → " + normal.statusCode() + " " + detail(normal.body()));
        }
        try (MiniWeb web = MiniWeb.start(MemberController.class, CommonNetAdvice.class, MemberOnlyAdvice.class)) {
            HttpResponse<String> res = get(web, "/members/999");
            assertThat(res.statusCode()).isEqualTo(500);
            out.add("");
            out.add("[어드바이스 둘: @Order(1) 그물 / 순서 없음 없는 회원]");
            out.add("GET /members/999 → " + res.statusCode() + " " + detail(res.body()));
        }
        try (MiniWeb web = MiniWeb.start(MemberController.class, CommonNetAdvice.class, FirstMemberAdvice.class)) {
            HttpResponse<String> res = get(web, "/members/999");
            assertThat(res.statusCode()).isEqualTo(404);
            out.add("");
            out.add("[어드바이스 둘: @Order(1) 그물 / @Order(0) 없는 회원]");
            out.add("GET /members/999 → " + res.statusCode() + " " + detail(res.body()));
        }
        CiOutput.record(LESSON, "search-order", String.join("\n", out));
    }

    private static String detail(String body) {
        return body.replaceAll("^.*\"detail\":\"([^\"]*)\".*$", "\"$1\"");
    }

    @Test
    @DisplayName("@Valid 검증은 인자 리졸버가 잭슨으로 객체를 만든 뒤 같은 자리에서 하고, 걸리면 컨트롤러를 부르지 않는다")
    void validationInsideArgumentResolver() {
        try (MiniWeb web = MiniWeb.start(MemberController.class, ApiExceptionHandler.class)) {
            STEPS.clear();
            int before = CREATE_CALLS.get();
            HttpResponse<String> res = post(web, "/members/traced", "{\"email\":\" \",\"age\":-1}");
            assertThat(res.statusCode()).isEqualTo(400);
            assertThat(CREATE_CALLS.get()).isEqualTo(before);
            List<String> shown = List.of("DispatcherServlet.doDispatch", "RequestMappingHandlerAdapter.invokeHandlerMethod",
                    "InvocableHandlerMethod.getMethodArgumentValues", "RequestResponseBodyMethodProcessor.resolveArgument");
            // 잭슨이 객체를 만든 것도, 검증기가 검사한 것도 같은 인자 리졸버(resolveArgument) 안이고, 만든 다음에 검사한다
            assertThat(readerPath).containsSubsequence(shown);
            assertThat(validatorPath).containsSubsequence(shown);
            assertThat(STEPS).containsExactly("readWithMessageConverters: 잭슨이 본문으로 TracedSignUp을 만듦",
                    "validateIfApplicable: 검증기가 email을 검사함");
            List<String> out = new ArrayList<>();
            out.add("검증기를 부른 길 (바깥 → 안)");
            validatorPath.stream().filter(shown::contains).forEach(p -> out.add("  " + p));
            out.add("");
            out.add("resolveArgument 안에서 일어난 순서");
            for (int i = 0; i < STEPS.size(); i++) {
                out.add("  " + (i + 1) + ". " + STEPS.get(i));
            }
            out.add("");
            out.add("응답 " + res.statusCode() + ", 컨트롤러 실행 횟수: " + (CREATE_CALLS.get() - before));
            CiOutput.record(LESSON, "valid-where", String.join("\n", out));
        }
    }

    @Test
    @DisplayName("@Valid 요청에 잘못된 값을 보내면 컨트롤러를 부르지 않고 400과 필드 오류를 얻는다. @Valid가 없으면 200")
    void validation() {
        try (MiniWeb web = MiniWeb.start(MemberController.class, ApiExceptionHandler.class)) {
            int before = CREATE_CALLS.get();
            String bad = "{\"email\":\" \",\"age\":-1}";
            // 오류 문구는 요청의 Accept-Language를 따른다. 출력이 실행 환경에 따라 바뀌지 않게 한국어를 청한다
            HttpResponse<String> invalid = web.exchange(web.request("/members").header("Content-Type", "application/json")
                    .header("Accept-Language", "ko").POST(HttpRequest.BodyPublishers.ofString(bad)));
            HttpResponse<String> english = web.exchange(web.request("/members").header("Content-Type", "application/json")
                    .header("Accept-Language", "en").POST(HttpRequest.BodyPublishers.ofString(bad)));
            HttpResponse<String> noValid = post(web, "/members/no-valid", bad);

            assertThat(invalid.statusCode()).isEqualTo(400);
            assertThat(CREATE_CALLS.get()).isEqualTo(before);
            assertThat(invalid.body()).contains("email").contains("age").contains("공백일 수 없습니다");
            assertThat(english.body()).contains("must not be blank");
            CiOutput.record(LESSON, "valid-en", "Accept-Language: en → " + english.body().replaceAll("^.*(\"errors\".*)}$", "$1"));
            assertThat(noValid.statusCode()).isEqualTo(200);
            CiOutput.record(LESSON, "valid", "보낸 본문: " + bad + "\n\nPOST /members (@Valid) → " + invalid.statusCode()
                    + "\n컨트롤러 실행 횟수: " + (CREATE_CALLS.get() - before) + "\n" + invalid.body()
                    + "\n\nPOST /members/no-valid (@Valid 없음) → " + noValid.statusCode() + "\n" + noValid.body());
        }
    }

    record NotNullBox(@NotNull String v) {
    }

    record NotEmptyBox(@NotEmpty String v) {
    }

    record NotBlankBox(@NotBlank String v) {
    }

    record PrimitiveAge(@NotNull int age) {
    }

    @Test
    @DisplayName("null, 빈 문자열, 공백 문자열에 대한 @NotNull, @NotEmpty, @NotBlank의 결과. int 필드의 @NotNull은 걸리지 않는다")
    void notNullEmptyBlank() {
        Validator v = Validation.buildDefaultValidatorFactory().getValidator();
        String[] values = {null, "", " "};
        String[] shown = {"null", "\"\"", "\" \""};
        List<String> rows = new ArrayList<>();
        rows.add("값       @NotNull  @NotEmpty  @NotBlank");
        boolean[][] blocked = new boolean[3][3];
        for (int i = 0; i < 3; i++) {
            blocked[i][0] = !v.validate(new NotNullBox(values[i])).isEmpty();
            blocked[i][1] = !v.validate(new NotEmptyBox(values[i])).isEmpty();
            blocked[i][2] = !v.validate(new NotBlankBox(values[i])).isEmpty();
            rows.add(String.format("%-7s  %-8s  %-9s  %s", shown[i], mark(blocked[i][0]), mark(blocked[i][1]), mark(blocked[i][2])));
        }
        assertThat(blocked[0]).containsExactly(true, true, true);
        assertThat(blocked[1]).containsExactly(false, true, true);
        assertThat(blocked[2]).containsExactly(false, false, true);
        assertThat(v.validate(new PrimitiveAge(0))).isEmpty();
        CiOutput.record(LESSON, "not-null-blank", String.join("\n", rows));
        // message 속성을 주면 그 문구가 오류 문구가 된다. @Email은 null을 통과시킨다
        assertThat(v.validate(new CustomMessage(" ")))
                .extracting(c -> c.getMessage()).containsExactly("이메일을 입력해 주세요");
        assertThat(v.validate(new EmailOnly(null))).isEmpty();
    }

    record CustomMessage(@NotBlank(message = "이메일을 입력해 주세요") String email) {
    }

    record EmailOnly(@Email String email) {
    }

    private static String mark(boolean b) {
        return b ? "막음" : "통과";
    }

    @Test
    @DisplayName("@RequestParam @Min(1) int page에 0을 주면 컨트롤러 전에 400이다")
    void methodValidation() {
        try (MiniWeb web = MiniWeb.start(MemberController.class)) {
            HttpResponse<String> zero = get(web, "/members?page=0");
            HttpResponse<String> one = get(web, "/members?page=1");

            assertThat(zero.statusCode()).isEqualTo(400);
            assertThat(one.statusCode()).isEqualTo(200);
            CiOutput.record(LESSON, "method-validation", "GET /members?page=0 → " + zero.statusCode() + "\n" + clean(zero.body())
                    + "\nGET /members?page=1 → " + one.statusCode());
        }
        // 다른 인자에 @Min이 바로 붙으면 @Valid 본문의 검증도 메서드 검증으로 하고 HandlerMethodValidationException이 난다
        try (MiniWeb web = MiniWeb.start(MemberController.class, NetOnlyAdvice.class)) {
            HttpResponse<String> limited = post(web, "/members/limited?limit=5", "{\"email\":\" \",\"age\":20}");
            HttpResponse<String> plain = post(web, "/members", "{\"email\":\" \",\"age\":20}");
            assertThat(limited.body()).contains("\"caught\":\"HandlerMethodValidationException\"");
            assertThat(plain.body()).contains("\"caught\":\"MethodArgumentNotValidException\"");
        }
    }

    @Test
    @DisplayName("enum에 없는 값은 HttpMessageNotReadableException으로 400이고, 핸들러로 같은 형식으로 바꿀 수 있다")
    void enumConversionFailure() {
        String body = "{\"email\":\"a@b.com\",\"age\":20,\"grade\":\"VIPP\"}";
        try (MiniWeb plain = MiniWeb.start(MemberController.class)) {
            HttpResponse<String> res = post(plain, "/members", body);
            assertThat(res.statusCode()).isEqualTo(400);
            CiOutput.record(LESSON, "enum-default", "보낸 본문: " + body + "\n어드바이스 없음 → " + res.statusCode() + "\n" + clean(res.body()));
        }
        try (MiniWeb web = MiniWeb.start(MemberController.class, ApiExceptionHandler.class)) {
            HttpResponse<String> res = post(web, "/members", body);
            assertThat(res.statusCode()).isEqualTo(400);
            assertThat(res.body()).contains("요청 본문을 읽을 수 없어요");
            CiOutput.record(LESSON, "enum-handled", "HttpMessageNotReadableException 핸들러 → " + res.statusCode() + "\n" + res.body());
        }
    }

    @Test
    @DisplayName("Exception 그물은 예상하지 못한 예외도 같은 형식의 500으로 내보내고 예외 메시지를 응답에 넣지 않는다")
    void fallback() {
        try (MiniWeb web = MiniWeb.start(MemberController.class, ApiExceptionHandler.class)) {
            HttpResponse<String> res = get(web, "/boom");

            assertThat(res.statusCode()).isEqualTo(500);
            assertThat(res.body()).contains("잠시 후 다시 시도해 주세요").doesNotContain("select");
            CiOutput.record(LESSON, "fallback", "GET /boom (예외 메시지에 SQL이 들어 있음) → " + res.statusCode() + "\n" + res.body());
        }
    }

    @Test
    @DisplayName("Exception 그물만 두고 ResponseEntityExceptionHandler를 상속하지 않으면 타입 변환 실패, 본문 읽기, 검증, 405도 그물에 걸려 500이다. 상속한 어드바이스에 그물을 두면 4xx로 남는다")
    void netCatchesSpringMvcExceptions() {
        try (MiniWeb web = MiniWeb.start(MemberController.class, NetOnlyAdvice.class)) {
            String enumBody = "{\"email\":\"a@b.com\",\"age\":20,\"grade\":\"VIPP\"}";
            String[] names = {"GET /members/abc (타입 변환 실패)", "GET /members?page=0 (@Min(1) 위반)",
                    "POST /members grade=VIPP (본문을 읽지 못함)", "POST /members age=-1 (@Valid 실패)",
                    "POST /boom (GET만 받는 주소)"};
            List<HttpResponse<String>> res = List.of(
                    get(web, "/members/abc"),
                    get(web, "/members?page=0"),
                    post(web, "/members", enumBody),
                    post(web, "/members", "{\"email\":\"a@b.com\",\"age\":-1}"),
                    web.exchange(web.request("/boom").POST(HttpRequest.BodyPublishers.noBody())));
            List<String> lines = new ArrayList<>();
            for (int i = 0; i < names.length; i++) {
                lines.add(names[i] + " → " + res.get(i).statusCode() + "\n" + res.get(i).body());
            }
            assertThat(res).allSatisfy(r -> assertThat(r.statusCode()).isEqualTo(500));
            assertThat(res.get(0).body()).contains("\"caught\":\"MethodArgumentTypeMismatchException\"");
            assertThat(res.get(2).body()).contains("\"caught\":\"HttpMessageNotReadableException\"");
            assertThat(res.get(4).body()).contains("\"caught\":\"HttpRequestMethodNotSupportedException\"");
            CiOutput.record(LESSON, "net-only", "어드바이스: Exception 그물만 (ResponseEntityExceptionHandler 상속 없음)\n"
                    + "caught: 그물이 받은 예외의 이름 (테스트에서 보탬)\n\n" + String.join("\n\n", lines));
        }
        // 레슨 질문 4 위젯의 세 단계(어드바이스 없음, 없는 회원 핸들러만, ApiExceptionHandler 전부)에서 GET /members/abc
        int none;
        int memberOnly;
        int all;
        try (MiniWeb web = MiniWeb.start(MemberController.class)) {
            none = get(web, "/members/abc").statusCode();
        }
        try (MiniWeb web = MiniWeb.start(MemberController.class, MemberOnlyAdvice.class)) {
            memberOnly = get(web, "/members/abc").statusCode();
        }
        try (MiniWeb web = MiniWeb.start(MemberController.class, ApiExceptionHandler.class)) {
            all = get(web, "/members/abc").statusCode();
        }
        assertThat(none).isEqualTo(400);
        assertThat(memberOnly).isEqualTo(400);
        assertThat(all).isEqualTo(500);
        CiOutput.record(LESSON, "net-stages", "GET /members/abc\n어드바이스 없음 → " + none
                + "\n없는 회원 핸들러만 → " + memberOnly + "\n검증, 본문, Exception 핸들러까지 → " + all);
        try (MiniWeb web = MiniWeb.start(MemberController.class, StandardWithNetAdvice.class)) {
            HttpResponse<String> typo = get(web, "/members/abc");
            HttpResponse<String> wrongMethod = web.exchange(web.request("/boom").POST(HttpRequest.BodyPublishers.noBody()));
            HttpResponse<String> boom = get(web, "/boom");

            assertThat(typo.statusCode()).isEqualTo(400);
            assertThat(wrongMethod.statusCode()).isEqualTo(405);
            assertThat(boom.statusCode()).isEqualTo(500);
            CiOutput.record(LESSON, "net-with-standard", "어드바이스: ResponseEntityExceptionHandler 상속 + Exception 그물\n\n"
                    + "GET /members/abc → " + typo.statusCode() + "\n" + typo.body()
                    + "\n\nPOST /boom (GET만 받는 주소) → " + wrongMethod.statusCode() + "\n" + wrongMethod.body()
                    + "\n\nGET /boom (예상하지 못한 예외) → " + boom.statusCode() + "\n" + boom.body());
        }
    }

    @Test
    @DisplayName("ResponseEntityExceptionHandler를 상속하거나 spring.mvc.problemdetails.enabled=true면 타입 변환 실패도 ProblemDetail 본문이다")
    void standardProblemDetails() {
        try (MiniWeb web = MiniWeb.start(MemberController.class, StandardAdvice.class);
                MiniWeb prop = MiniWeb.startWith(new String[] {"spring.mvc.problemdetails.enabled=true"}, MemberController.class)) {
            HttpResponse<String> a = get(web, "/members/abc");
            HttpResponse<String> b = get(prop, "/members/abc");

            assertThat(a.headers().firstValue("Content-Type").orElse("")).startsWith("application/problem+json");
            assertThat(b.headers().firstValue("Content-Type").orElse("")).startsWith("application/problem+json");
            CiOutput.record(LESSON, "standard", "ResponseEntityExceptionHandler 상속, GET /members/abc → " + a.statusCode() + "\n" + a.body()
                    + "\n\nspring.mvc.problemdetails.enabled=true, GET /members/abc → " + b.statusCode() + "\n" + b.body());
        }
    }
}
