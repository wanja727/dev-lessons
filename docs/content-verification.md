# 콘텐츠 검증

레슨과 문제는 모두 AI로 만든다. 한 사람이 다 읽어 확인할 수 없으므로, 무엇을 어떤 근거로 믿는지를 기록으로 남긴다. 이 문서는 그 틀과, 틀의 첫 단계인 검수 장부를 적는다.

## 원칙

1. **모든 콘텐츠는 주장에서 나온다.** 레슨 자료의 `says`와 `claims`가 원본이다. 결론, 포인트, 빈칸, 문제, 모범 답은 어느 주장에서 나왔는지 거슬러 올라갈 수 있어야 한다
2. **검사하는 쪽은 만든 쪽과 다른 근거에 기댄다.** 쓸 수 있는 근거는 실행 결과, 문서 원문, 정답을 모르는 다른 모델, 학습자의 기록이다. 만든 모델에게 맞는지 다시 묻는 것은 검사로 치지 않는다
3. **검수했다는 말은 장부에서 나온다.** 어떤 항목이 검증됐는지는 장부의 기록으로 계산한다. 기록에는 검사한 때의 내용 해시가 함께 남아서, 내용을 고치면 그 기록은 효력을 잃는다

## 단계

| 단계 | 하는 일 | 지금 |
|---|---|---|
| G0 설계 승인 | 사람이 `covers`, `claims`, 질문을 확인한다 | 있음 (new-lesson 스킬) |
| G1 생성 | AI가 본문과 문제를 쓴다 | 있음 |
| G2 기계 검사 | 형식, 레슨 표준, 빈칸 규칙 | 있음 (`check:questions`, Retrievo의 `checkContent`) |
| G3 근거 | 주장마다 테스트나 문서 인용이 있다 | 레슨의 `claims`만 있음. 문제마다 근거를 잇는 칸은 없음 |
| G4 독립 검수 | 다른 모델이 아래 표의 검사를 한다. 바뀐 항목만 다시 돈다 | 가리고 풀기를 JPA 과정에 한 번 돌림. 도구는 아직 저장소에 없음 |
| G5 사람 판정 | G4의 지적과 판단이 들어간 주장만 사람이 본다 | 장부의 "열린 지적" 목록 |
| G6 운영 신호 | 첫 시도 정답률, 학습자가 바로잡은 판정 | 기록은 Retrievo에 남음. 모아 보는 화면은 없음 |

## 항목과 검사

장부는 아래 항목 단위로 적는다. 항목 이름은 레슨 안에서 고유하다.

| 항목 | 이름 | 원본 | 필요한 검사 |
|---|---|---|---|
| 레슨 본문 (질문 구역) | `section:q1` | 레슨 자료의 `questions[]` (확인 문제 제외) | `claim-trace`, `learner-read` |
| 예측해 보기 | `predict` | 레슨 자료의 `predict` | `blind-solve` |
| 확인 문제 | `quiz:q1` | 레슨 자료의 본문 안 `quiz` | `blind-solve` |
| 핵심 질문 (말로 답하기) | `core:q1` | 문제 파일의 `coreQuestions[]` (`text`, `answer`, `points`) | `learner-loop`, `model-answer` |
| 빈칸 채우기 | `blanks:q1` | 문제 파일의 `coreQuestions[].blanks` | `blank-fill` |
| 판정 문제 | `question:<key>` | 문제 파일의 `questions[]` | `blind-solve`, `evidence` |
| 설명형 문제 | `question:<key>` | 문제 파일의 `questions[]` (`descriptive`) | `model-answer` |

| 검사 | 통과의 뜻 |
|---|---|
| `blind-solve` | 정답과 해설을 가린 문제를 다른 모델이 풀어 정답과 같았고, 문제의 결함을 짚지 않았다 |
| `evidence` | 정답의 근거(검증 테스트나 문서 인용)가 문제에 연결돼 있고, 근거가 정답과 맞는다 |
| `model-answer` | 모범 답을 채점기에 넣으면 모든 포인트를 통과한다 |
| `learner-loop` | 레슨 본문만 읽은 모델이 핵심 질문에 답해 모든 포인트를 통과했다 |
| `blank-fill` | 질문과 빈칸 줄만 본 모델이 채운 답이 받는 답 안에 있고, 답이 하나로 좁혀진다 |
| `claim-trace` | 본문의 단정하는 문장마다 근거가 되는 주장이 있다 |
| `learner-read` | 선수 지식만 가진 모델이 읽었을 때 설명 없이 나오는 용어가 없다 |
| `human` | 사람이 읽고 확인했다. 어느 항목에나 적을 수 있고, 필요한 검사에는 들지 않는다 |

