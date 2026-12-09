---
title: "트랜잭션 전파와 롤백 규칙"
unit: 스프링
order: 711
stage: 트랜잭션과 JPA
summary: "@Transactional 메서드가 다른 @Transactional 메서드를 부를 때 트랜잭션이 몇 개인지, 안쪽만 따로 커밋하거나 롤백하는 REQUIRES_NEW, 어떤 예외에 롤백하는지, 메서드 안에서 예외를 잡으면 어떻게 되는지. 트랜잭션 매니저의 로그와 상태 객체로 합류, 롤백 전용 표시, 바깥을 떼어 두는 순간을 따라가고, 풀 고갈과 감사 애스펙트의 자리까지 돌려 봐요."
minutes: 30
page: tx-propagation
verifiedBy:
  - verification/src/test/java/lab/devlessons/txpropagation/TxPropagationLessonTest.java
  - verification/src/test/java/lab/devlessons/propagation/PropagationTest.java
sources:
  - https://github.com/spring-projects/spring-framework/blob/6.2.x/framework-docs/modules/ROOT/pages/data-access/transaction/declarative/tx-propagation.adoc
  - https://github.com/spring-projects/spring-framework/blob/6.2.x/framework-docs/modules/ROOT/pages/data-access/transaction/declarative/rolling-back.adoc
  - https://docs.spring.io/spring-framework/docs/6.2.x/javadoc-api/org/springframework/transaction/support/AbstractPlatformTransactionManager.html
  - https://docs.spring.io/spring-framework/docs/6.2.x/javadoc-api/org/springframework/transaction/interceptor/RuleBasedTransactionAttribute.html
  - https://github.com/spring-projects/spring-framework/blob/6.2.x/spring-tx/src/main/java/org/springframework/transaction/support/AbstractPlatformTransactionManager.java
updated: 2026-12-09
---

선수 레슨: @Transactional 동작 원리.
