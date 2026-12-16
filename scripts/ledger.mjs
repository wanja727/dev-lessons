// 검수 장부: 콘텐츠 항목마다 어떤 검사를 언제, 누가, 어떤 내용에 대해 통과했는지 적은 기록 (docs/content-verification.md).
//
//   node ledger.mjs status [--lesson <slug>] [--unit <과정 이름>] [--md]   지금 콘텐츠와 장부를 맞춰 본 현황
//   node ledger.mjs check                                                  장부가 깨지지 않았는지 (CI)
//   node ledger.mjs record --check <검사> --by <검사한 쪽> --results <파일.jsonl> [--at <날짜>] [--rev <커밋>]
//   node ledger.mjs prune                                                  지운 항목의 기록을 장부에서 뺀다
//
// 기록에는 검사한 때의 내용 해시를 함께 적는다. 내용을 고치면 해시가 달라져 그 기록은 "낡음"이 되고, 다시 검사해야 한다.
// record의 결과 파일은 한 줄에 하나: {"id":"<slug>/<항목>","result":"pass|flag","note":"","resolution":{"how":"refuted|accepted|fixed","note":""}}
// --rev를 주면 그 커밋의 내용으로 해시를 계산한다. 검사를 돌린 뒤에 내용을 고쳤을 때 쓴다.
import { execFileSync } from "node:child_process";
import { createHash } from "node:crypto";
import { existsSync, mkdirSync, readdirSync, readFileSync, writeFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";
import { parse } from "yaml";

const ROOT = join(dirname(fileURLToPath(import.meta.url)), "..");
const QUESTIONS = "content/questions";
const PAGES = "site/src/content/lesson-pages";
const LEDGER = "ledger";

const JUDGMENT_TYPES = new Set(["multiple_choice", "ox", "code_predict", "line_pick"]);

/** 검사의 종류. 장부에는 여기 있는 이름만 적을 수 있다 */
export const CHECKS = {
  "blind-solve": "정답을 가린 문제를 다른 모델이 풀어 정답과 같았고, 문제의 결함을 짚지 않았다",
  evidence: "정답의 근거(검증 테스트나 문서 인용)가 문제에 연결돼 있고, 근거가 정답과 맞는다",
  "model-answer": "모범 답을 채점기에 넣으면 모든 포인트를 통과한다",
  "learner-loop": "레슨 본문만 읽은 모델이 핵심 질문에 답해 모든 포인트를 통과했다",
  "blank-fill": "질문과 빈칸 줄만 본 모델이 채운 답이 받는 답 안에 있고, 답이 하나로 좁혀진다",
  "claim-trace": "본문의 단정하는 문장마다 근거가 되는 주장(says, claims)이 있다",
  "learner-read": "선수 지식만 가진 모델이 읽었을 때 설명 없이 나오는 용어가 없다",
  human: "사람이 읽고 확인했다",
};

/** 항목의 종류마다 다 차야 "검증됨"이 되는 검사 */
export const REQUIRED = {
  question: ["blind-solve", "evidence"],
  descriptive: ["model-answer"],
  quiz: ["blind-solve"],
  predict: ["blind-solve"],
  core: ["learner-loop", "model-answer"],
  blanks: ["blank-fill"],
  section: ["claim-trace", "learner-read"],
};

export const KIND_NAMES = {
  section: "레슨 본문 (질문 구역)",
  predict: "예측해 보기",
  quiz: "확인 문제",
  core: "핵심 질문 (말로 답하기)",
  blanks: "빈칸 채우기",
  question: "판정 문제",
  descriptive: "설명형 문제",
};

const RESULTS = new Set(["pass", "flag"]);
const RESOLUTIONS = new Set(["refuted", "accepted", "fixed"]);

/** 키 순서와 상관없이 같은 내용이면 같은 글이 되게 한다 */
function canonical(value) {
  if (Array.isArray(value)) return `[${value.map(canonical).join(",")}]`;
  if (value && typeof value === "object") {
    return `{${Object.keys(value)
      .filter((k) => value[k] !== undefined)
      .sort()
      .map((k) => `${JSON.stringify(k)}:${canonical(value[k])}`)
      .join(",")}}`;
  }
  return JSON.stringify(value ?? null);
}

export function hashOf(value) {
  return createHash("sha256").update(canonical(value)).digest("hex").slice(0, 12);
}

/**
 * 레슨 하나의 검수 항목을 뽑는다.
 * @param questionFile 문제 파일(content/questions)을 읽은 값. 없으면 null
 * @param page 레슨 자료(lesson-pages)를 읽은 값. 없으면 null
 * @returns {{id: string, kind: string, status?: string, hash: string}[]}
 */
export function itemsOf(questionFile, page) {
  const items = [];
  const codes = page?.codes ?? {};
  // 본문과 예측이 가리키는 코드는 이름 대신 내용으로 바꿔, 코드를 고치면 그 항목의 해시가 달라지게 한다
  const withCode = (block) =>
    block && typeof block.code === "string" && codes[block.code] !== undefined
      ? { ...block, code: codes[block.code] }
      : block;

  if (page?.predict) {
    items.push({ id: "predict", kind: "predict", hash: hashOf(withCode(page.predict)) });
  }
  for (const section of page?.questions ?? []) {
    const body = section.body ?? [];
    const rest = body.filter((b) => !b?.quiz).map(withCode);
    items.push({ id: `section:${section.id}`, kind: "section", hash: hashOf({ ...section, body: rest }) });
    body
      .filter((b) => b?.quiz)
      .forEach((b, i) => {
        const id = i === 0 ? `quiz:${section.id}` : `quiz:${section.id}-${i + 1}`;
        items.push({ id, kind: "quiz", hash: hashOf(b.quiz) });
      });
  }
  for (const core of questionFile?.coreQuestions ?? []) {
    const { key, text, answer, points, blanks } = core;
    items.push({ id: `core:${key}`, kind: "core", hash: hashOf({ text, answer, points }) });
    if (blanks) items.push({ id: `blanks:${key}`, kind: "blanks", hash: hashOf({ text, blanks }) });
  }
  for (const question of questionFile?.questions ?? []) {
    // 상태는 내용이 아니다. draft를 reviewed로 바꿔도 검사한 내용은 그대로다
    const { status, ...content } = question;
    const kind = JUDGMENT_TYPES.has(question.type) ? "question" : "descriptive";
    items.push({ id: `question:${question.key}`, kind, status, hash: hashOf(content) });
  }
  return items;
}

/**
 * 항목 하나에서 검사 하나가 어떤 상태인지 본다.
 * ok: 지금 내용으로 통과했다 (지적이 있었지만 반박됐거나 받아들이기로 한 것도 포함)
 * open: 지금 내용에 닫지 않은 지적이 있다
 * stale: 기록은 있지만 그 뒤에 내용이 바뀌었다
 * none: 기록이 없다
 */
export function checkState(item, check, records) {
  const mine = records.filter((r) => r.item === item.id && r.check === check);
  const current = mine.filter((r) => r.hash === item.hash);
  if (current.length > 0) {
    const last = current[current.length - 1];
    if (last.result === "pass") return "ok";
    return last.resolution && last.resolution.how !== "fixed" ? "ok" : "open";
  }
  return mine.length > 0 ? "stale" : "none";
}

/** 항목의 상태: verified(필요한 검사가 다 참), open(열린 지적), partial(일부만), stale(낡은 기록뿐), none(기록 없음) */
export function itemState(item, records) {
  const states = REQUIRED[item.kind].map((c) => checkState(item, c, records));
  if (states.includes("open")) return "open";
  if (states.every((s) => s === "ok")) return "verified";
  if (states.includes("ok")) return "partial";
  if (states.includes("stale")) return "stale";
  return "none";
}

/** 장부 파일 하나가 맞게 쓰였는지 본다. items는 그 레슨의 지금 항목이다 */
export function validateLedger(slug, ledger, items) {
  const errors = [];
  if (ledger.lesson !== slug) errors.push(`lesson이 "${ledger.lesson}"이다. 파일 이름과 같게 "${slug}"로 적는다`);
  if (!Array.isArray(ledger.records)) return [...errors, "records가 배열이 아니다"];
  const byId = new Map(items.map((i) => [i.id, i]));
  ledger.records.forEach((r, i) => {
    const at = `records[${i}] (${r.item} ${r.check})`;
    const item = byId.get(r.item);
    if (!item) errors.push(`${at}: 이 레슨에 없는 항목이다. 항목을 지웠으면 node ledger.mjs prune으로 기록도 뺀다`);
    if (!CHECKS[r.check]) errors.push(`${at}: 모르는 검사다. 쓸 수 있는 이름: ${Object.keys(CHECKS).join(", ")}`);
    else if (item && r.check !== "human" && !REQUIRED[item.kind].includes(r.check)) {
      errors.push(`${at}: ${KIND_NAMES[item.kind]}에는 쓰지 않는 검사다`);
    }
    if (!/^[0-9a-f]{12}$/.test(r.hash ?? "")) errors.push(`${at}: hash가 12자리 해시가 아니다`);
    if (!RESULTS.has(r.result)) errors.push(`${at}: result는 pass나 flag다`);
    if (!r.by) errors.push(`${at}: by(검사한 쪽)가 없다`);
    if (!/^\d{4}-\d{2}-\d{2}$/.test(r.at ?? "")) errors.push(`${at}: at은 YYYY-MM-DD로 적는다`);
    if (r.result === "flag" && !r.note) errors.push(`${at}: 지적(flag)에는 무엇을 짚었는지 note로 적는다`);
    if (r.resolution) {
      if (r.result !== "flag") errors.push(`${at}: resolution은 지적(flag)에만 적는다`);
      if (!RESOLUTIONS.has(r.resolution.how)) errors.push(`${at}: resolution.how는 refuted, accepted, fixed 가운데 하나다`);
      if (!r.resolution.note) errors.push(`${at}: resolution.note에 근거를 적는다`);
    }
  });
  return errors;
}

/* ---------- 파일 읽기 ---------- */

function git(args) {
  return execFileSync("git", args, { cwd: ROOT, encoding: "utf8", maxBuffer: 64 * 1024 * 1024 });
}

/** 디렉터리의 YAML 파일을 slug별로 읽는다. rev를 주면 그 커밋의 내용을 읽는다 */
function readYamlDir(dir, rev) {
  const out = new Map();
  const names = rev
    ? git(["ls-tree", "--name-only", `${rev}:${dir}`]).split("\n")
    : readdirSync(join(ROOT, dir));
  for (const name of names.filter((n) => n.endsWith(".yaml"))) {
    const text = rev ? git(["show", `${rev}:${dir}/${name}`]) : readFileSync(join(ROOT, dir, name), "utf8");
    out.set(name.replace(/\.yaml$/, ""), parse(text));
  }
  return out;
}

/** @returns {Map<string, {unit: string, items: object[]}>} */
export function loadLessons(rev) {
  const questionFiles = readYamlDir(QUESTIONS, rev);
  const pages = readYamlDir(PAGES, rev);
  const lessons = new Map();
  for (const slug of [...new Set([...questionFiles.keys(), ...pages.keys()])].sort()) {
    const questionFile = questionFiles.get(slug) ?? null;
    const page = pages.get(slug) ?? null;
    lessons.set(slug, { unit: page?.unit ?? questionFile?.lesson?.unit ?? "", items: itemsOf(questionFile, page) });
  }
  return lessons;
}

function loadLedgers() {
  const out = new Map();
  const dir = join(ROOT, LEDGER);
  if (!existsSync(dir)) return out;
  for (const name of readdirSync(dir).filter((n) => n.endsWith(".json"))) {
    out.set(name.replace(/\.json$/, ""), JSON.parse(readFileSync(join(dir, name), "utf8")));
  }
  return out;
}

function saveLedger(slug, ledger) {
  mkdirSync(join(ROOT, LEDGER), { recursive: true });
  ledger.records.sort((a, b) => a.item.localeCompare(b.item) || a.check.localeCompare(b.check) || a.at.localeCompare(b.at));
  // 기록 하나를 한 줄로 적어, 고친 기록이 diff에서 한 줄로 보이게 한다
  const lines = ledger.records.map((r) => `    ${JSON.stringify(r)}`).join(",\n");
  writeFileSync(join(ROOT, LEDGER, `${slug}.json`), `{\n  "lesson": ${JSON.stringify(slug)},\n  "records": [\n${lines}\n  ]\n}\n`);
}

/* ---------- 명령 ---------- */

function summarize(lessons, ledgers) {
  const kinds = {};
  let reviewedWithoutEvidence = 0;
  let reviewed = 0;
  const open = [];
  const stale = [];
  for (const [slug, { items }] of lessons) {
    const records = ledgers.get(slug)?.records ?? [];
    for (const item of items) {
      const row = (kinds[item.kind] ??= { total: 0, verified: 0, partial: 0, open: 0, stale: 0, none: 0, checks: {} });
      const state = itemState(item, records);
      row.total += 1;
      row[state] += 1;
      for (const check of REQUIRED[item.kind]) {
        if (checkState(item, check, records) === "ok") row.checks[check] = (row.checks[check] ?? 0) + 1;
      }
      if (state === "open") open.push(`${slug}/${item.id}`);
      if (REQUIRED[item.kind].some((c) => checkState(item, c, records) === "stale")) stale.push(`${slug}/${item.id}`);
      if (item.status === "reviewed") {
        reviewed += 1;
        if (state !== "verified") reviewedWithoutEvidence += 1;
      }
    }
  }
  return { kinds, reviewed, reviewedWithoutEvidence, open, stale };
}

function printStatus(summary, lessonCount, markdown) {
  const order = Object.keys(KIND_NAMES).filter((k) => summary.kinds[k]);
  const rows = order.map((kind) => {
    const r = summary.kinds[kind];
    const checks = REQUIRED[kind].map((c) => `${c} ${r.checks[c] ?? 0}`).join(", ");
    return [KIND_NAMES[kind], r.total, r.verified, r.partial, r.open, r.stale, r.none, checks];
  });
  const head = ["종류", "전체", "검증됨", "일부", "열린 지적", "낡음", "기록 없음", "검사별 통과"];
  if (markdown) {
    console.log(`### 검수 장부 (레슨 ${lessonCount}개)\n`);
    console.log(`| ${head.join(" | ")} |\n|${head.map(() => "---").join("|")}|`);
    for (const row of rows) console.log(`| ${row.join(" | ")} |`);
    console.log("");
  } else {
    console.log(`검수 장부 (레슨 ${lessonCount}개)`);
    console.log(head.join("\t"));
    for (const row of rows) console.log(row.join("\t"));
  }
  console.log(`reviewed로 적힌 문제 ${summary.reviewed}개 가운데 필요한 검사가 다 차지 않은 것: ${summary.reviewedWithoutEvidence}개`);
  const list = (title, ids) => {
    if (ids.length === 0) return;
    console.log(`\n${title} (${ids.length}개)`);
    for (const id of ids) console.log(`${markdown ? "- " : "  "}${id}`);
  };
  list("열린 지적: 고치거나, 근거를 대고 닫는다", summary.open);
  list("낡은 기록: 검사한 뒤 내용이 바뀌었다. 다시 검사한다", summary.stale);
}

function option(args, name) {
  const i = args.indexOf(name);
  return i === -1 ? undefined : args[i + 1];
}

function main(args) {
  const command = args[0] ?? "status";

  if (command === "status") {
    let lessons = loadLessons();
    const lesson = option(args, "--lesson");
    const unit = option(args, "--unit");
    if (lesson) lessons = new Map([...lessons].filter(([slug]) => slug === lesson));
    if (unit) lessons = new Map([...lessons].filter(([, l]) => l.unit === unit));
    printStatus(summarize(lessons, loadLedgers()), lessons.size, args.includes("--md"));
    return 0;
  }

  if (command === "check") {
    const lessons = loadLessons();
    let count = 0;
    for (const [slug, ledger] of loadLedgers()) {
      const errors = lessons.has(slug)
        ? validateLedger(slug, ledger, lessons.get(slug).items)
        : ["이 이름의 레슨이 없다"];
      for (const e of errors) console.error(`${LEDGER}/${slug}.json: ${e}`);
      count += errors.length;
    }
    console.log(count === 0 ? "장부: 오류 0" : `장부: 오류 ${count}`);
    return count === 0 ? 0 : 1;
  }

  if (command === "record") {
    const check = option(args, "--check");
    const by = option(args, "--by");
    const file = option(args, "--results");
    const rev = option(args, "--rev");
    const at = option(args, "--at") ?? new Date().toISOString().slice(0, 10);
    if (!CHECKS[check] || !by || !file) {
      console.error("사용: node ledger.mjs record --check <검사> --by <검사한 쪽> --results <파일.jsonl> [--at <날짜>] [--rev <커밋>]");
      return 1;
    }
    const lessons = loadLessons(rev);
    const ledgers = loadLedgers();
    const touched = new Set();
    const lines = readFileSync(file, "utf8").split(/\r?\n/).filter((l) => l.trim());
    for (const line of lines) {
      const { id, result, note, resolution } = JSON.parse(line);
      const [slug, itemId] = [id.slice(0, id.indexOf("/")), id.slice(id.indexOf("/") + 1)];
      const item = lessons.get(slug)?.items.find((i) => i.id === itemId);
      if (!item) {
        console.error(`없는 항목: ${id}`);
        return 1;
      }
      const ledger = ledgers.get(slug) ?? { lesson: slug, records: [] };
      ledgers.set(slug, ledger);
      // 같은 내용을 같은 검사로 다시 돌렸으면 앞의 기록을 바꾼다
      ledger.records = ledger.records.filter((r) => !(r.item === itemId && r.check === check && r.hash === item.hash));
      const record = { item: itemId, check, hash: item.hash, result, by, at };
      if (note) record.note = note;
      if (resolution) record.resolution = resolution;
      ledger.records.push(record);
      touched.add(slug);
    }
    for (const slug of touched) saveLedger(slug, ledgers.get(slug));
    console.log(`기록 ${lines.length}개를 장부 ${touched.size}개에 적었다`);
    return main(["check"]);
  }

  if (command === "prune") {
    const lessons = loadLessons();
    let removed = 0;
    for (const [slug, ledger] of loadLedgers()) {
      const ids = new Set((lessons.get(slug)?.items ?? []).map((i) => i.id));
      const kept = ledger.records.filter((r) => ids.has(r.item));
      if (kept.length === ledger.records.length) continue;
      removed += ledger.records.length - kept.length;
      saveLedger(slug, { ...ledger, records: kept });
    }
    console.log(`지운 항목의 기록 ${removed}개를 장부에서 뺐다`);
    return 0;
  }

  console.error(`모르는 명령: ${command}`);
  return 1;
}

if (import.meta.url === pathToFileURL(process.argv[1]).href) {
  process.exit(main(process.argv.slice(2)));
}
