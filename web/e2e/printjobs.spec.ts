// The web's jobs pages (D109). Jobs are made in the desktop app, so here they are made through the
// API, as it does. This runs after the journey, and uses names of its own.
import { createHash } from "node:crypto";
import fs from "node:fs";
import { expect, test } from "@playwright/test";
import type { APIRequestContext, Page } from "@playwright/test";
import { api, signedIn, slicerFile, token } from "./support";

test.describe.configure({ mode: "serial" });
// A request still on its way through a stand-in when the browser closes would fail a test that had passed.
test.afterEach(({ page }) => page.unrouteAll({ behavior: "ignoreErrors" }));

type Print = { status: string; id: string; code: string; printerId: string; machineId: string | null; machineName: string | null; plateName: string; copy: number };
type Job = { id: string; code: string; name: string; prints: Print[] };

const auth = () => ({ Authorization: `Bearer ${token()}` });
async function send(request: APIRequestContext, method: "post" | "put", url: string, data: unknown) {
  const response = await request[method](`/api/v1${url}`, { data, headers: auth() });
  expect(response.ok(), `${method} ${url}: ${await response.text()}`).toBeTruthy();
  return response.json();
}

let projectId = "";
let printerId = "";

async function makeJob(request: APIRequestContext, name: string, extra: { quantity?: number; orderRef?: string; note?: string; adjustments?: Record<string, string>; engines?: Record<string, string> } = {}): Promise<Job> {
  const quantity = extra.quantity ?? 1;
  const plates = ["Case", "Inserts"].map((plate) => ({ plate, copies: [{ count: quantity, printerId }] }));
  return send(request, "post", "/jobs", { projectId, name, ...extra, quantity, plates });
}

const slice = (request: APIRequestContext, job: Job, at: number) =>
  send(request, "put", `/jobs/${job.id}/prints/${job.prints[at].id}/slice`, {
    printerId, slice: { seconds: 4 * 3600 + 720, grams: 118.4, filamentGrams: [96.2, 22.2], fingerprint: "a".repeat(64), slicedOn: "Study Mac" },
  });
const setStatus = (request: APIRequestContext, job: Job, at: number, status: string, message?: string) =>
  send(request, "put", `/jobs/${job.id}/prints/${job.prints[at].id}/status`, { status, message });

/** No printer can be reached from a test, so which machine each print is on is made up on the way to the page. */
async function withMachines(page: Page) {
  const place = (job: Job) => ({ ...job, prints: job.prints.map((print, at) => {
    const right = at % 2 === 1;
    const heard = print.status === "PRINTING" ? { progress: 42, statusSource: "MACHINE" } : {};
    return { ...print, ...heard, machineId: right ? "right" : "left", machineName: right ? "Right P1S" : "Left P1S" };
  }) });
  await page.route(/\/api\/v1\/jobs(\?|\/[^/]+$|$)/, async (route) => {
    if (route.request().method() !== "GET") return route.continue();
    const response = await route.fetch();
    const body = await response.json();
    // Only one job is given machines in the lists, so that a filter by machine has something to leave out.
    const json = Array.isArray(body) ? body.map((job: Job) => (job.name === "Gift set" ? place(job) : job)) : place(body);
    await route.fulfill({ response, json });
  });
}

const shot = async (page: Page, name: string) => {
  if (!process.env.PRINTDESK_SHOTS) return;
  await page.waitForLoadState("networkidle");
  await page.screenshot({ path: `${process.env.PRINTDESK_SHOTS}/${name}.png`, fullPage: true });
};
const phone = { width: 390, height: 844 };
const desktop = { width: 1440, height: 900 };

/** Nothing may be wider than the window: on a phone that would mean scrolling sideways. */
const fits = async (page: Page) => expect(await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth)).toBeLessThanOrEqual(0);

let gift: Job;

