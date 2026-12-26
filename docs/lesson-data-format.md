# 레슨 자료 파일 형식

레슨 본문은 `.astro` 페이지를 직접 쓰지 않고 자료 파일의 칸을 채워서 만든다. 페이지의 구역과 모양은 틀이 정한다. 무엇을 어떻게 쓰는지는 `docs/lesson-standard.md`에 있고, 이 문서는 칸과 블록만 적는다. 레슨을 쓰다가 모자란 칸이 나오면 그때 더한다.

| 무엇 | 어디 |
| --- | --- |
| 자료 파일 | `site/src/content/lesson-pages/<슬러그>.yaml` |
| 칸의 검사 | `site/src/content.config.ts`의 `lessonPages`. 빠진 칸이 있으면 빌드가 실패한다 |
| 페이지 틀 | `site/src/components/lesson/LessonPage.astro` |
| 본문 블록 | `site/src/components/lesson/Blocks.astro` |
| 공통 모양 | `site/src/styles/core-question.css` |
| 진행 표시와 스크립트(예측, 확인 문제, 보지 않고 답하기) | `site/src/components/CoreQuestionKit.astro` |
| 공통 위젯 | `site/src/components/lesson/WidgetKit.astro` |
| 레슨 전용 위젯 | `site/src/components/lesson-widgets/<슬러그>/<이름>.astro` |
| 주소 | `site/src/pages/lessons/[slug].astro`가 자료 파일마다 `/lessons/<슬러그>/`를 만든다 |
| 설계서 모아 보기 | `site/src/pages/designs/[...all].astro`. 개발 서버의 `/designs/`에서만 나온다 |

빌드는 맨 위의 칸과 질문의 칸을 검사한다. 본문 블록과 위젯 설정의 안쪽은 모르는 블록 이름과 아래에 따로 적은 것만 막는다. 코드 한 줄의 길이와 가운뎃점은 자료 파일에서 검사하지 않는다. 올리기 전에 375px 폭에서 눈으로 확인한다. 검사는 틀린 칸 때문에 문제가 실제로 생기면 그때 조인다.

예로 볼 파일: 유형마다의 기준 레슨(표준 1장 "레슨 유형과 기준 레슨"). `cookie-session-token.yaml`은 타임라인과 두 칸 비교를, `tx-basics.yaml`은 공통 위젯 네 가지를 쓴다.

## 두 단계: 설계서와 본문

자료 파일은 두 단계를 거친다. 설계서는 따로 쓰는 문서가 아니라 이 파일의 앞부분이다.

| `stage` | 무엇 | 검사 | 페이지 |
| --- | --- | --- | --- |
| `design` | 설계서. 본문을 쓰기 전에 확인받는다 | 아래 "설계 단계의 칸"이 다 있어야 한다 | 레슨 페이지는 만들지 않는다. 개발 서버의 `/designs/`에 모아서 보여 준다 |
| `full` | 본문까지 다 채운 파일. `stage`를 적지 않으면 `full`이다 | "맨 위의 칸"과 "질문 하나"가 다 있어야 한다 | `/lessons/<슬러그>/` |

순서는 이렇다.

1. `stage: design`으로 파일을 만들어 설계 단계의 칸을 채운다. 레슨 목록(`site/src/content/lessons`)에는 아직 넣지 않는다
2. `site`에서 `npm run dev`를 켜고 `/dev-lessons/designs/`에서 확인받는다. 과정 하나의 설계서를 묶어서 한 번에 본다
3. 승인되면 같은 파일에서 `stage: design` 줄을 지우고 나머지 칸을 채운다. 설계 때 채운 칸은 지우지 않는다. 페이지에는 나오지 않고, 승인받은 내용이 바뀌었는지 diff로 보인다

### 설계 단계의 칸

