---
title: "@Transactional 동작 원리"
unit: 스프링
order: 710
stage: 트랜잭션과 JPA
summary: "@Transactional을 붙이면 프록시 안에서 누가 트랜잭션을 여닫는지, 메서드 안의 SQL들이 어떻게 같은 커넥션을 쓰는지, 같은 클래스 안의 호출에서 트랜잭션이 빠지는 이유, 어디에 붙여야 걸리는지, 프록시 없이 트랜잭션을 여는 TransactionTemplate. 트랜잭션 인터셉터와 매니저의 로그를 따라가며 확인해요."
minutes: 30
page: transactional-proxy
verifiedBy:
  - verification/src/test/java/lab/devlessons/txproxy/TxProxyLessonTest.java
  - verification/src/test/java/lab/devlessons/transaction/TransactionalProxyTest.java
  - verification/src/test/java/lab/devlessons/transaction/SelfInvocationTest.java
sources:
  - https://github.com/spring-projects/spring-framework/blob/6.2.x/framework-docs/modules/ROOT/pages/data-access/transaction/declarative/tx-decl-explained.adoc
  - https://github.com/spring-projects/spring-framework/blob/6.2.x/framework-docs/modules/ROOT/pages/data-access/transaction/declarative/annotations.adoc
  - https://github.com/spring-projects/spring-framework/blob/6.2.x/framework-docs/modules/ROOT/pages/data-access/transaction/strategies.adoc
  - https://github.com/spring-projects/spring-framework/blob/6.2.x/framework-docs/modules/ROOT/pages/data-access/transaction/tx-resource-synchronization.adoc
  - https://github.com/spring-projects/spring-framework/blob/6.2.x/framework-docs/modules/ROOT/pages/data-access/transaction/programmatic.adoc
  - https://docs.spring.io/spring-framework/docs/6.2.x/javadoc-api/org/springframework/transaction/interceptor/BeanFactoryTransactionAttributeSourceAdvisor.html
  - https://docs.spring.io/spring-framework/docs/6.2.x/javadoc-api/org/springframework/transaction/interceptor/DefaultTransactionAttribute.html
  - https://docs.spring.io/spring-framework/docs/6.2.x/javadoc-api/org/springframework/transaction/support/TransactionSynchronizationManager.html
  - https://docs.spring.io/spring-framework/docs/6.2.x/javadoc-api/org/springframework/orm/jpa/JpaTransactionManager.html
  - https://docs.spring.io/spring-framework/docs/6.2.x/javadoc-api/org/springframework/transaction/support/TransactionTemplate.html
  - https://github.com/spring-projects/spring-framework/blob/6.2.x/spring-tx/src/main/java/org/springframework/transaction/interceptor/TransactionAspectSupport.java
  - https://docs.spring.io/spring-data/jpa/reference/3.5/jpa/transactions.html
updated: 2026-12-09
---

선수 레슨: AOP, 트랜잭션 기초.