test("jobs: none yet, here and on the project", async ({ page, request }) => {
  const imported = await request.post("/api/v1/imports?name=Travel_Case.3mf", { data: slicerFile(), headers: { ...auth(), "Content-Type": "application/octet-stream" } });
  expect(imported.ok()).toBeTruthy();
  const draft = await imported.json();
  const project = await send(request, "post", `/imports/${draft.id}/confirm`, {
    projectName: "Travel Case",
    slots: [{ filamentSlot: 1, name: "Body" }, { filamentSlot: 2, name: "Logo" }, { filamentSlot: 3, name: "Insert" }],
    jobs: [{ plateIndex: 1, name: "Case" }, { plateIndex: 2, name: "Inserts" }],
  });
  projectId = project.id;
  printerId = (await send(request, "post", "/printers", { name: "Jobs P1S", model: "Bambu Lab P1S", machinePreset: null })).id;
  const material = await send(request, "post", "/materials", { name: "Jobs PLA", type: "PLA", presets: {} });
  const color = async (name: string, hex: string) => (await send(request, "post", "/colors", { name, hex, materialId: material.id })).id;
  const [charcoal, orange, ash] = [await color("Charcoal", "#404145"), await color("Orange", "#F28C28"), await color("Ash Gray", "#9B9EA3")];
  const option = (slot: string, colorId: string) => ({ name: `${slot} color`, kind: "COLOR", slot, allowedColors: [colorId], defaultColor: colorId });
  await send(request, "put", `/projects/${projectId}/options`, { options: [option("Body", charcoal), option("Logo", orange), option("Insert", ash)] });

  await signedIn(page, "/jobs");
  await expect(page.getByText("There is nothing to print. New jobs are made in the desktop app.")).toBeVisible();
  await expect(page.getByRole("navigation").getByRole("link", { name: "Jobs", exact: true })).toBeVisible();
  await page.goto(`/projects/${projectId}`);
  await expect(page.getByRole("region", { name: "Jobs" })).toContainText("No jobs yet. Make one from this project in the desktop app.");
});

test("jobs: grouped by what they need, counted in the sidebar, and found by filter", async ({ page, request }) => {
  // Done: to be found on the other tab.
  const sample = await makeJob(request, "Shop sample");
  await setStatus(request, sample, 0, "DONE");
  await setStatus(request, sample, 1, "DONE");
  const stopped = await makeJob(request, "Smoke set", { orderRef: "1179" });
  await slice(request, stopped, 0);
  await slice(request, stopped, 1);
  await setStatus(request, stopped, 0, "DONE");
  await setStatus(request, stopped, 1, "ATTENTION", "Stopped on the printer at 61%");
  const failed = await makeJob(request, "Shop stock", { quantity: 2 });
  await send(request, "put", `/jobs/${failed.id}/prints/${failed.prints[0].id}/slice-failure`, { printerId, message: "The case does not fit the plate" });
  const sent = await makeJob(request, "Grape lid", { orderRef: "1183" });
  await slice(request, sent, 0);
  await slice(request, sent, 1);
  await setStatus(request, sent, 0, "SENT");
  await setStatus(request, sent, 1, "DONE");
  await makeJob(request, "Still slicing");
  gift = await makeJob(request, "Gift set", { quantity: 3, orderRef: "1182", note: "Gift wrap. Check the hinge before packing." });
  for (let at = 0; at < 6; at++) await slice(request, gift, at);
  await setStatus(request, gift, 0, "DONE");
  await setStatus(request, gift, 1, "PRINTING");
  await setStatus(request, gift, 3, "DONE");

  await page.setViewportSize(desktop);
  await withMachines(page);
  await signedIn(page, "/jobs");
  const group = (name: string) => page.getByRole("region", { name });
  // Ready comes before printing: a job with both waits for a person.
  await expect(group("Waiting for you").getByRole("listitem")).toHaveCount(3);
  await expect(group("Waiting for you").getByRole("link")).toHaveText(["Gift set", "Shop stock", "Smoke set"]);
  await expect(group("On the machines").getByRole("link")).toHaveText(["Grape lid"]);
  await expect(group("Slicing").getByRole("link")).toHaveText(["Still slicing"]);
  await expect(page.getByRole("navigation").getByRole("link", { name: /^Jobs/ })).toContainText("3 waiting");
  await expect(page.getByRole("button", { name: "Active 5" })).toHaveAttribute("aria-pressed", "true");
  await expect(page.getByRole("button", { name: "Done 1" })).toBeVisible();

  const row = page.getByRole("listitem", { name: "Gift set" });
  await expect(row).toContainText("Order 1182 · Gift wrap");
  await expect(row).toContainText("Case, Inserts × 3");
  await expect(row).toContainText("6 prints");
  await expect(row).toContainText("Left P1S, Right P1S");
  await expect(row).toContainText("Ready");
  await expect(row).toContainText("2 of 6 done · 3 ready to send");
  await expect(row).toContainText("25h 12m");
  await expect(row).toContainText("710.4 g");
  await expect(row.getByRole("img", { name: "Colors: Charcoal, Orange, Ash Gray" })).toBeVisible();
  await expect(page.getByRole("listitem", { name: "Smoke set" })).toContainText("Inserts: Stopped on the printer at 61%");
  await expect(page.getByRole("listitem", { name: "Shop stock" })).toContainText("Case: The case does not fit the plate");
  await shot(page, "jobs-list-desktop");

  const only = page.getByRole("main").getByRole("listitem");
  const find = page.getByLabel("Find a job");
  await find.fill("1183");
  await expect(only).toHaveCount(1);
  await find.fill(`${stopped.code}-2`);
  await expect(only).toHaveCount(1);
  await expect(only).toHaveAccessibleName("Smoke set");
  await find.fill("nothing like it");
  await expect(page.getByText("No active job matches.")).toBeVisible();
  await find.fill("");
  await page.getByLabel("Machine", { exact: true }).selectOption({ label: "Right P1S" });
  await expect(only).toHaveCount(1);
  await expect(only).toHaveAccessibleName("Gift set");
  await page.getByLabel("Machine", { exact: true }).selectOption({ label: "All machines" });
  await page.getByLabel("Project", { exact: true }).selectOption({ label: "Travel Case" });
  await expect(page.getByRole("button", { name: "Active 5" })).toBeVisible();

  await page.getByRole("button", { name: "Done 1" }).click();
  await expect(only).toHaveCount(1);
  await expect(only).toHaveAccessibleName("Shop sample");

  await page.setViewportSize(phone);
  await page.getByRole("button", { name: /^Active/ }).click();
  await expect(page.getByRole("listitem", { name: "Gift set" })).toBeVisible();
  await fits(page);
  await shot(page, "jobs-list-phone");
});