| 칸 | 내용 |
| --- | --- |
| `title`, `unit` | 제목과 단원 |
| `roadmap` | 로드맵의 번호 (예: `J6`) |
| `type` | 레슨 유형. `동작 확인`, `자바 실행`, `설계`, `개념 설명` 가운데 하나 (표준 1장 "레슨 유형과 기준 레슨") |
| `prerequisites`, `assume` | 먼저 배울 레슨, 알고 있다고 보는 것 |
| `example` | 레슨 전체에서 쓰는 예제 한 줄 |
| `intro` | 도입부. 문단 2개의 목록 (표준 1장 "도입부") |
| `covers` | 이 주제에서 알아야 할 것. `{topic, where}`의 목록, 3개 이상. `where`에는 다루는 곳을 적는다: "질문 2", "실무에서는", "질문 1의 더 알아보기", "다루지 않음: 웹 보안 기초(N10)" (표준 1장 "알아야 할 것부터 적는다") |
| `codes` | 선택. 레슨 전체에서 쓰는 코드. 요청과 응답 같은 글 덩어리도 여기에 둔다 |
| `predict` | 먼저 예측해 보기의 `text`(물을 것)와 `answer`(답. 어느 질문에서 밝히는지도 적는다) |
| `questions` | 핵심 질문 3~6개. 질문마다 `id`, `title`, `conclusion`, `says`(본문이 말할 것, 1개 이상), `widget`(쓸 위젯. 위젯을 두는 질문에만 적는다), `asks`(문제 개요, 2개 이상) |
| `practice` | "실무에서는" 구역의 계획. `says`에 보여 줄 것을 적는다: 스프링의 코드나 설정, 흔한 실수와 고친 코드. 테스트로 확인할 것인지 공식 문서가 근거인지도 적는다 (표준 1장 "실무에서는") |
| `claims` | 테스트로 확인할 주장. `{claim, how, test}`의 목록. `how`는 확인하는 방법, `test`는 이미 있는 테스트의 이름(선택) |
| `sources` | 선택. 테스트로 확인할 수 없는 것(정의, 용어)의 근거 |

위젯은 레슨에 1개 이상이면 되므로 `widget`은 위젯을 두는 질문에만 적는다. 적지 않은 질문은 설계서 화면에 "두지 않음"으로 나온다. `widget`은 `{kind, note}`다. `kind`는 공통 위젯의 종류나 `custom`이고, `note`에는 그 위젯으로 무엇을 보여 줄지 적는다. `custom`이면 `why`에 공통 위젯으로 안 되는 이유를 적어야 한다. 빠지면 빌드가 실패한다.

`asks`가 2개 이상이어야 하는 것은 판정 문제 2개를 채우지 못하는 질문은 빼기 때문이다 (표준 1장 "질문").

## 맨 위의 칸

| 칸 | 내용 |
| --- | --- |
| `title`, `unit`, `minutes` | 제목, 단원, 걸리는 시간(분). 레슨 목록(`site/src/content/lessons/<슬러그>.md`)과 같아야 한다. 다르면 빌드가 실패한다 |
| `description` | 검색 결과에 보이는 설명 한 문장 |
| `prerequisites` | 먼저 배울 레슨. `{slug, title}`의 목록. 없으면 `[]` |
| `assume` | "알고 있다고 보는 것" 뒤에 올 글 |
| `intro` | 도입부. 문단의 목록. 머리의 제목 아래에 나온다. 틀은 없어도 받지만 꼭 적는다 |
| `covers` | 설계 때 채운 "알아야 할 것". 페이지에는 나오지 않는다 |
| `links` | 글에서 `link:이름`으로 가리킬 주소 |
| `figures` | 이름 붙인 그림. 본문의 `figure` 블록이 이름으로 가져다 쓴다. 아래 "그림" |
| `codes` | 이름 붙인 코드 블록. 본문과 예측이 이름으로 가져다 쓴다. 같은 코드를 강조만 바꿔 여러 번 보여 주려면 이름을 달리해 둘 넣는다 |
| `predict` | 먼저 예측해 보기. `title`, `text`, `code`(코드 이름), `label`, `options`(`{value, label}`), `answer`(정답의 `value`), `storageKey`(고른 값을 기억할 이름), `explain`(보기를 고른 자리에서 판정 아래에 바로 보여 주는 해설. 아래 "예측의 해설") |
| `questions` | 핵심 질문 3~6개. 아래 "질문 하나" |
| `practice` | "실무에서는" 구역. `title`(선택. 없으면 "스프링에서는 이렇게 써요"), `says`(설계 때 채운 계획), `body`(본문 블록의 목록). 확인 문제(`quiz`)는 넣지 않는다. 꼭 적는다 |
| `interview` | 면접 질문 `question`과 모범 답 `model`(`{label, text}`의 목록. 정의, 원리, 주의할 점, 경험) |
| `verified` | 검증 구역. 무엇으로 확인했는지 한 줄과 테스트 파일 링크를 적은 글 하나 (표준 7장). 표나 테스트 코드는 넣지 않는다 |
| `footer` | 근거를 적는 맨 아래 글 |

