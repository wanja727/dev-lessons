---
name: new-lesson
description: Dev Lessons 저장소에 새 대화형 레슨을 만들거나 기존 레슨을 고칠 때 쓴다. 레슨 페이지, 검증 테스트, 메타데이터, 문제 초안을 레슨 표준(docs/lesson-standard.md)대로 한 번에 만든다. "다음 레슨 만들어줘", "영속성 컨텍스트 레슨", "레슨 고쳐줘" 같은 요청에 사용.
---

# 새 레슨 만들기

먼저 `docs/lesson-standard.md`를 읽는다. 이 스킬은 그 표준을 실행하는 순서다. 무엇을 어떻게 쓰는지는 표준에, 자료 파일의 칸은 `docs/lesson-data-format.md`에 있다.

## 1. 주제 정하기

- 사용자가 주제를 말하지 않았으면 `docs/roadmap.md`와 GitHub 이슈(`gh issue list --label lesson`)에서 선수 레슨이 모두 끝난 것 중 우선순위가 가장 높은 것을 제안한다
- 레슨 슬러그는 영문 소문자와 하이픈 (예: `jpa-persistence-context`)

## 2. 알아야 할 것, 핵심 질문, 검증할 주장부터 적기

먼저 이 주제에서 학습자가 알아야 할 것을 전부 적는다(`covers`, 표준 1장). 분량을 생각하지 않고 적는다. 그 목록에서 핵심 질문(보통 3~5개)과 질문마다 결론 한 문장을 뽑고, 항목마다 어디서 다루는지 적는다. 도입부(`intro`)와 "실무에서는"에 보여 줄 스프링 코드(`practice.says`)도 함께 적는다. 사용자에게 보여 주고 시작한다. 그다음 "이 레슨이 말할 동작"을 목록으로 만든다. 예: "같은 id로 두 번 find하면 SELECT는 1번".
각 주장을 `verification/src/test/java/lab/devlessons/<주제>/` 테스트로 만든다.

- 공통 도구: `lab.devlessons.support.SqlCapture`(나간 SQL 수집), `PostgresContainerConfig`(Testcontainers PostgreSQL)
- JPA 동작은 `@DataJpaTest` + `@AutoConfigureTestDatabase(replace = NONE)` + `@Import(PostgresContainerConfig.class)`
- 데이터를 넣은 뒤 `em.flush(); em.clear(); SqlCapture.clear();` 로 시작 상태를 맞춘다
- 트랜잭션 경계가 중요한 주제는 `@SpringBootTest`(테스트에 트랜잭션이 없어야 한다)
- 엔티티는 주제 패키지에 따로 둔다. 다른 레슨의 엔티티를 고치지 않는다
- 웹 요청을 다루는 스프링 코드는 필요한 자동 설정만 켠 작은 앱을 띄워 확인한다. 본보기는 `cookiesessiontoken/SpringSessionPracticeTest.java`다 (DB와 배치 설정을 켜지 않는다)
- 주장이 틀렸다면 실패했을 경우를 테스트에 넣는다 (표준 7장)
- 직접 해 보기는 고장 난 코드를 고쳐 테스트를 통과시키는 임무다. `...PracticeTest` 파일에 따로 두고, 시작 상태의 실패 메시지와 풀이의 통과를 직접 돌려 확인한 뒤 되돌린다. 맞는 임무가 없는 레슨에는 넣지 않는다 (표준 1장 "직접 해 보기")
- 로컬에서는 `verification`에서 `./gradlew test --tests '*테스트이름'`으로 그 레슨의 테스트만 돌린다. 테스트가 남긴 `build/ci-output/<슬러그>.json`을 `site/public/ci/`에 복사하면 개발 서버에서 실제 출력이 보인다. 로컬에 JDK 21이 없으면 푸시 후 CI(`Verify lessons`) 결과로 확인한다. **테스트가 실패하면 레슨 내용을 고친다** (테스트를 레슨에 맞추지 않는다)

## 3. 레슨 페이지

