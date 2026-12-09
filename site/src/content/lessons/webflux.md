---
title: 웹플럭스
unit: 스프링
order: 716
stage: 실무 시스템
summary: "웹플럭스에서 요청이 네티의 이벤트 루프를 거쳐 컨트롤러에 닿는 길, Mono와 Flux가 구독할 때 실행되는 방식, 기다리는 동안 스레드를 놓아주는 모습, 이벤트 루프에서 블로킹하거나 block()이나 ThreadLocal에 기대면 생기는 일, MVC와 웹플럭스를 고르는 기준. 호출 경로와 스레드 덤프를 찍고 같은 일을 두 방식으로 만들어 걸린 시간을 재 봐요."
minutes: 28
page: webflux
verifiedBy:
  - verification/src/test/java/lab/devlessons/webflux/WebFluxLessonTest.java
sources:
  - https://github.com/spring-projects/spring-framework/blob/6.2.x/framework-docs/modules/ROOT/pages/web/webflux/new-framework.adoc
  - https://github.com/spring-projects/spring-framework/blob/6.2.x/framework-docs/modules/ROOT/pages/web/webflux/dispatcher-handler.adoc
  - https://projectreactor.io/docs/netty/1.2.14/reference/http-server.html#_event_loop_group
  - https://projectreactor.io/docs/core/3.7.15/reference/reactiveProgramming.html
  - https://projectreactor.io/docs/core/3.7.15/reference/coreFeatures/schedulers.html
  - https://projectreactor.io/docs/core/3.7.15/reference/advancedFeatures/context.html
  - https://docs.spring.io/spring-boot/3.5/reference/web/reactive.html
updated: 2026-12-09
---

선수 레슨: 서블릿과 톰캣, 스프링 MVC 요청 흐름, 동기와 비동기.
