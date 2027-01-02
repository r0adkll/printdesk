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
type Place = { unit: number | null; position: number };
type Spool = { tray: Place; material: string | null; colorHex: string | null; isEmpty: boolean; left: number | null };
type Need = { number: number; colorHex: string; grams: number };
type How = { trays: ({ filament: number } & Place)[]; levelBed?: boolean; timelapse?: boolean };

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

const names: Record<string, string> = { "#161616": "Coal", "#C9A24A": "Brass", "#FFFFFF": "Chalk", "#B3261E": "Brick", "#1B6CA8": "Tide" };
const spool = (position: number, material: string | null, colorHex: string | null, left: number | null = null, unit: number | null = 0): Spool => ({ tray: { unit, position }, material, colorHex, isEmpty: false, left });
const empty = (position: number, unit = 0): Spool => ({ tray: { unit, position }, material: null, colorHex: null, isEmpty: true, left: null });
const nameOf = ({ unit, position }: Place) => (unit == null ? "the external spool" : `${"ABCD"[unit]}${position + 1}`);
const is = (a?: Place | null, b?: Place | null) => !!a && !!b && a.unit === b.unit && a.position === b.position;

/** What the server answers for prints in PLA, in few words: its own tests hold it to the rules. */
function planFor(needs: Need[], spools: Spool[], how: How) {
  const capital = (text: string) => text[0].toUpperCase() + text.slice(1);
  const isPla = (each: Spool) => !each.material || each.material.startsWith("PLA");
  const warned = (need: Need, each: Spool) => (!each.material ? `The machine does not know what is in ${nameOf(each.tray)}.` : each.colorHex === need.colorHex ? null : `${capital(nameOf(each.tray))} is another color: ${each.colorHex}.`);
  const against = (each: Spool) => (each.isEmpty ? `${nameOf(each.tray)} is empty.` : !isPla(each) ? `${nameOf(each.tray)} holds ${each.material}, not PLA.` : each.tray.unit == null && needs.length > 1 ? "The external spool can only be used by a print with one filament." : null);
  const trays = needs.map((need) => {
    const byHand = how.trays.find((each) => each.filament === need.number);
    return spools.find((each) => !against(each) && (byHand ? is(each.tray, byHand) : !!each.material && each.colorHex === need.colorHex))?.tray ?? null;
  });
  const free = spools.filter((each) => !against(each) && !trays.some((tray) => is(tray, each.tray))).length;
  const filaments = needs.map((need, at) => {
    const problem = trays[at] ? null : `Filament ${need.number} (PLA ${need.colorHex}) is in another color: ${spools.filter((each) => each.material && !against(each)).map((each) => `${each.colorHex} in ${nameOf(each.tray)}`).join(", ")}.`;
    return {
      number: need.number, materialType: "PLA", colorHex: need.colorHex, colorName: names[need.colorHex], grams: need.grams, tray: trays[at], trayName: trays[at] && nameOf(trays[at]!), problem, needsLoading: !trays[at] && !free,
      options: spools.map((each) => {
        const holder = needs.findIndex((_, other) => other !== at && is(trays[other], each.tray));
        const reason = against(each) ?? (holder < 0 ? null : `${nameOf(each.tray)} is taken by filament ${needs[holder].number}.`);
        return { tray: each.tray, name: nameOf(each.tray), material: each.material, colorHex: each.colorHex, isEmpty: each.isEmpty, canUse: !reason, warning: against(each) ? null : warned(need, each), reason, swapWith: !against(each) && holder >= 0 && trays[at] ? needs[holder].number : null };
      }),
    };
  });
  const units = [...new Set(spools.map((each) => each.tray.unit))];
  return {
    canSend: trays.every(Boolean), problems: filaments.flatMap((each) => each.problem ?? []), warnings: filaments.flatMap((each) => each.options.find((option) => is(option.tray, each.tray))?.warning ?? []), fileName: "x.gcode.3mf", sizeBytes: 5, filaments,
    loaded: units.map((unit) => ({ unit, name: unit == null ? "External spool" : `AMS ${unit + 1}`, slots: spools.filter((each) => each.tray.unit === unit).map((each) => ({ tray: each.tray, name: nameOf(each.tray), material: each.material, colorHex: each.colorHex, colorName: names[each.colorHex ?? ""] ?? null, remainingPercent: each.left, isEmpty: each.isEmpty })) })),
  };
}

