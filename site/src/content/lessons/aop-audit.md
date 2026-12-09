---
title: "AOP"
unit: 스프링
order: 709
stage: 기초
summary: 스프링 AOP가 서비스 코드를 고치지 않고 기능을 끼워 넣는 원리, 프록시 안에서 어드바이스 체인이 도는 길, 자동 프록시 생성기가 빈을 프록시로 바꾸는 때, 프록시의 종류와 걸리지 않는 곳, 같은 클래스 안의 호출에서 빠지는 이유, 애스펙트가 여럿일 때의 겹. 감사 로그 애스펙트로 호출 경로를 찍으며 확인해요.
minutes: 30
page: aop-audit
verifiedBy:
  - verification/src/test/java/lab/devlessons/aoplesson/AopLessonTest.java
sources:
  - https://github.com/spring-projects/spring-framework/blob/6.2.x/framework-docs/modules/ROOT/pages/core/aop/introduction-defn.adoc
  - https://github.com/spring-projects/spring-framework/blob/6.2.x/framework-docs/modules/ROOT/pages/core/aop/proxying.adoc
  - https://github.com/spring-projects/spring-framework/blob/6.2.x/framework-docs/modules/ROOT/pages/core/aop/ataspectj/advice.adoc
  - https://github.com/spring-projects/spring-framework/blob/6.2.x/framework-docs/modules/ROOT/pages/core/aop/ataspectj/at-aspectj.adoc
  - https://github.com/spring-projects/spring-framework/blob/6.2.x/framework-docs/modules/ROOT/pages/core/beans/factory-extension.adoc
  - https://docs.spring.io/spring-framework/docs/6.2.x/javadoc-api/org/springframework/aop/framework/autoproxy/AbstractAutoProxyCreator.html
  - https://docs.spring.io/spring-boot/3.5/api/java/org/springframework/boot/autoconfigure/aop/AopAutoConfiguration.html
updated: 2026-12-09
---

선수 레슨: 스프링 빈과 의존성 주입, 빈의 생명주기와 스코프, 프록시와 데코레이터 패턴.
