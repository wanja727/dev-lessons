---
title: "필터와 인터셉터"
unit: 스프링
order: 707
stage: 기초
summary: 필터와 인터셉터를 누가 어떤 순서로 부르는지, 등록하는 법과 여러 개일 때의 순서, 공통 기능을 어디에 둘지, 컨트롤러에서 예외가 났을 때 불리는 것. 톰캣의 필터 체인과 DispatcherServlet의 실행 체인을 호출 경로와 실제 기록으로 확인해요.
minutes: 28
page: filter-interceptor
verifiedBy:
  - verification/src/test/java/lab/devlessons/filterinterceptor/FilterInterceptorTest.java
sources:
  - https://jakarta.ee/specifications/servlet/6.0/jakarta-servlet-spec-6.0.html#filtering
  - https://github.com/spring-projects/spring-framework/blob/6.2.x/framework-docs/modules/ROOT/pages/web/webmvc/mvc-servlet/handlermapping-interceptor.adoc
  - https://github.com/spring-projects/spring-framework/blob/6.2.x/framework-docs/modules/ROOT/pages/web/webmvc/mvc-config/interceptors.adoc
  - https://github.com/spring-projects/spring-framework/blob/6.2.x/framework-docs/modules/ROOT/pages/web/webmvc/mvc-servlet/exceptionhandlers.adoc
  - https://docs.spring.io/spring-framework/docs/6.2.x/javadoc-api/org/springframework/web/servlet/HandlerInterceptor.html
  - https://docs.spring.io/spring-framework/docs/6.2.x/javadoc-api/org/springframework/web/filter/OncePerRequestFilter.html
  - https://docs.spring.io/spring-boot/3.5/reference/web/servlet.html
updated: 2026-12-09
---

선수 레슨: 스프링 MVC 요청 흐름.
