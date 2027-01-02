// Starts a Printdesk server on an empty data folder for the tests, and leaves a token where they can read it.
// With `--sign-in` it also stands in for a sign-in provider that lets one made-up person in at once, since
// only a browser with a session can open the live connection. `--simulate` does the same, with the server
// from the server's tests that has simulated machines and cameras (Simulation.kt).
import { execFileSync, spawn } from "node:child_process";
import fs from "node:fs";
import http from "node:http";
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
const simulate = process.argv.includes("--simulate");
const signIn = simulate || process.argv.includes("--sign-in");
const tokenFile = path.join(here, simulate ? ".token-simulate" : signIn ? ".token-sign-in" : ".token");
if (signIn) {
  const provider = http.createServer((request, response) => {
    const url = new URL(request.url, "http://127.0.0.1");
    const answer = (body) => response.writeHead(200, { "Content-Type": "application/json" }).end(JSON.stringify(body));
    const at = `http://127.0.0.1:${provider.address().port}`;
    if (url.pathname === "/.well-known/openid-configuration") answer({ authorization_endpoint: `${at}/authorize`, token_endpoint: `${at}/token`, userinfo_endpoint: `${at}/userinfo` });
    else if (url.pathname === "/authorize") {
      const back = new URL(url.searchParams.get("redirect_uri"));
      back.searchParams.set("code", "made-up");
      back.searchParams.set("state", url.searchParams.get("state"));
      response.writeHead(302, { Location: back.href }).end();
    } else if (url.pathname === "/token") answer({ access_token: "made-up" });
    else answer({ sub: "tester", name: "Test Person", preferred_username: "tester" });
  });
  await new Promise((resolve) => provider.listen(0, "127.0.0.1", resolve));
  Object.assign(env, {
    PRINTDESK_OIDC_ISSUER: `http://127.0.0.1:${provider.address().port}`, PRINTDESK_OIDC_CLIENT_ID: "e2e", PRINTDESK_OIDC_CLIENT_SECRET: "e2e",
    PRINTDESK_OIDC_ALLOWED: "tester", PRINTDESK_PUBLIC_URL: `http://localhost:${process.argv[2]}`,
  });
}
const token = execFileSync(binary, ["create-token", "e2e"], { env, stdio: ["ignore", "pipe", "ignore"] }).toString().trim().split("\n").pop();
fs.writeFileSync(tokenFile, token);

const classpath = path.resolve(here, "../../server/build/simulation/classpath.txt");
if (simulate && !fs.existsSync(classpath)) {
  console.error(`${classpath} is missing. Run './gradlew :server:simulation' at the repo root.`);
  process.exit(1);
}
const java = process.env.JAVA_HOME ? path.join(process.env.JAVA_HOME, "bin/java") : "java";
const server = simulate ? spawn(java, ["-Djava.awt.headless=true", "-cp", fs.readFileSync(classpath, "utf8"), "app.printdesk.server.SimulationKt"], { env, stdio: "inherit" }) : spawn(binary, [], { env, stdio: "inherit" });
const stop = () => {
  server.kill();
  fs.rmSync(dataDir, { recursive: true, force: true });
  fs.rmSync(tokenFile, { force: true });
  process.exit(0);
};
process.on("SIGTERM", stop);
process.on("SIGINT", stop);
server.on("exit", (code) => process.exit(code ?? 1));
