// Writes random resolution cases with the answers of the JavaScript engine, one JSON per line.
//
//   node generate.mjs --cases 20000 --seed 1 > build/cases.jsonl
//   node generate.mjs --cases 500 --seed 1 | gzip -9n > ../spec-testkit/src/main/resources/traffical-parity/decisions.jsonl.gz
//
// `ParityTest` replays the file against the Kotlin engine, and `check_python.py` against the
// Python one. The generator stays inside the behaviour that sdk-spec defines. Where the engines
// differ on purpose (malformed bundles, conditions without an operand, relational operators on
// strings), the spec's hostile fixtures and the engine's own tests take over.

import { decide } from "@traffical/core";

const args = Object.fromEntries(
  process.argv.slice(2).reduce((pairs, arg, i, all) => (arg.startsWith("--") ? [...pairs, [arg.slice(2), all[i + 1]]] : pairs), []),
);
const caseCount = Number(args.cases ?? 5000);
let state = Number(args.seed ?? 1) >>> 0;

// mulberry32
function random() {
  state = (state + 0x6d2b79f5) >>> 0;
  let t = state;
  t = Math.imul(t ^ (t >>> 15), t | 1);
  t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
  return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
}
const chance = (p) => random() < p;
const int = (min, max) => min + Math.floor(random() * (max - min + 1));
const pick = (items) => items[int(0, items.length - 1)];
const times = (n, f) => Array.from({ length: n }, (_, i) => f(i));

const oddCharacters = ["a", "b", "|", ":", "_", "é", "日", "\ud83d", "\ude00", "\u0000", "\n", '"', "\\", "\u2028", "\ufeff", "%"];
const oddText = () => times(int(1, 8), () => pick(oddCharacters)).join("");
const words = ["alpha", "beta", "DE", "de", "", " ", "0", "1", "true", "null", "ünï", "日本", "😀 emoji", "a.b", "a|b:c", "x".repeat(70), "\ud800lone", "e\u0301"];
const numbers = [0, -0, 1, -1, 42, 0.1, 0.30000000000000004, 1e21, 1e-7, 123456789012, 9007199254740991, 9007199254740993, 1.5e300, 5e-324, 1.7976931348623157e308, 1e20, 123456789.125, -2.5, 4.35, 2 ** 70];
const fields = ["country", "age", "plan", "price", "flag", "tags", "user", "user.name", "user.tier.level", "tags.0", "tags.1", "tags.length", "tags.01", "a.b", "missing", "missing.deep", "product"];

function number() {
  if (chance(0.5)) return pick(numbers);
  if (chance(0.5)) return int(-1000, 1000);
  return (random() - 0.5) * 10 ** int(-12, 24);
}
const scalar = () => pick([() => pick(words), number, () => chance(0.5), () => null])();
const json = (depth = 0) =>
  depth > 2 || chance(0.6) ? scalar() : chance(0.5) ? times(int(0, 3), () => json(depth + 1)) : Object.fromEntries(times(int(0, 3), (i) => [`k${i}`, json(depth + 1)]));

// A value near the double limit overflows a bandit score. The JavaScript engine then takes the
// last allocation and reports no probability; every other engine chooses uniformly.
const feature = () => pick([number(), int(-100, 100)].filter((value) => Math.abs(value) < 1e200));

function context() {
  const result = {};
  const set = (p, key, value) => {
    if (chance(p)) result[key] = value();
  };
  const id = () => (chance(0.75) ? `user-${int(1, 100000)}` : pick([() => pick(words), number, () => chance(0.5), () => null])());
  set(0.93, "userId", id);
  set(0.6, "merchantId", id);
  set(0.6, "deviceId", id);
  set(0.7, "country", () => pick(["DE", "SA", "US", "de", null, 7]));
  set(0.7, "age", () => (chance(0.8) ? int(0, 90) + (chance(0.3) ? 0.5 : 0) : pick(["42", true, null])));
  set(0.7, "plan", () => pick(["free", "pro", "enterprise", "", true, null]));
  set(0.6, "price", feature);
  set(0.5, "flag", () => pick([true, false, "true", 1, null]));
  set(0.5, "tags", () => (chance(0.8) ? times(int(0, 3), scalar) : scalar()));
  set(0.6, "user", () => (chance(0.8) ? { name: pick(words), tier: chance(0.7) ? { level: number() } : scalar() } : scalar()));
  set(0.2, "user.name", scalar);
  set(0.3, "a.b", scalar);
  set(0.3, "a", () => ({ b: scalar() }));
  set(0.7, "product", () => (chance(0.7) ? `prod-${int(1, 4)}` : scalar()));
  set(0.5, "count", () => (chance(0.8) ? int(0, 6) : pick([2.9, -3, 0.5, "3", null, true, 1])));
  return result;
}

