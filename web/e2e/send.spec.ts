// Sending a print from the server (D118). No printer can be reached from a test, so the machine, what it
// says and what the server does with it are made up on the way to the page. The server's own tests send
// to a simulated printer.
import { expect, test } from "@playwright/test";
import type { APIRequestContext, Page } from "@playwright/test";
import { signedIn, slicerFile, token } from "./support";

test.describe.configure({ mode: "serial" });
test.afterEach(({ page }) => page.unrouteAll({ behavior: "ignoreErrors" }));

type Print = { id: string; plateName: string; status: string } & Record<string, unknown>;
type Job = { id: string; name: string; prints: Print[] };
type How = { trays: { filament: number; unit: number; position: number }[]; levelBed?: boolean; timelapse?: boolean };

const auth = () => ({ Authorization: `Bearer ${token()}` });
async function send(request: APIRequestContext, method: "post" | "put" | "delete", url: string, data?: unknown) {
  const response = await request[method](`/api/v1${url}`, { data, headers: auth() });
  expect(response.ok(), `${method} ${url}: ${await response.text()}`).toBeTruthy();
  return response.status() === 204 ? null : response.json();
}
const shot = async (page: Page, name: string) => {
  if (!process.env.PRINTDESK_SHOTS) return;
  await page.waitForLoadState("networkidle");
  await page.screenshot({ path: `${process.env.PRINTDESK_SHOTS}/${name}.png` });
};
const phone = { width: 390, height: 844 };
const desktop = { width: 1440, height: 900 };
const fits = async (page: Page) => expect(await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth)).toBeLessThanOrEqual(0);

let printerId = "";
let job: Job;

test.beforeAll(async ({ request }) => {
  const imported = await request.post("/api/v1/imports?name=Cable_Clip.3mf", { data: slicerFile(), headers: { ...auth(), "Content-Type": "application/octet-stream" } });
  const draft = await imported.json();
  const project = await send(request, "post", `/imports/${draft.id}/confirm`, {
    projectName: "Cable Clip", slots: [{ filamentSlot: 1, name: "Body" }, { filamentSlot: 2, name: "Logo" }, { filamentSlot: 3, name: "Insert" }],
    jobs: [{ plateIndex: 1, name: "Clip" }, { plateIndex: 2, name: "Base" }],
  });
  printerId = (await send(request, "post", "/printers", { name: "Send P1S", model: "Bambu Lab P1S", machinePreset: null })).id;
  const material = await send(request, "post", "/materials", { name: "Send PLA", type: "PLA", presets: {} });
  const color = async (name: string, hex: string) => (await send(request, "post", "/colors", { name, hex, materialId: material.id })).id;
  const ids = [await color("Coal", "#161616"), await color("Brass", "#C9A24A"), await color("Slate", "#5A6470")];
  await send(request, "put", `/projects/${project.id}/options`, { options: ["Body", "Logo", "Insert"].map((slot, at) => ({ name: `${slot} color`, kind: "COLOR", slot, allowedColors: [ids[at]], defaultColor: ids[at] })) });
  job = await send(request, "post", "/jobs", { projectId: project.id, name: "Desk order", quantity: 1, plates: ["Clip", "Base"].map((plate) => ({ plate, copies: [{ count: 1, printerId }] })) });
  for (const print of job.prints) await send(request, "put", `/jobs/${job.id}/prints/${print.id}/slice`, { printerId, slice: { seconds: 2700, grams: 62.4, filamentGrams: [50, 12.4], fingerprint: "a".repeat(64), slicedOn: "Study Mac" } });
});
test.afterAll(async ({ request }) => { await send(request, "delete", `/jobs/${job.id}`); });

