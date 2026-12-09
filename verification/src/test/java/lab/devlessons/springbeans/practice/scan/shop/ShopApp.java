package lab.devlessons.springbeans.practice.scan.shop;

import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.Configuration;

// 직접 해 보기 임무 3. 앱의 설정 클래스예요.
// @ComponentScan은 따로 적지 않으면 이 클래스가 있는 패키지와 그 아래만 스캔해요.
// 스프링 부트의 @SpringBootApplication도 안에 @ComponentScan을 품고 있어서 똑같이 동작해요.
@Configuration
@ComponentScan
public class ShopApp {
}