## 질문 하나

| 칸 | 내용 |
| --- | --- |
| `id` | `q1`, `q2` 순서대로. 문제 파일의 `coreQuestions` 키와 같다 |
| `title` | 질문 문장. 문제 파일의 `coreQuestions`의 `text`와 같다 |
| `conclusion` | 결론 상자. `lead`(답 한 문장)와, `sub`(받치는 문장) 또는 `subList`(받치는 항목들) |
| `says` | 본문이 말할 것의 목록. 설계 단계에서 채운다. 페이지에는 나오지 않고, 문제를 쓸 때 근거로 삼는다 |
| `widget`, `asks` | 설계 단계에서 채운 위젯 계획과 문제 개요. 페이지에는 나오지 않는다 |
| `body` | 본문 블록의 목록. 확인 문제(`quiz`)가 하나 있어야 한다 |
| `recall` | "보지 않고 답하기"의 모범 답 |

틀이 알아서 넣는 것: "질문 N" 표시, 핵심 질문 목록과 그 위의 안내 문장, "실무에서는" 표시, 진행 표시, "보지 않고 답하기" 구역, 면접 답의 순서 문장.

## 본문 블록

블록 하나는 칸 하나짜리 항목이다.

| 블록 | 내용 |
| --- | --- |
| `p` | 문단 |
| `muted` | 흐린 문단. 덧붙이는 말 |
| `h3` | 작은 제목 |
| `ol`, `ul` | 번호 목록, 점 목록. 글의 목록 |
| `code` | `codes`의 이름. 옆에 `notes`를 두면 코드 아래 설명이 된다. `notes`의 항목은 `{mark, text}`이고, `mark`는 코드에서 `[[ ]]`로 강조한 부분이다. `as: code`를 주면 `mark`에 코드 색을 입힌다. 낱말 하나에만 색을 줄 때는 `as: str`(문자열 색), `as: anno`(어노테이션 색). 앞에서 이미 보여 준 코드를 다시 보여 줄 때는 `again: true`를 준다. 코드 위에 "앞에서 본 코드" 표시가 붙는다 (표준 3장 "코드") |
| `prewrap` | 로그처럼 줄일 수 없는 한 줄. 화면 폭에 맞춰 줄을 바꾼다 |
| `table` | `head`(칸 이름들)와 `rows`(행들). 좁은 화면에서는 카드로 쌓인다 |
| `callout` | 강조 상자 |
| `more` | 접어 두는 "더 알아보기". `summary`와 `body`(본문 블록) |
| `ci` | 검증 테스트가 남긴 실제 출력. `key`, `label`, `source`. `code`에 `codes`의 이름을 적으면 실행한 코드와 실제 출력이 한 상자에 나온다. 그 코드를 바로 위에 따로 또 보여 주지 않는다 |
| `quiz` | 장마다 하나 있는 확인 문제. `q`, `options`, `answer`(보기 번호, 1부터), `explain`. 이 네 칸의 글에서는 `` `코드` ``만 해석한다. 굵게와 링크는 쓰지 않는다 |
| `next` | "다음 질문:" 뒤에 올 글 |
| `widget` | 위젯. 아래 "위젯" |
| `figure` | 그림. `figures`의 이름. 옆에 `mark`(강조할 상자의 `key`들), `only`(보여 줄 상자의 `key`들), `again: true`("앞에서 본 그림" 표시)를 둘 수 있다. 아래 "그림" |

