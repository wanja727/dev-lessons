---
title: "스프링 빈과 의존성 주입"
unit: 스프링
order: 702
stage: 기초
summary: 스프링 컨테이너가 하는 일, 앱이 뜰 때 빈을 만드는 순서, 생성자로 주입받는 이유, 같은 타입의 빈이 둘일 때 후보를 좁히는 규칙, 빈이 하나만 만들어지는 이유. 다섯 가지 질문에 스스로 답할 수 있게 작은 컨테이너를 띄워 빈 정의 목록과 보관함이 바뀌는 모습과 에러를 직접 보고, 마지막에 검증 코드를 고쳐 돌려 봐요.
minutes: 25
page: spring-beans
verifiedBy:
  - verification/src/test/java/lab/devlessons/springbeans/SpringBeansLessonTest.java
sources:
  - https://github.com/spring-projects/spring-framework/blob/6.2.x/framework-docs/modules/ROOT/pages/core/beans/introduction.adoc
  - https://github.com/spring-projects/spring-framework/blob/6.2.x/framework-docs/modules/ROOT/pages/core/beans/definition.adoc
  - https://github.com/spring-projects/spring-framework/blob/6.2.x/framework-docs/modules/ROOT/pages/core/beans/dependencies/factory-collaborators.adoc
  - https://github.com/spring-projects/spring-framework/blob/6.2.x/framework-docs/modules/ROOT/pages/core/beans/dependencies/factory-lazy-init.adoc
  - https://github.com/spring-projects/spring-framework/blob/6.2.x/framework-docs/modules/ROOT/pages/core/beans/factory-extension.adoc
  - https://github.com/spring-projects/spring-framework/blob/6.2.x/framework-docs/modules/ROOT/pages/core/beans/factory-scopes.adoc
  - https://github.com/spring-projects/spring-framework/blob/6.2.x/framework-docs/modules/ROOT/pages/core/beans/annotation-config/autowired-qualifiers.adoc
  - https://github.com/spring-projects/spring-framework/blob/6.2.x/framework-docs/modules/ROOT/pages/core/beans/java/configuration-annotation.adoc
  - https://docs.spring.io/spring-boot/3.5/reference/using/structuring-your-code.html
updated: 2026-12-08
---

선수 레슨: 의존 역전 원칙과 의존성 주입. 어노테이션을 클래스에 붙여 본 적이 있으면 돼요. 직접 해 보기에는 JDK 21과 git이 필요해요(Docker는 필요 없어요).
