// 학습자 모델 고리: 레슨 본문만 읽은 모델이 핵심 질문에 답하고, 다른 모델이 그 답을 포인트로 채점한다.
// 떨어진 포인트는 본문이 그 내용을 가르치지 않았거나, 포인트가 본문에 없는 것을 요구한다는 신호다 (docs/content-verification.md).
// 이 스크립트는 모델을 부르지 않는다. 모델에게 줄 종이를 만들고, 모델이 낸 답을 모은다. 돌리는 순서는 .claude/skills/learner-loop.
//
//   node learner-loop.mjs sheets --out <폴더> [--lesson <slug>] [--unit <과정>]   <slug>.lesson.md (본문과 질문)
//   node learner-loop.mjs grading --out <폴더>     <slug>.answers.jsonl을 읽어 <slug>.grading.md (질문, 포인트, 답)
//   node learner-loop.mjs collect --out <폴더>     <slug>.grades.jsonl을 읽어 results.jsonl (ledger.mjs record에 넘긴다)
//
// 학습자에게 주지 않는 것: 결론 상자(conclusion), 모범 답(recall, 문제 파일의 answer), 포인트, 설계 때의 칸(says, asks, covers, claims), 면접 질문의 모범 답.
import { existsSync, mkdirSync, readdirSync, readFileSync, writeFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";
import { parse, stringify } from "yaml";

const ROOT = join(dirname(fileURLToPath(import.meta.url)), "..");
const QUESTIONS = join(ROOT, "content/questions");
const PAGES = join(ROOT, "site/src/content/lesson-pages");
const CI_BASE = "https://wanja727.github.io/dev-lessons/ci";

/* ---------- 레슨 자료를 글로 옮기기 ---------- */

const text = (v) => (typeof v === "string" ? v : stringify(v).trimEnd());
/** 코드의 강조 표시와 줄 바꿈 표시를 뺀다 */
const plainCode = (code) => String(code).replace(/\[\[|\]\]/g, "").replace(/[⤷⤶]/g, "");
const fenced = (code) => `\`\`\`\n${plainCode(code).trimEnd()}\n\`\`\``;

/**
 * 본문 블록을 학습자가 화면에서 보는 순서대로 글로 옮긴다.
 * @param ctx {{codes: object, figures: object, ci: object|null}} ci는 검증 테스트가 남긴 실제 출력
 */
export function renderBlocks(blocks, ctx) {
  const out = [];
  for (const b of blocks ?? []) {
    if (b == null) continue;
    if (typeof b === "string") out.push(b);
    else if ("p" in b) out.push(text(b.p).replace(/\s*\{\{predict-result\}\}/g, ""));
    else if ("muted" in b) out.push(text(b.muted));
    else if ("h3" in b) out.push(`### ${text(b.h3)}`);
    else if ("ol" in b) out.push(b.ol.map((item, i) => `${i + 1}. ${text(item)}`).join("\n"));
    else if ("ul" in b) out.push(b.ul.map((item) => `- ${text(item)}`).join("\n"));
    else if ("code" in b) {
      out.push(fenced(ctx.codes[b.code] ?? b.code));
      if (b.notes) out.push(b.notes.map((n) => `- \`${n.mark}\`: ${n.text}`).join("\n"));
    } else if ("prewrap" in b) out.push(fenced(text(b.prewrap)));
    else if ("table" in b) {
      const row = (cells) => `| ${cells.map(text).join(" | ")} |`;
      out.push([row(b.table.head ?? []), ...(b.table.rows ?? []).map(row)].join("\n"));
    } else if ("callout" in b) out.push(`> ${text(b.callout).replace(/\n/g, "\n> ")}`);
    else if ("more" in b) out.push(`#### 더 알아보기: ${b.more.summary}\n\n${renderBlocks(b.more.body, ctx)}`);
    else if ("ci" in b) {
      if (b.ci.code) out.push(fenced(ctx.codes[b.ci.code] ?? b.ci.code));
      const output = ctx.ci?.[b.ci.key];
      out.push(output ? `실제로 돌린 출력:\n${fenced(output)}` : "(실제로 돌린 출력이 여기 나온다. 이 종이에는 넣지 못했다)");
    } else if ("quiz" in b) {
      const q = b.quiz;
      const options = q.options.map((o, i) => `${i + 1}. ${o}`).join("\n");
      out.push(`확인 문제: ${q.q}\n${options}\n정답: ${q.answer}. ${q.explain ?? ""}`);
    } else if ("next" in b) out.push(`다음 질문: ${text(b.next)}`);
    else if ("widget" in b) out.push(`눌러 보는 화면 (자료를 그대로 옮김):\n${fenced(stringify(b.widget))}`);
    else if ("figure" in b) out.push(`그림 (자료를 그대로 옮김):\n${fenced(stringify(ctx.figures[b.figure] ?? b.figure))}`);
    else out.push(fenced(stringify(b)));
  }
  return out.join("\n\n");
}

/**
 * 레슨 하나를 학습자가 읽는 글로 옮긴다. 모범 답과 설계 칸은 넣지 않는다.
 * 질문마다 맨 위에 있는 결론 상자도 넣지 않는다. 결론은 답을 그대로 적은 문장이라, 주면 본문을 읽지 않고 베껴 쓸 수 있다.
 * 보려는 것은 본문의 설명만으로 그 답에 이를 수 있는가다.
 */
export function renderLesson(page, ci = null) {
  const ctx = { codes: page.codes ?? {}, figures: page.figures ?? {}, ci };
  const out = [`# ${page.title}`];
  if (page.assume) out.push(`알고 있다고 보는 것: ${page.assume}`);
  for (const paragraph of page.intro ?? []) out.push(text(paragraph));
  const predict = page.predict;
  if (predict) {
    out.push(`## 먼저 예측해 보기: ${predict.title ?? ""}`, text(predict.text ?? ""));
    if (predict.code && ctx.codes[predict.code]) out.push(fenced(ctx.codes[predict.code]));
    if (predict.options) {
      const answer = predict.options.find((o) => o.value === predict.answer);
      out.push(predict.options.map((o) => `- ${o.label}`).join("\n"));
      out.push(`정답: ${answer?.label ?? predict.answer}. ${predict.explain ?? ""}`);
    }
  }
  (page.questions ?? []).forEach((section, i) => {
    out.push(`## 질문 ${i + 1}. ${section.title}`);
    out.push(renderBlocks(section.body, ctx));
  });
  if (page.practice?.body) {
    out.push(`## ${page.practice.title ?? "스프링에서는 이렇게 써요"}`, renderBlocks(page.practice.body, ctx));
  }
  return out.filter(Boolean).join("\n\n");
}

/* ---------- 채점 종이 ---------- */

const TRAILING = /^(.*\S)\s*\(([^()]*)\)$/s;

/** 포인트 끝의 괄호를 꼭 말할 내용에서 뗀다. Retrievo의 GradingPrompt.split과 같은 규칙이다. 바꾸면 함께 고친다 */
export function splitPoint(point) {
  let must = point.trim();
  const optional = [];
  const condition = [];
  for (;;) {
    const m = TRAILING.exec(must);
    if (!m || !m[2].trim()) break;
    (m[2].trim().endsWith("말하면 돼요") ? condition : optional).unshift(m[2].trim());
    must = m[1].trim();
  }
  return { must, optional, condition };
}

const squash = (s) => String(s).replace(/[`*\s]/g, "");

/** 학습자가 댄 인용이 종이에 실제로 있는지 본다. 띄어쓰기와 굵게, 코드 표시는 무시한다 */
export function missingQuotes(quotes, sheet) {
  const haystack = squash(sheet);
  return (quotes ?? []).filter((q) => squash(q).length > 0 && !haystack.includes(squash(q)));
}

function readJsonl(file) {
  return readFileSync(file, "utf8")
    .split(/\r?\n/)
    .filter((l) => l.trim())
    .map((l) => JSON.parse(l));
}

const readYaml = (dir, slug) => parse(readFileSync(join(dir, `${slug}.yaml`), "utf8"));

/* ---------- 명령 ---------- */

function option(args, name) {
  const i = args.indexOf(name);
  return i === -1 ? undefined : args[i + 1];
}

async function fetchCi(slug) {
  try {
    const response = await fetch(`${CI_BASE}/${slug}.json`);
    return response.ok ? (await response.json()).outputs ?? null : null;
  } catch {
    return null;
  }
}

async function sheets(args, out) {
  const lesson = option(args, "--lesson");
  const unit = option(args, "--unit");
  const slugs = readdirSync(PAGES)
    .filter((n) => n.endsWith(".yaml"))
    .map((n) => n.replace(/\.yaml$/, ""))
    .filter((slug) => !lesson || slug === lesson);
  let count = 0;
  for (const slug of slugs) {
    const page = readYaml(PAGES, slug);
    if (unit && page.unit !== unit) continue;
    if (!existsSync(join(QUESTIONS, `${slug}.yaml`))) continue;
    const core = readYaml(QUESTIONS, slug).coreQuestions ?? [];
    const ci = await fetchCi(slug);
    const questions = core.map((q) => `- ${q.key}: ${q.text}`).join("\n");
    writeFileSync(
      join(out, `${slug}.lesson.md`),
      `${renderLesson(page, ci)}\n\n---\n\n# 답할 질문\n\n${questions}\n`,
    );
    count += 1;
    if (!ci) console.log(`${slug}: 실제 출력을 가져오지 못해 빼고 만들었다`);
  }
  console.log(`학습자 종이 ${count}개를 ${out}에 만들었다`);
  return 0;
}

