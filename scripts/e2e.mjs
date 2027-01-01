#!/usr/bin/env node
// Starts the real demo (two services and the Blackboard process) on spare ports with an empty data directory
// and checks it from outside, including hard kills.
import { spawn, execFileSync } from "node:child_process";
import { mkdtempSync, rmSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { fileURLToPath } from "node:url";
import assert from "node:assert/strict";

const root = fileURLToPath(new URL("..", import.meta.url));
const data = mkdtempSync(join(tmpdir(), "casebook-e2e-"));
const java = process.env.JAVA_HOME ? join(process.env.JAVA_HOME, "bin", "java") : "java";
const SHOP = 18081;
const CASEBOOK = 18090;
const BOOKINGS = 18082;
const base = `http://localhost:${CASEBOOK}`;
const running = {};

async function start(name, port, extra = {}) {
  const child = spawn(java, ["-jar", `${name}/target/${name.split("/").at(-1)}.jar`], {
    cwd: root, stdio: ["ignore", process.env.VERBOSE ? "inherit" : "ignore", "inherit"],
    env: { ...process.env, SPRING_PROFILES_ACTIVE: "demo", PORT: port, CASEBOOK_CONFIG: "examples/shop.yml", SHOP_URL: `http://localhost:${SHOP}`,
      BLACKBOARD_STORAGE_DIR: join(data, "boards"), BLACKBOARD_CORPUS_DIR: join(data, "evidence"), BOOKINGS_URL: `http://localhost:${BOOKINGS}`, ...extra },
  });
  running[name] = child;
  for (let i = 0; i < 120; i++) {
    if (child.exitCode !== null) throw new Error(`${name} stopped`);
    const up = await fetch(`http://localhost:${port}${name.includes("bookings") ? "/bookings/bk-1" : "/actuator/health"}`).then((r) => r.ok, () => false);
    if (up) return;
    await new Promise((r) => setTimeout(r, 500));
  }
  throw new Error(`${name} did not start`);
}

async function call(service, body, key = "demo-investigator-key") {
  const response = await fetch(`${base}/api/v1/services/${service}`, {
    method: "POST", headers: { "content-type": "application/json", ...(key && { "x-api-key": key }) }, body: JSON.stringify(body),
  });
  const answer = await response.json();
  return { http: response.status, code: answer.head.code, ...answer.body };
}
const investigate = (reference) => call("case.investigate", { reference });
const active = (view, type) => view.records.filter((r) => r.type === type && r.status === "active");

let passed = 0;
async function check(name, work) {
  await work();
  passed++;
  console.log(`ok  ${name}`);
}

try {
  await start("examples/shop-service", SHOP);
  await start("casebook-service", CASEBOOK);

  await check("each demo order gets its verdict", async () => {
    for (const [reference, verdict] of [["ORD-1001", "CONSISTENT"], ["ORD-1002", "CHARGED_WITHOUT_ORDER"], ["ORD-1003", "STOCK_LEAK"], ["ORD-1004", "AMOUNT_MISMATCH"]]) {
      const view = await investigate(reference);
      assert.deepEqual(view.verdicts, [verdict]);
      assert.equal(view.evidenceVerified, true);
    }
  });
  await check("a fix at the source replaces the decision", async () => {
    await call("demo.change", { reference: "ORD-1002", action: "FIX" });
    const view = await investigate("ORD-1002");
    assert.deepEqual(view.verdicts, ["CONSISTENT"]);
    assert.equal(active(view, "decision").length, 1);
  });
  await check("an outage is inconclusive, then recovers", async () => {
    await call("demo.outage", { source: "payment", down: true });
    for (let i = 0; i < 5; i++) {
      const view = await investigate("ORD-1004");
      assert.equal(view.state, "INCONCLUSIVE");
      assert.deepEqual(view.unreachable, ["payment"]);
      assert.deepEqual(view.previousVerdicts, ["AMOUNT_MISMATCH"]);
    }
    await call("demo.outage", { source: "payment", down: false });
    await new Promise((r) => setTimeout(r, 3500));
    const view = await investigate("ORD-1004");
    assert.deepEqual(view.verdicts, ["AMOUNT_MISMATCH"]);
    assert.equal(active(view, "question").length, 0);
  });
  await check("a second agent in another process reopens the decision", async () => {
    execFileSync(process.execPath, ["scripts/second-agent.mjs", "ORD-1003", "stock"], { cwd: root, env: { ...process.env, CASEBOOK_DATA: data } });
    const challenged = await call("case.get", { reference: "ORD-1003" });
    assert.equal(challenged.state, "UNDER_REVIEW");
    assert.equal((await investigate("ORD-1003")).state, "UNDER_REVIEW");
    const recordId = active(challenged, "challenge")[0].id;
    assert.equal((await call("case.answer", { reference: "ORD-1003", recordId, reason: "Counted by hand" })).state, "REOPENED");
    assert.deepEqual((await investigate("ORD-1003")).verdicts, ["STOCK_LEAK"]);
  });
  await check("twenty investigations at once leave one decision", async () => {
    await call("demo.change", { reference: "ORD-1001", action: "REFUND" });
    const views = await Promise.all(Array.from({ length: 20 }, () => investigate("ORD-1001")));
    views.forEach((view) => assert.deepEqual(view.verdicts, ["ORDER_WITHOUT_PAYMENT"]));
    const last = await call("case.get", { reference: "ORD-1001" });
    assert.equal(active(last, "decision").length, 1);
    assert.equal(active(last, "observation").length, 3);
    assert.equal(last.records.length, 7);
  });
  await check("a killed Casebook loses nothing", async () => {
    const before = await call("case.get", { reference: "ORD-1002" });
    await call("demo.change", { reference: "ORD-1002", action: "RESET" });
    const interrupted = investigate("ORD-1002").catch(() => null);
    await new Promise((r) => setTimeout(r, 40));
    const gone = new Promise((r) => running["casebook-service"].once("exit", r));
    running["casebook-service"].kill("SIGKILL");
    await gone;
    await interrupted;
    await start("casebook-service", CASEBOOK);
    const view = await investigate("ORD-1002");
    assert.deepEqual(view.verdicts, ["CHARGED_WITHOUT_ORDER"]);
    assert.equal(active(view, "decision").length, 1);
    assert.equal(active(view, "observation").length, 3);
    assert.deepEqual(view.records.slice(0, before.records.length).map((r) => r.content), before.records.map((r) => r.content));
  });
  await check("callers without the right key are refused", async () => {
    assert.equal((await call("case.get", { reference: "ORD-1001" }, null)).http, 401);
    assert.equal((await call("case.investigate", { reference: "ORD-1001" }, "demo-agent-key")).http, 403);
    assert.equal((await call("case.update", { reference: "ORD-1001", ticket: 1 })).http, 404);
    assert.equal((await call("case.get", { reference: "../../etc" })).http, 400);
    assert.equal((await investigate("ORD-9999")).code, "UNKNOWN_REFERENCE");
  });
  await check("an agent reads a case over MCP and sees nothing else", async () => {
    const mcp = async (method, params) => {
      const response = await fetch(`${base}/mcp`, {
        method: "POST", headers: { authorization: "Bearer demo-agent-key", "content-type": "application/json", accept: "application/json, text/event-stream" },
        body: JSON.stringify({ jsonrpc: "2.0", id: 1, method, params }),
      });
      const text = await response.text();
      return JSON.parse(text.startsWith("{") ? text : text.split("\n").find((line) => line.startsWith("data:")).slice(5)).result;
    };
    await mcp("initialize", { protocolVersion: "2025-06-18", capabilities: {}, clientInfo: { name: "e2e", version: "1" } });
    const { tools } = await mcp("tools/list", {});
    assert.equal(tools.length, 1);
    const result = await mcp("tools/call", { name: tools[0].name, arguments: { reference: "ORD-1004" } });
    assert.match(JSON.stringify(result), /AMOUNT_MISMATCH/);
  });
  await check("another configuration covers an ordinary Spring Boot service", async () => {
    const gone = new Promise((r) => running["casebook-service"].once("exit", r));
    running["casebook-service"].kill();
    await gone;
    await start("examples/bookings-service", BOOKINGS);
    await start("casebook-service", CASEBOOK, { CASEBOOK_CONFIG: "examples/bookings.yml" });
    for (const [reference, verdict] of [["bk-1", "CONSISTENT"], ["bk-2", "STAY_NOT_INVOICED"], ["bk-3", "PAID_BUT_CANCELLED"]]) {
      const view = await investigate(reference);
      assert.deepEqual(view.verdicts, [verdict]);
      assert.equal(view.evidenceVerified, true);
      assert.equal(active(view, "observation").length, 2);
      // Only the configured fields are kept, so the guest's name is not.
      assert.doesNotMatch(JSON.stringify(view), /Asha|Ravi|Meera/);
    }
    assert.deepEqual((await call("case.get", { reference: "bk-3" })).advice, ["Refund 3500.00 INR, or confirm the booking again."]);
    execFileSync(process.execPath, ["scripts/second-agent.mjs", "bk-3", "invoice"], { cwd: root, env: { ...process.env, CASEBOOK_DATA: data } });
    assert.equal((await call("case.get", { reference: "bk-3" })).state, "UNDER_REVIEW");
    assert.equal((await investigate("bk-99")).code, "UNKNOWN_REFERENCE");
  });
  console.log(`${passed} checks passed`);
} finally {
  for (const child of Object.values(running)) child.kill("SIGKILL");
  rmSync(data, { recursive: true, force: true });
}
