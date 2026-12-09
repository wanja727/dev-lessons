---
title: "스프링 부트의 자동 설정"
unit: 스프링
order: 704
stage: 기초
summary: 의존성만 넣었는데 빈이 생기는 이유, 자동 설정을 누가 언제 처리하는지, 자동 설정이 빈을 만드는 조건, 내가 같은 빈을 만들면 일어나는 일, 동작을 바꾸는 순서. 자동 설정을 켠 작은 앱에서 후보가 걸러지는 수와 빈 정의의 차례를 세고, 조건 평가 보고서를 읽어 봐요.
minutes: 30
page: spring-boot-auto-config
verifiedBy:
  - verification/src/test/java/lab/devlessons/autoconfig/AutoConfigTest.java
sources:
  - https://docs.spring.io/spring-boot/3.5/reference/using/auto-configuration.html
  - https://docs.spring.io/spring-boot/3.5/reference/features/developing-auto-configuration.html
  - https://docs.spring.io/spring-boot/3.5/reference/using/build-systems.html#using.build-systems.starters
  - https://docs.spring.io/spring-boot/3.5/how-to/spring-mvc.html#howto.spring-mvc.customize-jackson-objectmapper
  - https://docs.spring.io/spring-boot/3.5/api/rest/actuator/conditions.html
  - https://docs.spring.io/spring-framework/docs/6.2.x/javadoc-api/org/springframework/context/annotation/ConfigurationClassPostProcessor.html
  - https://docs.spring.io/spring-framework/docs/6.2.x/javadoc-api/org/springframework/context/annotation/DeferredImportSelector.html
  - https://docs.spring.io/spring-framework/docs/6.2.x/javadoc-api/org/springframework/http/converter/json/Jackson2ObjectMapperBuilder.html
updated: 2026-12-09
---

선수 레슨: 스프링 빈과 의존성 주입.
