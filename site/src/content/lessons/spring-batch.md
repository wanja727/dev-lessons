---
title: "스프링 배치"
unit: 스프링
order: 715
stage: 실무 시스템
summary: 스프링 배치가 대량 데이터를 청크 단위로 처리하고 커밋하는 방식과 그 안쪽(청크마다 여는 트랜잭션, 함께 커밋되는 메타데이터), 중간에 실패했을 때 어디부터 다시 하는지, 완료된 Job과 Job 파라미터, 잘못된 데이터와 일시적 오류를 다루는 skip과 retry. 25건을 청크 10으로 돌리다 실패시키고 다시 시작하며 메타데이터 테이블을 따라가요.
minutes: 32
page: spring-batch
verifiedBy:
  - verification/src/test/java/lab/devlessons/batch/SpringBatchLessonTest.java
  - verification/src/test/java/lab/devlessons/batch/SpringBatchTest.java
sources:
  - https://docs.spring.io/spring-batch/reference/5.2/step/chunk-oriented-processing.html
  - https://docs.spring.io/spring-batch/reference/5.2/step/chunk-oriented-processing/restart.html
  - https://docs.spring.io/spring-batch/reference/5.2/step/chunk-oriented-processing/configuring-skip.html
  - https://docs.spring.io/spring-batch/reference/5.2/step/chunk-oriented-processing/retry-logic.html
  - https://docs.spring.io/spring-batch/reference/5.2/domain.html
  - https://docs.spring.io/spring-batch/reference/5.2/schema-appendix.html
  - https://docs.spring.io/spring-boot/3.5/how-to/batch.html
updated: 2026-12-09
---

선수 레슨: 트랜잭션 전파와 롤백 규칙.