test("jobs: a job's page shows every copy, and its details can be changed", async ({ page }) => {
  await page.setViewportSize(desktop);
  await withMachines(page);
  await signedIn(page, "/jobs");
  // The whole row is pressed, not only the name.
  await page.getByRole("listitem", { name: "Gift set" }).click({ position: { x: 300, y: 20 } });
  await expect(page.getByRole("heading", { level: 1, name: "Gift set" })).toBeVisible();
  await expect(page.getByText("2 of 6 prints done · 1 printing · 3 ready to send")).toBeVisible();
  await expect(page.getByRole("list", { name: "Copies of Case" }).getByRole("listitem")).toHaveCount(3);
  await expect(page.getByRole("list", { name: "Copies of Inserts" }).getByRole("listitem")).toHaveCount(3);
  const first = page.getByRole("listitem", { name: "Case 1 of 3" });
  await expect(first).toContainText("Left P1S");
  await expect(first).toContainText(`${gift.code}-1`);
  await expect(first).toContainText("4h 12m · 118.4 g");
  await expect(first).toContainText("sliced on Study Mac");
  await expect(first).toContainText(/Finished at \d/);
  const options = page.getByRole("region", { name: "Options and colors" });
  await expect(options).toContainText("Jobs PLA Charcoal");
  await expect(options).toContainText("Version 1");
  await expect(page.getByText("Jobs are created and sent from the desktop app.")).toBeVisible();
  // The job said nothing of it, so it goes by the default.
  await expect(options).toContainText("Route layer starts around wallsOn by default, for plates whose recipe avoids crossing walls");
  await shot(page, "job-page-desktop");

  await expect(page.getByRole("listitem", { name: "Case 2 of 3" }).getByRole("progressbar", { name: "Printed" })).toHaveAttribute("value", "42");
  await page.setViewportSize(phone);
  // Loaded again at this width: a long picture taken straight after a resize comes out repeated.
  await page.reload();
  await expect(first).toBeVisible();
  await fits(page);
  await shot(page, "job-page-phone");
  await page.setViewportSize(desktop);

  const details = page.getByRole("region", { name: "Details" });
  await expect(details).toContainText("1182");
  await details.getByRole("button", { name: "Edit details" }).click();
  await details.getByLabel("Name", { exact: true }).fill("  ");
  await details.getByRole("button", { name: "Save" }).click();
  await expect(details.getByRole("alert")).toHaveText("a job needs a name");
  await details.getByLabel("Name", { exact: true }).fill("Gift set for Friday");
  await details.getByLabel("Order reference").fill("1190");
  await details.getByLabel("Note").fill("");
  await details.getByRole("button", { name: "Save" }).click();
  await expect(page.getByRole("heading", { level: 1, name: "Gift set for Friday" })).toBeVisible();
  await page.reload();
  await expect(details).toContainText("1190");
  await expect(details).toContainText("None");
});