function lookUp(sample, field) {
  if (Object.hasOwn(sample, field)) return sample[field];
  return field.split(".").reduce((node, key) => (node !== null && typeof node === "object" ? node[key] : undefined), sample);
}

function condition(sample) {
  // Mostly operands that fit the context, or almost no condition would ever match.
  const present = fields.filter((name) => lookUp(sample, name) !== undefined);
  const field = chance(0.8) && present.length > 0 ? pick(present) : pick(fields);
  const actual = lookUp(sample, field);
  if (actual !== undefined && chance(0.5)) {
    if (typeof actual === "string") {
      const cut = int(0, actual.length);
      const op = pick(["eq", "in", "contains", "startsWith", "endsWith", "neq", "nin"]);
      if (op === "in" || op === "nin") return { field, op, values: [scalar(), actual] };
      if (op === "startsWith") return { field, op, value: actual.slice(0, cut) };
      return { field, op, value: op === "contains" || op === "endsWith" ? actual.slice(cut) : actual };
    }
    if (typeof actual === "number") {
      const op = pick(["eq", "in", "gt", "gte", "lt", "lte"]);
      return op === "in" ? { field, op, values: [scalar(), actual] } : { field, op, value: actual + (op === "eq" ? 0 : pick([-1, 0, 1])) };
    }
    return { field, op: pick(["eq", "neq"]), value: actual };
  }
  const op = pick(["eq", "neq", "in", "nin", "gt", "gte", "lt", "lte", "contains", "startsWith", "endsWith", "regex", "exists", "notExists", "unknownOp"]);
  const seen = Object.values(sample).flatMap((v) => (v !== null && typeof v === "object" ? Object.values(v) : [v]));
  const operand = () => (chance(0.5) && seen.length > 0 ? pick(seen) : json(1));
  switch (op) {
    case "in":
    case "nin":
      return chance(0.95) ? { field, op, values: times(int(0, 4), operand) } : { field, op };
    case "gt":
    case "gte":
    case "lt":
    case "lte":
      return { field, op, value: number() };
    case "contains":
    case "startsWith":
    case "endsWith":
      return { field, op, value: chance(0.9) ? pick(["", "a", "D", "pro", "ü", "0", "tru", " "]) : operand() };
    case "regex":
      return { field, op, value: pick(["^D", "e$", "[a-z]+", "(", "^(free|pro)$", "p.o", "", "[0-9]{2,}", "日", "^\\S+$", 3]) };
    case "exists":
    case "notExists":
      return { field, op };
    default:
      return { field, op, value: operand() };
  }
}

const coefficients = () => ({
  intercept: (random() - 0.5) * 4,
  numeric: times(int(0, 2), () => ({ key: pick(["age", "price", "missing"]), coef: (random() - 0.5) / 10, missing: random() - 0.5 })),
  categorical: times(int(0, 2), () => ({
    key: pick(["country", "plan", "flag", "price"]),
    values: Object.fromEntries(times(int(0, 3), () => [pick(["DE", "SA", "free", "pro", "true", "false", "7", "42", "0.1", "1e+21"]), random() - 0.5])),
    missing: random() - 0.5,
  })),
});

