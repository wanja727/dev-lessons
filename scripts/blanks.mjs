// 빈칸 문장(coreQuestions[].blanks)의 기준을 본다. Retrievo 앱의 frontend/src/lib/blanks.ts(checkSpec)와 같은 기준이다.
// 기준을 바꾸면 두 곳을 함께 고친다. 쓰는 법은 Retrievo의 docs/content-format.md "빈칸 문장".
//
// 줄 하나는 "찍어 둔 {스냅샷|snapshot}과 지금 값을 비교해요 (비교는 flush할 때 해요)" 모양이다.
// 중괄호 안의 첫 낱말이 문장에 원래 있던 말이고, 그 뒤는 같은 답으로 받아 주는 말이다.
// 문장 끝 괄호는 답을 본 뒤에만 보이는 풀이라서, 빈칸을 두지 않고 길이와 답 노출도 따지지 않는다.

/** 한 줄의 길이 한도(괄호 덧붙임은 빼고 센다) */
export const MAX_LINE = 45;
/** 질문 하나의 줄 수 한도 */
export const MAX_LINES = 4;

const MARK = /\{([^{}]+)\}/g;

/** 문장 끝 괄호를 뗀다. 앱의 splitPoint와 같다 */
function splitPoint(point) {
  const m = /^(.*\S)\s*\(([^()]*)\)\s*$/s.exec(point);
  return m ? { main: m[1], aside: m[2] } : { main: point, aside: null };
}

/** 줄을 글과 빈칸으로 나눈다. 빈칸은 { answers: [...] } */
export function parseBlankLine(marked) {
  const { main, aside } = splitPoint(marked);
  const parts = [];
  let last = 0;
  for (const m of main.matchAll(MARK)) {
    if (m.index > last) parts.push(main.slice(last, m.index));
    parts.push({ answers: m[1].split("|").map((a) => a.trim()) });
    last = m.index + m[0].length;
  }
  if (last < main.length) parts.push(main.slice(last));
  return { parts, aside };
}

const blanksOf = (line) => line.parts.filter((p) => typeof p !== "string");
const shownAnswer = (blank) => blank.answers[0].replace(/`/g, "");
const isHangul = (ch) => ch >= "가" && ch <= "힣";

/** 글에 낱말이 보이는가. 영문과 숫자는 낱말 단위로 본다 ("id"는 "IDENTITY" 안에 있어도 보이는 것이 아니다) */
function shows(text, word) {
  const t = text.toLowerCase().replace(/`/g, "");
  const w = word.toLowerCase();
  if (/^[\x20-\x7e]+$/.test(w)) {
    const inWord = (ch) => ch !== undefined && /[a-z0-9_]/.test(ch);
    for (let at = t.indexOf(w); at !== -1; at = t.indexOf(w, at + 1)) {
      if (!inWord(t[at - 1]) && !inWord(t[at + w.length])) return true;
    }
    return false;
  }
  return t.replace(/\s/g, "").includes(w.replace(/\s/g, ""));
}

/** 앞줄에 기대는 말. 줄만 읽어도 무엇을 묻는지 알 수 있어야 한다 (주어가 빠진 줄까지는 잡지 못한다) */
const LEANING = /^(그 뒤|그래서|그러면|그럼|그때|이때|있으면|없으면|아니면)|그것|거기/;

/**
 * 빈칸 문장이 기준에 맞는지 본다. 어긋난 곳을 글로 돌려주고, 없으면 빈 목록이다.
 * 앱의 checkSpec이 보는 것에 더해, 표시가 바르게 닫혔는지와 받아 주는 답을 본다 (앱에서는 jpa.test.ts가 보던 것).
 */
export function checkBlanks(lines, question = "") {
  const issues = [];
  if (!Array.isArray(lines) || lines.some((l) => typeof l !== "string")) return ["blanks는 문자열 목록이어야 한다"];
  if (lines.length < 1 || lines.length > MAX_LINES) issues.push(`줄이 ${lines.length}개다 (1~${MAX_LINES}개)`);
  const parsed = lines.map(parseBlankLine);
  const visible = parsed.map((p) => p.parts.map((part) => (typeof part === "string" ? part : "□")).join(""));
  parsed.forEach((line, i) => {
    const n = i + 1;
    const blanks = blanksOf(line);
    if (blanks.length === 0) issues.push(`${n}번째 줄에 빈칸이 없다`);
    if (/[{}|]/.test(line.parts.filter((p) => typeof p === "string").join(""))) issues.push(`${n}번째 줄의 빈칸 표시가 어긋났다 (중괄호나 |가 남았다. 문장 끝 괄호 안에는 빈칸을 두지 않는다)`);
    if (/[{}]/.test(line.aside ?? "")) issues.push(`${n}번째 줄의 문장 끝 괄호 안에 빈칸이 있다`);
    const length = [...line.parts.map((part) => (typeof part === "string" ? part : shownAnswer(part))).join("")].length;
    if (length > MAX_LINE) issues.push(`${n}번째 줄이 ${length}자다 (괄호를 빼고 ${MAX_LINE}자까지)`);
    const leaning = LEANING.exec(visible[i].trim());
    if (leaning) issues.push(`${n}번째 줄이 앞줄에 기댄다 ("${leaning[0]}")`);
    for (const blank of blanks) {
      if (blank.answers.some((a) => a === "")) {
        issues.push(`${n}번째 줄에 빈 답이 있다`);
        continue;
      }
      const answer = shownAnswer(blank);
      if (shows(question, answer)) issues.push(`${n}번째 줄의 답 "${answer}"가 질문 글에 보인다`);
      visible.forEach((text, j) => {
        if (shows(text, answer)) issues.push(`${n}번째 줄의 답 "${answer}"가 ${j + 1}번째 줄에 보인다`);
      });
      // 영문으로 적는 칸은 한글 표기도 받는다 (Hibernate와 하이버네이트). 숫자 칸은 따지지 않는다
      const en = ![...answer].some(isHangul) && !/^[\d\s.,]+$/.test(answer);
      if (en && !blank.answers.some((a) => /[가-힣]/.test(a))) issues.push(`${n}번째 줄의 영문 답 "${answer}"에 한글 표기가 없다`);
    }
  });
  return issues;
}
