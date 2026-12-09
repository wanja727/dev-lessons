package lab.devlessons.configprofiles.scanned;

import java.time.Duration;

/** @ConfigurationProperties를 빠뜨린 record. 스캔해도 빈이 되지 않는다 */
public record PlainPgSettings(String url, Duration timeout) {
}