위젯은 읽는 폭보다 넓게 쓴다. 그래서 틀이 위젯 앞뒤의 블록을 따로 묶는다. 블록의 순서만 맞게 적으면 된다.

## 그림

그림 파일이 아니라 자료로 적고, 틀이 HTML로 그린다. 글자가 본문과 같은 글꼴로 나오고, 좁은 화면에서 줄이 바뀌고, 검색과 화면 낭독기가 읽고, 강조를 바꿔 다시 보여 줄 수 있다.

종류는 넷이다(`kind`). 보여 줄 구조에 맞는 것을 고른다(표준 6장 "그림과 위젯 고르기").

| `kind` | 무엇 | 쓰는 곳 |
| --- | --- | --- |
| `flow` (기본) | 상자를 화살표로 이은 흐름 | 일이 일어나는 순서, 단계 |
| `layers` | 바깥이 안을 감싸는 겹 | 바깥에서 안으로 들어갔다가 다시 나오는 구조: 필터와 서블릿과 컨트롤러, 프록시와 대상, 트랜잭션 안의 트랜잭션 |
| `sequence` | 참여자들이 차례로 주고받는 것 | 누가 누구를 부르는지가 중요할 때: 호출자와 프록시와 대상, 요청 스레드와 다른 스레드, 서버와 DB |
| `tree` | 아래로 갈라지는 구조 | 부모와 자식: Job과 Step, 클래스 계층, 설정의 우선순위 |

### 흐름 (flow)

예: `spring-beans.yaml`.

```yaml
figures:
  startup:
    caption: 컨테이너가 앱을 띄울 때 하는 일
    nodes:
      - key: defs                    # mark와 only가 가리키는 이름
        title: ② 빈 정의 목록
        tag: 객체는 아직 0개          # 제목 옆의 작은 말
        text: 어떤 클래스를 어떤 이름으로 만들지 적은 목록이에요.
        rows:                        # 코드 글꼴로 적는 줄
          - coffeeService → CoffeeService
        arrow: 목록을 다 모은 뒤      # 다음 상자로 가는 화살표 옆의 말
      - key: create
        title: ③ 목록 순서대로 객체 만들기
        inside:                      # 상자 안의 상자 (한 겹)
          - {key: ctor, title: 생성자 주입, text: 넣을 빈부터 만들어요.}
          - {key: field, title: 필드 주입, text: 처리기가 필드를 채워요.}
```

- 상자는 위에서 아래로 이어진다. `dir: right`를 주면 넓은 화면에서 가로로 잇는다(좁은 화면에서는 늘 세로). 가로는 상자가 셋 이하이고 글이 짧을 때만 쓴다

### 겹 (layers)

```yaml
figures:
  onion:
    kind: layers
    caption: 요청은 바깥에서 안으로 들어가고, 응답은 안에서 밖으로 나와요.
    nodes:                           # 바깥부터 안쪽 순서
      - {key: filter, title: 필터, tag: 서블릿 컨테이너, text: 모든 요청을 먼저 받아요.}
      - {key: servlet, title: '`DispatcherServlet`', text: 맡을 컨트롤러를 찾아요.}
      - {key: interceptor, title: 인터셉터, tag: 스프링 MVC}
      - {key: controller, title: 컨트롤러, rows: ['GET /orders/1 → OrderController.find']}
```

