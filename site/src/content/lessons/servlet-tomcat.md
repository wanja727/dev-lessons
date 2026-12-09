---
title: "서블릿과 톰캣"
unit: 스프링
order: 701
stage: 기초
summary: 톰캣 안에서 요청이 컨트롤러까지 지나는 길(커넥터, 컨테이너, 필터, DispatcherServlet), 요청을 스레드에 넘기는 Acceptor와 Poller, 스레드가 모두 바쁠 때 요청이 기다리는 대기 줄, 서블릿 객체 하나를 지키는 Wrapper. 네 가지 질문에 스스로 답할 수 있게 내장 톰캣을 띄워 호출 경로, 스레드 덤프, 응답 시간을 확인해요.
minutes: 30
page: servlet-tomcat
verifiedBy:
  - verification/src/test/java/lab/devlessons/servlettomcat/ServletTomcatTest.java
sources:
  - https://jakarta.ee/specifications/servlet/6.0/jakarta-servlet-spec-6.0
  - https://github.com/spring-projects/spring-framework/blob/6.2.x/framework-docs/modules/ROOT/pages/web/webmvc/mvc-servlet.adoc
  - https://docs.spring.io/spring-boot/3.5/appendix/application-properties/index.html
  - https://docs.spring.io/spring-boot/3.5/reference/web/servlet.html
  - https://tomcat.apache.org/tomcat-10.1-doc/config/http.html
  - https://tomcat.apache.org/tomcat-10.1-doc/architecture/overview.html
  - https://tomcat.apache.org/tomcat-10.1-doc/api/org/apache/catalina/Wrapper.html
  - https://tomcat.apache.org/tomcat-10.1-doc/api/org/apache/tomcat/util/threads/TaskQueue.html
  - https://github.com/spring-projects/spring-framework/blob/6.2.x/framework-docs/modules/ROOT/pages/integration/rest-clients.adoc
  - https://docs.spring.io/spring-framework/docs/6.2.x/javadoc-api/org/springframework/web/context/request/RequestContextHolder.html
updated: 2026-12-09
---

선수 레슨: HTTP 요청과 응답, 스레드 풀. 스프링 MVC는 몰라도 돼요.
