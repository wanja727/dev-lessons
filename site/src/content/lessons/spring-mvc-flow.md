---
title: "스프링 MVC 요청 흐름"
unit: 스프링
order: 706
stage: 기초
summary: DispatcherServlet이 요청 하나를 핸들러 매핑과 핸들러 어댑터에 맡기는 순서, 앱이 뜰 때 만드는 경로의 표, 인자를 채우는 리졸버, 반환 값을 본문에 쓰는 메시지 컨버터. 실제 호출 경로를 찍고 단계마다 일부러 실패하는 요청을 보내, 어느 단계에서 어떤 예외와 상태 코드가 나오는지 봐요.
minutes: 28
page: spring-mvc-flow
verifiedBy:
  - verification/src/test/java/lab/devlessons/mvcflow/MvcFlowTest.java
sources:
  - https://github.com/spring-projects/spring-framework/blob/6.2.x/framework-docs/modules/ROOT/pages/web/webmvc/mvc-servlet/special-bean-types.adoc
  - https://github.com/spring-projects/spring-framework/blob/6.2.x/framework-docs/modules/ROOT/pages/web/webmvc/mvc-servlet/sequence.adoc
  - https://docs.spring.io/spring-framework/docs/6.2.x/javadoc-api/org/springframework/web/servlet/DispatcherServlet.html
  - https://github.com/spring-projects/spring-framework/blob/6.2.x/framework-docs/modules/ROOT/pages/web/webmvc/mvc-controller/ann-methods/arguments.adoc
  - https://github.com/spring-projects/spring-framework/blob/6.2.x/framework-docs/modules/ROOT/pages/web/webmvc/message-converters.adoc
  - https://docs.spring.io/spring-framework/docs/6.2.x/javadoc-api/org/springframework/web/servlet/mvc/support/DefaultHandlerExceptionResolver.html
updated: 2026-12-09
---

선수 레슨: 스프링 빈과 의존성 주입, 서블릿과 톰캣.
