// A very small MCP client for a server that speaks over standard input and output.
import { spawn } from "node:child_process";
import { fileURLToPath } from "node:url";

export async function openBlackboard(storageDir, evidenceDir) {
  const server = fileURLToPath(new URL("../vendor/blackboard-mcp/index.mjs", import.meta.url));
  const child = spawn(process.execPath, [server], {
    env: { ...process.env, BLACKBOARD_STORAGE_DIR: storageDir, BLACKBOARD_CORPUS_DIR: evidenceDir },
    stdio: ["pipe", "pipe", "inherit"],
  });
  const waiting = new Map();
  let buffer = "";
  let nextId = 0;
  child.stdout.on("data", (chunk) => {
    buffer += chunk;
    for (let end; (end = buffer.indexOf("\n")) >= 0; buffer = buffer.slice(end + 1)) {
      const message = JSON.parse(buffer.slice(0, end));
      waiting.get(message.id)?.(message);
      waiting.delete(message.id);
    }
  });
  const send = (message) => child.stdin.write(JSON.stringify({ jsonrpc: "2.0", ...message }) + "\n");
  const request = (method, params) => new Promise((resolve) => {
    waiting.set(++nextId, resolve);
    send({ id: nextId, method, params });
  });
  await request("initialize", { protocolVersion: "2025-06-18", capabilities: {}, clientInfo: { name: "second-agent", version: "1" } });
  send({ method: "notifications/initialized" });
  return {
    async call(name, args) {
      const { result, error } = await request("tools/call", { name, arguments: args });
      if (error || result.isError) throw new Error(error?.message ?? result.content[0].text);
      return JSON.parse(result.content[0].text);
    },
    close: () => child.kill(),
  };
}
