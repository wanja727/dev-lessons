---
title: "예외 처리와 검증"
unit: 스프링
order: 708
stage: 기초
summary: 컨트롤러에서 난 예외를 DispatcherServlet이 예외 처리기에 차례로 묻고 톰캣의 /error까지 가는 길, @ExceptionHandler를 찾는 순서, 인자를 만드는 자리에서 일어나는 검증, 에러 응답을 ProblemDetail 한 형식으로 맞추는 법. 처리기마다 무엇을 했는지 찍은 기록으로 확인해요.
minutes: 30
page: exception-validation
verifiedBy:
  - verification/src/test/java/lab/devlessons/exceptionvalidation/ExceptionValidationTest.java
sources:
  - https://github.com/spring-projects/spring-framework/blob/6.2.x/framework-docs/modules/ROOT/pages/web/webmvc/mvc-servlet/exceptionhandlers.adoc
  - https://github.com/spring-projects/spring-framework/blob/6.2.x/framework-docs/modules/ROOT/pages/web/webmvc/mvc-controller/ann-exceptionhandler.adoc
  - https://github.com/spring-projects/spring-framework/blob/6.2.x/framework-docs/modules/ROOT/pages/web/webmvc/mvc-controller/ann-advice.adoc
  - https://github.com/spring-projects/spring-framework/blob/6.2.x/framework-docs/modules/ROOT/pages/web/webmvc/mvc-ann-rest-exceptions.adoc
  - https://github.com/spring-projects/spring-framework/blob/6.2.x/framework-docs/modules/ROOT/pages/web/webmvc/mvc-controller/ann-methods/requestbody.adoc
  - https://github.com/spring-projects/spring-framework/blob/6.2.x/framework-docs/modules/ROOT/pages/web/webmvc/mvc-controller/ann-validation.adoc
  - https://docs.spring.io/spring-framework/docs/6.2.x/javadoc-api/org/springframework/web/servlet/mvc/support/DefaultHandlerExceptionResolver.html
  - https://docs.spring.io/spring-boot/3.5/reference/web/servlet.html#web.servlet.spring-mvc.error-handling
  - https://github.com/spring-projects/spring-boot/wiki/Spring-Boot-2.3-Release-Notes
  - https://jakarta.ee/specifications/bean-validation/3.0/jakarta-bean-validation-spec-3.0
  - https://www.rfc-editor.org/rfc/rfc9457
updated: 2026-12-09
---

선수 레슨: 스프링 MVC 요청 흐름, 필터와 인터셉터, REST API 설계.