/** Heron, to which the server may send, and Wren, to which it may not. */
async function withHeron(page: Page) {
  const option = (position: number, material: string | null, colorHex: string | null, canUse = true, warning: string | null = null) =>
    ({ tray: { unit: 0, position }, name: `A${position + 1}`, material, colorHex, isEmpty: false, canUse, warning });
  const world = {
    on: true, readiness: "ACCEPTS", explanation: "The machine says that it takes prints from other software: Developer Mode is on.", ended: false,
    print: {} as Record<string, unknown>, gold: true, refuse: null as string | null, checks: [] as How[], sends: [] as How[], switches: [] as boolean[],
  };
  const machine = (id: string, name: string, lanSend: boolean) => ({ id, name, printerId, host: "192.0.2.10", serial: "01P00A000000000", fingerprint: "00".repeat(32), hasCode: true, issuerVerified: true, lanSend });
  const sending = (id: string) => ({ machineId: id, enabled: id === "heron" && world.on, readiness: world.readiness, explanation: world.explanation, offSinceMachineChanged: id === "heron" && world.ended });
  const place = (each: Job) => (each.id !== job.id ? each : { ...each, prints: each.prints.map((print, at) => ({
    ...print, machineId: at === 0 ? "heron" : "wren", machineName: at === 0 ? "Heron" : "Wren",
    slice: { ...(print.slice as object), file: { name: "x.gcode.3mf", sizeBytes: 5, slicedOn: "Study Mac" } }, ...(at === 0 ? world.print : {}),
  })) });
  const tray = (position: number, subBrand: string, colorHex: string) => ({ unit: 0, position, isEmpty: false, materialType: subBrand.split(" ")[0], subBrand, colorHex, filamentId: null, remainingPercent: null });
  await page.route(/\/api\/v1\/machines(\/|$)/, async (route) => {
    const path = new URL(route.request().url()).pathname.replace("/api/v1/machines", "");
    const id = path.split("/")[1];
    if (path === "") return route.fulfill({ json: { machines: [machine("heron", "Heron", world.on), machine("wren", "Wren", false)], statusUnavailable: null } });
    if (path === "/ended-prints") return route.fulfill({ json: [] });
    if (path.endsWith("/camera")) return route.fulfill({ status: 404, json: { error: "not found" } });
    if (path.endsWith("/lan-send")) {
      if (route.request().method() === "PUT") { world.on = route.request().postDataJSON().enabled; world.switches.push(world.on); world.ended = false; }
      return route.fulfill({ json: sending(id) });
    }
    const state = {
      activity: "IDLE", activityName: "IDLE", progressPercent: null, remainingMinutes: null, layer: null, totalLayers: null, jobName: null, fileName: null, nozzles: [{ id: 0, diameterMm: 0.4, type: null }],
      nozzleTemperature: { celsius: 24, targetCelsius: 0 }, bedTemperature: { celsius: 23, targetCelsius: 0 }, error: null, externalSpools: [], updatedAtEpochMillis: Date.now(),
      amsUnits: [{ id: 0, humidity: null, temperatureCelsius: null, trays: [tray(0, "PLA Basic", "#161616"), tray(1, "PLA Matte", world.gold ? "#C9A24A" : "#FFFFFF"), tray(2, "PETG", "#C9A24A")] }],
    };
    return route.fulfill({ json: { machineId: id, machineName: id, readAtEpochMillis: Date.now(), state, problem: null, printCode: null, lastHeardAtEpochMillis: null } });
  });
  await page.route(/\/api\/v1\/jobs(\?|\/|$)/, async (route) => {
    const url = route.request().url();
    const how = route.request().method() === "POST" ? route.request().postDataJSON() as How : null;
    if (url.endsWith("/send-lan/check")) {
      world.checks.push(how!);
      const picked = how!.trays.find((each) => each.filament === 2);
      const tray2 = picked ? { unit: picked.unit, position: picked.position } : world.gold ? { unit: 0, position: 1 } : null;
      const other = (at: number, hex: string) => `A${at} is another color: ${hex}.`;
      const second = world.gold ? option(1, "PLA Matte", "#C9A24A") : option(1, "PLA Matte", "#FFFFFF", true, other(2, "#FFFFFF"));
      return route.fulfill({ json: {
        canSend: !!tray2, problems: tray2 ? [] : ["Filament 2 (PLA #C9A24A) is in another color: #161616 in A1, #FFFFFF in A2."], warnings: picked && !world.gold ? [other(2, "#FFFFFF")] : [], fileName: "x.gcode.3mf", sizeBytes: 5,
        filaments: [
          { number: 1, materialType: "PLA", colorHex: "#161616", tray: { unit: 0, position: 0 }, trayName: "A1", options: [option(0, "PLA Basic", "#161616"), option(1, "PLA Matte", "#FFFFFF", true, other(2, "#FFFFFF")), option(2, "PETG", "#C9A24A", false)] },
          { number: 2, materialType: "PLA", colorHex: "#C9A24A", tray: tray2, trayName: null, options: [option(0, "PLA Basic", "#161616", true, other(1, "#161616")), second, option(2, "PETG", "#C9A24A", false)] },
        ],
      } });
    }
    if (url.endsWith("/send-lan")) {
      world.sends.push(how!);
      if (world.refuse) return route.fulfill({ status: 409, json: { error: world.refuse } });
      world.print = { lanSend: { stage: "UPLOADING", percent: 0 } };
      return route.fulfill({ status: 202, json: place(await (await route.fetch({ url: url.replace(/\/prints\/.*/, ""), method: "GET", postData: "" })).json()) });
    }
    if (route.request().method() !== "GET") return route.continue();
    const response = await route.fetch();
    const body = await response.json();
    await route.fulfill({ response, json: Array.isArray(body) ? body.map(place) : body.prints ? place(body) : body });
  });
  return world;
}