test("jobs: a job's page says what its slicing adjustments were set to", async ({ page, request }) => {
  const job = await makeJob(request, "As the presets have it", { adjustments: { "route-layer-starts": "OFF" } });
  await page.setViewportSize(desktop);
  await signedIn(page, `/jobs/${job.id}`);
  await expect(page.getByRole("region", { name: "Options and colors" })).toContainText("Route layer starts around wallsOff");
  await shot(page, "job-page-adjustment-off");
  expect((await request.delete(`/api/v1/jobs/${job.id}`, { headers: auth() })).ok()).toBeTruthy();

  // In OrcaSlicer it depends on the printer's preset, so until a plate is sliced nobody knows.
  const orca = await makeJob(request, "All in OrcaSlicer", { engines: { Case: "orca", Inserts: "orca" } });
  await page.goto(`/jobs/${orca.id}`);
  const options = page.getByRole("region", { name: "Options and colors" });
  await expect(options).toContainText("Route layer starts around wallsOn by default, for plates whose recipe avoids crossing walls, unless the printer's preset already has it");
  await expect(page.getByText(/with OrcaSlicer$/)).toHaveCount(2);

  // Then it says what was done to each.
  const sliced = async (plate: string, outcome: Record<string, unknown>) => {
    const print = orca.prints.find((each) => each.plateName === plate)!;
    await send(request, "put", `/jobs/${orca.id}/prints/${print.id}/slice`, { printerId: print.printerId, slice: {
      seconds: 600, grams: 12, filamentGrams: [12], fingerprint: "b".repeat(64), slicedOn: "Study Mac", adjustments: [{ id: "route-layer-starts", ...outcome }],
    } });
  };
  await sliced("Case", { outcome: "APPLIED", machineSettings: { farthest_point_timelapse: "1" } });
  await sliced("Inserts", { outcome: "NOT_APPLICABLE", reason: "Not needed: Orca's printer presets already do this" });
  await page.reload();
  await expect(options).toContainText("Case: AppliedInserts: Not needed: Orca's printer presets already do this");
  await shot(page, "job-page-orca");
  expect((await request.delete(`/api/v1/jobs/${orca.id}`, { headers: auth() })).ok()).toBeTruthy();
});

test("jobs: sliced on the server, or why not, and its file can be had", async ({ page, request }) => {
  await page.setViewportSize(desktop);
  // This server has no slicer, which it says at once.
  const job: Job = await send(request, "post", "/jobs", {
    projectId, name: "On the server", quantity: 2, sliceOn: "SERVER", plates: ["Case", "Inserts"].map((plate) => ({ plate, copies: [{ count: 2, printerId }] })),
  });
  await signedIn(page, `/jobs/${job.id}`);
  const first = page.getByRole("listitem", { name: "Case 1 of 2" });
  await expect(first).toContainText("This server does not have Bambu Studio.");
  await expect(page.getByRole("button", { name: "Re-slice" })).toHaveCount(0);

  // A desktop slices one and sends the file.
  const file = Buffer.from("not really gcode");
  const print = job.prints.find((each) => each.plateName === "Case" && each.copy === 1)!;
  const at = `/api/v1/jobs/${job.id}/prints/${print.id}`;
  expect((await request.post(`${at}/reslice`, { headers: auth() })).ok()).toBeTruthy();
  await page.reload();
  await expect(first).toContainText("Waiting for a computer with the desktop app to slice it");
  const fingerprint = createHash("sha256").update(file).digest("hex");
  await send(request, "put", `/jobs/${job.id}/prints/${print.id}/slice`, { printerId, slice: { seconds: 600, grams: 12, filamentGrams: [12], fingerprint, slicedOn: "Study Mac" } });
  await page.reload();
  await expect(first).toContainText("no file on the server");
  expect((await request.put(`${at}/sliced`, { data: file, headers: { ...auth(), "Content-Type": "application/octet-stream" } })).ok()).toBeTruthy();
  await page.reload();
  const coming = page.waitForEvent("download");
  await first.getByRole("button", { name: "Download the sliced file of Case 1 of 2" }).click();
  const got = await coming;
  expect(got.suggestedFilename()).toMatch(new RegExp(`- Case ${print.code}\\.gcode\\.3mf$`));
  expect(fs.readFileSync((await got.path())!).equals(file)).toBeTruthy();

  // With a slicer there, which here is only said to be.
  await page.route("**/api/v1/slicing", (route) => route.fulfill({ json: { enabled: true, concurrency: 1, engines: [{ engine: "bambu", version: "2.9.2" }, { engine: "orca", version: "2.5.5" }] } }));
  const light = "Inserts was sliced for P1S at 12 g, where an earlier slice with the same presets took 140 g. Something is probably missing from it. If it is right, accept the lower weight.";
  await page.route(`**/api/v1/jobs/${job.id}`, async (route) => {
    const response = await route.fetch();
    const body: Job = await response.json();
    const prints = body.prints.map((each) => {
      if (each.plateName === "Case" && each.copy === 2) return { ...each, status: "SLICING", message: null };
      if (each.plateName === "Inserts" && each.copy === 1) return { ...each, tooLight: true, message: light };
      return each;
    });
    await route.fulfill({ response, json: { ...body, prints } });
  });
  await page.reload();
  await expect(page.getByRole("listitem", { name: "Case 2 of 2" })).toContainText("Slicing on the server");
  await expect(page.getByRole("button", { name: "Re-slice" })).toBeVisible();
  await expect(page.getByRole("button", { name: "Slice Inserts 2 of 2 again" })).toBeVisible();
  await shot(page, "job-page-server-slicing");
  await page.setViewportSize(phone);
  await page.reload();
  await expect(first).toBeVisible();
  await fits(page);
  await shot(page, "job-page-server-slicing-phone");
  await page.setViewportSize(desktop);
  const asked = page.waitForRequest((each) => each.method() === "POST" && each.url().includes("/reslice"));
  await page.getByRole("button", { name: "Accept the lower weight of Inserts 1 of 2" }).click();
  expect((await asked).url()).toContain("?on=server&anyWeight=true");
  await page.unrouteAll({ behavior: "wait" });
  expect((await request.delete(`/api/v1/jobs/${job.id}`, { headers: auth() })).ok()).toBeTruthy();
});

