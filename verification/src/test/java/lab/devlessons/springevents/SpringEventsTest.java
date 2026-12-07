package lab.devlessons.springevents;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import javax.sql.DataSource;
import lab.devlessons.propagation.PropRecord;
import lab.devlessons.propagation.PropRecordRepository;
import lab.devlessons.support.CiOutput;
import lab.devlessons.support.PostgresContainerConfig;
import lab.devlessons.support.SqlCapture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Import;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.interceptor.TransactionAspectSupport;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 레슨 "스프링 이벤트"(S13)의 주장을 PostgreSQL 컨테이너로 확인한다. 테스트에는 트랜잭션이 없다.
 * 레슨용 빈은 테스트의 중첩 클래스로 두고 @Import로만 넣는다.
 */
@SpringBootTest
@Import({PostgresContainerConfig.class, SpringEventsTest.MemberService.class, SpringEventsTest.Listeners.class,
        SpringEventsTest.CouponService.class, SpringEventsTest.CouponWriter.class, SpringEventsTest.WriteProbe.class})
class SpringEventsTest {

    private static final String LESSON = "spring-events";
    static final List<String> LOG = Collections.synchronizedList(new ArrayList<>());

    /** 이벤트. mode로 어느 리스너가 반응할지 고른다 */
    public record MemberJoined(String email, String mode) {
    }

    static String where() {
        return Thread.currentThread().getName().replaceAll("Test worker", "main")
                + ", 트랜잭션 " + (TransactionSynchronizationManager.isActualTransactionActive() ? "있음" : "없음");
    }

    public static class MemberService {
        private final JdbcTemplate jdbc;
        private final ApplicationEventPublisher events;

        public MemberService(JdbcTemplate jdbc, ApplicationEventPublisher events) {
            this.jdbc = jdbc;
            this.events = events;
        }

        /** 레슨의 코드 predict */
        @Transactional
        public void join(String email, String mode) {
            jdbc.update("insert into ev_member(email) values (?)", email);
            LOG.add("join: publishEvent 앞 (" + where() + ")");
            events.publishEvent(new MemberJoined(email, mode));
            LOG.add("join: publishEvent 뒤");
        }

        @Transactional
        public void joinThenFail(String email, String mode) {
            join(email, mode);
            throw new IllegalStateException("가입 검증 실패");
        }

        /** 트랜잭션 없이 이벤트를 낸다 */
        public void publishOutside(String email, String mode) {
            events.publishEvent(new MemberJoined(email, mode));
        }
    }

    public static class CouponService {
        private final JdbcTemplate jdbc;

        public CouponService(JdbcTemplate jdbc) {
            this.jdbc = jdbc;
        }

        public void issuePlain(String email) {
            jdbc.update("insert into ev_coupon(email) values (?)", email);
        }

        @Transactional(propagation = Propagation.REQUIRES_NEW)
        public void issueNew(String email) {
            jdbc.update("insert into ev_coupon(email) values (?)", email);
        }
    }

    /** 커밋 뒤 리스너에서 쿠폰을 쓰는 여러 방법. JdbcTemplate은 ev_coupon, JPA는 다른 레슨의 엔티티 PropRecord(prop_record)에 쓴다 */
    public static class CouponWriter {
        private final JdbcTemplate jdbc;
        private final PropRecordRepository repository;
        @PersistenceContext
        EntityManager em;

        public CouponWriter(JdbcTemplate jdbc, PropRecordRepository repository) {
            this.jdbc = jdbc;
            this.repository = repository;
        }

        public void jdbcPlain(String tag) {
            jdbc.update("insert into ev_coupon(email) values (?)", tag);
        }

        @Transactional
        public void jdbcRequired(String tag) {
            noteNew(tag);
            jdbc.update("insert into ev_coupon(email) values (?)", tag);
        }

        @Transactional(propagation = Propagation.REQUIRES_NEW)
        public void jdbcNew(String tag) {
            noteNew(tag);
            jdbc.update("insert into ev_coupon(email) values (?)", tag);
        }

        /** 이 메서드의 트랜잭션이 새로 연 것인지, 열린 것에 합류한 것인지 남긴다 */
        static void noteNew(String tag) {
            WriteProbe.SEEN.add(tag + " 메서드의 트랜잭션: "
                    + (TransactionAspectSupport.currentTransactionStatus().isNewTransaction() ? "새로 엶" : "열린 것에 합류"));
        }

