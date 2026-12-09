package lab.devlessons.springbeans.practice.scan.common;

import org.springframework.stereotype.Component;

// 직접 해 보기 임무 3
@Component
public class CafeMailSender {
    public String send(String to, String msg) {
        return "[메일 → " + to + "] " + msg;
    }
}
