package lab.devlessons.springbeans.practice.scan.cafe;

import lab.devlessons.springbeans.practice.scan.common.CafeMailSender;
import org.springframework.stereotype.Service;

// 직접 해 보기 임무 3
@Service
public class CafeOrderService {
    private final CafeMailSender mailSender;

    public CafeOrderService(CafeMailSender mailSender) {
        this.mailSender = mailSender;
    }

    public String order(String name) {
        return mailSender.send(name, "주문 완료");
    }
}
