# Dev Lessons

백엔드 개발 개념을 대화형 레슨으로 가르치고, 레슨의 주장을 테스트로 검증하는 저장소.

- 레슨을 만들거나 고칠 때는 `.claude/skills/new-lesson` 스킬과 `docs/lesson-standard.md`를 따른다
- 레슨 순서와 선수 관계: `docs/roadmap.md`
- 콘텐츠를 어떤 근거로 믿는지와 검수 장부(`ledger/`): `docs/content-verification.md`. 독립된 검사를 돌렸으면 결과를 `scripts`의 `node ledger.mjs record`로 장부에 적는다. 문제나 질문 구역을 지웠으면 `node ledger.mjs prune`을 돌린다
- 레슨의 본문, 핵심 질문, 포인트를 쓰거나 고친 뒤에는 `.claude/skills/learner-loop` 스킬로 학습자 모델 고리를 돌려 본문이 포인트를 가르치는지 확인한다
- 새 레슨을 썼거나 본문을 크게 고쳤으면 그 레슨만 읽기 검토를 돌린다: `scripts/reader-review.mjs`로 검토용 파일을 만들고, 검토는 `scripts/prompts/reader-review.md`, 반영은 `scripts/prompts/reader-apply.md`를 따른다. 빈칸 문장을 여럿 새로 썼으면 `scripts/blank-review.mjs`와 `scripts/prompts/blank-review.md`로 빈칸 자리를 본다
- 검수의 우선순위는 이해하기 쉬움, 알맞은 예시, 빠진 핵심, 빈칸의 자리다. 바뀐 레슨만 검사하고, 전체를 다시 돌리는 것은 사용자가 말했을 때만 한다
- `site/` Astro 사이트(GitHub Pages), `verification/` Spring Boot 3.5 + Testcontainers 검증 테스트
- 레슨에 적은 동작이 테스트와 다르면 테스트가 맞다. 레슨을 고친다
- 검증 테스트는 `verification`에서 `./gradlew test --tests '*테스트이름'`으로 돌린다. Testcontainers를 쓰는 테스트는 Docker가 켜져 있어야 한다. 로컬에서 돌지 않으면 CI 결과로 확인한다

## 올리는 방식

혼자 개발하는 저장소다. PR과 머지를 기다리는 시간을 없애려고 main 하나로 관리한다.

- 끝난 변경은 main에 바로 커밋하고 push한다. PR과 이슈를 거치지 않는다
- push하면 CI가 검사하고, 통과해야 배포된다. push한 뒤 실행 결과를 확인하고, 실패하면 바로 고쳐 다시 올린다
- 커밋 메시지에 무엇을 왜 바꿨는지 적는다. PR 본문이 하던 일이다
- 올리기 전에 로컬에서 돌릴 수 있는 검사를 돌린다: `scripts`에서 `npm run check:questions`, `site`에서 `npx astro build`, 검증 코드를 바꿨으면 그 테스트
- PR을 쓰는 경우: 되돌리기 어려운 변경이다. DB의 칸을 바꾸는 것, 틀이나 형식을 크게 고치는 것. 이때는 사용자에게 먼저 말하고, 머지는 사용자가 말했을 때 한다
- 이슈는 큰 일(과정 하나, 기능 하나)마다 하나만 만든다
- 여러 세션이 같은 폴더에서 동시에 일하면 서로의 작업이 섞인다. 그때는 세션마다 워크트리를 쓴다
- 레슨도 같다. 하나를 다 쓰면 main에 바로 올린다. 문제는 `status: draft`로 올리고, 검수한 뒤 `reviewed`로 바꿔 다시 올린다
