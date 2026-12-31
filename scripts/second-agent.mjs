#!/usr/bin/env node
// Plays a second agent: a separate process with its own Blackboard server that joins Casebook's board through the shared
// directory and challenges the evidence. Casebook is not told; it finds out from the board.
// Usage: node scripts/second-agent.mjs ORD-1002 payment "The provider reported a delay"
import { resolve } from "node:path";
import { randomUUID } from "node:crypto";
import { openBlackboard } from "./mcp-stdio.mjs";

const [reference, source = "payment", reason = "The payment provider reported delayed data. Please check by hand."] = process.argv.slice(2);
if (!reference) {
  console.error("Usage: node scripts/second-agent.mjs <order reference> [order|payment|stock] [reason]");
  process.exit(2);
}
const data = resolve(process.env.CASEBOOK_DATA ?? "data");
const blackboard = await openBlackboard(`${data}/boards`, `${data}/evidence`);
try {
  const board = `case-${reference}`;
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
