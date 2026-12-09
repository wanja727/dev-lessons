---
title: "빈의 생명주기와 스코프"
unit: 스프링
order: 703
stage: 기초
summary: 빈이 만들어지고 사라지는 순서와 그 일을 하는 컨테이너 안의 코드, 초기화 코드를 @PostConstruct에 두는 이유, 싱글톤 빈에 상태를 두면 생기는 일, 스코프에 따라 빈을 꺼내는 길, 싱글톤 빈이 request 스코프 빈을 프록시로 쓰는 원리. 컨테이너를 열고 닫으며 호출 경로를 찍고, 동시에 올린 숫자가 사라지는 것을 직접 봐요.
minutes: 35
page: bean-lifecycle-scope
verifiedBy:
  - verification/src/test/java/lab/devlessons/beanlifecycle/BeanLifecycleTest.java
sources:
  - https://github.com/spring-projects/spring-framework/blob/6.2.x/framework-docs/modules/ROOT/pages/core/beans/factory-nature.adoc
  - https://github.com/spring-projects/spring-framework/blob/6.2.x/framework-docs/modules/ROOT/pages/core/beans/annotation-config/postconstruct-and-predestroy-annotations.adoc
  - https://github.com/spring-projects/spring-framework/blob/6.2.x/framework-docs/modules/ROOT/pages/core/beans/factory-scopes.adoc
  - https://github.com/spring-projects/spring-framework/blob/6.2.x/framework-docs/modules/ROOT/pages/core/beans/annotation-config/value-annotations.adoc
  - https://docs.spring.io/spring-framework/docs/6.2.x/javadoc-api/org/springframework/beans/factory/support/DefaultSingletonBeanRegistry.html
  - https://docs.spring.io/spring-framework/docs/6.2.x/javadoc-api/org/springframework/beans/factory/annotation/AutowiredAnnotationBeanPostProcessor.html
  - https://docs.spring.io/spring-framework/docs/6.2.x/javadoc-api/org/springframework/web/context/request/RequestContextHolder.html
  - https://docs.spring.io/spring-framework/docs/6.2.x/javadoc-api/org/springframework/web/context/annotation/RequestScope.html
  - https://docs.spring.io/spring-boot/3.5/reference/features/spring-application.html
  - https://docs.spring.io/spring-boot/3.5/reference/web/graceful-shutdown.html
  - https://docs.oracle.com/en/java/javase/17/docs/api/java.base/java/lang/Runtime.html
updated: 2026-12-09
---

선수 레슨: 서블릿과 톰캣, 스프링 빈과 의존성 주입.
