---
title: "스프링 빈과 의존성 주입"
unit: 스프링
order: 702
stage: 기초
summary: 스프링 컨테이너가 하는 일, 생성자로 주입받는 이유, 같은 타입의 빈이 둘일 때 고르는 규칙, 빈이 하나만 만들어진다는 것. 네 가지 질문에 스스로 답할 수 있게 작은 컨테이너를 띄워 만드는 순서와 에러를 직접 봐요.
minutes: 20
page: spring-beans
verifiedBy:
  - verification/src/test/java/lab/devlessons/springbeans/SpringBeansLessonTest.java
sources:
  - https://docs.spring.io/spring-framework/reference/core/beans/introduction.html
  - https://docs.spring.io/spring-framework/reference/core/beans/dependencies/factory-collaborators.html
  - https://docs.spring.io/spring-framework/reference/core/beans/annotation-config/autowired-qualifiers.html
  - https://docs.spring.io/spring-boot/3.5/reference/using/structuring-your-code.html
updated: 2026-11-25
---

선수 레슨: 의존 역전 원칙과 의존성 주입. 어노테이션을 클래스에 붙여 본 적이 있으면 돼요.
