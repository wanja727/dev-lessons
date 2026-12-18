import assert from "node:assert/strict";
import { test } from "node:test";
import { stringify } from "yaml";
import { findUnsynced } from "./check-blanks-sync.mjs";

const file = (...coreQuestions) => stringify({ coreQuestions });
const q = (over = {}) => ({ key: "q1", text: "질문", points: ["커밋하면 보여요"], blanks: ["{커밋}하면 보여요"], ...over });

test("포인트만 고치면 알린다", () => {
  const [hit, ...rest] = findUnsynced(file(q()), file(q({ points: ["롤백하면 사라져요"] })));
  assert.equal(rest.length, 0);
  assert.equal(hit.key, "q1");
  assert.deepEqual(hit.removed, ["커밋하면 보여요"]);
  assert.deepEqual(hit.added, ["롤백하면 사라져요"]);
});

test("포인트를 빼기만 해도 알린다", () => {
  const before = file(q({ points: ["하나", "둘"] }));
  assert.deepEqual(findUnsynced(before, file(q({ points: ["하나"] })))[0].removed, ["둘"]);
});

test("빈칸 문장도 함께 고쳤으면 알리지 않는다", () => {
  assert.deepEqual(findUnsynced(file(q()), file(q({ points: ["새 글"], blanks: ["새 {글}"] }))), []);
});

test("빈칸 문장만 고쳤거나 질문 글만 고쳤으면 알리지 않는다", () => {
  assert.deepEqual(findUnsynced(file(q()), file(q({ blanks: ["새 {글}"] }))), []);
  assert.deepEqual(findUnsynced(file(q()), file(q({ text: "새 질문" }))), []);
});

test("띄어쓰기와 줄바꿈만 바뀌었으면 알리지 않는다", () => {
  assert.deepEqual(findUnsynced(file(q()), file(q({ points: ["커밋하면\n  보여요 "] }))), []);
});

test("새로 생긴 질문과 빈칸 문장이 없는 질문은 넘어간다", () => {
  assert.deepEqual(findUnsynced(file(q()), file(q(), q({ key: "q2" }))), []);
  assert.deepEqual(findUnsynced(file(q({ blanks: undefined })), file(q({ points: ["새 글"], blanks: undefined }))), []);
});