function policy(id, bucketCount, keys, sample, entityState) {
  const count = chance(0.03) ? 0 : chance(0.9) ? int(1, 4) : int(5, 12);
  const isOverlapping = chance(0.15);
  const cuts = [...times(count - 1, () => int(0, bucketCount - 1)), bucketCount - 1].sort((a, b) => a - b);
  let start = 0;
  const allocations = times(count, (i) => {
    const end = Math.max(start, cuts[i]);
    // Allocations may overlap, and may go past the last bucket. The first one that fits wins.
    const from = int(0, bucketCount - 1);
    const range = isOverlapping ? [from, from + int(0, bucketCount)] : [start, end];
    start = chance(0.9) ? end + 1 : end + int(1, 50);
    return {
      ...(chance(0.9) ? { id: `${id}_a${i}` } : {}),
      ...(chance(0.7) ? { key: chance(0.9) ? `key_${i}` : "same" } : {}),
      name: pick([`alloc ${i}`, `control`, `treatment ${i}`]),
      bucketRange: range,
      overrides: Object.fromEntries(times(int(0, 3), () => [pick(keys), json()])),
    };
  });
  const result = {
    id,
    ...(chance(0.7) ? { key: `policy-${id}` } : {}),
    state: chance(0.85) ? "running" : pick(["draft", "paused", "completed", "someday"]),
    ...(chance(0.95) ? { kind: pick(["adaptive", "adaptive", "static", "static", "someday"]) } : {}),
    allocations,
    conditions: chance(0.5) ? [] : times(int(1, 2), () => condition(sample)),
  };
  if (chance(0.3)) {
    const from = int(0, bucketCount - 1);
    result.eligibleBucketRange = chance(0.8)
      ? { start: from, end: int(from, bucketCount - 1) }
      : pick([{ start: from, end: from - 1 }, { start: 0.5, end: from + 0.5 }, { start: -5, end: from }, { start: from }, { end: from }, {}]);
  }
  if (chance(0.3)) result.contextLogging = { allowedFields: times(int(0, 4), () => pick(fields)) };
  if (chance(0.25)) {
    result.contextualModel = {
      type: "linear_contextual",
      gamma: pick([1, 0.1, 5, 0, random()]),
      actionProbabilityFloor: pick([0, 0.05, 0.1, 0.6, -1]),
      defaultAllocationScore: random(),
      coefficients: Object.fromEntries(allocations.filter(() => chance(0.8)).map((a) => [a.key ?? a.name, coefficients()])),
      ...(chance(0.7) ? { generatedAt: "2026-01-02T03:04:05Z" } : {}),
      ...(chance(0.7) ? { modelVersion: "model-7" } : {}),
    };
  }
  if (chance(0.25)) {
    result.entityConfig = {
      entityKeys: pick([["product"], ["product", "country"], ["missing"], ["price"]]),
      resolutionMode: chance(0.85) ? "bundle" : "edge",
      ...(chance(0.4) ? { dynamicAllocations: { countKey: "count" } } : {}),
    };
    const weights = (n) => {
      const raw = times(n, () => (chance(0.1) ? 0 : random()));
      const sum = raw.reduce((a, b) => a + b, 0) || 1;
      return { entityId: "_", weights: chance(0.8) ? raw.map((w) => w / sum) : raw, computedAt: "2026-01-01T00:00:00Z" };
    };
    if (chance(0.7)) {
      entityState[id] = {
        _global: weights(chance(0.8) ? count : int(1, 5)),
        entities: Object.fromEntries(times(int(0, 3), () => [`prod-${int(1, 4)}`, weights(chance(0.8) ? count : int(1, 5))])),
      };
    }
  }
  return result;
}

function edgeResults(bundle) {
  const policies = bundle.layers.flatMap((layer) => layer.policies).filter((p) => p.entityConfig?.resolutionMode === "edge");
  return Object.fromEntries(policies.filter(() => chance(0.6)).map((p) => [p.id, { allocationIndex: int(0, 5), entityId: "edge" }]));
}

function generate() {
  const bucketCount = pick([1000, 1000, 1000, 10000, 100, 1, 7, 2147483647]);
  const layerIds = times(int(0, 4), (i) => (chance(0.05) ? "same" : pick([`layer_${i}`, `läyer ${i}`, `l|${i}:x`, oddText()])));
  const keys = times(6, (i) => `param.${i}`);
  // Some parameters belong to more than one layer.
  const owned = chance(0.8) ? keys : [...keys, ...keys];
  const sample = context();
  const entityState = {};
  let nextPolicy = 0;
  const bundle = {
    version: `v${int(1, 1000)}`,
    orgId: "org_1",
    projectId: "proj_1",
    env: "production",
    hashing: { unitKey: chance(0.9) ? "userId" : "deviceId", bucketCount },
    parameters: owned
      .filter(() => chance(0.85) && layerIds.length > 0)
      .map((key) => ({ key, type: "json", default: json(), layerId: pick([...layerIds, ...layerIds, "layer_gone"]), namespace: "main" })),
    layers: layerIds.map((id) => ({
      id,
      ...(chance(0.3) ? { unitKey: pick(["merchantId", "deviceId", "merchantId", "", "  "]) } : {}),
      policies: times(int(0, 3), () => policy(chance(0.9) ? `p${nextPolicy++}` : pick(["same", oddText()]), bucketCount, keys, sample, entityState)),
    })),
    entityState,
  };
  const defaults = Object.fromEntries([...keys, "param.unknown"].filter(() => chance(0.6)).map((key) => [key, `default:${key}`]));
  // The context goes through JSON first, as the replaying engines only see its JSON form.
  const wire = JSON.parse(JSON.stringify({ bundle, context: sample, defaults, edgeResults: edgeResults(bundle) }));
  const decision = decide(wire.bundle, wire.context, wire.defaults, { edgeResults: new Map(Object.entries(wire.edgeResults)) });
  return {
    ...wire,
    expected: {
      assignments: decision.assignments,
      unitKeyValue: decision.metadata.unitKeyValue,
      layers: decision.metadata.layers,
      filteredContext: decision.metadata.filteredContext ?? null,
      configVersion: decision.metadata.configVersion,
    },
  };
}

for (let i = 0; i < caseCount; i++) {
  if (!process.stdout.write(`${JSON.stringify(generate())}\n`)) {
    await new Promise((resolve) => process.stdout.once("drain", resolve));
  }
}