- 겹은 2~5개다. 다섯을 넘으면 좁은 화면에서 안쪽 상자가 너무 좁아진다
- 상자에는 `key`, `title`, `tag`, `text`, `rows`만 쓴다

### 주고받기 (sequence)

```yaml
figures:
  call:
    kind: sequence
    caption: 프록시가 트랜잭션을 열고 닫아요.
    lanes:                           # 참여자. 2~4개
      - {key: caller, title: OrderController}
      - {key: proxy, title: 프록시, tag: 스프링이 만든 객체}
      - {key: target, title: OrderService, tag: 진짜 객체}
    steps:
      - {key: s1, from: caller, to: proxy, text: '`order()` 호출'}
      - {key: s2, from: proxy, to: proxy, text: 트랜잭션 시작}        # from과 to가 같으면 혼자 하는 일
      - {key: s3, from: proxy, to: target, text: '`order()` 호출', note: 여기서 진짜 메서드가 실행돼요.}
      - {key: s4, from: target, to: proxy, text: 반환, reply: true}   # 돌려주는 값은 점선
```

- 단계마다 번호가 붙는다. 본문에서 "③에서"처럼 가리킬 수 있다. `only`로 일부만 보여 줄 때도 번호는 전체 그림의 번호 그대로다
- 참여자는 2~4개다. 넷이면 좁은 화면에서 이름 칸이 좁으니 이름을 짧게 쓴다. 다섯이 필요하면 그림을 둘로 나눈다
- 단계의 `text`는 짧게 쓴다(한 줄). 설명은 `note`에 적는다
- 단계는 6~8개까지가 읽기 좋다. 더 길면 `only`로 나눠 보여 주거나, 눌러 가며 보는 `timeline` 위젯으로 만든다

### 트리 (tree)

```yaml
figures:
  job:
    kind: tree
    caption: 배치 작업의 구조
    nodes:
      - key: job
        title: Job
        text: 한 번 실행하는 일의 전체예요.
        children:
          - key: step1
            title: Step 1
            children:
              - {key: reader, title: ItemReader, text: 한 건씩 읽어요.}
              - {key: writer, title: ItemWriter, rows: ['chunk size = 100']}
          - {key: step2, title: Step 2}
```

- 네 단까지다. 상자에는 `key`, `title`, `tag`, `text`, `rows`, `children`을 쓴다

### 본문에서 쓰기

```yaml
- figure: startup                    # 전체
- figure: startup                    # 뒤 질문에서 일부만, 한 상자를 강조해서
  only: [defs, create]
  mark: [create]
  again: true
```

- `title`, `text`, `caption`, 주고받기의 `text`와 `note`에는 `**굵게**`, `` `코드` ``, 링크를 쓸 수 있다. `tag`, `rows`, `arrow`는 글자 그대로 나온다
- `mark`를 주면 그것만 강조하고 나머지 글은 흐려진다. 주고받기 그림에서는 단계나 참여자의 `key`를 준다
- `only`는 흐름(상자)과 주고받기(단계)에서만 쓴다
- `mark`와 `only`의 `key`가 그림에 없거나 종류에 없는 칸을 쓰면 Retrievo의 빌드가 실패한다
- 누르면 바뀌는 것은 그림이 아니라 위젯(`steps`, `timeline`)으로 만든다

## 글 쓰는 법

글에 쓸 수 있는 표시는 세 가지뿐이다. HTML은 해석하지 않고 글자 그대로 보여 준다.

| 표시 | 뜻 |
| --- | --- |
| `**굵게**` | 굵은 글씨 |
| `` `코드` `` | 코드 조각. `<`와 `>`를 그대로 써도 된다 |
| `[글](주소)` | 링크. 주소 자리에 `lesson:슬러그`를 쓰면 그 레슨으로, `link:이름`을 쓰면 `links`의 주소로 간다 |

