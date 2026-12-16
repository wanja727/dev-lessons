package lab.devlessons.lazy;

import jakarta.persistence.*;

/** 레슨의 "흔한 실수" 코드(equalsBad)처럼 equals에서 getClass()를 비교하는 팀. 프록시와 비교할 때 무엇이 나오는지 본다 */
@Entity
@Table(name = "lazy_equals_team")
public class EqualsTeam {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    private String name;

    protected EqualsTeam() {
    }

    public EqualsTeam(String name) {
        this.name = name;
    }

    public Long getId() {
        return id;
    }

    @Override
    public boolean equals(Object o) {
        if (o == null || getClass() != o.getClass()) {
            return false;
        }
        return id.equals(((EqualsTeam) o).id);
    }

    @Override
    public int hashCode() {
        return getClass().hashCode();
    }
}