test("send: switched on under Setup after saying what it takes, and shown on the machine's card", async ({ page }) => {
  await page.setViewportSize(desktop);
  const world = await withHeron(page);
  world.on = false;
  await signedIn(page, "/machines");
  await expect(page.getByRole("heading", { name: "Heron" })).toBeVisible();
  await expect(page.getByText("Sends from server")).toHaveCount(0);
  await page.getByRole("button", { name: "Setup" }).click();
  const control = page.getByRole("switch", { name: "Send from the server to Heron" });
  await expect(control).not.toBeChecked();
  await expect(page.getByText("Off. Prints for it are sent from the desktop app.")).toHaveCount(2);
  await shot(page, "send-switch-off");

  await control.click();
  const dialog = page.getByRole("dialog", { name: "Send prints to Heron from the server?" });
  await expect(dialog).toContainText("switch on LAN Only Mode and then Developer Mode");
  await expect(dialog).toContainText("The Handy app");
  await expect(dialog).toContainText("Pause or stop a print");
  await shot(page, "send-switch-explained");
  await page.setViewportSize(phone);
  await fits(page);
  await shot(page, "send-switch-explained-phone");
  await page.setViewportSize(desktop);
  await dialog.getByRole("button", { name: "Cancel" }).click();
  await expect(control).not.toBeChecked();
  expect(world.switches).toEqual([]);

  await control.click();
  await dialog.getByRole("button", { name: "Switch on" }).click();
  await expect(control).toBeChecked();
  await expect(page.getByText("Accepts prints")).toBeVisible();
  await shot(page, "send-switch-accepts");
  await page.setViewportSize(phone);
  await fits(page);
  await shot(page, "send-switch-accepts-phone");
  await page.setViewportSize(desktop);
  await page.getByRole("button", { name: "Now" }).click();
  await expect(page.getByText("Sends from server")).toHaveCount(1);
  await shot(page, "send-badge");

  // What the machine says later.
  for (const [readiness, explanation, words] of [
    ["REFUSES", "The machine only takes prints from Bambu Lab's own software. Printdesk can send to it when it is in LAN-only mode with Developer Mode switched on.", "Refuses prints"],
    ["UNKNOWN", "This machine does not say whether Developer Mode is on. Sending a print will tell.", "Can't tell whether it accepts prints"],
  ]) {
    Object.assign(world, { readiness, explanation });
    await page.reload();
    await page.getByRole("button", { name: "Setup" }).click();
    await expect(page.getByText(words)).toBeVisible();
    await shot(page, `send-switch-${readiness.toLowerCase()}`);
  }
  await control.click();
  await expect(control).not.toBeChecked();
  expect(world.switches).toEqual([true, false]);
  world.ended = true;
  await page.reload();
  await page.getByRole("button", { name: "Setup" }).click();
  await expect(page.getByText("The server switched this off, because the machine's serial number or certificate changed.")).toBeVisible();
  await shot(page, "send-switch-ended");
});

