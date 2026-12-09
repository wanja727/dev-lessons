---
title: "@Async"
unit: 스프링
order: 714
stage: 실무 시스템
summary: "@Async를 붙이면 프록시의 AsyncExecutionInterceptor가 일을 실행기에 넘기는 길, 이름 없는 @Async가 실행기를 고르는 규칙, 스프링 부트의 기본 스레드 풀이 작업을 받는 순서와 함정, 예외가 가는 곳, 트랜잭션과 로그인 정보와 MDC가 따라가지 않는 이유. 스레드 이름, 호출 경로, 풀 설정, 로그를 찍어 봐요."
minutes: 32
page: spring-async
verifiedBy:
  - verification/src/test/java/lab/devlessons/springasync/SpringAsyncTest.java
sources:
  - https://github.com/spring-projects/spring-framework/blob/6.2.x/framework-docs/modules/ROOT/pages/integration/scheduling.adoc
  - https://docs.spring.io/spring-framework/docs/6.2.x/javadoc-api/org/springframework/scheduling/annotation/EnableAsync.html
  - https://docs.spring.io/spring-framework/docs/6.2.x/javadoc-api/org/springframework/aop/interceptor/AsyncExecutionInterceptor.html
  - https://docs.spring.io/spring-framework/docs/6.2.x/javadoc-api/org/springframework/scheduling/concurrent/ThreadPoolTaskExecutor.html
  - https://docs.spring.io/spring-boot/3.5/reference/features/task-execution-and-scheduling.html
  - https://docs.spring.io/spring-security/reference/6.5/features/integrations/concurrency.html
updated: 2026-12-09
---

선수 레슨: AOP, 스레드 풀, @Transactional 동작 원리.
