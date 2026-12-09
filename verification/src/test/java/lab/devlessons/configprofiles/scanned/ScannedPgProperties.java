package lab.devlessons.configprofiles.scanned;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 레슨 "설정과 프로파일"의 실무 구역: @ConfigurationPropertiesScan이 찾는 record.
 * 이 패키지만 스캔하게 해서 다른 테스트의 record와 섞이지 않게 한다.
 */
@ConfigurationProperties("payment.pg")
public record ScannedPgProperties(String url, Duration timeout) {
}
