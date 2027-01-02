import { defineConfig } from "@playwright/test";

// End-to-end tests: a real server with the built web app, driven through a real browser.
// Before running: `npm run build` here, then `./gradlew :server:installDist :server:simulation` at the repo root.
const port = Number(process.env.PRINTDESK_E2E_PORT ?? 18081);

export default defineConfig({
  testDir: "e2e",
  // One server and one data folder for the whole run, so tests run in order, one at a time.
  workers: 1,
  fullyParallel: false,
  forbidOnly: !!process.env.CI,
  reporter: process.env.CI ? [["list"], ["html", { open: "never" }]] : "list",
  use: {
    baseURL: `http://localhost:${port}`,
    // The Chrome that is installed, here and on CI's machines. Playwright's own Chromium cannot play H.264,
    // which cameras send (D121).
    channel: "chrome",
    trace: "retain-on-failure",
  },
  // The second server signs people in through a stand-in provider, for the live connection's tests.
  // The third does too, and has simulated machines with cameras.
  webServer: [`${port}`, `${port + 1} --sign-in`, `${port + 2} --simulate`].map((args) => ({
    command: `node e2e/serve.mjs ${args}`,
    url: `http://localhost:${args.split(" ")[0]}/healthz`,
    reuseExistingServer: false,
    timeout: 60_000,
  })),
});