        public void jpaPersistPlain(String tag) {
            em.persist(new PropRecord(tag));
        }

        public void jpaSavePlain(String tag) {
            repository.save(new PropRecord(tag));
        }

        @Transactional
        public void jpaRequired(String tag) {
            noteNew(tag);
            em.persist(new PropRecord(tag));
        }

        @Transactional(propagation = Propagation.REQUIRES_NEW)
        public void jpaNew(String tag) {
            noteNew(tag);
            em.persist(new PropRecord(tag));
        }
    }

    /** mode가 probe-로 시작하면, 커밋 뒤 리스너 안의 상태를 기록하고 CouponWriter로 쓴다 */
    public static class WriteProbe {
        static final List<String> SEEN = Collections.synchronizedList(new ArrayList<>());
        private final CouponWriter writer;
        private final DataSource dataSource;
        private final ApplicationContext context;

        public WriteProbe(CouponWriter writer, DataSource dataSource, ApplicationContext context) {
            this.writer = writer;
            this.dataSource = dataSource;
            this.context = context;
        }

        @TransactionalEventListener
        public void after(MemberJoined e) throws Exception {
            if (!e.mode().startsWith("probe-")) {
                return;
            }
            String tag = e.email();
            Connection c = DataSourceUtils.getConnection(dataSource);
            try {
                SEEN.add(tag + " 리스너 안: 트랜잭션 " + (TransactionSynchronizationManager.isActualTransactionActive() ? "있음" : "없음")
                        + ", 가입 트랜잭션의 커넥션이 아직 묶여 있음: " + TransactionSynchronizationManager.hasResource(dataSource)
                        + ", 그 커넥션의 autoCommit: " + c.getAutoCommit());
            } finally {
                DataSourceUtils.releaseConnection(c, dataSource);
            }
            SqlCapture.clear();
            try {
                switch (e.mode()) {
                    case "probe-jdbc-plain" -> writer.jdbcPlain(e.email());
                    case "probe-jdbc-required" -> writer.jdbcRequired(e.email());
                    case "probe-jdbc-new" -> writer.jdbcNew(e.email());
                    case "probe-jpa-persist" -> writer.jpaPersistPlain(e.email());
                    case "probe-jpa-save" -> writer.jpaSavePlain(e.email());
                    case "probe-jpa-required" -> writer.jpaRequired(e.email());
                    case "probe-jpa-new" -> writer.jpaNew(e.email());
                    default -> throw new IllegalArgumentException(e.mode());
                }
            } catch (RuntimeException ex) {
                SEEN.add(tag + " 예외: " + ex.getClass().getSimpleName());
            }
            boolean jpa = e.mode().contains("jpa");
            if (jpa) {
                SEEN.add(tag + " Hibernate가 보낸 insert: "
                        + SqlCapture.sqls().stream().filter(q -> q.contains("insert into prop_record")).count() + "개");
            }
            // 리스너가 끝나기 전에, 풀에서 따로 빌린 다른 커넥션으로 본다
            try (Connection other = dataSource.getConnection();
                    var ps = other.prepareStatement(jpa ? "select count(*) from prop_record where name = ?"
                            : "select count(*) from ev_coupon where email = ?")) {
                ps.setString(1, tag);
                try (var rs = ps.executeQuery()) {
                    rs.next();
                    SEEN.add(tag + " 쓴 직후 다른 커넥션에서 보이는 행: " + rs.getInt(1));
                }
            }
        }

        String transactionManagers() {
            return context.getBeansOfType(PlatformTransactionManager.class).entrySet().stream()
                    .map(en -> en.getKey() + "=" + en.getValue().getClass().getSimpleName()).sorted().toList().toString();
        }
    }

    public static class Listeners {
        private final CouponService coupons;

        public Listeners(CouponService coupons) {
            this.coupons = coupons;
        }

        @EventListener
        public void plain(MemberJoined e) {
            if (e.mode().startsWith("plain")) {
                LOG.add("@EventListener 실행 (" + where() + ")");
                if (e.mode().equals("plain-fail")) {
                    throw new IllegalStateException("메일 서버 응답 없음");
                }
            }
        }

