#!/usr/bin/env node
// Plays a second agent: a separate process with its own Blackboard server that joins Casebook's board through the shared
// directory and challenges the evidence. Casebook is not told; it finds out from the board.
// Usage: node scripts/second-agent.mjs ORD-1002 payment "The provider reported a delay"
import { resolve } from "node:path";
import { createHash, randomUUID } from "node:crypto";
import { openBlackboard } from "./mcp-stdio.mjs";

const [reference, source = "payment", reason = "The payment provider reported delayed data. Please check by hand."] = process.argv.slice(2);
if (!reference) {
  console.error("Usage: node scripts/second-agent.mjs <reference> [system] [reason]");
  process.exit(2);
}
const data = resolve(process.env.CASEBOOK_DATA ?? "data");
const blackboard = await openBlackboard(`${data}/boards`, `${data}/evidence`);
try {
  // The same name Casebook uses: small letters add a hash, for file systems that ignore case.
  const suffix = reference === reference.toUpperCase() ? "" : `-${createHash("sha256").update(reference).digest("hex").slice(0, 16)}`;
  const board = `case-${suffix ? reference.toLowerCase() : reference}${suffix}`;
  const { snapshot } = await blackboard.call("bb_packet", { blackboard_id: board });
  const target = snapshot.records.find((r) => r.type === "observation" && r.status === "active" && r.anchors.includes(`source:${source}`));
  if (!target) throw new Error(`No active ${source} observation on ${board}`);
  const result = await blackboard.call("bb_record", {
    blackboard_id: board, idempotency_key: `second-agent:${randomUUID()}`, action: "challenge", record_id: target.id, content: reason,
  });
  console.log(`Challenged ${target.id} (${target.content})`);
  console.log(`Decisions reopened by the board: ${result.reopened_decisions.join(", ") || "none"}`);
} finally {
  blackboard.close();
}