필요한 검사가 지금 내용으로 다 통과해야 그 항목이 "검증됨"이다. 검사 이름과 항목별 필요한 검사는 `scripts/ledger.mjs`의 `CHECKS`와 `REQUIRED`가 원본이다. 바꾸면 이 표도 함께 고친다.

## 검수 장부

`ledger/<레슨 slug>.json`. 기록이 있는 레슨만 파일이 있다. 손으로 쓰지 않고 `record` 명령으로 적는다.

```json
{
  "lesson": "osiv",
  "records": [
    {"item":"question:osiv-connections-after","check":"blind-solve","hash":"a1b2c3d4e5f6","result":"flag","by":"claude-sonnet","at":"2026-12-16","note":"무엇을 짚었는지","resolution":{"how":"refuted","note":"OsivOnTest가 확인한다"}}
  ]
}
```

- `hash`: 검사한 때의 항목 내용. 문제의 `status`는 내용에 넣지 않는다. 본문과 예측이 가리키는 코드(`codes`)는 내용에 넣는다
- `result`: `pass`나 `flag`(지적). 지적에는 `note`가 있어야 한다
- `resolution`: 지적을 어떻게 닫았는지
  - `refuted`: 테스트나 문서로 지적이 틀렸음을 보였다. 그 항목은 통과로 친다
  - `accepted`: 지적이 맞지만 그대로 두기로 했다. 이유를 적는다. 통과로 친다
  - `fixed`: 내용을 고쳤다. 고친 내용은 해시가 달라지므로 다시 검사해야 통과가 된다

항목의 상태는 다섯 가지다.

| 상태 | 뜻 |
|---|---|
| 검증됨 | 필요한 검사가 지금 내용으로 다 통과했다 |
| 일부 | 필요한 검사 가운데 일부만 통과했다 |
| 열린 지적 | 지금 내용에 닫지 않은 지적이 있다. 사람이 볼 목록이다 |
| 낡음 | 기록은 있지만 검사한 뒤 내용이 바뀌었다 |
| 기록 없음 | 검사한 적이 없다 |

### 명령

`scripts`에서 돌린다.

```
npm run ledger                              # 전체 현황
node ledger.mjs status --unit JPA           # 과정 하나
node ledger.mjs status --lesson osiv        # 레슨 하나
npm run check:ledger                        # 장부가 맞게 쓰였는지 (CI의 Check ledger가 돌린다)
node ledger.mjs record --check blind-solve --by <검사한 모델> --results <파일.jsonl>
node ledger.mjs prune                       # 지운 항목의 기록을 뺀다
```

`record`의 결과 파일은 한 줄에 항목 하나다.

```
{"id":"osiv/question:osiv-connections-after","result":"pass"}
{"id":"osiv/question:osiv-x","result":"flag","note":"답이 둘이다","resolution":{"how":"refuted","note":"OsivOnTest.x"}}
```

검사를 돌린 뒤에 내용을 고쳤다면 `--rev <검사한 때의 커밋>`을 준다. 그 커밋의 내용으로 해시를 계산한다.

## 문제의 `status`와의 관계

지금은 장부가 `status`를 바꾸지 않는다. 앱은 여전히 `status: reviewed`인 문제를 보여 주고, 장부는 그 가운데 필요한 검사가 다 차지 않은 것이 몇 개인지 알려 준다.

문제 1,523개는 모두 `reviewed`지만, 대부분 2026-11-25에 만든 모델이 다시 읽고 바꾼 것이라 원칙 2의 검사를 거치지 않았다. 장부에서는 "기록 없음"으로 보인다. 검사 도구가 갖춰지면 "검증됨이어야 `reviewed`로 올릴 수 있다"를 CI의 규칙으로 바꾼다. 그 전에는 강제하지 않는다.

## 남은 일

1. 학습자 모델 고리 (`learner-loop`): 레슨 본문, 핵심 질문, 포인트를 한 번에 검사한다
2. 가리고 풀기 도구를 저장소에 넣고 확인 문제와 예측까지 넓힌다. 문제마다 근거를 잇는 칸을 만든다 (`evidence`)
3. 빈칸 채워 보기 (`blank-fill`), 모범 답의 포인트 통과 (`model-answer`)
4. 본문 문장의 주장 추적 (`claim-trace`), 선수 지식만으로 읽기 (`learner-read`)
5. 결함을 일부러 심어 검사가 몇 개를 잡는지 재기 (검출률, 오탐률)
6. 장부로 `reviewed`를 강제하기
