---
title: "스프링 이벤트"
unit: 스프링
order: 713
stage: 실무 시스템
summary: 스프링 이벤트의 리스너를 누가 언제 어느 스레드에서 부르는지, 리스너가 실패하면 이벤트를 낸 쪽이 어떻게 되는지, @TransactionalEventListener가 트랜잭션 동기화로 커밋 뒤에 리스너를 부르는 원리, 커밋 뒤에 도는 리스너에서 조심할 것. 회원 가입 이벤트로 호출 스택과 DB에 남은 행을 확인해요.
minutes: 28
page: spring-events
verifiedBy:
  - verification/src/test/java/lab/devlessons/springevents/SpringEventsTest.java
sources:
  - https://github.com/spring-projects/spring-framework/blob/6.2.x/framework-docs/modules/ROOT/pages/core/beans/context-introduction.adoc
  - https://github.com/spring-projects/spring-framework/blob/6.2.x/framework-docs/modules/ROOT/pages/data-access/transaction/event.adoc
  - https://docs.spring.io/spring-framework/docs/6.2.x/javadoc-api/org/springframework/transaction/event/TransactionalEventListener.html
  - https://docs.spring.io/spring-framework/docs/6.2.x/javadoc-api/org/springframework/transaction/support/TransactionSynchronization.html
updated: 2026-12-09
---

선수 레슨: @Transactional 동작 원리, 트랜잭션 전파와 롤백 규칙, 옵저버 패턴과 이벤트.
