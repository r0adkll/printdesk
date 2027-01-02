// The live connection (D111), against the server that signs people in: a browser that signed in with
// a token cannot open one. Changes are made through the API, as another device would.
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { expect, test } from "@playwright/test";
import type { APIRequestContext, Page, WebSocketRoute } from "@playwright/test";
import { signedIn, slicerFile } from "./support";

const port = Number(process.env.PRINTDESK_E2E_PORT ?? 18081);
const here = path.dirname(fileURLToPath(import.meta.url));
const base = `http://localhost:${port + 1}`;

test.describe.configure({ mode: "serial" });
test.use({ baseURL: base });

const auth = () => ({ Authorization: `Bearer ${fs.readFileSync(path.join(here, ".token-sign-in"), "utf8").trim()}` });
async function send(request: APIRequestContext, method: "post" | "put" | "delete", url: string, data?: unknown) {
  const response = await request[method](`/api/v1${url}`, { data, headers: auth() });
  expect(response.ok(), `${method} ${url}: ${await response.text()}`).toBeTruthy();
  return response.status() === 204 ? undefined : response.json();
}

async function signIn(page: Page, to = "/") {
  await page.goto("/");
  await page.getByRole("button", { name: "Sign in" }).click();
  await expect(page.getByRole("status").filter({ hasText: "Live" })).toBeVisible();
  if (to !== "/") await page.goto(to);
  await expect(page.getByRole("status").filter({ hasText: "Live" })).toBeVisible();
}

/** Well under the 15 s the pages would otherwise ask on, which is off while live anyway. */
const soon = { timeout: 5_000 };

let projectId = "";
let job: { id: string; prints: { id: string }[] };

const makeJob = async (request: APIRequestContext, name: string) => {
  const printer = (await send(request, "post", "/printers", { name: `${name} printer`, model: "Bambu Lab P1S", machinePreset: null })).id;
  return send(request, "post", "/jobs", { projectId, name, quantity: 1, plates: ["Case", "Inserts"].map((plate) => ({ plate, copies: [{ count: 1, printerId: printer }] })) });
};

test("live: a job made and changed elsewhere shows on the open pages, which do not ask on a clock", async ({ page, context, request }) => {
  const imported = await request.post("/api/v1/imports?name=Live_Case.3mf", { data: slicerFile(), headers: { ...auth(), "Content-Type": "application/octet-stream" } });
  expect(imported.ok()).toBeTruthy();
  projectId = (await send(request, "post", `/imports/${(await imported.json()).id}/confirm`, {
    projectName: "Live Case",
    slots: [{ filamentSlot: 1, name: "Body" }, { filamentSlot: 2, name: "Logo" }, { filamentSlot: 3, name: "Insert" }],
    jobs: [{ plateIndex: 1, name: "Case" }, { plateIndex: 2, name: "Inserts" }],
  })).id;
  const material = (await send(request, "post", "/materials", { name: "Live PLA", type: "PLA", presets: {} })).id;
  const colour = (await send(request, "post", "/colors", { name: "Slate", hex: "#404145", materialId: material })).id;
  const option = (slot: string) => ({ name: `${slot} color`, kind: "COLOR", slot, allowedColors: [colour], defaultColor: colour });
  await send(request, "put", `/projects/${projectId}/options`, { options: ["Body", "Logo", "Insert"].map(option) });

  await signIn(page, "/jobs");
  await expect(page.getByText("There is nothing to print.", { exact: false })).toBeVisible();

  // Longer than the clock the pages fall back to: nothing is asked for while nothing changes.
  await page.waitForLoadState("networkidle");
  let asked = 0;
  page.on("request", (each) => { if (each.url().includes("/api/v1/jobs")) asked++; });
  await page.waitForTimeout(16_000);
  expect(asked).toBe(0);

  job = await makeJob(request, "Made elsewhere");
  await expect(page.getByRole("listitem", { name: "Made elsewhere" })).toBeVisible(soon);

  const other = await context.newPage();
  await other.goto(`/jobs/${job.id}`);
  await expect(other.getByText("0 of 2 prints done", { exact: false })).toBeVisible();

  await send(request, "put", `/jobs/${job.id}/prints/${job.prints[0].id}/status`, { status: "ATTENTION", message: "Stopped at 61%" });
  await expect(page.getByRole("listitem", { name: "Made elsewhere" })).toContainText("Stopped at 61%", soon);
  await expect(page.getByRole("navigation").getByRole("link", { name: /^Jobs/ })).toContainText("1 waiting", soon);
  await expect(other.getByText("1 needing attention", { exact: false })).toBeVisible(soon);
  if (process.env.PRINTDESK_SHOTS) await page.screenshot({ path: `${process.env.PRINTDESK_SHOTS}/live-jobs.png` });

  await send(request, "delete", `/jobs/${job.id}`);
  await expect(other.getByText("This job is not there any more.")).toBeVisible(soon);
  await expect(page.getByRole("listitem", { name: "Made elsewhere" })).toHaveCount(0, soon);
});