/** Heron, to which the server may send, and Wren, to which it may not. */
async function withHeron(page: Page) {
  const world = {
    on: true, readiness: "ACCEPTS", explanation: "The machine says that it takes prints from other software: Developer Mode is on.", ended: false,
    print: {} as Record<string, unknown>,
    spools: [spool(0, "PLA Basic", "#161616", 82), spool(1, "PLA Matte", "#C9A24A", 54), spool(2, "PETG", "#C9A24A"), empty(3)],
    needs: [{ number: 1, colorHex: "#161616", grams: 50 }, { number: 2, colorHex: "#C9A24A", grams: 12.4 }] as Need[], against: [] as string[], warns: [] as string[], refuse: null as string | null, checks: [] as How[], sends: [] as How[], switches: [] as boolean[],
  };
  const machine = (id: string, name: string, lanSend: boolean) => ({ id, name, printerId, host: "192.0.2.10", serial: "01P00A000000000", fingerprint: "00".repeat(32), hasCode: true, issuerVerified: true, lanSend });
  const sending = (id: string) => ({ machineId: id, enabled: id === "heron" && world.on, readiness: world.readiness, explanation: world.explanation, offSinceMachineChanged: id === "heron" && world.ended });
  const place = (each: Job) => (each.id !== job.id ? each : { ...each, prints: each.prints.map((print, at) => ({
    ...print, machineId: at === 0 ? "heron" : "wren", machineName: at === 0 ? "Heron" : "Wren",
    slice: { ...(print.slice as object), file: { name: "x.gcode.3mf", sizeBytes: 5, slicedOn: "Study Mac" } }, ...(at === 0 ? world.print : {}),
  })) });
  const trays = (unit: number | null) => world.spools.filter((each) => each.tray.unit === unit).map((each) => ({ ...each.tray, isEmpty: each.isEmpty, materialType: each.material?.split(" ")[0] ?? null, subBrand: each.material, colorHex: each.colorHex, filamentId: null, remainingPercent: each.left }));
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
      nozzleTemperature: { celsius: 24, targetCelsius: 0 }, bedTemperature: { celsius: 23, targetCelsius: 0 }, error: null, externalSpools: trays(null), updatedAtEpochMillis: Date.now(),
      amsUnits: [0, 1].filter((unit) => trays(unit).length).map((id) => ({ id, humidity: null, temperatureCelsius: null, trays: trays(id) })),
    };
    return route.fulfill({ json: { machineId: id, machineName: id, readAtEpochMillis: Date.now(), state, problem: null, printCode: null, lastHeardAtEpochMillis: null } });
  });
  await page.route(/\/api\/v1\/jobs(\?|\/|$)/, async (route) => {
    const url = route.request().url();
    const how = route.request().method() === "POST" ? route.request().postDataJSON() as How : null;
    if (url.endsWith("/send-lan/check")) {
      world.checks.push(how!);
      const plan = planFor(world.needs, world.spools, how!);
      return route.fulfill({ json: { ...plan, canSend: plan.canSend && !world.against.length, problems: [...world.against, ...plan.problems], warnings: [...world.warns, ...plan.warnings] } });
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
  await expect(dialog.getByRole("listitem", { name: "Coal" })).toContainText(/A1.*PLA Basic · 82% left.*Matched automatically/);
  await expect(dialog.getByRole("listitem", { name: "Brass" })).toContainText(/PLA · 12\.4 g.*A2.*PLA Matte/);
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
  world.spools[1] = spool(1, "PLA Matte", "#FFFFFF");
  await signedIn(page, `/jobs/${job.id}`);
  await page.getByRole("button", { name: "Send Clip 1 of 1 from the server" }).click();
  const dialog = page.getByRole("dialog");
  await expect(dialog).toContainText("is in another color: #161616 in A1, #FFFFFF in A2.");
  const trays = dialog.getByRole("group", { name: "Choose the tray for Brass (filament 2, PLA)" });
  await dialog.getByLabel(/^The plate on Heron is clear/).check();
  const go = dialog.getByRole("button", { name: "Send to Heron" });
  await expect(go).toBeDisabled();
  // It can be reached, to hear why, and does nothing.
  const petg = trays.getByRole("button", { name: /^A3: PETG/ });
  await expect(petg).toHaveAttribute("aria-disabled", "true");
  await expect(petg).toHaveAccessibleDescription("A3 holds PETG, not PLA.");
  await petg.click({ force: true });
  await expect(go).toBeDisabled();
  await shot(page, "send-check-refused");
  await page.setViewportSize(phone);
  await fits(page);
  await shot(page, "send-check-refused-phone");
  await page.setViewportSize(desktop);
  await trays.getByRole("button", { name: /^A2: PLA Matte, Chalk/ }).click();
  await expect(dialog.getByText("A2 is another color: #FFFFFF.")).toHaveCount(1);
  await expect(trays).toHaveCount(0);
  await expect(go).toBeEnabled();
  await shot(page, "send-check-picked");
  await go.click();
  await expect(dialog).toHaveCount(0);
  expect(world.sends[0].trays).toEqual([{ filament: 2, unit: 0, position: 1 }]);
});

const twoUnits = [
  spool(0, "PLA Basic", "#161616", 82), spool(1, "PLA Matte", "#C9A24A", 54), spool(2, "PETG HF", "#1B6CA8", 30), empty(3),
  spool(0, "PLA Basic", "#FFFFFF", 97, 1), spool(1, "PLA Basic", "#B3261E", 12, 1), spool(2, null, null, null, 1), empty(3, 1), spool(254, "PLA", "#1B6CA8", null, null),
];

test("send: a tray is changed in the drawing of the AMS, with the keyboard too, and goes back to automatic", async ({ page }) => {
  await page.setViewportSize(desktop);
  const world = await withHeron(page);
  world.spools = twoUnits;
  world.needs.push({ number: 3, colorHex: "#B3261E", grams: 4.2 });
  await signedIn(page, `/jobs/${job.id}`);
  await page.getByRole("button", { name: "Send Clip 1 of 1 from the server" }).click();
  const dialog = page.getByRole("dialog");
  const card = (name: string) => dialog.getByRole("listitem", { name, exact: true }).getByRole("button");
  await expect(card("Brick")).toContainText("B2");
  await expect(dialog.getByRole("img", { name: "B2: PLA Basic, Brick, 12% left, used by filament 3" })).toBeVisible();
  await expect(dialog.getByRole("button", { name: "Reset to automatic" })).toHaveCount(0);
  await shot(page, "trays-automatic");

  await card("Brass").focus();
  await page.keyboard.press("Enter");
  const mine = dialog.getByRole("button", { name: /^A2: PLA Matte/ });
  await expect(mine).toBeFocused();
  await expect(mine).toHaveAttribute("aria-pressed", "true");
  await expect(dialog.getByText("The external spool can only be used by a print with one filament.").last()).toBeVisible();
  await shot(page, "trays-open");
  // Escape closes the trays and not the dialog.
  await page.keyboard.press("Escape");
  await expect(mine).toHaveCount(0);
  await expect(card("Brass")).toBeFocused();
  await page.keyboard.press("Enter");
  for (const at of ["A3", "A4", "B1"]) { await page.keyboard.press("Tab"); await expect(dialog.getByRole("button", { name: new RegExp(`^${at}:`) })).toBeFocused(); }
  await page.keyboard.press("Enter");
  await expect(card("Brass")).toContainText(/B1.*Another color/);
  await expect(card("Coal")).toContainText("Matched automatically");
  await expect(dialog.getByText("B1 is another color: #FFFFFF.")).toBeVisible();
  expect(world.checks.at(-1)!.trays).toEqual([{ filament: 2, unit: 1, position: 0 }]);
  await shot(page, "trays-another-color");

  // Brick has B2, and takes B1 for it.
  await card("Brass").click();
  await dialog.getByRole("button", { name: /^B2: PLA Basic/ }).click();
  await expect(card("Brick")).toContainText("B1");
  expect(world.checks.at(-1)!.trays).toEqual([{ filament: 2, unit: 1, position: 1 }, { filament: 3, unit: 1, position: 0 }]);
  await dialog.getByRole("button", { name: "Reset to automatic" }).click();
  await expect(card("Brass")).toContainText(/A2.*Matched automatically/);
  expect(world.checks.at(-1)!.trays).toEqual([]);

  await page.setViewportSize(phone);
  await fits(page);
  await shot(page, "trays-automatic-phone");
  await card("Brass").click();
  await expect(dialog.getByText("A3 holds PETG HF, not PLA.").first()).toBeVisible();
  await fits(page);
  await shot(page, "trays-open-phone");
});

test("send: a picked tray stays while it can be used, and is let go when its spool is taken out", async ({ page }) => {
  await page.setViewportSize(desktop);
  const world = await withHeron(page);
  world.spools = [...world.spools.slice(0, 2), spool(2, "PLA Basic", "#FFFFFF", 90), empty(3)];
  await signedIn(page, `/jobs/${job.id}`);
  await page.getByRole("button", { name: "Send Clip 1 of 1 from the server" }).click();
  const dialog = page.getByRole("dialog");
  const brass = dialog.getByRole("listitem", { name: "Brass", exact: true }).getByRole("button");
  await brass.click();
  await dialog.getByRole("button", { name: /^A3: PLA Basic/ }).click();
  await expect(brass).toContainText("A3");
  // A machine's state is read again by pressing the button, as this page has no live connection.
  world.spools = [...world.spools.slice(0, 3), spool(3, "PLA Basic", "#B3261E", 40)];
  await dialog.getByRole("button", { name: "Check again" }).click();
  await expect(dialog.getByRole("img", { name: /^A4: PLA Basic, Brick/ })).toBeVisible();
  await expect(brass).toContainText("A3");
  world.spools = [...world.spools.slice(0, 2), empty(2), world.spools[3]];
  await dialog.getByRole("button", { name: "Check again" }).click();
  await expect(dialog.getByText("A3 is empty. Brass was matched automatically again.")).toBeVisible();
  await expect(brass).toContainText(/A2.*Matched automatically/);
  expect(world.checks.at(-1)!.trays).toEqual([]);
  await shot(page, "trays-pick-lost");
});

test("send: more filaments than trays, and one from the external spool", async ({ page }) => {
  await page.setViewportSize(desktop);
  const world = await withHeron(page);
  world.needs.push({ number: 3, colorHex: "#B3261E", grams: 4.2 }, { number: 4, colorHex: "#FFFFFF", grams: 1 });
  await signedIn(page, `/jobs/${job.id}`);
  const button = page.getByRole("button", { name: "Send Clip 1 of 1 from the server" });
  await button.click();
  const dialog = page.getByRole("dialog");
  await expect(dialog).toContainText("The print needs 4 filaments, and Heron has trays for 2 of them.");
  await expect(dialog).toContainText("Load PLA in Brick and PLA in Chalk, then Check again.");
  await dialog.getByLabel(/^The plate on Heron is clear/).check();
  await expect(dialog.getByRole("button", { name: "Send to Heron" })).toBeDisabled();
  await shot(page, "trays-too-few");
  await dialog.getByRole("button", { name: "Cancel" }).click();

  world.needs = [world.needs[1]];
  world.spools = [world.spools[0], empty(1), ...world.spools.slice(2), spool(254, "PLA", "#C9A24A", null, null)];
  await button.click();
  const brass = dialog.getByRole("listitem", { name: "Brass", exact: true }).getByRole("button");
  await expect(brass).toContainText("External");
  await brass.click();
  await expect(dialog.getByRole("button", { name: /^External spool: PLA, Brass/ })).toBeFocused();
  await shot(page, "trays-external");
});

test("send: what is said of the machine and of the slice stands above the trays", async ({ page }) => {
  await page.setViewportSize(desktop);
  const world = await withHeron(page);
  world.warns = ["Heron says that no USB drive is plugged in. It needs one to receive files over the network."];
  await signedIn(page, `/jobs/${job.id}`);
  await page.getByRole("button", { name: "Send Clip 1 of 1 from the server" }).click();
  const dialog = page.getByRole("dialog");
  const above = async (text: string) => expect((await dialog.getByText(text).boundingBox())!.y).toBeLessThan((await dialog.getByRole("heading", { name: "Filaments and their trays" }).boundingBox())!.y);
  await expect(dialog.getByText(world.warns[0])).toBeVisible();
  await above(world.warns[0]);
  // A warning holds nothing back, and the wrong number of colors does.
  await dialog.getByLabel(/^The plate on Heron is clear/).check();
  const go = dialog.getByRole("button", { name: "Send to Heron" });
  await expect(go).toBeEnabled();
  world.needs = world.needs.slice(0, 1);
  world.against = ["This slice uses 1 filament, but the plate has parts in 4, so some would come out in the wrong color. Slice it again before sending it."];
  await dialog.getByRole("button", { name: "Check again" }).click();
  await expect(dialog.getByText(world.against[0])).toBeVisible();
  await above(world.against[0]);
  await expect(go).toBeDisabled();
  await shot(page, "trays-wrong-colors");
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
