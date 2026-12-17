// 빈칸 문장의 빈칸이 딱 떨어지는 낱말에 놓였는지 가려낸다 (기준: prompts/blank-review.md).
// 형식(길이, 답 노출)은 blanks.mjs가 CI에서 보지만, 빈칸이 놓인 자리가 좋은지는 사람이나 모델이 읽어야 안다.
//
//   node blank-review.mjs sheets --out <폴더> [--batches 6]   검토용 파일(batch-N.md)을 만든다
//   (검토하는 에이전트가 batch-N.fixes.jsonl을 쓴다. 지시문: prompts/blank-review.md)
//   node blank-review.mjs apply --out <폴더> [--dry]           제안을 검사하고 문제 파일에 적용한다
//
// 제안 한 줄: {"id":"<slug>/<q키>/<줄 번호>","new":"고친 줄" 또는 null(줄을 뺀다),"why":"까닭"}
// 적용하기 전에 질문마다 고친 뒤의 줄 전체를 blanks.mjs의 기준으로 본다. 어긋나면 그 질문의 제안은 적용하지 않고 알린다.
import { readdirSync, readFileSync, writeFileSync, mkdirSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";
import { parse } from "yaml";
import { checkBlanks } from "./blanks.mjs";

const ROOT = join(dirname(fileURLToPath(import.meta.url)), "..");
const QUESTIONS = join(ROOT, "content/questions");

function option(args, name) {
  const i = args.indexOf(name);
  return i === -1 ? undefined : args[i + 1];
}

const slugs = () =>
  readdirSync(QUESTIONS)
    .filter((n) => n.endsWith(".yaml"))
    .map((n) => n.replace(/\.yaml$/, ""))
    .sort();

const coreOf = (slug) => parse(readFileSync(join(QUESTIONS, `${slug}.yaml`), "utf8")).coreQuestions ?? [];

function sheets(out, batches) {
  mkdirSync(out, { recursive: true });
  const all = slugs();
  const size = Math.ceil(all.length / batches);
  let lines = 0;
  for (let b = 0; b < batches; b += 1) {
    const parts = [];
    for (const slug of all.slice(b * size, (b + 1) * size)) {
      for (const q of coreOf(slug)) {
        if (!Array.isArray(q.blanks) || q.blanks.length === 0) continue;
        lines += q.blanks.length;
        parts.push(
          [
            `## ${slug}/${q.key}`,
            `질문: ${q.text}`,
            `모범 답: ${q.answer}`,
            "포인트:",
            ...q.points.map((p) => `- ${p}`),
            "빈칸 문장:",
            ...q.blanks.map((line, i) => `[${slug}/${q.key}/${i + 1}] ${line}`),
          ].join("\n"),
        );
      }
    }
    writeFileSync(join(out, `batch-${b + 1}.md`), `${parts.join("\n\n")}\n`);
  }
  console.log(`빈칸 문장 ${lines}줄을 검토용 파일 ${batches}개로 ${out}에 만들었다`);
  return 0;
}

/** 문제 파일의 글에서 핵심 질문마다 blanks 줄이 놓인 곳을 찾는다. { "<키>": { head: 줄 번호, items: [줄 번호...] } } */
export function locateBlanks(text) {
  const lines = text.split("\n");
  const found = {};
  let inCore = false;
  let key = null;
  let block = null;
  lines.forEach((line, n) => {
    if (/^\S/.test(line)) inCore = /^coreQuestions:/.test(line);
    if (!inCore) return;
    const k = /^ {2}- key:\s*["']?([^"'\s]+)/.exec(line);
    if (k) {
      key = k[1];
      block = null;
      return;
    }
    if (/^ {4}blanks:\s*$/.test(line)) {
      block = { head: n, items: [] };
      found[key] = block;
      return;
    }
    if (block && /^ {6}- /.test(line)) block.items.push(n);
    else if (block && /\S/.test(line)) block = null;
  });
  return found;
}

function apply(out, dry) {
  const fixes = new Map();
  for (const name of readdirSync(out).filter((n) => n.endsWith(".fixes.jsonl"))) {
    for (const raw of readFileSync(join(out, name), "utf8").split(/\r?\n/)) {
      if (!raw.trim()) continue;
      const fix = JSON.parse(raw);
      const [slug, key, index] = fix.id.split("/");
      const at = `${slug}/${key}`;
      if (!fixes.has(at)) fixes.set(at, []);
      fixes.get(at).push({ ...fix, slug, key, index: Number(index) });
    }
  }
  let applied = 0;
  let removed = 0;
  const rejected = [];
  const bySlug = new Map();
  for (const [at, list] of fixes) {
    const slug = at.split("/")[0];
    if (!bySlug.has(slug)) bySlug.set(slug, []);
    bySlug.get(slug).push(list);
  }
  for (const [slug, groups] of bySlug) {
    const file = join(QUESTIONS, `${slug}.yaml`);
    const text = readFileSync(file, "utf8");
    const lines = text.split("\n");
    const core = coreOf(slug);
    const where = locateBlanks(text);
    const drop = new Set();
    for (const list of groups) {
      const { key } = list[0];
      const q = core.find((c) => c.key === key);
      const loc = where[key];
      if (!q || !loc || loc.items.length !== q.blanks.length) {
        rejected.push(`${slug}/${key}: 문제 파일에서 빈칸 줄을 찾지 못했다`);
        continue;
      }
      const next = [...q.blanks];
      let bad = false;
      for (const fix of list) {
        if (!(fix.index >= 1 && fix.index <= next.length)) bad = true;
        else next[fix.index - 1] = fix.new;
      }
      const kept = next.filter((l) => l !== null);
      const issues = bad ? ["줄 번호가 범위를 벗어났다"] : kept.length === 0 ? [] : checkBlanks(kept, String(q.text));
      if (issues.length > 0) {
        rejected.push(`${slug}/${key}: ${issues.join(" / ")}`);
        continue;
      }
      for (const fix of list) {
        const n = loc.items[fix.index - 1];
        if (fix.new === null) {
          drop.add(n);
          removed += 1;
        } else {
          lines[n] = `      - ${JSON.stringify(fix.new)}`;
          applied += 1;
        }
      }
      if (kept.length === 0) drop.add(loc.head);
    }
    if (!dry) writeFileSync(file, lines.filter((_, n) => !drop.has(n)).join("\n"));
  }
  console.log(`${dry ? "(적용하지 않고 검사만) " : ""}고친 줄 ${applied}개, 뺀 줄 ${removed}개, 받지 않은 질문 ${rejected.length}개`);
  for (const r of rejected) console.log(`  ${r}`);
  return 0;
}

function main(args) {
  const out = option(args, "--out");
  if (!out || !["sheets", "apply"].includes(args[0])) {
    console.error("사용: node blank-review.mjs sheets --out <폴더> [--batches 6] | apply --out <폴더> [--dry]");
    return 1;
  }
  return args[0] === "sheets" ? sheets(out, Number(option(args, "--batches") ?? 6)) : apply(out, args.includes("--dry"));
}

if (import.meta.url === pathToFileURL(process.argv[1]).href) {
  process.exit(main(process.argv.slice(2)));
}