test("live: a seam corner chosen elsewhere shows on the open plate", async ({ page, request }) => {
  await signIn(page);
  await page.getByRole("link", { name: "Live Case" }).click();
  await page.getByRole("button", { name: "Plate Case", exact: true }).click();
  const dot = page.getByRole("button", { name: "Seam at back right of Case" });
  await expect(dot).toHaveAttribute("aria-pressed", "false");
  await send(request, "put", `/projects/${projectId}/seams`, { job: "Case", objectName: "Case", corner: "HIGH_X_HIGH_Y" });
  await expect(dot).toHaveAttribute("aria-pressed", "true", soon);
});

test("live: a project renamed or deleted elsewhere, and its jobs with it", async ({ page, context, request }) => {
  await makeJob(request, "Goes with it");
  await signIn(page);
  await expect(page.getByRole("link", { name: "Live Case" })).toBeVisible();
  const other = await context.newPage();
  await other.goto("/jobs");
  await expect(other.getByRole("listitem", { name: "Goes with it" })).toBeVisible();

  await send(request, "put", `/projects/${projectId}/name`, { name: "Renamed Case" });
  await expect(page.getByRole("link", { name: "Renamed Case" })).toBeVisible(soon);
  await send(request, "delete", `/projects/${projectId}`);
  await expect(page.getByText("No projects yet.", { exact: false })).toBeVisible(soon);
  await expect(other.getByRole("listitem", { name: "Goes with it" })).toHaveCount(0, soon);
});

test("live: while cut off it says so, and reads again once back", async ({ page, request }) => {
  let cut = false;
  let open: WebSocketRoute | undefined;
  await page.routeWebSocket(/\/api\/v1\/live$/, (socket) => {
    if (cut) return void socket.close();
    socket.connectToServer();
    open = socket;
  });
  await signIn(page, "/materials");

  cut = true;
  await open!.close();
  await expect(page.getByRole("status").filter({ hasText: "Reconnecting…" })).toBeVisible();
  await send(request, "post", "/materials", { name: "Added while away", type: "PLA", presets: {} });
  await expect(page.getByText("Added while away")).toHaveCount(0);
  cut = false;
  await expect(page.getByRole("status").filter({ hasText: "Live" })).toBeVisible({ timeout: 20_000 });
  await expect(page.getByText("Added while away").first()).toBeVisible(soon);
});

test("live: what a machine says shows on its card as it says it, and nothing is asked for it", async ({ page, request }) => {
  const printer = (await send(request, "post", "/printers", { name: "Bench P1S", model: "Bambu Lab P1S", machinePreset: null })).id;
  const state = {
    activity: "IDLE", activityName: "IDLE", progressPercent: null, remainingMinutes: null, layer: null, totalLayers: null, jobName: null, fileName: null, nozzles: [], amsUnits: [], externalSpools: [],
    nozzleTemperature: null, bedTemperature: null, error: null, updatedAtEpochMillis: Date.now(),
  };
  const status = (change: object) => ({ machineId: "heron", machineName: "Heron", readAtEpochMillis: Date.now(), state: { ...state, ...change }, problem: null, printCode: null, lastHeardAtEpochMillis: null });
  let asked = 0;
  // No printer can be reached from a test, so there is one made up, which speaks over the real connection.
  await page.route(/\/api\/v1\/machines(\/|$)/, async (route) => {
    const url = route.request().url();
    if (url.endsWith("/ended-prints")) return route.fulfill({ json: [] });
    if (url.endsWith("/status")) { asked++; return route.fulfill({ json: status({}) }); }
    return route.fulfill({ json: { machines: [{ id: "heron", name: "Heron", printerId: printer, host: "192.0.2.10", serial: "01P00A000000000", fingerprint: "00".repeat(32), hasCode: true, issuerVerified: true }], statusUnavailable: null } });
  });
  let open: WebSocketRoute | undefined;
  await page.routeWebSocket(/\/api\/v1\/live$/, (socket) => { socket.connectToServer(); open = socket; });
  await signIn(page, "/machines");
  const card = page.getByRole("list", { name: "Machines" }).getByRole("listitem", { name: "Heron" });
  await expect(card).toContainText("Nothing printing.");
  await page.waitForLoadState("networkidle");
  asked = 0;
  open!.send(JSON.stringify({ type: "machineStatus", status: status({ activity: "PRINTING", progressPercent: 42, remainingMinutes: 72, jobName: "Cable clip" }) }));
  await expect(card).toContainText("Printing 42%", soon);
  await expect(card).toContainText("1h 12m left");
  await expect(page.getByText(/^Not live/)).toHaveCount(0);
  expect(asked).toBe(0);
});

test("live: signed in with a token there is no connection, and nothing is said of one", async ({ browser }) => {
  const context = await browser.newContext({ baseURL: `http://localhost:${port}` });
  const page = await context.newPage();
  let sockets = 0;
  page.on("websocket", () => sockets++);
  await signedIn(page, "/jobs");
  await expect(page.getByRole("heading", { name: "Jobs", exact: true })).toBeVisible();
  await page.waitForLoadState("networkidle");
  await expect(page.getByText(/^(Live|Reconnecting…)$/)).toHaveCount(0);
  expect(sockets).toBe(0);
  await context.close();
});
