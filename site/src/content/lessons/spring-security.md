---
title: "인증과 인가"
unit: 스프링
order: 712
stage: 실무 시스템
summary: 인증과 인가의 차이와 401, 403, 톰캣에서 컨트롤러까지 시큐리티 필터가 서는 자리(DelegatingFilterProxy, FilterChainProxy), 401과 403을 정하는 ExceptionTranslationFilter, 아이디와 비밀번호를 확인하는 AuthenticationManager와 UserDetailsService, 로그인한 사용자가 놓이는 SecurityContextHolder, 세션 방식과 토큰 방식. 시큐리티를 켠 작은 앱에서 호출 경로를 찍어 봐요.
minutes: 32
page: spring-security
verifiedBy:
  - verification/src/test/java/lab/devlessons/springsecurity/SpringSecurityLessonTest.java
sources:
  - https://docs.spring.io/spring-security/reference/6.5/servlet/architecture.html
  - https://docs.spring.io/spring-security/reference/6.5/servlet/authorization/authorize-http-requests.html
  - https://docs.spring.io/spring-security/reference/6.5/servlet/authentication/architecture.html
  - https://docs.spring.io/spring-security/reference/6.5/servlet/authentication/passwords/dao-authentication-provider.html
  - https://docs.spring.io/spring-security/reference/6.5/servlet/authorization/method-security.html
  - https://docs.spring.io/spring-security/reference/6.5/servlet/exploits/csrf.html
  - https://docs.spring.io/spring-security/reference/6.5/features/authentication/password-storage.html
updated: 2026-12-09
---

선수 레슨: 필터와 인터셉터, 예외 처리와 검증, 쿠키, 세션, 토큰.
