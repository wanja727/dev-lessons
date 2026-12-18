// 포인트(points)를 고치고 빈칸 문장(blanks)은 그대로 둔 핵심 질문을 알려 준다.
// 둘은 같은 답을 따로 적은 글이라, 한쪽만 고치면 말로 답하기와 빈칸 채우기, 카드 복습의 뒷면이 서로 다른 답을 가르칠 수 있다.
//
//   node check-blanks-sync.mjs [기준 커밋]   기준을 적지 않으면 origin/main. 아직 커밋하지 않은 변경도 본다
//
// 알리기만 하고 실패시키지 않는다. 글만 다듬어 뜻이 그대로면 빈칸 문장을 고칠 것이 없는데, 뜻이 바뀌었는지는 기계가 알 수 없다.
import { execFileSync } from "node:child_process";
import { existsSync, readFileSync } from "node:fs";
import { basename, join } from "node:path";
import { fileURLToPath, pathToFileURL } from "node:url";
import { parse } from "yaml";

const ROOT = join(fileURLToPath(import.meta.url), "..", "..");
const QUESTIONS = "content/questions";

/** 띄어쓰기와 줄바꿈만 다른 것은 같은 글로 본다 */
const flat = (lines) => JSON.stringify((lines ?? []).map((l) => String(l).replace(/\s+/g, " ").trim()));

/**
 * 문제 파일의 앞뒤를 견준다.
 * 빈칸 문장이 없는 질문과 새로 생긴 질문은 견줄 것이 없어 넘어간다.
 * @returns {{key: string, removed: string[], added: string[], blanks: string[]}[]}
 */
export function findUnsynced(beforeText, afterText) {
  const before = new Map((parse(beforeText)?.coreQuestions ?? []).map((q) => [q.key, q]));
  const found = [];
  for (const now of parse(afterText)?.coreQuestions ?? []) {
    const old = before.get(now.key);
    if (!old || !now.blanks?.length) continue;
    if (flat(old.points) === flat(now.points) || flat(old.blanks) !== flat(now.blanks)) continue;
    const oldPoints = (old.points ?? []).map(String);
    const newPoints = (now.points ?? []).map(String);
    found.push({
      key: now.key,
      removed: oldPoints.filter((p) => !newPoints.includes(p)),
      added: newPoints.filter((p) => !oldPoints.includes(p)),
      blanks: now.blanks,
    });
  }
  return found;
}

const git = (...args) => execFileSync("git", args, { cwd: ROOT, encoding: "utf8", maxBuffer: 1e8, stdio: ["ignore", "pipe", "ignore"] });

function main() {
  const base = process.argv[2] || "origin/main";
  try {
    git("rev-parse", "--verify", `${base}^{commit}`);
  } catch {
    console.log(`빈칸 문장 맞춰 보기: 기준 커밋 ${base}을(를) 찾지 못해 건너뛴다`);
    return;
  }
  const files = git("diff", "--name-only", "--no-renames", "--diff-filter=M", base, "--", QUESTIONS)
    .split("\n")
    .filter((f) => f.endsWith(".yaml") && existsSync(join(ROOT, f)));
  let count = 0;
  for (const file of files) {
    for (const hit of findUnsynced(git("show", `${base}:${file}`), readFileSync(join(ROOT, file), "utf8"))) {
      count++;
      const name = `${basename(file, ".yaml")}/${hit.key}`;
      const message = `${name}: 포인트를 고쳤는데 빈칸 문장은 그대로다. 빈칸 채우기와 카드 뒷면의 답도 맞는지 본다`;
      console.log(process.env.GITHUB_ACTIONS ? `::warning file=${file}::${message}` : `\n확인 ${message}`);
      hit.removed.forEach((p) => console.log(`  전 포인트: ${p}`));
      hit.added.forEach((p) => console.log(`  새 포인트: ${p}`));
      hit.blanks.forEach((b) => console.log(`  지금 빈칸: ${b}`));
    }
  }
  console.log(`빈칸 문장 맞춰 보기: 바뀐 문제 파일 ${files.length}개, 확인할 질문 ${count}개 (기준 ${base})`);
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) main();
