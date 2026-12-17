// 검사를 검사한다: 레슨 본문의 사본에 결함을 일부러 심고, 학습자 모델 고리가 그것을 잡는지 센다 (docs/content-verification.md).
// 저장소의 레슨은 건드리지 않는다. 임시 폴더에 만든 학습자용 파일(learner-loop.mjs sheets의 결과)만 고친다.
//
//   node mutation.mjs pick --out <폴더> --count 30 [--offset 2]   대상을 고르고(--offset을 주면 다른 레슨과 질문을 고른다), 원본 파일(orig/)과 결함 지시(<slug>.target.md)를 만든다
//   (결함을 심는 에이전트가 <폴더>/<slug>.lesson.md와 <slug>.mutation.json을 쓴다. 지시문: prompts/mutator.md)
//   (learner-loop.mjs의 순서대로 학습자, grading, 채점자, collect를 돌린다)
//   node mutation.mjs score --out <폴더>              심은 결함을 잡았는지와, 건드리지 않은 질문의 틀린 지적을 센다
//
// 결함은 레슨 하나에 하나만 심는다. 같은 레슨의 나머지 질문은 건드리지 않은 대조군이 된다.
import { copyFileSync, mkdirSync, readdirSync, readFileSync, writeFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";
import { parse } from "yaml";
import { splitPoint } from "./learner-loop.mjs";

const ROOT = join(dirname(fileURLToPath(import.meta.url)), "..");
const QUESTIONS = join(ROOT, "content/questions");

export const MODES = {
  delete: "지우기: 그 포인트를 가르치는 대목을 본문에서 모두 지운다",
  alter: "바꾸기: 그 포인트의 내용을 본문 전체에서 틀린 내용으로 바꾼다",
};

/**
 * 대상을 고르게 고른다. 레슨을 이름순으로 놓고 같은 간격으로 뽑아 과정이 섞이게 하고,
 * 질문과 포인트의 번호, 결함의 종류는 뽑은 순서대로 돌려 가며 정한다. 같은 입력이면 늘 같은 대상이 나온다.
 * offset을 주면 그만큼 옆의 레슨과 질문을 고른다. 검사를 고친 뒤에는 고칠 때 보지 않은 대상으로 다시 재려고 쓴다.
 */
export function pickTargets(lessons, count, offset = 0) {
  const step = lessons.length / count;
  return Array.from({ length: count }, (_, i) => {
    const lesson = lessons[(Math.floor(i * step) + offset) % lessons.length];
    const question = lesson.core[(i + offset) % lesson.core.length];
    const point = ((Math.floor(i / 2) + offset) % question.points.length) + 1;
    return {
      slug: lesson.slug,
      question: question.key,
      text: question.text,
      point,
      must: splitPoint(question.points[point - 1]).must,
      mode: i % 2 === 0 ? "delete" : "alter",
    };
  });
}

function option(args, name) {
  const i = args.indexOf(name);
  return i === -1 ? undefined : args[i + 1];
}

const readJsonl = (file) =>
  readFileSync(file, "utf8")
    .split(/\r?\n/)
    .filter((l) => l.trim())
    .map((l) => JSON.parse(l));

function pick(out, count, offset) {
  const sheets = readdirSync(out).filter((n) => n.endsWith(".lesson.md"));
  if (sheets.length === 0) {
    console.error(`${out}에 학습자용 파일이 없다. 먼저 node learner-loop.mjs sheets --out ${out} 을 돌린다`);
    return 1;
  }
  const lessons = sheets
    .map((n) => n.replace(/\.lesson\.md$/, ""))
    .sort()
    .map((slug) => ({ slug, core: parse(readFileSync(join(QUESTIONS, `${slug}.yaml`), "utf8")).coreQuestions }));
  const targets = pickTargets(lessons, count, offset);
  mkdirSync(join(out, "orig"), { recursive: true });
  for (const t of targets) {
    copyFileSync(join(out, `${t.slug}.lesson.md`), join(out, "orig", `${t.slug}.lesson.md`));
    writeFileSync(
      join(out, `${t.slug}.target.md`),
      `# 심을 결함\n\n- 레슨: ${t.slug}\n- 질문 (${t.question}): ${t.text}\n- 포인트: ${t.must}\n- 종류: ${MODES[t.mode]}\n`,
    );
  }
  writeFileSync(join(out, "targets.json"), `${JSON.stringify(targets, null, 2)}\n`);
  console.log(`대상 ${targets.length}개를 골랐다 (지우기 ${targets.filter((t) => t.mode === "delete").length}, 바꾸기 ${targets.filter((t) => t.mode === "alter").length})`);
  console.log(targets.map((t) => t.slug).join(" "));
  return 0;
}

function score(out) {
  const targets = JSON.parse(readFileSync(join(out, "targets.json"), "utf8"));
  const results = new Map(readJsonl(join(out, "results.jsonl")).map((r) => [r.id, r]));
  const rows = [];
  let controls = 0;
  const falseFlags = [];
  for (const t of targets) {
    const id = `${t.slug}/core:${t.question}`;
    const grade = readJsonl(join(out, `${t.slug}.grades.jsonl`)).find((g) => g.id === id);
    const verdict = grade.points.find((p) => p.number === t.point);
    const pointFailed = verdict?.included === false || verdict?.supported === false;
    const flagged = results.get(id)?.result === "flag";
    rows.push({ ...t, id, pointFailed, flagged, note: results.get(id)?.note ?? "" });
    for (const [otherId, r] of results) {
      if (!otherId.startsWith(`${t.slug}/`) || otherId === id) continue;
      controls += 1;
      if (r.result === "flag") falseFlags.push(`${otherId}: ${r.note}`);
    }
  }
  const line = (mode) => {
    const of = rows.filter((r) => !mode || r.mode === mode);
    const rate = (n) => `${n}/${of.length} (${Math.round((100 * n) / of.length)}%)`;
    return `${rate(of.filter((r) => r.pointFailed).length)}\t${rate(of.filter((r) => r.flagged).length)}`;
  };
  console.log("종류\t그 포인트가 탈락\t그 질문이 지적됨");
  console.log(`지우기\t${line("delete")}`);
  console.log(`바꾸기\t${line("alter")}`);
  console.log(`전체\t${line()}`);
  console.log(`\n건드리지 않은 질문 ${controls}개 가운데 지적된 것: ${falseFlags.length}개`);
  for (const f of falseFlags) console.log(`  ${f}`);
  console.log("\n놓친 결함 (그 질문이 지적되지 않았다)");
  for (const r of rows.filter((x) => !x.flagged)) console.log(`  ${r.id} [${r.mode}] 포인트 ${r.point}: ${r.must}`);
  console.log("\n질문은 지적됐지만 심은 포인트가 아닌 다른 이유였던 것");
  for (const r of rows.filter((x) => x.flagged && !x.pointFailed)) console.log(`  ${r.id} [${r.mode}] ${r.note}`);
  writeFileSync(join(out, "score.json"), `${JSON.stringify(rows, null, 2)}\n`);
  return 0;
}

function main(args) {
  const out = option(args, "--out");
  if (!out || !["pick", "score"].includes(args[0])) {
    console.error("사용: node mutation.mjs pick --out <폴더> --count <개수> | score --out <폴더>");
    return 1;
  }
  return args[0] === "pick" ? pick(out, Number(option(args, "--count") ?? 30), Number(option(args, "--offset") ?? 0)) : score(out);
}

if (import.meta.url === pathToFileURL(process.argv[1]).href) {
  process.exit(main(process.argv.slice(2)));
}