function answerFiles(out, suffix) {
  return readdirSync(out)
    .filter((n) => n.endsWith(suffix))
    .map((n) => n.slice(0, -suffix.length));
}

function grading(out) {
  let count = 0;
  for (const slug of answerFiles(out, ".answers.jsonl")) {
    const core = readYaml(QUESTIONS, slug).coreQuestions ?? [];
    const answers = new Map(readJsonl(join(out, `${slug}.answers.jsonl`)).map((a) => [a.id, a]));
    const sheet = readFileSync(join(out, `${slug}.lesson.md`), "utf8");
    const parts = [];
    for (const q of core) {
      const answer = answers.get(q.key);
      if (!answer) {
        console.error(`${slug}: ${q.key}의 답이 없다`);
        return 1;
      }
      const points = q.points
        .map((p, i) => {
          const { must, optional, condition } = splitPoint(p);
          const lines = [`<point number="${i + 1}">`, `<must>${must}</must>`];
          for (const c of condition) lines.push(`<condition>${c}</condition>`);
          for (const o of optional) lines.push(`<optional>${o}</optional>`);
          return [...lines, "</point>"].join("\n");
        })
        .join("\n");
      // 인용은 글에 실제로 있는 것만 넘긴다. 채점자는 답과 따로, 인용에 그 포인트가 있는지도 판정한다
      const invented = new Set(missingQuotes(answer.quotes, sheet));
      const quotes = (answer.quotes ?? [])
        .filter((quote) => !invented.has(quote))
        .map((quote) => `<quote>${quote}</quote>`)
        .join("\n");
      parts.push(
        `## ${slug}/core:${q.key}\n\n<question>${q.text}</question>\n<points>\n${points}\n</points>\n<answer>\n${answer.answer}\n</answer>\n<quotes>\n${quotes}\n</quotes>`,
      );
    }
    writeFileSync(join(out, `${slug}.grading.md`), `${parts.join("\n\n")}\n`);
    count += 1;
  }
  console.log(`채점 종이 ${count}개를 만들었다`);
  return 0;
}

