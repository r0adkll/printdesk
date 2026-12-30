// Starts a Printdesk server on an empty data folder for the tests, and leaves a token where they can read it.
import { execFileSync, spawn } from "node:child_process";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { fileURLToPath } from "node:url";

const here = path.dirname(fileURLToPath(import.meta.url));
const binary = path.resolve(here, "../../server/build/install/printdesk/bin/printdesk");
if (!fs.existsSync(binary)) {
  console.error(`${binary} is missing. Run 'npm run build' in web/, then './gradlew :server:installDist' at the repo root.`);
  process.exit(1);
}
const dataDir = fs.mkdtempSync(path.join(os.tmpdir(), "printdesk-e2e-"));
const env = { ...process.env, PRINTDESK_DATA_DIR: dataDir, PRINTDESK_PORT: process.argv[2], PRINTDESK_SNAPSHOT_AT: "off", PRINTDESK_OIDC_ISSUER: "" };
const token = execFileSync(binary, ["create-token", "e2e"], { env, stdio: ["ignore", "pipe", "ignore"] }).toString().trim().split("\n").pop();
fs.writeFileSync(path.join(here, ".token"), token);

const server = spawn(binary, [], { env, stdio: "inherit" });
const stop = () => {
  server.kill();
  fs.rmSync(dataDir, { recursive: true, force: true });
  fs.rmSync(path.join(here, ".token"), { force: true });
  process.exit(0);
};
process.on("SIGTERM", stop);
process.on("SIGINT", stop);
server.on("exit", (code) => process.exit(code ?? 1));