        @TransactionalEventListener
        public void afterCommit(MemberJoined e) {
            if (e.mode().startsWith("after")) {
                LOG.add("@TransactionalEventListener 실행 (" + where() + ")");
                switch (e.mode()) {
                    case "after-fail" -> throw new IllegalStateException("메일 서버 응답 없음");
                    case "after-coupon-plain" -> coupons.issuePlain(e.email());
                    case "after-coupon-new" -> coupons.issueNew(e.email());
                    default -> {
                    }
                }
            }
        }
    }

    @Autowired MemberService members;
    @Autowired JdbcTemplate jdbc;
    @Autowired WriteProbe probe;

    @BeforeEach
    void tables() {
        jdbc.execute("create table if not exists ev_member(id serial primary key, email text not null)");
        jdbc.execute("create table if not exists ev_coupon(id serial primary key, email text not null)");
        jdbc.update("delete from ev_member");
        jdbc.update("delete from ev_coupon");
        LOG.clear();
    }

    private int count(String table) {
        return jdbc.queryForObject("select count(*) from " + table, Integer.class);
    }

    @Test
    @DisplayName("@EventListener는 publishEvent를 부른 스레드에서 그 자리에서 바로 돌고, 같은 트랜잭션 안에 있다")
    void plainListenerRunsInline() {
        members.join("kim@a.com", "plain");

        assertThat(LOG).containsExactly(
                "join: publishEvent 앞 (main, 트랜잭션 있음)",
                "@EventListener 실행 (main, 트랜잭션 있음)",
                "join: publishEvent 뒤");
        CiOutput.record(LESSON, "inline", String.join("\n", LOG));
    }

    @Test
    @DisplayName("@EventListener가 예외를 던지면 가입 트랜잭션이 롤백되고 예외가 join을 부른 쪽으로 간다")
    void plainListenerFailureRollsBack() {
        assertThatThrownBy(() -> members.join("kim@a.com", "plain-fail")).isInstanceOf(IllegalStateException.class);

        assertThat(count("ev_member")).isZero();
        CiOutput.record(LESSON, "plain-fail", String.join("\n", LOG)
                + "\njoin을 부른 쪽이 받은 예외: IllegalStateException\n남은 회원: " + count("ev_member") + "명");
    }

    @Test
    @DisplayName("@TransactionalEventListener는 커밋된 뒤에 돌고, 그 예외는 가입을 되돌리지 않는다")
    void afterCommitListener() {
        members.join("kim@a.com", "after");
        List<String> ok = new ArrayList<>(LOG);
        LOG.clear();
        String thrown;
        try {
            members.join("lee@a.com", "after-fail");
            thrown = "없음";
        } catch (Exception e) {
            thrown = e.getClass().getSimpleName() + ": " + e.getMessage();
        }

        assertThat(ok).containsExactly("join: publishEvent 앞 (main, 트랜잭션 있음)", "join: publishEvent 뒤",
                "@TransactionalEventListener 실행 (main, 트랜잭션 있음)");
        assertThat(count("ev_member")).isEqualTo(2);
        CiOutput.record(LESSON, "after-commit", "성공한 가입:\n" + String.join("\n", ok)
                + "\n\n메일이 실패한 가입:\njoin을 부른 쪽이 받은 예외: " + thrown + "\n남은 회원: " + count("ev_member") + "명");
    }

    @Test
    @DisplayName("가입이 롤백되면 @TransactionalEventListener는 돌지 않는다")
    void rolledBackSkipsListener() {
        assertThatThrownBy(() -> members.joinThenFail("kim@a.com", "after")).isInstanceOf(IllegalStateException.class);

        assertThat(LOG).noneMatch(l -> l.startsWith("@TransactionalEventListener"));
        assertThat(count("ev_member")).isZero();
        CiOutput.record(LESSON, "rollback", String.join("\n", LOG) + "\n(가입 검증 실패로 롤백)\n리스너 실행: 없음\n남은 회원: 0명");
    }