test("send: a check with the trays, then one send, and how far it is", async ({ page }) => {
  await page.setViewportSize(desktop);
  const world = await withHeron(page);
  await signedIn(page, `/jobs/${job.id}`);
  const row = page.getByRole("listitem", { name: "Clip 1 of 1" });
  const button = page.getByRole("button", { name: "Send Clip 1 of 1 from the server" });
  await expect(button).toBeVisible();
  // Wren's print is sent from the desktop app, as before.
  await expect(page.getByRole("button", { name: /from the server$/ })).toHaveCount(1);
  await shot(page, "send-job-before");
  await button.click();
  const dialog = page.getByRole("dialog", { name: "Before you send Clip" });
  await expect(dialog).toContainText("Idle");
  await expect(dialog.getByRole("listitem", { name: "Coal" })).toContainText("A1PLA Basic");
  await expect(dialog.getByRole("listitem", { name: "Brass" })).toContainText("A2PLA Matte");
  const go = dialog.getByRole("button", { name: "Send to Heron" });
  await expect(go).toBeDisabled();
  await shot(page, "send-check");
  await page.setViewportSize(phone);
  await fits(page);
  await shot(page, "send-check-phone");
  await page.setViewportSize(desktop);
  await dialog.getByLabel("Record a timelapse").check();
  await dialog.getByLabel(/^The plate on Heron is clear/).check();
  await go.click();
  await expect(dialog).toHaveCount(0);
  expect(world.sends).toEqual([{ trays: [], levelBed: true, timelapse: true }]);
  await expect(button).toHaveCount(0);

  // This page has no live connection, so it asks every other second until it is over.
  world.print = { lanSend: { stage: "UPLOADING", percent: 42 } };
  await expect(row).toContainText("Uploading to Heron · 42%", { timeout: 4_000 });
  await expect(row).toContainText("Sending");
  await shot(page, "send-uploading");
  await page.setViewportSize(phone);
  await fits(page);
  await shot(page, "send-uploading-phone");
  await page.setViewportSize(desktop);
  world.print = { lanSend: { stage: "STARTING", percent: 100 } };
  await expect(row).toContainText("Starting · waiting for Heron to begin", { timeout: 4_000 });
  await shot(page, "send-starting");
  world.print = { status: "SENT", sentOverLan: true, sentAtEpochMillis: Date.now() };
  await expect(row).toContainText(/Sent from the server at \d+:\d\d [AP]M · takes about 45m/, { timeout: 4_000 });
  await expect(row).not.toContainText("not started");
  await shot(page, "send-sent");
});

test("send: where the server will not guess, a person picks the tray, but never another plastic", async ({ page }) => {
  await page.setViewportSize(desktop);
  const world = await withHeron(page);
  world.gold = false;
  await signedIn(page, `/jobs/${job.id}`);
  await page.getByRole("button", { name: "Send Clip 1 of 1 from the server" }).click();
  const dialog = page.getByRole("dialog");
  await expect(dialog).toContainText("is in another color: #161616 in A1, #FFFFFF in A2.");
  const trays = dialog.getByRole("group", { name: "Tray for Brass" });
  await dialog.getByLabel(/^The plate on Heron is clear/).check();
  const go = dialog.getByRole("button", { name: "Send to Heron" });
  await expect(go).toBeDisabled();
  await expect(trays.getByRole("radio", { name: /^A3/ })).toBeDisabled();
  await shot(page, "send-check-refused");
  await page.setViewportSize(phone);
  await fits(page);
  await shot(page, "send-check-refused-phone");
  await page.setViewportSize(desktop);
  await trays.getByText("PLA Matte").click();
  await expect(dialog.getByText("A2 is another color: #FFFFFF.")).toHaveCount(1);
  await expect(trays).toHaveCount(0);
  await expect(go).toBeEnabled();
  await shot(page, "send-check-picked");
  await go.click();
  await expect(dialog).toHaveCount(0);
  expect(world.sends[0].trays).toEqual([{ filament: 2, unit: 0, position: 1 }]);
});

test("send: a print that was not sent says why, and can be tried again", async ({ page }) => {
  await page.setViewportSize(desktop);
  const world = await withHeron(page);
  world.refuse = "Heron is busy with another print.";
  await signedIn(page, `/jobs/${job.id}`);
  const row = page.getByRole("listitem", { name: "Clip 1 of 1" });
  await page.getByRole("button", { name: "Send Clip 1 of 1 from the server" }).click();
  const dialog = page.getByRole("dialog");
  await dialog.getByLabel(/^The plate on Heron is clear/).check();
  await dialog.getByRole("button", { name: "Send to Heron" }).click();
  await expect(dialog.getByRole("alert")).toContainText("Heron is busy with another print.");
  await dialog.getByRole("button", { name: "Cancel" }).click();
  await expect(row).toContainText("Heron is busy with another print.");
  await expect(row.getByText("Try again")).toBeVisible();

  const why = "Heron has the file, but did not show within 90 seconds that it began to print. Look at the machine before sending again: it may still start. If it does nothing at all, Developer Mode is probably off.";
  world.refuse = null;
  world.print = { message: why };
  await page.reload();
  await expect(row).toContainText(why);
  await expect(row).toContainText("Ready");
  await shot(page, "send-failed");
  await page.setViewportSize(phone);
  await fits(page);
  await shot(page, "send-failed-phone");
  await page.getByRole("button", { name: "Try again: send Clip 1 of 1 from the server" }).click();
  await expect(dialog).toBeVisible();
});