- `.astro` 페이지를 쓰지 않는다. 자료 파일 `site/src/content/lesson-pages/<slug>.yaml`의 칸을 채우면 틀이 페이지를 만든다. `cookie-session-token.yaml`과 그 유형의 기준 레슨(표준 1장 "레슨 유형과 기준 레슨")을 본보기로 삼는다
- 본문을 쓰기 전에 같은 파일을 `stage: design`으로 만들어 설계 단계의 칸만 채우고 확인받는다 (`docs/lesson-data-format.md`의 "두 단계"). 승인되면 `stage` 줄을 지우고 나머지 칸을 채운다
- 질문마다 결론, 본문 블록, 확인 문제, 다음 질문으로 잇는 말을 채운다 (표준 1장 "질문 한 장의 순서")
- 도입부(`intro`)는 표준 1장 "도입부", "실무에서는"(`practice`)은 표준 1장 "실무에서는"대로 쓴다. 독자는 스프링을 써 보기만 했고 원리는 모른다고 본다
- 코드와 글은 표준 3장대로 쓴다. 글에 쓸 수 있는 표시는 굵게, 코드 조각, 링크 세 가지다 (자료 형식 문서의 "글 쓰는 법")
- 위젯은 표준 6장대로 둔다. 공통 위젯(`classify`, `toggle`, `steps`, `compare`, `timeline`)에서 먼저 고르고, 안 되는 것만 `site/src/components/lesson-widgets/<slug>/<이름>.astro`에 직접 만들되 왜 안 되는지 사용자에게 먼저 말한다. 설계 단계의 `widget` 칸은 위젯을 두는 질문에만 적는다
- 여러 단계나 객체가 이어지는 구조는 그림 블록(`figure`)으로 그리고, 임무가 있으면 "실무에서는"의 끝에 직접 해 보기 블록(`try`)을 둔다 (자료 형식 문서의 "그림", "직접 해 보기")
- 실제 출력(`ci`)과 "검증" 구역(`verified`)은 표준 7장대로 쓴다
- 다 쓴 뒤 `covers`의 항목이 적힌 곳에서 실제로 설명됐는지 하나씩 맞춰 본다. 분량을 맞추려고 내용을 빼지 않는다 (표준 1장 "분량")
- 화면이 그대로면 개발 서버를 다시 켠다. 오래 켜 둔 서버는 옛 스타일을 내놓기도 한다

## 4. 메타데이터

`site/src/content/lessons/<slug>.md` 프론트매터: title, unit, order(과정 번호×100 + 로드맵의 과정 안 번호. 예: J6은 106, K13은 213, T10은 1010. 문제 파일의 `lesson.order`도 같은 값), stage(기초, 동시성, 트랜잭션과 JPA, DB와 운영, 실무 시스템 중 하나), summary, minutes, page, verifiedBy(테스트 경로, 1개 이상 필수), sources(공식 문서 URL), updated.
출처 URL은 `curl -o /dev/null -w '%{http_code}'`로 200인지 확인한다.

## 5. 문제 초안

표준 4장대로 문제를 만들어 `content/questions/<slug>.yaml`에 `status: draft`로 넣는다. 문제 원본은 이 파일이다. 노션 문제 DB에는 넣지 않는다.

- 핵심 질문마다 본문의 예시로 묻는 문제를 먼저, 다른 상황으로 옮긴 문제를 그다음에, "실무에서는"의 코드로 묻는 문제를 셋째로 적는다
- 핵심 질문마다 모범 답, 포인트, 빈칸 문장을 적는다
- 다 쓴 뒤 문제 파일을 본문 옆에 놓고 낱말이 같은지 맞춰 본다 (표준 4장 "근거와 답")
- 올리기 전에 `scripts`에서 `npm run check:questions`를 돌려 본다

## 6. 마무리

- main에 바로 커밋하고 push한다 (`CLAUDE.md`의 "올리는 방식"). 커밋 메시지에 표준 5장의 숫자(자료 파일의 크기, 문제 수)를 적는다
- push한 뒤 CI(`Deploy site`, `Check questions`, 검증 코드를 바꿨으면 `Verify lessons`)가 통과하는지 확인한다. 실패하면 바로 고쳐 다시 올린다
- 배포된 페이지를 375px 너비에서 열어 가로 스크롤과 콘솔 오류를 확인한다. 이 사이트의 레슨 페이지는 Retrievo 앱(`retrievo.kr/lessons/<슬러그>`)으로 옮겨지므로 그쪽에서 본다. 배포 뒤 앱이 다시 빌드되기까지 몇 분 걸린다
- 로드맵 이슈를 닫고 `docs/roadmap.md` 상태를 갱신한다