`{{predict-result}}`는 예측이 맞았는지 알려 주는 문장이 들어갈 자리다. 예측의 답을 밝히는 문단에 한 번 넣는다. 틀렸으면 화면 틀이 "내 예측: 고른 것"을 보여 준다.

"아직 배우기 전이라 틀려도 괜찮아요"라는 안내도 화면 틀이 보기 위에 보여 준다. 두 문장 모두 레슨에 적지 않는다.

### 예측의 해설

학습 앱 Retrievo는 독자가 보기를 고르면 그 자리에서 "맞아요." 또는 `정답은 "<정답 보기>"이에요.`를 보여 주고, 그 아래에 `predict.explain`과 답을 밝히는 질문으로 가는 링크를 보여 준다. 이 저장소의 Astro 사이트는 `explain`을 그리지 않는다.

- 왜 그 답인지를 1~3문장으로 쓴다. 이유를 먼저 쓴다
- 예측 문제 바로 아래에서 혼자 읽혀야 한다. 독자는 아직 본문을 읽지 않았으므로 본문의 흐름("앞에서 본", "이제")이나 본문에서만 소개하는 이름을 가리키지 않는다
- 화면이 정답 보기를 이미 알려 주므로 "정답은 ~이에요"로 시작하지 않는다. 맞힌 사람과 틀린 사람이 같은 글을 읽으므로 맞았는지 틀렸는지는 적지 않는다
- 본문에 적은 사실만 쓴다. `**굵게**`와 `` `코드` ``를 쓸 수 있다. 링크는 쓰지 않는다

코드 블록 안의 표시는 `docs/lesson-standard.md`의 "코드"와 같다: `[[강조]]`, 줄 끝의 `⤶`와 `⤷`.

## 위젯

### 공통 위젯

자료만으로 만든다. `kind`로 고른다.

| `kind` | 무엇 | 예 |
| --- | --- | --- |
| `classify` | 상황 분류하기. 상황마다 어느 것에 해당하는지 고른다. `categories`와 `items`(`{text, answer, explain}`, `answer`는 1부터) | `tx-basics`의 질문 5 |
| `toggle` | 켜고 끄며 비교하기. `selector`에서 하나를 고르면 `scenes`에서 그 장면을 보여 준다. `run`이 있으면 실행 버튼을 눌러야 보이고, 그 전에는 `initial`을 보여 준다 | `jpa-n-plus-1`의 질문 2, `tx-basics`의 질문 4, `connection-pool`의 질문 4 |
| `steps` | 한 단계씩 실행하기. 버튼을 누를 때마다 `scenarios`의 다음 장면으로 넘어간다. `buttons: each`면 단계마다 버튼을 따로 두고(`label`), 아니면 "다음 단계" 버튼 하나를 둔다. `selector`가 있으면 시나리오를 고른다 | `tx-basics`의 질문 1과 2 |
| `compare` | 두 칸 비교. 칸 둘과 그 안의 항목을 `sides`에 한 번 적어 두고, 요구나 버튼을 고르면 양쪽에서 강조할 항목만 바뀐다. 고르는 방식은 `toggle`과 같다: `selector`로 고르거나, `run` 버튼 하나를 눌러 `initial`에서 `scenes`의 하나뿐인 장면으로 넘어간다. `layout`에 `sides`가 있어야 한다 | `srp-ocp`의 질문 1, 2, 4. 아래 "두 칸 비교의 예" |
| `timeline` | 타임라인. 두 쪽(`lanes`, 이름 둘)이 주고받는 것을 차례로 쌓는다. 넘기는 방식은 `steps`와 같다. 단계마다 `log` 대신 `event`를 적는다. `layout`에 `timeline`이 있어야 한다 | `cookie-session-token`의 질문 2. 아래 "타임라인의 예" |