test("slicing on the server is switched and set on the printers page", async ({ page, request }) => {
  await signedIn(page, "/printers");
  const section = page.getByRole("region", { name: "Slicing on the server" });
  await expect(section).toContainText("This server has no slicer");
  await section.getByLabel("Plates at once").selectOption("2");
  await expect.poll(async () => (await request.get("/api/v1/slicing", { headers: auth() })).json()).toEqual({ enabled: true, concurrency: 2, engines: [] });
  // The box follows the server, so it changes a moment after the press: too late for uncheck().
  await section.getByLabel("Slice on the server").click();
  await expect(section.getByLabel("Slice on the server")).not.toBeChecked();
  await expect(section.getByLabel("Plates at once")).toBeDisabled();
  await page.reload();
  await expect(section.getByLabel("Slice on the server")).not.toBeChecked();
  await shot(page, "printers-server-slicing");
  await send(request, "put", "/slicing", { enabled: true, concurrency: 1 });
});

test("jobs: a status given by hand, then the whole job marked done, which moves it", async ({ page }) => {
  await signedIn(page, `/jobs/${gift.id}`);
  const copy = page.getByRole("listitem", { name: "Case 3 of 3" });
  const change = copy.getByRole("button", { name: "Status of Case 3 of 3: Ready. Change" });
  // Escape closes the menu and leaves the status alone.
  await change.click();
  await page.keyboard.press("Escape");
  await expect(copy.getByRole("group")).toHaveCount(0);
  await expect(change).toBeFocused();
  await change.click();
  await copy.getByRole("group").getByRole("button", { name: "Cancelled" }).click();
  await expect(copy.getByRole("button", { name: /Cancelled\. Change/ })).toBeVisible();
  await expect(copy).toContainText("set by hand");
  await expect(page.getByText("2 of 6 prints done · 1 printing · 2 ready to send · 1 cancelled")).toBeVisible();

  await page.getByRole("button", { name: "Mark done" }).click();
  await expect(page.getByText("Sets 3 unfinished prints to Done.")).toBeVisible();
  await page.getByRole("button", { name: "Really mark done?" }).click();
  await expect(page.getByText("5 of 6 prints done · 1 cancelled")).toBeVisible();
  await expect(page.getByRole("button", { name: "Mark done" })).toHaveCount(0);
  // The cancelled copy stays cancelled.
  await expect(copy.getByRole("button", { name: /Cancelled\. Change/ })).toBeVisible();

  await expect(page.getByRole("navigation").getByRole("link", { name: /^Jobs/ })).toContainText("2 waiting");
  await page.getByRole("link", { name: "← Jobs" }).click();
  await expect(page.getByRole("button", { name: "Active 4" })).toBeVisible();
  await page.getByRole("button", { name: "Done 2" }).click();
  await expect(page.getByRole("listitem", { name: "Gift set for Friday" })).toContainText("Done");
});

