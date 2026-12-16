import assert from "node:assert/strict";
import { test } from "node:test";
import { checkState, hashOf, itemState, itemsOf, validateLedger } from "./ledger.mjs";

const questionFile = {
  coreQuestions: [{ key: "q1", text: "질문", answer: "답", points: ["포인트"], blanks: ["{빈칸}"] }],
  questions: [
    { key: "a", type: "multiple_choice", status: "reviewed", body: "문제", choices: ["1", "2"], answer: "1" },
    { key: "d", type: "descriptive", status: "draft", body: "설명해 보세요" },
  ],
};
const page = {
  codes: { run: "select 1" },
  predict: { title: "예측", code: "run", answer: "x" },
  questions: [{ id: "q1", title: "질문", body: [{ p: "본문" }, { code: "run" }, { quiz: { q: "확인", options: ["가", "나"], answer: 1 } }] }],
};
const item = (items, id) => items.find((i) => i.id === id);
const record = (it, check, extra = {}) => ({ item: it.id, check, hash: it.hash, result: "pass", by: "모델", at: "2026-12-16", ...extra });

test("레슨의 항목을 종류별로 뽑는다", () => {
  const items = itemsOf(questionFile, page);
  assert.deepEqual(
    items.map((i) => `${i.id}=${i.kind}`),
    ["predict=predict", "section:q1=section", "quiz:q1=quiz", "core:q1=core", "blanks:q1=blanks", "question:a=question", "question:d=descriptive"],
  );
});

test("해시는 키 순서와 상관없고, 상태만 바꿔서는 달라지지 않는다", () => {
  assert.equal(hashOf({ a: 1, b: [1, 2] }), hashOf({ b: [1, 2], a: 1 }));
  const before = item(itemsOf(questionFile, page), "question:a").hash;
  const changed = structuredClone(questionFile);
  changed.questions[0].status = "hidden";
  assert.equal(item(itemsOf(changed, page), "question:a").hash, before);
  changed.questions[0].answer = "2";
  assert.notEqual(item(itemsOf(changed, page), "question:a").hash, before);
});

test("본문이 가리키는 코드를 고치면 그 구역과 예측의 해시가 달라지고, 확인 문제는 그대로다", () => {
  const before = itemsOf(questionFile, page);
  const after = itemsOf(questionFile, { ...page, codes: { run: "select 2" } });
  assert.notEqual(item(after, "section:q1").hash, item(before, "section:q1").hash);
  assert.notEqual(item(after, "predict").hash, item(before, "predict").hash);
  assert.equal(item(after, "quiz:q1").hash, item(before, "quiz:q1").hash);
});

test("검사한 뒤 내용이 바뀌면 낡은 기록이 된다", () => {
  const q = item(itemsOf(questionFile, page), "question:a");
  assert.equal(checkState(q, "blind-solve", []), "none");
  assert.equal(checkState(q, "blind-solve", [record(q, "blind-solve")]), "ok");
  assert.equal(checkState(q, "blind-solve", [record(q, "blind-solve", { hash: "000000000000" })]), "stale");
});

test("지적은 반박하거나 받아들여야 닫힌다. 고쳤다는 기록은 닫지 않는다", () => {
  const q = item(itemsOf(questionFile, page), "question:a");
  const flag = (resolution) => [record(q, "blind-solve", { result: "flag", note: "답이 둘", resolution })];
  assert.equal(checkState(q, "blind-solve", flag(undefined)), "open");
  assert.equal(checkState(q, "blind-solve", flag({ how: "refuted", note: "테스트가 반박" })), "ok");
  assert.equal(checkState(q, "blind-solve", flag({ how: "fixed", note: "고침" })), "open");
});

test("필요한 검사가 다 차야 검증됨이다", () => {
  const q = item(itemsOf(questionFile, page), "question:a");
  assert.equal(itemState(q, []), "none");
  assert.equal(itemState(q, [record(q, "blind-solve")]), "partial");
  assert.equal(itemState(q, [record(q, "blind-solve"), record(q, "evidence")]), "verified");
  assert.equal(itemState(q, [record(q, "blind-solve"), record(q, "evidence", { result: "flag", note: "근거와 다름" })]), "open");
});

test("장부의 잘못 쓴 기록을 잡는다", () => {
  const items = itemsOf(questionFile, page);
  const q = item(items, "question:a");
  assert.deepEqual(validateLedger("x", { lesson: "x", records: [record(q, "blind-solve")] }, items), []);
  const errors = validateLedger(
    "x",
    {
      lesson: "y",
      records: [
        record(q, "learner-loop"),
        record({ id: "question:없음", hash: q.hash }, "blind-solve"),
        record(q, "blind-solve", { result: "flag" }),
        record(q, "blind-solve", { at: "어제" }),
      ],
    },
    items,
  );
  assert.equal(errors.length, 5);
});