function collect(out) {
  const results = [];
  let passed = 0;
  for (const slug of answerFiles(out, ".grades.jsonl")) {
    const core = readYaml(QUESTIONS, slug).coreQuestions ?? [];
    const sheet = readFileSync(join(out, `${slug}.lesson.md`), "utf8");
    const answers = new Map(readJsonl(join(out, `${slug}.answers.jsonl`)).map((a) => [a.id, a]));
    const grades = new Map(readJsonl(join(out, `${slug}.grades.jsonl`)).map((g) => [g.id, g]));
    for (const q of core) {
      const id = `${slug}/core:${q.key}`;
      const answer = answers.get(q.key);
      const grade = grades.get(id);
      if (!answer || !grade || grade.points?.length !== q.points.length) {
        console.error(`${id}: 답이나 채점이 없거나 포인트 수가 맞지 않는다`);
        return 1;
      }
      const notes = [];
      for (const p of grade.points) {
        const must = splitPoint(q.points[p.number - 1]).must;
        if (!p.included) notes.push(`포인트 ${p.number} 탈락 ("${must}"): ${p.comment}`);
        // 답에는 있는데 인용한 본문에는 없으면, 학습자가 원래 아는 지식으로 채운 것일 수 있다
        else if (p.supported === false) notes.push(`포인트 ${p.number}는 답에 있지만 인용한 본문에 근거가 없다 ("${must}"): ${p.comment}`);
      }
      const invented = missingQuotes(answer.quotes, sheet);
      if (invented.length > 0) notes.push(`본문에 없는 인용: ${invented.map((s) => `"${s}"`).join(", ")}`);
      // 학습자가 막힌 곳은 포인트를 다 채웠으면 지적으로 치지 않고 참고로 남긴다. 본문을 읽는 검사(learner-read)가 볼 거리다
      const remark = answer.missing ? `학습자가 막힌 곳: ${answer.missing}` : "";
      if (notes.length === 0) {
        passed += 1;
        results.push(remark ? { id, result: "pass", note: remark } : { id, result: "pass" });
      } else {
        if (remark) notes.push(remark);
        results.push({ id, result: "flag", note: notes.join(" / ") });
      }
    }
  }
  writeFileSync(join(out, "results.jsonl"), `${results.map((r) => JSON.stringify(r)).join("\n")}\n`);
  console.log(`핵심 질문 ${results.length}개: 통과 ${passed}, 지적 ${results.length - passed}`);
  for (const r of results.filter((x) => x.result === "flag")) console.log(`\n지적 ${r.id}\n  ${r.note}`);
  for (const r of results.filter((x) => x.result === "pass" && x.note)) console.log(`\n참고 ${r.id}\n  ${r.note}`);
  return 0;
}

async function main(args) {
  const command = args[0];
  const out = option(args, "--out");
  if (!out || !["sheets", "grading", "collect"].includes(command)) {
    console.error("사용: node learner-loop.mjs sheets|grading|collect --out <폴더> [--lesson <slug>] [--unit <과정>]");
    return 1;
  }
  mkdirSync(out, { recursive: true });
  if (command === "sheets") return sheets(args, out);
  if (command === "grading") return grading(out);
  return collect(out);
}

if (import.meta.url === pathToFileURL(process.argv[1]).href) {
  process.exit(await main(process.argv.slice(2)));
}