    @Test
    @DisplayName("커밋 뒤 리스너에서 REQUIRES_NEW 없이 쓴 행과 REQUIRES_NEW로 쓴 행")
    void writeAfterCommit() {
        members.join("kim@a.com", "after-coupon-plain");
        int plain = count("ev_coupon");
        members.join("lee@a.com", "after-coupon-new");
        int withNew = count("ev_coupon") - plain;

        assertThat(withNew).isEqualTo(1);
        CiOutput.record(LESSON, "write-after-commit", "커밋 뒤 리스너에서 그냥 insert → 남은 쿠폰 " + plain + "장"
                + "\n커밋 뒤 리스너에서 REQUIRES_NEW로 insert → 남은 쿠폰 " + withNew + "장");
        CiOutput.record(LESSON, "write-after-commit-plain", String.valueOf(plain));
    }

    @Test
    @DisplayName("커밋 뒤 리스너의 쓰기: 그냥, @Transactional(REQUIRED), REQUIRES_NEW를 JdbcTemplate과 JPA로 견준다")
    void writeAfterCommitCases() {
        jdbc.update("delete from prop_record");
        WriteProbe.SEEN.clear();
        String[][] cases = {
                {"probe-jdbc-plain", "JdbcTemplate, 그냥"},
                {"probe-jdbc-required", "JdbcTemplate, @Transactional(REQUIRED)"},
                {"probe-jdbc-new", "JdbcTemplate, REQUIRES_NEW"},
                {"probe-jpa-persist", "JPA persist, 그냥"},
                {"probe-jpa-save", "JPA 리포지토리 save, 그냥"},
                {"probe-jpa-required", "JPA persist, @Transactional(REQUIRED)"},
                {"probe-jpa-new", "JPA persist, REQUIRES_NEW"},
        };
        List<String> lines = new ArrayList<>();
        lines.add("트랜잭션 매니저: " + probe.transactionManagers());
        java.util.Map<String, Integer> left = new java.util.LinkedHashMap<>();
        for (String[] c : cases) {
            String tag = c[0] + "@a.com";
            members.join(tag, c[0]);
            int n = c[0].contains("jdbc")
                    ? jdbc.queryForObject("select count(*) from ev_coupon where email = ?", Integer.class, tag)
                    : jdbc.queryForObject("select count(*) from prop_record where name = ?", Integer.class, tag);
            left.put(c[0], n);
            lines.add(c[1] + " → 남은 행 " + n);
        }
        List<String> inside = WriteProbe.SEEN.stream().map(l -> l.replace("@a.com", "")).toList();

        assertThat(left).containsExactly(java.util.Map.entry("probe-jdbc-plain", 1), java.util.Map.entry("probe-jdbc-required", 1),
                java.util.Map.entry("probe-jdbc-new", 1), java.util.Map.entry("probe-jpa-persist", 0),
                java.util.Map.entry("probe-jpa-save", 0), java.util.Map.entry("probe-jpa-required", 0),
                java.util.Map.entry("probe-jpa-new", 1));
        assertThat(inside).filteredOn(l -> l.contains("리스너 안"))
                .allMatch(l -> l.endsWith("트랜잭션 있음, 가입 트랜잭션의 커넥션이 아직 묶여 있음: true, 그 커넥션의 autoCommit: true"));
        assertThat(inside).contains("probe-jdbc-required 메서드의 트랜잭션: 열린 것에 합류",
                "probe-jdbc-plain 쓴 직후 다른 커넥션에서 보이는 행: 1",
                "probe-jpa-persist Hibernate가 보낸 insert: 0개", "probe-jpa-required 메서드의 트랜잭션: 열린 것에 합류",
                "probe-jpa-new 메서드의 트랜잭션: 새로 엶", "probe-jpa-new Hibernate가 보낸 insert: 1개");
        CiOutput.record(LESSON, "write-cases", String.join("\n", lines));
        CiOutput.record(LESSON, "write-cases-inside", String.join("\n", inside));
    }

    @Test
    @DisplayName("트랜잭션 밖에서 낸 이벤트는 @TransactionalEventListener가 기본으로 듣지 않는다")
    void outsideTransaction() {
        members.publishOutside("kim@a.com", "after");

        assertThat(LOG).isEmpty();
        CiOutput.record(LESSON, "outside", "트랜잭션 없이 publishEvent → @TransactionalEventListener 실행: 없음");
    }
}
