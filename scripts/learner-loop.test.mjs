import assert from "node:assert/strict";
import { test } from "node:test";
import { missingQuotes, renderLesson, splitPoint } from "./learner-loop.mjs";

const page = {
  title: "연관관계 매핑",
  codes: { run: "team.[[getMembers]]().add(kim);" },
  predict: { title: "무엇이 저장될까요?", text: "골라 보세요", code: "run", options: [{ value: "null", label: "null" }], answer: "null", explain: "주인이 아니에요." },
  questions: [
    {
      id: "q1",
      title: "DB에 반영되는 쪽은 어디인가요?",
      conclusion: { lead: "결론 상자의 문장" },
      says: ["설계 때 적은 문장"],
      recall: "보지 않고 답하기의 모범 답",
      body: [
        { p: "외래 키를 가진 쪽이 **주인**이에요. {{predict-result}}" },
        { ci: { key: "out", code: "run" } },
        { quiz: { q: "어느 쪽일까요?", options: ["Member", "Team"], answer: 1, explain: "다 쪽이에요." } },
      ],
    },
  ],
  practice: { body: [{ ul: ["편의 메서드를 써요"] }] },
  interview: { question: "면접 질문", model: [{ label: "정의", text: "면접 모범 답" }] },
};

test("학습자용 파일에는 본문만 들어가고 결론, 모범 답, 설계 칸은 빠진다", () => {
  const sheet = renderLesson(page, { out: "team_id = null" });
  for (const shown of ["외래 키를 가진 쪽이 **주인**이에요.", "team.getMembers().add(kim);", "team_id = null", "정답: 1. 다 쪽이에요.", "편의 메서드를 써요", "정답: null. 주인이 아니에요."]) {
    assert.ok(sheet.includes(shown), shown);
  }
  for (const hidden of ["결론 상자의 문장", "설계 때 적은 문장", "보지 않고 답하기의 모범 답", "면접 모범 답", "predict-result", "[["]) {
    assert.ok(!sheet.includes(hidden), hidden);
  }
});

test("실제 출력을 못 가져오면 그 자리를 알린다", () => {
  assert.ok(renderLesson(page, null).includes("이 파일에는 넣지 못했다"));
});

test("포인트 끝의 괄호를 덧붙임과 조건으로 뗀다", () => {
  assert.deepEqual(splitPoint("객체의 참조는 한쪽으로만 가요 (양쪽으로 가려면 필드가 둘 필요해요)"), {
    must: "객체의 참조는 한쪽으로만 가요",
    optional: ["양쪽으로 가려면 필드가 둘 필요해요"],
    condition: [],
  });
  assert.deepEqual(splitPoint("IDENTITY, SEQUENCE가 있어요 (예시) (하나 이상 말하면 돼요)"), {
    must: "IDENTITY, SEQUENCE가 있어요",
    optional: ["예시"],
    condition: ["하나 이상 말하면 돼요"],
  });
  assert.equal(splitPoint("가운데 (괄호)는 그대로 둬요").must, "가운데 (괄호)는 그대로 둬요");
});

test("학습자용 파일에 없는 인용을 찾는다. 띄어쓰기와 굵게, 코드 표시는 무시한다", () => {
  const sheet = "외래 키를 가진 쪽이 **주인**이에요.\n`mappedBy`는 거울이에요.";
  assert.deepEqual(missingQuotes(["외래 키를 가진 쪽이 주인이에요.", "mappedBy는  거울이에요."], sheet), []);
  assert.deepEqual(missingQuotes(["주인은 일 쪽이에요."], sheet), ["주인은 일 쪽이에요."]);
});

test("결함을 심을 대상은 종류가 반반이고 같은 입력이면 같다", async () => {
  const { pickTargets } = await import("./mutation.mjs");
  const lessons = Array.from({ length: 10 }, (_, i) => ({
    slug: `l${i}`,
    core: [{ key: "q1", text: "?", points: ["가 (없어도 돼요)", "나"] }, { key: "q2", text: "?", points: ["다"] }],
  }));
  const targets = pickTargets(lessons, 4);
  assert.deepEqual(targets, pickTargets(lessons, 4));
  assert.equal(new Set(targets.map((t) => t.slug)).size, 4);
  assert.equal(targets.filter((t) => t.mode === "delete").length, 2);
  for (const t of targets) assert.ok(t.must.length > 0);
});
