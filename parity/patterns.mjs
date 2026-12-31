// Prints random patterns and texts with the answer of JavaScript's RegExp, as one JSON array per
// line: [pattern, text, whether it matches].
//
//   node patterns.mjs --cases 3000 --seed 1 > ../spec-testkit/src/main/resources/traffical-parity/patterns.jsonl
import { parseArgs } from "node:util";
import { setFlagsFromString } from "node:v8";

// With it, V8 gives wrong answers in rare cases: in Node 26, /[^]*? ^|../ does not find "abc".
setFlagsFromString("--no-regexp-optimization");

const { values: options } = parseArgs({
  options: { cases: { type: "string", default: "3000" }, seed: { type: "string", default: "1" } },
});

let state = Number(options.seed) >>> 0;
function random() {
  // Mulberry32.
  state = (state + 0x6d2b79f5) >>> 0;
  let t = state;
  t = Math.imul(t ^ (t >>> 15), t | 1);
  t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
  return ((t ^ (t >>> 14)) >>> 0) / 2 ** 32;
}
const int = (min, max) => min + Math.floor(random() * (max - min + 1));
const chance = (p) => random() < p;
const pick = (list) => list[int(0, list.length - 1)];
const times = (count, make) => Array.from({ length: count }, make);

const characters = ["a", "b", "c", "B", "1", "7", "_", "-", ".", "@", " ", "\n", "\r", "\t", "\u00a0", "\u2028", "\u0085", "ü", "日", "٣", "[", "&", "]", "{", "}"];
const escapes = ["\\d", "\\D", "\\w", "\\W", "\\s", "\\S", "\\.", "\\-", "\\[", "\\n", "\\x61", "\\u0062"];
const special = new Set([".", "[", "]"]);

const literal = () => {
  const char = pick(characters);
  return special.has(char) ? `\\${char}` : char;
};

function characterClass() {
  const item = () => {
    if (chance(0.25)) return pick(["a-c", "A-Z", "0-9", "\\w-.", "a-\\d", "&&"]);
    if (chance(0.3)) return pick(escapes);
    const char = pick(characters);
    return char === "]" ? "\\]" : char;
  };
  return `[${chance(0.3) ? "^" : ""}${times(int(0, 4), item).join("")}${chance(0.1) ? "-" : ""}]`;
}

function atom(depth) {
  const kind = random();
  if (kind < 0.45 || depth > 3) return literal();
  if (kind < 0.55) return ".";
  if (kind < 0.68) return pick(escapes);
  if (kind < 0.7) return pick(["{id}", "{,2}", "{a,1}", "{"]);
  if (kind < 0.82) return characterClass();
  return `(${pick(["", "?:", "?<plan_name>"])}${alternatives(depth + 1)})`;
}

function item(depth) {
  if (chance(0.08)) return pick(["^", "$", "\\b", "\\B"]);
  const quantifier = chance(0.4) ? pick(["*", "+", "?", "{2}", "{1,}", "{0,2}", "{1,3}"]) + (chance(0.2) ? "?" : "") : "";
  return atom(depth) + quantifier;
}

const sequence = (depth) => times(int(0, 4), () => item(depth)).join("");
const alternatives = (depth) => times(chance(0.3) ? int(2, 3) : 1, () => sequence(depth)).join("|");

for (let printed = 0; printed < Number(options.cases); ) {
  const pattern = `${chance(0.3) ? "^" : ""}${alternatives(0)}${chance(0.3) ? "$" : ""}`;
  let regex;
  try {
    regex = new RegExp(pattern);
  } catch {
    continue; // Such as a group name that is used twice.
  }
  // Short, because JavaScript tries one way after the other.
  const text = times(int(0, 8), () => pick(characters)).join("");
  console.log(JSON.stringify([pattern, text, regex.test(text)]));
  printed++;
}
