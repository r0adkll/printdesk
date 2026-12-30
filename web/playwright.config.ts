import { defineConfig } from "@playwright/test";

// End-to-end tests: a real server with the built web app, driven through a real browser.
// Before running: `npm run build` here, then `./gradlew :server:installDist` at the repo root.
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
    // Locally, use the Chrome that is already installed instead of downloading a browser.
    channel: process.env.CI ? undefined : "chrome",
    trace: "retain-on-failure",
  },
  webServer: {
    command: `node e2e/serve.mjs ${port}`,
    url: `http://localhost:${port}/healthz`,
    reuseExistingServer: false,
    timeout: 60_000,
  },
});