test("jobs: listed on their project, a page at a time, and deleted", async ({ page, request }) => {
  for (let n = 1; n <= 5; n++) await makeJob(request, `Extra ${n}`);
  await page.setViewportSize(desktop);
  await signedIn(page, `/projects/${projectId}`);
  const section = page.getByRole("region", { name: "Jobs" });
  const rows = section.getByRole("listitem");
  await expect(rows).toHaveCount(10);
  await expect(rows.first()).toHaveAccessibleName("Extra 5");
  await section.getByRole("button", { name: "Load more" }).click();
  await expect(rows).toHaveCount(11);
  await expect(section.getByRole("button", { name: "Load more" })).toHaveCount(0);
  await page.evaluate(() => window.scrollTo(0, 0));
  await shot(page, "project-jobs-desktop");
  await page.setViewportSize(phone);
  await page.reload();
  await expect(rows.first()).toBeVisible();
  await fits(page);
  await shot(page, "project-jobs-phone");
  await page.setViewportSize(desktop);

  await page.getByRole("button", { name: "Delete this project…" }).click();
  await expect(page.getByText("and every job made from it")).toBeVisible();

  await section.getByRole("link", { name: "Extra 5" }).click();
  await page.getByRole("button", { name: "Delete job" }).click();
  await expect(page.getByRole("heading", { name: "Extra 5" })).toBeVisible(); // one press does nothing by itself
  await page.getByRole("button", { name: "Really delete job?" }).click();
  await expect(page.getByRole("heading", { name: "Jobs", exact: true })).toBeVisible();
  await expect(page.getByRole("listitem", { name: "Extra 4" })).toBeVisible();
  await expect(page.getByRole("listitem", { name: "Extra 5" })).toHaveCount(0);

  await page.goto("/jobs/no-such-job");
  await expect(page.getByRole("status")).toHaveText("This job is not there any more.");
});

