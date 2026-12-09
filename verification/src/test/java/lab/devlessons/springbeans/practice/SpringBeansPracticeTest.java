package lab.devlessons.springbeans.practice;

import static org.assertj.core.api.Assertions.assertThat;

import lab.devlessons.springbeans.practice.scan.cafe.CafeOrderService;
import lab.devlessons.springbeans.practice.scan.cafe.CafeApp;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.stereotype.Component;
import org.springframework.stereotype.Controller;
import org.springframework.stereotype.Service;

/**
 * 레슨 "스프링 빈과 의존성 주입"의 직접 해 보기. 고장 난 코드 셋을 고쳐 테스트를 통과시켜요.
 *
 * <p>처음 돌리면 세 테스트가 모두 실패해요. 그것이 시작 상태예요.
 * 실패 메시지를 읽고 원인을 찾아 "임무" 안의 코드를 고쳐요. 맨 아래의 테스트 메서드는 고치지 않아요.
 *
 * <p>돌리는 법 (저장소 맨 위 폴더에서): docker compose run --rm lab "*SpringBeansPracticeTest*"
 * JDK 21이 있으면 verification 폴더에서: ./gradlew test --tests "*SpringBeansPracticeTest*"
 */
class SpringBeansPracticeTest {

    public interface NoticeSender {
        String send(String to, String msg);
    }

    // ══ 임무 1: 앱이 뜨지 않아요 ══════════════════════════════════
    // 알림을 문자로만 보내다가 메일 구현을 하나 더 만들었더니 앱이 뜨지 않아요.
    // CoffeeService에 문자(SmsNoticeSender)가 들어가게 고쳐요. 두 구현은 모두 빈으로 남겨 둬요.
    static class Mission1 {

        @Component("smsNoticeSender")
        static class SmsNoticeSender implements NoticeSender {
            public String send(String to, String msg) {
                return "[SMS → " + to + "] " + msg;
            }
        }

        @Component("mailNoticeSender")
        static class MailNoticeSender implements NoticeSender {
            public String send(String to, String msg) {
                return "[메일 → " + to + "] " + msg;
            }
        }

        @Service("coffeeService")
        static class CoffeeService {
            final NoticeSender sender;

            CoffeeService(NoticeSender sender) {
                this.sender = sender;
            }

            String order(String name) {
                return sender.send(name, "주문 완료");
            }
        }
    }

    // ══ 임무 2: 앱은 뜨는데 주문하면 죽어요 ════════════════════════
    // 앱은 잘 뜨는데 주문을 넣으면 NullPointerException이 나요.
    // 주문이 문자로 나가게 고쳐요. 고칠 곳은 이 임무 안의 한 클래스예요.
    static class Mission2 {

        @Component("smsNoticeSender")
        static class SmsNoticeSender implements NoticeSender {
            public String send(String to, String msg) {
                return "[SMS → " + to + "] " + msg;
            }
        }

        @Service("coffeeService")
        static class CoffeeService {
            @Autowired
            NoticeSender sender;

            String order(String name) {
                return sender.send(name, "주문 완료");
            }
        }

        @Controller("coffeeController")
        static class CoffeeController {
            private final CoffeeService coffeeService = new CoffeeService();

            String order(String name) {
                return coffeeService.order(name);
            }
        }
    }

    // ══ 임무 3: @Component를 붙였는데 빈이 없대요 ══════════════════
    // 고칠 코드는 이 파일이 아니라 옆의 scan 폴더에 있어요.
    //   scan/cafe/CafeApp.java        앱의 설정 클래스 (@ComponentScan)
    //   scan/cafe/CafeOrderService.java   주문 서비스. MailSender를 생성자로 받아요
    //   scan/common/CafeMailSender.java   메일 보내기. @Component가 붙어 있어요
    // MailSender에 @Component가 붙어 있는데도 앱이 뜨지 않아요. 앱이 뜨게 고쳐요.

    // ══ 테스트: 여기부터는 고치지 않아요 ══════════════════════════

    @Test
    @DisplayName("임무 1: CoffeeService에 문자 알림이 들어간다")
    void mission1() {
        try (var ctx = new AnnotationConfigApplicationContext(Mission1.SmsNoticeSender.class,
                Mission1.MailNoticeSender.class, Mission1.CoffeeService.class)) {
            assertThat(ctx.getBeansOfType(NoticeSender.class)).as("두 구현은 모두 빈으로 남겨 둬요").hasSize(2);
            assertThat(ctx.getBean(Mission1.CoffeeService.class).order("민지")).isEqualTo("[SMS → 민지] 주문 완료");
        }
    }

    @Test
    @DisplayName("임무 2: 컨트롤러로 주문하면 문자가 나간다")
    void mission2() {
        try (var ctx = new AnnotationConfigApplicationContext(Mission2.SmsNoticeSender.class,
                Mission2.CoffeeService.class, Mission2.CoffeeController.class)) {
            assertThat(ctx.getBean(Mission2.CoffeeController.class).order("민지")).isEqualTo("[SMS → 민지] 주문 완료");
        }
    }

    @Test
    @DisplayName("임무 3: 앱이 뜨고 주문하면 메일이 나간다")
    void mission3() {
        try (var ctx = new AnnotationConfigApplicationContext(CafeApp.class)) {
            assertThat(ctx.getBean(CafeOrderService.class).order("민지")).isEqualTo("[메일 → 민지] 주문 완료");
        }
    }
}
