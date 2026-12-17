// 읽는 사람의 자리에서 레슨의 검토용 파일을 만든다. 기준은 prompts/reader-review.md.
//
//   node reader-review.mjs sheets --out <폴더> [--lesson <slug>] [--unit <과정>]
//
// 검토용 파일은 learner-loop.mjs sheets가 만든 본문에서 "답할 질문"을 떼고 두 가지를 붙인 것이다.
//   - 이 레슨이 다룬다고 적은 것 (자료 파일의 covers)
//   - 앞 레슨이 이미 가르친 것 (선수 레슨을 끝까지 거슬러 올라가 모은 covers)
// 앞 레슨이 가르친 것을 주지 않으면, 검토하는 쪽이 이미 배운 용어에 풀이를 더하라고 한다.

import { execFileSync } from "node:child_process";
import { existsSync, readFileSync, readdirSync, writeFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import { parse } from "yaml";

const HERE = dirname(fileURLToPath(import.meta.url));
const PAGES = join(HERE, "..", "site", "src", "content", "lesson-pages");

const cache = new Map();
function page(slug) {
  if (!cache.has(slug)) {
    const file = join(PAGES, `${slug}.yaml`);
    cache.set(slug, existsSync(file) ? parse(readFileSync(file, "utf8")) : null);
  }
  return cache.get(slug);
}

/** 이 레슨이 실제로 가르치는 것. 다른 레슨에 넘긴 항목은 뺀다. */
function taught(slug) {
  return (page(slug)?.covers ?? []).filter((c) => !String(c.where).startsWith("다루지 않음")).map((c) => c.topic);
}

/** 선수 레슨을 끝까지 거슬러 올라가 모은다. 먼저 배우는 것이 앞에 온다. */
export function priorLessons(slug, seen = new Set()) {
  const list = [];
  for (const { slug: before } of page(slug)?.prerequisites ?? []) {
    if (seen.has(before) || !page(before)) continue;
    seen.add(before);
    list.push(...priorLessons(before, seen), before);
  }
  return list;
}

function main(args) {
  const out = args[args.indexOf("--out") + 1];
  if (args[0] !== "sheets" || !args.includes("--out") || !out) {
    console.error("사용: node reader-review.mjs sheets --out <폴더> [--lesson <slug>] [--unit <과정>]");
    return 1;
  }
  execFileSync(process.execPath, [join(HERE, "learner-loop.mjs"), ...args], { stdio: "inherit" });
  for (const name of readdirSync(out).filter((n) => n.endsWith(".lesson.md"))) {
    const slug = name.replace(/\.lesson\.md$/, "");
    const file = join(out, name);
    let text = readFileSync(file, "utf8");
    const cut = text.indexOf("# 답할 질문");
    if (cut === -1) continue; // 이미 고친 파일
    const covers = (page(slug).covers ?? []).map((c) => `- ${c.topic} → ${c.where}`).join("\n");
    const prior = priorLessons(slug)
      .map((before) => `## ${page(before).title}\n\n${taught(before).map((t) => `- ${t}`).join("\n")}`)
      .join("\n\n");
    text = `${text.slice(0, cut)}# 이 레슨이 다룬다고 적은 것\n\n${covers}\n\n---\n\n# 앞 레슨이 이미 가르친 것\n\n${prior || "선수 레슨이 없다."}\n`;
    writeFileSync(file, text);
  }
  return 0;
}

if (process.argv[1] && fileURLToPath(import.meta.url) === process.argv[1]) {
  process.exit(main(process.argv.slice(2)));
}
