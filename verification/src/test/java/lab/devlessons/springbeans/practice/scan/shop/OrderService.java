package lab.devlessons.springbeans.practice.scan.shop;

import lab.devlessons.springbeans.practice.scan.common.MailSender;
import org.springframework.stereotype.Service;

// 직접 해 보기 임무 3
@Service
public class OrderService {
    private final MailSender mailSender;

    public OrderService(MailSender mailSender) {
        this.mailSender = mailSender;
    }

    public String order(String name) {
        return mailSender.send(name, "주문 완료");
    }
}