// No printer can be reached from a test, so what the machines say, and which one a print is on, is made up here.
test("machines: what each is at, what comes next and what it did last, and the same on the job's page", async ({ page, request }) => {
  const order = await makeJob(request, "Bench order", { quantity: 2 });
  for (const at of [0, 1, 2]) await slice(request, order, at);
  await setStatus(request, order, 0, "PRINTING");
  await setStatus(request, order, 1, "SENT");
  const earlier = await makeJob(request, "Earlier order");
  await slice(request, earlier, 0);
  await setStatus(request, earlier, 0, "DONE");

  // The two cases on Heron, the inserts on Magpie.
  const place = (job: Job) => (job.id !== order.id ? job : { ...job, prints: job.prints.map((print) => {
    const heron = print.plateName === "Case";
    const heard = print.status === "PRINTING" ? { progress: 42, statusSource: "MACHINE" } : {};
    return { ...print, ...heard, machineId: heron ? "heron" : "magpie", machineName: heron ? "Heron" : "Magpie" };
  }) });
  await page.route(/\/api\/v1\/jobs(\?|\/[^/]+$|$)/, async (route) => {
    if (route.request().method() !== "GET") return route.continue();
    const response = await route.fetch();
    const body = await response.json();
    await route.fulfill({ response, json: Array.isArray(body) ? body.map(place) : place(body) });
  });

  const tray = (position: number, subBrand?: string, colorHex?: string) =>
    ({ unit: 0, position, isEmpty: !subBrand, materialType: subBrand?.split(" ")[0] ?? null, subBrand: subBrand ?? null, colorHex: colorHex ?? null, filamentId: null, remainingPercent: null });
  const idle = {
    activity: "IDLE", activityName: "IDLE", progressPercent: null as number | null, remainingMinutes: null as number | null, layer: null as number | null, totalLayers: null as number | null, jobName: null as string | null, fileName: null,
    nozzles: [{ id: 0, diameterMm: 0.4, type: null }], nozzleTemperature: { celsius: 24, targetCelsius: 0 }, bedTemperature: { celsius: 23, targetCelsius: 0 }, error: null as { code: string; message: string | null } | null,
    amsUnits: [{ id: 0, humidity: null, temperatureCelsius: null, trays: [tray(0, "PLA Basic", "#161616"), tray(1, "PLA Matte", "#C9A24A"), tray(2, "PETG", "#1B6CA8"), tray(3)] }],
    externalSpools: [], updatedAtEpochMillis: Date.now(),
  };
  const printing = { ...idle, activity: "PRINTING", activityName: "RUNNING", progressPercent: 42, remainingMinutes: 72, layer: 84, totalLayers: 200, nozzleTemperature: { celsius: 220, targetCelsius: 220 }, bedTemperature: { celsius: 41, targetCelsius: 55 } };
  type Status = { state: typeof idle | null; problem?: { kind: string; message: string }; printCode?: string; lastHeardAtEpochMillis?: number };
  let says: Record<string, Status> = { heron: { state: idle }, magpie: { state: idle }, wren: { state: idle } };
  const asked: string[] = [];
  const machine = (id: string, name: string) => ({ id, name, printerId, host: "192.0.2.10", serial: "01P00A000000000", fingerprint: "00".repeat(32), hasCode: true, issuerVerified: true });
  await page.route(/\/api\/v1\/machines(\/|$)/, async (route) => {
    const path = new URL(route.request().url()).pathname.replace("/api/v1/machines", "");
    if (path === "") return route.fulfill({ json: { machines: [machine("heron", "Heron"), machine("magpie", "Magpie"), machine("wren", "Wren")], statusUnavailable: null } });
    if (path === "/ended-prints") {
      const { prints } = await (await route.fetch({ url: new URL(`/api/v1/jobs/${earlier.id}`, route.request().url()).href })).json() as Job;
      return route.fulfill({ json: [{ jobId: earlier.id, jobName: "Earlier order", projectName: "Pocket Case", quantity: 1, print: { ...prints[0], machineId: "wren", machineName: "Wren" } }] });
    }
    if (path.endsWith("/camera")) return route.fulfill({ status: 404, json: { error: "not found" } });
    if (path.endsWith("/lan-send")) return route.fulfill({ status: 404, json: { error: "not found" } });
    const id = path.split("/")[1];
    asked.push(id);
    return route.fulfill({ json: { machineId: id, machineName: id, readAtEpochMillis: Date.now(), problem: null, printCode: null, lastHeardAtEpochMillis: null, ...says[id] } });
  });

  await page.setViewportSize(desktop);
  await signedIn(page, "/machines");
  const card = (name: string) => page.getByRole("list", { name: "Machines" }).getByRole("listitem", { name, exact: true });
  await expect(page.getByText("3 idle")).toBeVisible();
  await expect(page.getByText(/^Not live, read at/)).toBeVisible();
  await expect(card("Wren").getByRole("region", { name: "Last prints" })).toContainText("Earlier order");
  await expect(card("Wren").getByRole("region", { name: "Up next" })).toContainText("No prints waiting for it.");
  await shot(page, "machines-now-idle");

  says = { ...says, heron: { state: { ...printing, jobName: `Case ${order.prints[0].code}` }, printCode: order.prints[0].code } };
  await page.reload();
  const heron = card("Heron");
  await expect(heron).toContainText("Printing 42%");
  await expect(heron).toContainText("Case 1 of 2");
  await expect(heron).toContainText(/Finishes .*at .+ · 1h 1[12]m left/);
  await expect(heron).toContainText("Layer 84 of 200");
  await expect(heron).toContainText("Bed 41 → 55 °C");
  await expect(heron.getByRole("region", { name: "Up next" }).getByRole("listitem")).toContainText(["Case 2 of 2"]);
  await expect(card("Magpie").getByRole("region", { name: "Up next" }).getByRole("listitem")).toContainText(["Inserts 1 of 2"]);
  await shot(page, "machines-now-printing");

  says = { ...says, magpie: { state: { ...printing, jobName: "Cable clip x12", progressPercent: 88, remainingMinutes: 9 } } };
  await page.reload();
  await expect(card("Magpie")).toContainText("Not from Printdesk: there is no print code in its name.");
  await expect(page.getByText("2 printing · 1 idle")).toBeVisible();
  await shot(page, "machines-now-foreign");

  says = {
    ...says,
    magpie: { state: { ...printing, activity: "PAUSED", activityName: "PAUSE", jobName: "Cable clip x12", progressPercent: 31, remainingMinutes: 95, error: { code: "0300-8004", message: "The filament ran out." } } },
    wren: { state: null, problem: { kind: "UNREACHABLE", message: "Could not reach port 8883 of 192.0.2.10. The printer is off." }, lastHeardAtEpochMillis: Date.now() - 42 * 60_000 },
  };
  await page.reload();
  await expect(card("Magpie")).toContainText("The filament ran out. (0300-8004)");
  await expect(card("Magpie")).toContainText("Paused · 1h 35m left once it resumes");
  await expect(card("Wren")).toContainText("It can't be reached on the network.");
  await expect(card("Wren")).toContainText("Last heard from");
  await expect(page.getByText("1 printing · 1 offline · 1 needs you")).toBeVisible();
  // Where a machine is and how it is signed in to is under Setup alone.
  await expect(page.getByText(/192\.0\.2|01P00/)).toHaveCount(0);
  await shot(page, "machines-now-trouble");
  await page.setViewportSize(phone);
  await fits(page);
  await shot(page, "machines-now-trouble-phone");
  await page.setViewportSize(desktop);
  await card("Wren").getByRole("button", { name: "Open setup for Wren" }).click();
  await expect(page.getByText("Could not reach port 8883 of 192.0.2.10.")).toBeVisible();
  await shot(page, "machines-setup");
  await page.getByRole("button", { name: "Now", exact: true }).click();

  // A printer that refused the code could shut Printdesk out if it were asked again and again.
  says = { ...says, wren: { state: null, problem: { kind: "NOT_AUTHORIZED", message: "The access code was not accepted." } } };
  await page.reload();
  await expect(card("Wren")).toContainText("Needs setup");
  await page.waitForLoadState("networkidle");
  asked.length = 0;
  await expect.poll(() => asked.filter((id) => id === "heron").length, { timeout: 20_000 }).toBe(1);
  expect(asked).not.toContain("wren");

  await heron.getByRole("link", { name: "Bench order" }).first().click();
  await expect(page.getByRole("heading", { name: "Bench order" })).toBeVisible();
  await expect(page.getByText(/^Printing now finishes .*at .+ · 8h 24m of printing still to start · 1 print not sliced yet$/)).toBeVisible();
  const cases = page.getByRole("list", { name: "Copies of Case" }).getByRole("listitem");
  await expect(cases.first()).toContainText(/Finishes .*at .+ · 1h 1[12]m left/);
  await expect(cases.nth(1)).toContainText(/Sent at .+, not started · takes about 4h 12m/);
  await expect(page.getByRole("list", { name: "Copies of Inserts" }).getByRole("listitem").first()).toContainText("Takes about 4h 12m");
  await shot(page, "job-page-timing");
  await page.setViewportSize(phone);
  await fits(page);
  await shot(page, "job-page-timing-phone");
});