장면은 아래 조각으로 이루어진다. 무엇을 어떤 순서로 놓을지는 위젯의 `layout`에 적는다.

| 조각 | 내용 |
| --- | --- |
| `selector` | 고르는 버튼 묶음. `label`과 `options`(`{value, label}`) |
| `buttons` | 실행, 다음 단계, 처음으로 버튼이 놓이는 줄 |
| `duo` | 나란한 두 칸. 칸마다 `label`과 `rows`(`{k, v, mark}`) 또는 `text`. `mark`는 `changed`(바뀜)나 `bad`(문제). `state`는 `active`(강조)나 `dim`(흐리게) |
| `phases` | 구간별 로그. 구간마다 `title`, `count`, `log` |
| `log` | 번호 붙은 로그. `toggle`에서는 줄의 목록, `steps`에서는 그 단계에 더할 한 줄. `{note: 글}`은 번호 없는 줄 |
| `gantt` | 시간 막대. `total`, `axis`(눈금 글 셋), `rows`(`{label, bars}`), 막대는 `{kind, from, to}`. `kind`는 `hold`, `wait`, `fail`, `api` |
| `legend` | 막대 색의 뜻. `{kind, label}`의 목록 |
| `sides` | `compare`의 두 칸. 위젯의 `sides`에 칸마다 `label`과 `items`(`{name, note}`)를 적는다. 장면의 `sides`는 칸마다 `marks`(강조할 항목. `{name, tag, mark}`), `add`(그 장면에서 새로 생기는 항목. `{name, note, tag}`), `result`(칸 아래의 결과 줄. `{k, v, mark}`의 목록)를 준다. `tag`는 항목 오른쪽에 붙는 말("고침", "새로 만듦")이다. `mark`는 `changed`(기본)나 `bad`(문제). `marks`의 `name`이 그 칸에 없으면 빌드가 실패한다 |
| `timeline` | `timeline`의 주고받은 것. 단계의 `event`는 `dir`(`right`는 왼쪽에서 오른쪽으로, `left`는 그 반대), `title`, `text`(요청이나 응답의 글. `[[ ]]`로 새로 생긴 헤더를 강조한다), `note`(아래 설명)다. 앞의 것은 남고 방금 것이 강조된다 |
| `verdict` | 한 줄 정리 |

#### 두 칸 비교의 예

```yaml
- widget:
    kind: compare
    layout: [selector, sides, verdict]
    selector:
      label: 바뀐 요구
      options:
        - {value: rate, label: VIP 할인율 변경}
        - {value: text, label: 영수증 문구 변경}
    sides:
      - label: 나누기 전
        items:
          - {name: OrderService, note: 할인 계산과 영수증 문구}
      - label: 나눈 뒤
        items:
          - {name: DiscountCalculator, note: 할인 계산}
          - {name: ReceiptWriter, note: 영수증 문구}
    scenes:
      rate:
        sides:
          - marks: [{name: OrderService, tag: 고침, mark: bad}]
            result: [{k: 고치는 클래스, v: '1'}]
          - marks: [{name: DiscountCalculator, tag: 고침}]
            result: [{k: 고치는 클래스, v: '1'}]
        verdict: 나눈 뒤에는 할인 계산만 든 클래스를 고쳐요.
      text:
        sides:
          - marks: [{name: OrderService, tag: 고침, mark: bad}]
          - marks: [{name: ReceiptWriter, tag: 고침}]
```

버튼 하나로 쓸 때는 `selector` 대신 `run: {label: SILVER 등급 더하기}`를 두고 `layout`에 `buttons`를 넣는다. 누르기 전의 모습은 `initial`에, 누른 뒤의 모습은 `scenes`에 장면 하나로 적는다. "처음으로" 버튼은 틀이 넣는다.

#### 타임라인의 예

