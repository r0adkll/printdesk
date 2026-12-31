// Starts a Printdesk server on an empty data folder for the tests, and leaves a token where they can read it.
import { execFileSync, spawn } from "node:child_process";
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import zlib from "node:zlib";
import { fileURLToPath } from "node:url";

const here = path.dirname(fileURLToPath(import.meta.url));
const binary = path.resolve(here, "../../server/build/install/printdesk/bin/printdesk");
if (!fs.existsSync(binary)) {
  console.error(`${binary} is missing. Run 'npm run build' in web/, then './gradlew :server:installDist' at the repo root.`);
  process.exit(1);
}
const dataDir = fs.mkdtempSync(path.join(os.tmpdir(), "printdesk-e2e-"));
// The filament catalog comes from a small made-up file, so the tests never reach for the internet.
const catalog = path.join(dataDir, "catalog-source.json.gz");
fs.writeFileSync(
  catalog,
  zlib.gzipSync(
    JSON.stringify({
      version: "2026.01.01",
      brands: [{ id: "b-bambu", name: "Bambu Lab" }, { id: "b-over", name: "Overture" }],
      filaments: [
        { id: "l-basic", name: "PLA Basic", brand_id: "b-bambu", material: "PLA" },
        { id: "l-matte", name: "PLA Matte", brand_id: "b-bambu", material: "PLA" },
        { id: "l-over", name: "Overture PETG", brand_id: "b-over", material: "PETG" },
      ],
      variants: [
        { name: "Jade White", color_hex: "#FFFFFF", filament_id: "l-basic" },
        { name: "Black", color_hex: "#000000", filament_id: "l-basic" },
        { name: "Orange", color_hex: "#FF6A13", filament_id: "l-basic" },
        { name: "Charcoal", color_hex: "#000000", filament_id: "l-matte" },
        { name: "Black", color_hex: "#101010", filament_id: "l-over" },
      ],
    }),
  ),
);
const env = {
  ...process.env, PRINTDESK_DATA_DIR: dataDir, PRINTDESK_PORT: process.argv[2], PRINTDESK_SNAPSHOT_AT: "off", PRINTDESK_OIDC_ISSUER: "",
  PRINTDESK_CATALOG_URL: `file://${catalog}`,
  // TEST ONLY: a fixed, public key so the server can handle machines. Never use it for real data.
  PRINTDESK_SECRET_KEY: Buffer.from("printdesk-e2e-test-only-key-0000").toString("base64"),
};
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