test("jobs: only some parts of a plate, said wherever the print is named", async ({ page, request }) => {
  const draft = await (await request.post("/api/v1/imports?name=Parts_Case.3mf", { data: slicerFile("11", true), headers: { ...auth(), "Content-Type": "application/octet-stream" } })).json();
  const project = await send(request, "post", `/imports/${draft.id}/confirm`, {
    projectName: "Parts Case",
    slots: [{ filamentSlot: 1, name: "Body" }, { filamentSlot: 2, name: "Logo" }, { filamentSlot: 3, name: "Insert" }],
    jobs: [{ plateIndex: 2, name: "Inserts" }],
  });
  const orange = (await (await api(request).get("/colors")).json()).find((color: { name: string }) => color.name === "Orange").id;
  const option = (slot: string) => ({ name: `${slot} color`, kind: "COLOR", slot, allowedColors: [orange], defaultColor: orange });
  await send(request, "put", `/projects/${project.id}/options`, { options: ["Body", "Logo", "Insert"].map(option) });
  const make = (name: string, quantity: number) => send(request, "post", "/jobs", { projectId: project.id, name, quantity, plates: [{ plate: "Inserts", copies: [{ count: quantity, printerId }], parts: [{ name: "Lid insert" }] }] });
  const job = await make("A lid insert", 2);
  // Only the slot that the lid insert is in, and not that of the insert left out.
  expect(job.slots.map((slot: { slot: string }) => slot.slot)).toEqual(["Body"]);
  const refused = await api(request).post("/jobs", { projectId: project.id, name: "None", quantity: 1, plates: [{ plate: "Inserts", copies: [{ count: 1, printerId }], parts: [] }] });
  expect(refused.status()).toBe(422);

  await page.setViewportSize(desktop);
  await signedIn(page, "/jobs");
  await expect(page.getByRole("listitem", { name: "A lid insert" })).toContainText("Inserts · Lid insert only × 2");
  await page.goto(`/jobs/${job.id}`);
  await expect(page.getByRole("heading", { name: "Inserts · Lid insert only" })).toBeVisible();
  await expect(page.getByText("Prints Lid insert. Leaves out Insert.")).toBeVisible();
  await expect(page.getByRole("list", { name: "Copies of Inserts" }).getByRole("listitem")).toHaveCount(2);
  await shot(page, "job-parts-desktop");
  await page.setViewportSize(phone);
  await fits(page);
  await shot(page, "job-parts-phone");
});