```yaml
- widget:
    kind: timeline
    layout: [duo, timeline, buttons, verdict]
    lanes: [브라우저, 서버]
    initial:
      duo:
        - {label: 브라우저에 저장된 쿠키, state: dim, text: 없음}
        - {label: 서버가 요청에서 읽은 것, state: dim, text: 없음}
    scenarios:
      default:
        - event:
            dir: right
            title: 로그인 요청
            text: POST /login HTTP/1.1
            note: 아직 쿠키가 없어요.
        - event:
            dir: left
            title: 응답
            text: |
              HTTP/1.1 200 OK
              [[Set-Cookie: theme=dark]]
            note: 서버가 Set-Cookie 헤더로 값을 줘요.
          duo:
            - label: 브라우저에 저장된 쿠키
              rows: [{k: theme, v: dark, mark: changed}]
            - {label: 서버가 요청에서 읽은 것, text: 없음}
```

양쪽이 가진 것(저장된 쿠키, 세션 저장소)은 `duo`로 위에 두고 단계마다 바꾼다.

### 레슨 전용 위젯

언제 만드는지는 표준 6장에 있다.

```yaml
- widget: {kind: custom, name: jpa-n-plus-1/QuerySim}
```

- 파일은 `site/src/components/lesson-widgets/<슬러그>/<이름>.astro`다. 틀이 `<div class="panel">`로 감싸므로 안쪽 내용만 쓴다
- 스크립트는 `<script is:inline>` 안에 쓰고 `window.Lesson`(`$`, `pressGroup`, `store`)을 쓴다
- 그 위젯만 쓰는 모양은 같은 파일의 `<style is:global>`에 둔다
- 설계서에 왜 공통 위젯으로 안 되는지 적고 승인받는다

## 찾아보기 카드

용어 하나를 찾으면 두세 문장으로 알려 주고, 그 내용이 있는 레슨의 질문으로 보내는 카드다. 사이트의 `/terms/`(찾아보기)에 나온다. 파일은 `site/src/content/terms/<과정>.yaml`이고, 과정 하나의 카드를 `terms` 아래에 모은다.

```yaml
course: JPA                         # 찾아보기 첫머리에 "지금은 JPA 용어 N개"로 나온다
terms:
  - key: em-persist                 # 영문 소문자와 -. 페이지의 #앵커가 된다
    name: em.persist()              # 카드 제목
    aliases: [persist, 저장]        # 이 말로 찾아도 나온다
    summary: '엔티티를 영속성 컨텍스트에 넣어 ...'
    lesson: jpa-persistence-context # 레슨 슬러그
    at: q3                          # 질문 id, 또는 practice(실무에서는)
    also:                           # 함께 볼 곳. 없으면 뺀다
      - { lesson: id-generation, at: q1 }
    status: draft                   # 검수하면 reviewed
```

- 요약은 레슨 본문에 이미 있는 내용만 옮긴다. 결론 먼저, 해요체, 두세 문장. 레슨에 없는 말을 더하지 않는다. 더 말하고 싶으면 레슨을 먼저 고친다
- `lesson`과 `at`은 요약의 근거가 되는 곳이다. 레슨이나 질문이 없으면 빌드가 멈춘다
- 이름과 다른 이름이 두 카드에 겹치면 빌드가 멈춘다. 한 말은 한 카드로 간다
- 새 카드는 `draft`로 올린다. 페이지에 "검수 전" 표시가 붙는다. 레슨 본문에 대조해 검수한 뒤 `reviewed`로 바꾼다
- 레슨을 고쳐서 질문 번호나 내용이 바뀌면 그 레슨을 가리키는 카드도 맞춘다

## 아직 정하지 않은 것

- **레슨 목록과 합치기.** 제목, 단원, 시간이 레슨 목록(`site/src/content/lessons`)과 자료 파일 두 곳에 있다. 지금은 다르면 빌드가 실패하게만 했다
