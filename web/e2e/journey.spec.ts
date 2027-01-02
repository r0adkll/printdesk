// One journey, in order, on one server: from an empty library to a project that is ready to print.
import { expect, test } from "@playwright/test";
import type { Locator } from "@playwright/test";
import { api, preset, signedIn, slicerFile, token } from "./support";

/** A line of the "Ready to print?" card, such as a slot with its color or a job with its printer. */
const line = (ready: Locator, ...words: string[]) => ready.getByRole("listitem").filter({ hasText: new RegExp("^" + words.join("\\s*")) });

test.describe.configure({ mode: "serial" });
// A request still on its way through a stand-in when the browser closes would fail a test that had passed.
test.afterEach(({ page }) => page.unrouteAll({ behavior: "ignoreErrors" }));

test("signing in with a token: a wrong one is refused, the right one opens the app", async ({ page }) => {
  await page.goto("/");
  await page.getByLabel("API token").fill("pd_wrong");
  await page.getByRole("button", { name: "Continue" }).click();
  await expect(page.getByRole("alert")).toContainText("That token was not accepted");

  await page.getByLabel("API token").fill(token());
  await page.getByRole("button", { name: "Continue" }).click();
  await expect(page.getByRole("heading", { name: "Projects" })).toBeVisible();
  await expect(page.getByText("No projects yet.")).toBeVisible();
});

test("a file that is not a slicer project is refused with the server's reason", async ({ page }) => {
  await signedIn(page, "/imports");
  await page.getByLabel("Slicer file").setInputFiles({ name: "notes.3mf", mimeType: "application/octet-stream", buffer: Buffer.from("hello") });
  await expect(page.getByRole("alert")).toHaveText("notes.3mf was not imported: the file is neither a 3mf nor an STL");
});

test("importing a slicer file: review, name what matters, create the project", async ({ page }) => {
  await signedIn(page, "/imports");
  await page.getByLabel("Slicer file").setInputFiles({ name: "Pocket_Case-v2.3mf", mimeType: "application/octet-stream", buffer: slicerFile() });
  await expect(page.getByRole("heading", { name: "Review import" })).toBeVisible();

  // Guesses: the project from the file name, jobs from plate names, a slot when its parts share one name.
  await expect(page.getByLabel("Project name")).toHaveValue("Pocket Case v2");
  const jobs = page.getByPlaceholder("Case and lid");
  await expect(jobs).toHaveCount(2);
  await expect(jobs.first()).toHaveValue("Case plate");
  const slots = page.getByPlaceholder("Slot name, such as Body");
  await expect(slots).toHaveCount(3);
  await expect(slots.first()).toHaveValue("Case_Body");
  await expect(slots.nth(1)).toHaveValue("Logo");
  await expect(page.getByLabel("Keep plate 3")).toBeDisabled();

  // Gaps are pointed out only once a submit is tried, and the message goes away with the fix.
  await expect(page.getByRole("alert")).toHaveCount(0);
  await page.getByRole("button", { name: "Create project" }).click();
  await expect(page.getByRole("alert")).toHaveText("Give every kept plate a name.");
  await slots.first().fill("");
  await jobs.nth(1).fill("Inserts");
  await expect(page.getByRole("alert")).toHaveText("Name every slot the kept plates print with.");
  await slots.first().fill("Body");
  await expect(page.getByRole("alert")).toHaveCount(0);
  await jobs.first().fill("Case and lid");
  await page.getByLabel("Project name").fill("Pocket Case");

  await page.getByRole("button", { name: "Create project" }).click();
  await expect(page.getByRole("heading", { name: "Pocket Case" })).toBeVisible();
  await expect(page.getByText("slot 'Body' has no color: choose the material it is printed in")).toBeVisible();
  await expect(page.getByRole("button", { name: "Plate Case and lid", exact: true })).toContainText("needs a recipe");

  // The draft is used up: it no longer waits for review.
  await page.getByRole("navigation").getByRole("link", { name: "Import" }).click();
  await expect(page.getByText("Waiting for review")).toHaveCount(0);
});

test("colors: add, refuse a duplicate and a bad shade, rename", async ({ page }) => {
  // The old address still works: it lands on the colors that have no material, which is all of them so far.
  await signedIn(page, "/colors");
  await expect(page.getByRole("heading", { name: "Colors with no material" })).toBeVisible();
  const add = async (name: string, hex: string) => {
    await page.getByLabel("Name of new color").fill(name);
    await page.getByLabel("Hex value of new color").fill(hex);
    await page.getByRole("button", { name: "Add color" }).click();
  };
  for (const [name, hex] of [["Black", "#1B1B1D"], ["Purple", "#5E43B7"], ["Gold", "#C9A24A"], ["Pink", "#F930F3"]]) {
    await add(name, hex);
    await expect(page.getByLabel(`Name of ${name}`)).toBeVisible();
  }
  await add("black", "#000000");
  await expect(page.getByRole("alert")).toHaveText("there is already a color named 'black'");
  await add("Teal", "teal");
  await expect(page.getByRole("alert")).toHaveText("'teal' is not a color like #1B1B1D");

  await page.getByLabel("Name of Pink").fill("Hot Pink");
  await page.getByLabel("Name of Pink").locator("xpath=ancestor::form").getByRole("button", { name: "Save" }).click();
  await expect(page.getByLabel("Name of Hot Pink")).toBeVisible();
});

test("materials for the colors: made by hand, and each color given one", async ({ page }) => {
  await signedIn(page, "/materials");
  for (const [name, type] of [["PLA", "PLA"], ["TPU", "TPU"]]) {
    await page.getByRole("button", { name: "New material" }).click();
    await page.getByLabel("Name of new material").fill(name);
    await page.getByLabel("Type of new material").fill(type);
    await page.getByRole("button", { name: "Add", exact: true }).click();
    await expect(page.getByLabel(`Name of ${name}`)).toBeVisible();
  }
  // Each color is given its material; it then leaves the ones that have none and joins the material's own.
  const loose = page.getByRole("button", { name: "Colors with no material" });
  await loose.click();
  for (const [color, material] of [["Black", "PLA"], ["Purple", "PLA"], ["Gold", "PLA"], ["Hot Pink", "TPU"]]) {
    await page.getByRole("button", { name: `Edit ${color}` }).click();
    await page.getByLabel(`Material of ${color}`).selectOption({ label: material });
    await page.getByLabel(`Name of ${color}`).locator("xpath=ancestor::form").getByRole("button", { name: "Save" }).click();
    await expect(page.getByRole("button", { name: `Edit ${color}` })).toHaveCount(0);
  }
  await expect(loose).toContainText("0 colors");
  await page.getByRole("button", { name: "Material PLA" }).click();
  await expect(page.getByRole("region", { name: "Colors of PLA" }).getByRole("button", { name: /^Edit / })).toHaveCount(3);
});

test("the project editor: slots take materials, a choice between plates is a grid, a colorway is saved", async ({ page }) => {
  await signedIn(page, "/projects");
  await page.getByRole("link", { name: /Pocket Case/ }).click();
  const part = (name: string) => page.getByRole("button", { name, exact: true });
  const ready = page.locator("section[aria-labelledby=ready]");

  // A slot is printed in a material and then offers every color of it.
  await expect(part("Slot Body")).toContainText("needs a material");
  await page.getByRole("group", { name: "Materials for Body" }).getByRole("button", { name: "PLA" }).click();
  const body = page.getByRole("group", { name: "Colors offered for Body" });
  await expect(body.getByRole("checkbox")).toHaveCount(3);
  await expect(part("Slot Body")).toContainText("3 colors");
  // One is left out of this project; the rest stay.
  await body.getByRole("checkbox", { name: "Gold" }).click();
  await expect(body.getByRole("checkbox", { name: "Gold" })).not.toBeChecked();
  await expect(page.getByText("Offers 2 colors, with 1 left out.")).toBeVisible();

  await part("Slot Logo").click();
  await page.getByRole("group", { name: "Materials for Logo" }).getByRole("button", { name: "PLA" }).click();
  // The default is picked in a dialog with a search: typing narrows it, and Enter takes the first.
  await page.getByRole("button", { name: "Default color for Logo" }).click();
  const picker = page.getByRole("dialog", { name: "Default color for Logo" });
  const found = picker.getByRole("listbox", { name: "Colors" }).getByRole("option");
  await expect(found).toHaveCount(3);
  await picker.getByLabel("Search colors").fill("pla go");
  await expect(found).toHaveCount(1);
  await picker.getByLabel("Search colors").press("Enter");
  await expect(picker).toHaveCount(0);
  await expect(page.getByRole("button", { name: "Default color for Logo" })).toContainText("Gold");
  await part("Slot Insert").click();
  // A material can also be found by search, in a picker that stays open while several are ticked.
  await page.getByRole("button", { name: "Find a material…" }).click();
  const finder = page.getByRole("dialog", { name: "Materials for Insert" });
  await finder.getByLabel("Search materials").fill("tp");
  await expect(finder.getByRole("option")).toHaveCount(1);
  await finder.getByRole("option", { name: "TPU" }).click();
  await expect(finder.getByRole("option", { name: "TPU" })).toHaveAttribute("aria-selected", "true");
  await finder.getByRole("button", { name: "Done" }).click();
  await expect(part("Slot Insert")).toContainText("1 color");

  await expect(line(ready, "Body", "Black")).toBeVisible();
  await expect(line(ready, "Logo", "Gold")).toBeVisible();
  await expect(line(ready, "Insert", "Hot Pink")).toBeVisible();

  // A choice between plates, as a grid: with the inserts, or the case alone.
  await page.getByRole("button", { name: "+ Choice between plates" }).click();
  await expect(page.getByRole("button", { name: "Add choice" })).toBeDisabled();
  await page.getByLabel("Name of the choice").fill("Inserts");
  await page.getByLabel("Name of the alternative").nth(0).fill("With Inserts");
  await page.getByLabel("Name of the alternative").nth(1).fill("Without Inserts");
  await page.getByLabel("Inserts prints for With Inserts").check();
  await expect(page.getByText("prints every time", { exact: true })).toHaveCount(1); // the case, ticked nowhere
  await page.getByRole("button", { name: "Add choice" }).click();
  await expect(part("Choice Inserts")).toContainText("With Inserts or Without Inserts");
  await expect(line(ready, "Inserts")).toBeVisible(); // still printed by default
  await part("Plate Inserts").click();
  await expect(page.getByText("Only for With Inserts, of the choice")).toBeVisible();

  // The project as a model to turn: drawn in the slots' colors, a job at a time.
  const drawn = () => page.getByRole("img", { name: /^Model of / }).evaluate((element) => {
    const canvas = element as HTMLCanvasElement;
    const data = canvas.getContext("2d")!.getImageData(0, 0, canvas.width, canvas.height).data;
    let filled = 0;
    let sum = 0;
    for (let i = 3; i < data.length; i += 4) if (data[i] === 255) { filled++; sum += data[i - 3] * 3 + data[i - 2] * 5 + data[i - 1] * 7 + i % 1013; }
    return { filled, sum };
  });
  await ready.getByRole("button", { name: "3D" }).click();
  await expect(page.getByRole("img", { name: "Model of Case and lid, drag to turn" })).toBeVisible();
  await expect.poll(async () => (await drawn()).filled).toBeGreaterThan(2000);
  const before = await drawn();
  const box = (await page.getByRole("img", { name: /^Model of / }).boundingBox())!;
  await page.mouse.move(box.x + box.width / 2, box.y + box.height / 2);
  await page.mouse.down();
  await page.mouse.move(box.x + box.width / 2 + 70, box.y + box.height / 2 - 30, { steps: 4 });
  await page.mouse.up();
  await expect.poll(async () => (await drawn()).sum).not.toBe(before.sum);
  // Kept for a person to look at, when asked for.
  if (process.env.PRINTDESK_SHOTS) await page.screenshot({ path: `${process.env.PRINTDESK_SHOTS}/web-model.png` });
  // Expanded, it takes most of the window and is drawn again at that size; Escape puts it back.
  const model3d = page.getByRole("img", { name: /^Model of / });
  const inline = (await model3d.boundingBox())!;
  expect(inline.height).toBeGreaterThanOrEqual(400);
  await ready.getByRole("button", { name: "Expand" }).click();
  const dialog = page.getByRole("dialog", { name: "3D model" });
  const large = (await dialog.getByRole("img", { name: /^Model of / }).boundingBox())!;
  expect(large.width * large.height).toBeGreaterThan(inline.width * inline.height * 2);
  // As many pixels as it covers, up to the cap on the long side, so it is not a small bitmap stretched.
  await expect.poll(() => model3d.evaluate((element) => (element as HTMLCanvasElement).width)).toBe(Math.min(3200, Math.round(large.width)));
  await expect.poll(async () => (await drawn()).filled).toBeGreaterThan(20000);
  const unturned = await drawn();
  await page.mouse.move(large.x + large.width / 2, large.y + large.height / 2);
  await page.mouse.down();
  await page.mouse.move(large.x + large.width / 2 - 90, large.y + large.height / 2 + 20, { steps: 4 });
  await page.mouse.up();
  await expect.poll(async () => (await drawn()).sum).not.toBe(unturned.sum);
  if (process.env.PRINTDESK_SHOTS) await page.screenshot({ path: `${process.env.PRINTDESK_SHOTS}/web-model-expanded.png` });
  await page.keyboard.press("Escape"); // after a drag, so focus has moved within the dialog
  await expect(dialog).toHaveCount(0);
  await expect(ready.getByRole("button", { name: "Expand" })).toBeFocused();
  await ready.getByRole("button", { name: "Inserts", exact: true }).click();
  await expect(page.getByRole("img", { name: "Model of Inserts, drag to turn" })).toBeVisible();
  await ready.getByRole("button", { name: "Picture" }).click();
  await expect(page.getByRole("img", { name: /^Model of / })).toHaveCount(0);

  // A colorway: a color per slot from what it offers, and an answer for each choice.
  await page.getByRole("button", { name: "+ New colorway" }).click();
  await page.getByLabel("Colorway name").fill("Royal");
  await page.getByRole("button", { name: "Body color", exact: true }).click();
  const colors = page.getByRole("dialog", { name: "Body color" }).getByRole("listbox", { name: "Colors" });
  await expect(colors.getByRole("option")).toHaveCount(2); // Gold was left out
  await expect(colors.getByRole("option", { name: "Black" })).toHaveAttribute("aria-selected", "true");
  await colors.getByRole("option", { name: "Purple" }).click();
  await expect(page.getByRole("button", { name: "Body color", exact: true })).toContainText("Purple");
  await page.getByLabel("Inserts", { exact: true }).selectOption({ label: "Without Inserts" });
  await page.getByRole("button", { name: "Add colorway" }).click();
  await expect(part("Colorway Royal")).toBeVisible();

  // The colorway just saved is the one being checked: purple body, and no inserts job or Insert slot.
  await expect(ready.getByLabel("Check")).toHaveValue(/.+/);
  await expect(line(ready, "Body", "Purple")).toBeVisible();
  await expect(line(ready, "Insert")).toHaveCount(0);

  // Leaving out a color a colorway uses is refused, and nothing changes.
  await part("Slot Body").click();
  await body.getByRole("checkbox", { name: "Purple" }).click();
  await expect(page.getByRole("alert")).toHaveText("colorway 'Royal' would no longer work: 'Body color' does not offer that color");
  await expect(body.getByRole("checkbox", { name: "Purple" })).toBeChecked();
  await part("Slot Logo").click();
  await expect(page.getByRole("alert")).toHaveCount(0);
});

// Its own describe, so that only this test sees a high-density screen.
test.describe("the 3D view on a high-density screen", () => {
  test.use({ deviceScaleFactor: 2 });

  test("is drawn sharp at rest and lighter while it is dragged", async ({ page }) => {
    await signedIn(page, "/projects");
    await page.getByRole("link", { name: /Pocket Case/ }).click();
    const ready = page.locator("section[aria-labelledby=ready]");
    await ready.getByRole("button", { name: "3D" }).click();
    await ready.getByRole("button", { name: "Expand" }).click();
    const model = page.getByRole("dialog", { name: "3D model" }).getByRole("img", { name: /^Model of / });
    /** The bitmap's width now, and what it would be with 2 pixels to the point and [most] along the long side. */
    const widths = (most: number) => model.evaluate((element, most) => {
      const canvas = element as HTMLCanvasElement;
      return { drawn: canvas.width, wanted: Math.round(canvas.clientWidth * Math.min(2, most / Math.max(canvas.clientWidth, canvas.clientHeight))) };
    }, most);
    const isDrawnAt = (most: number) => expect.poll(async () => { const { drawn, wanted } = await widths(most); return drawn - wanted; }).toBe(0);

    await expect(model).toBeVisible();
    await isDrawnAt(3200);
    const box = (await model.boundingBox())!;
    // The window is small enough that sharp is twice the size on screen, and more than is drawn while moving.
    expect((await widths(3200)).drawn).toBe(Math.round(box.width * 2));
    expect((await widths(3200)).drawn).toBeGreaterThan(1600);
    await page.mouse.move(box.x + box.width / 2, box.y + box.height / 2);
    await page.mouse.down();
    await page.mouse.move(box.x + box.width / 2 + 60, box.y + box.height / 2 + 10, { steps: 4 });
    await isDrawnAt(1600);
    // Held still is not at rest: well past the delay, it is still the lighter drawing.
    await page.waitForTimeout(500);
    const held = await widths(1600);
    expect(held.drawn).toBe(held.wanted);
    expect(await model.boundingBox()).toEqual(box);
    await page.mouse.up();
    await isDrawnAt(3200);
    if (process.env.PRINTDESK_SHOTS) await page.screenshot({ path: `${process.env.PRINTDESK_SHOTS}/web-model-sharp.png`, scale: "device" });
  });
});

test("setup: printers, materials and recipes take the project to ready", async ({ page, request }) => {
  // Presets arrive from the slicer through the API, never through the web app.
  for (const p of [preset("MACHINE", "P2S 0.4"), preset("MACHINE", "P1S 0.4"), preset("PROCESS", "Case 0.20"), preset("PROCESS", "TPU 0.20"), preset("FILAMENT", "PLA tuned"), preset("FILAMENT", "TPU tuned")]) {
    expect((await api(request).post("/presets", p)).ok()).toBeTruthy();
  }
  await signedIn(page, "/presets");
  await expect(page.getByRole("region", { name: "Machine presets" }).getByRole("listitem")).toHaveCount(2);
  const nav = (name: string) => page.getByRole("navigation").getByRole("link", { name, exact: true }).click();

  await nav("Printers");
  for (const [name, machine] of [["P2S", "P2S 0.4"], ["P1S", "P1S 0.4"]]) {
    await page.getByLabel("Name of new printer").fill(name);
    await page.getByLabel("Model of new printer").fill(`Bambu Lab ${name}`);
    await page.getByLabel("Machine preset of new printer").selectOption({ label: machine });
    await page.getByRole("button", { name: "Add" }).click();
    await expect(page.getByLabel(`Name of ${name}`)).toBeVisible();
  }
  await page.getByLabel("Name of new printer").fill("p2s");
  await page.getByLabel("Model of new printer").fill("x");
  await page.getByRole("button", { name: "Add" }).click();
  await expect(page.getByRole("alert")).toHaveText("there is already a printer named 'p2s'");

  // Each material gets its filament preset for the printer it runs on.
  await nav("Materials");
  for (const [name, printer, filament] of [["PLA", "P2S", "PLA tuned"], ["TPU", "P1S", "TPU tuned"]]) {
    await page.getByRole("button", { name: `Material ${name}` }).click();
    await page.getByLabel(`Filament preset for ${name} on ${printer}`).selectOption({ label: filament });
    await page.getByRole("button", { name: "Save", exact: true }).click();
    await expect(page.getByRole("button", { name: `Material ${name}` })).not.toContainText(`no preset for ${printer}`);
  }

  await nav("Recipes");
  for (const [name, printer, process] of [["Case", "P2S", "Case 0.20"], ["TPU insert", "P1S", "TPU 0.20"]]) {
    await page.getByLabel("Name of new recipe").fill(name);
    await page.getByLabel(`Process preset for new recipe on ${printer}`).selectOption({ label: process });
    await page.getByRole("button", { name: "Add" }).click();
    await expect(page.getByLabel(`Name of ${name}`)).toBeVisible();
  }

  await nav("Projects");
  await page.getByRole("link", { name: /Pocket Case/ }).click();
  const ready = page.locator("section[aria-labelledby=ready]");
  // Each job is where its recipe is chosen.
  await page.getByRole("button", { name: "Plate Case and lid", exact: true }).click();
  await page.getByLabel("Recipe for Case and lid").selectOption({ label: "Case" });
  await page.getByRole("button", { name: "Plate Inserts", exact: true }).click();
  await page.getByLabel("Recipe for Inserts").selectOption({ label: "TPU insert" });
  await expect(page.getByRole("button", { name: "Plate Inserts", exact: true })).toContainText("TPU insert");
  await expect(ready.getByText("Everything this needs is set up.")).toBeVisible();
  // Each job lands on the one printer that has all of its settings.
  await expect(line(ready, "Case and lid", "on P2S")).toBeVisible();
  await expect(line(ready, "Inserts", "on P1S")).toBeVisible();
});

test("setup: a seam corner is chosen on a plate's outline, kept, and taken back", async ({ page, request }) => {
  await signedIn(page);
  await page.getByRole("link", { name: /Pocket Case/ }).click();
  const plate = () => page.getByRole("button", { name: "Plate Case and lid", exact: true }).click();
  await plate();
  const card = page.getByRole("group", { name: "Seam of Case" });
  const dot = (where: string) => card.getByRole("button", { name: `Seam at ${where} of Case` });
  const none = card.getByRole("button", { name: "No corner for Case" });
  await expect(card).toContainText("As the file has it");
  await expect(none).toHaveAttribute("aria-pressed", "true");
  // Each dot stands where it says it is, as seen from above with the plate's front at the bottom.
  const at = async (where: string) => (await dot(where).boundingBox())!;
  expect((await at("back left")).x).toBeLessThan((await at("back right")).x);
  expect((await at("back left")).y).toBeLessThan((await at("front left")).y);

  await dot("back right").click();
  await expect(dot("back right")).toHaveAttribute("aria-pressed", "true");
  await expect(card).toContainText("Back right");
  await page.reload();
  await plate();
  await expect(dot("back right")).toHaveAttribute("aria-pressed", "true");
  await expect(card).toContainText("Back right");
  const id = page.url().split("/").pop();
  const kept = async () => (await (await api(request).get(`/projects/${id}`)).json()).seams;
  expect(await kept()).toEqual([{ job: "Case and lid", objectName: "Case", occurrence: 1, corner: "HIGH_X_HIGH_Y" }]);

  // The model has a post there.
  const shot = (name: string) => process.env.PRINTDESK_SHOTS ? page.screenshot({ path: `${process.env.PRINTDESK_SHOTS}/${name}.png`, fullPage: true }) : undefined;
  const ready = page.locator("section[aria-labelledby=ready]");
  await shot("web-seam");
  await ready.getByRole("button", { name: "3D" }).click();
  await expect(ready.getByText("the green post is where the seam is hidden")).toBeVisible();
  await shot("web-seam-model");

  // At a phone's width the control is all there, and nothing runs off the side.
  await page.setViewportSize({ width: 390, height: 844 });
  await card.scrollIntoViewIfNeeded();
  await expect(dot("front left")).toBeVisible();
  expect(await page.evaluate(() => document.documentElement.scrollWidth)).toBeLessThanOrEqual(390);
  await shot("web-seam-phone");
  await dot("front left").click();
  await expect(card).toContainText("Front left");

  await none.click();
  await expect(card).toContainText("As the file has it");
  await expect(ready.getByText("the green post is where the seam is hidden")).toHaveCount(0);
  await page.reload();
  await plate();
  await expect(none).toHaveAttribute("aria-pressed", "true");
  expect(await kept()).toEqual([]);

  // One left from an earlier version is said, and can be taken back. The server refuses to make one, so it is made up.
  await page.route(`**/api/v1/projects/${id}`, async (route) => {
    const response = await route.fetch();
    await route.fulfill({ response, json: { ...(await response.json()), seams: [{ job: "Case and lid", objectName: "Clip", occurrence: 1, corner: "LOW_X_LOW_Y" }] } });
  });
  await page.reload();
  await plate();
  await expect(page.getByText("A corner is chosen for Clip, which this version does not have.")).toBeVisible();
  await expect(page.getByRole("button", { name: "Clear it" })).toBeVisible();
});

test("setup: a recipe is moved to OrcaSlicer, which needs presets of its own", async ({ page, request }) => {
  for (const p of [preset("MACHINE", "P2S 0.4", "orca"), preset("PROCESS", "Orca 0.20", "orca"), preset("FILAMENT", "PLA for Orca", "orca")]) {
    expect((await api(request).post("/presets", p)).ok()).toBeTruthy();
  }
  await signedIn(page, "/recipes");
  const nav = (name: string) => page.getByRole("navigation").getByRole("link", { name, exact: true }).click();
  const settings = page.getByLabel("Process preset for Case on P2S", { exact: true });
  await expect(settings.locator("option")).toContainText(["None", "Case 0.20"]);
  await page.getByLabel("Slicer of Case", { exact: true }).selectOption("OrcaSlicer");
  // Only OrcaSlicer's presets are offered for it, and Bambu Studio's are kept for the way back.
  await expect(settings.locator("option")).toHaveText(["None", "Orca 0.20"]);
  await settings.selectOption("Orca 0.20");
  await expect(page.getByText("P1S, P2S have no OrcaSlicer machine preset")).toBeVisible();
  if (process.env.PRINTDESK_SHOTS) await page.screenshot({ path: `${process.env.PRINTDESK_SHOTS}/web-recipe-orca.png`, fullPage: true });
  await page.getByRole("button", { name: "Save", exact: true }).and(page.locator(":enabled")).click();
  await expect(page.getByRole("button", { name: "Save", exact: true }).and(page.locator(":enabled"))).toHaveCount(0);

  // What is missing is said on the project, by name.
  await nav("Projects");
  await page.getByRole("link", { name: /Pocket Case/ }).click();
  const ready = page.locator("section[aria-labelledby=ready]");
  await expect(ready.getByText(/P2S has no OrcaSlicer machine preset and material 'PLA' has no OrcaSlicer profile for P2S/)).toBeVisible();

  await nav("Printers");
  await page.getByLabel("OrcaSlicer machine preset of P2S", { exact: true }).selectOption("P2S 0.4");
  if (process.env.PRINTDESK_SHOTS) await page.screenshot({ path: `${process.env.PRINTDESK_SHOTS}/web-printer-orca.png`, fullPage: true });
  await page.getByRole("button", { name: "Save", exact: true }).and(page.locator(":enabled")).click();
  await expect(page.getByRole("button", { name: "Save", exact: true }).and(page.locator(":enabled"))).toHaveCount(0);
  await nav("Materials");
  await page.getByRole("button", { name: "Material PLA" }).click();
  await page.getByLabel("OrcaSlicer filament preset for PLA on P2S", { exact: true }).selectOption("PLA for Orca");
  if (process.env.PRINTDESK_SHOTS) await page.screenshot({ path: `${process.env.PRINTDESK_SHOTS}/web-material-orca.png`, fullPage: true });
  await page.getByRole("button", { name: "Save", exact: true }).click();

  await nav("Projects");
  await page.getByRole("link", { name: /Pocket Case/ }).click();
  await expect(ready.getByText("Everything this needs is set up.")).toBeVisible();
  await expect(line(ready, "Case and lid", "on P2S, sliced with OrcaSlicer")).toBeVisible();

  // Back again, Bambu Studio's preset is where it was.
  await nav("Recipes");
  await page.getByLabel("Slicer of Case", { exact: true }).selectOption("Bambu Studio");
  await expect(settings.locator("option:checked")).toHaveText("Case 0.20");
  await page.getByRole("button", { name: "Save", exact: true }).and(page.locator(":enabled")).click();
  await expect(page.getByRole("button", { name: "Save", exact: true }).and(page.locator(":enabled"))).toHaveCount(0);
});

test("a new version starts from the project's names and keeps its options", async ({ page }) => {
  await signedIn(page, "/imports");
  await page.getByLabel("Slicer file").setInputFiles({ name: "Pocket_Case-v3.3mf", mimeType: "application/octet-stream", buffer: slicerFile("12") });

  // As a new project it cannot take the name there is; what was typed stays, and the draft with it.
  const name = page.getByLabel("Project name");
  await name.fill("pocket case");
  await page.getByPlaceholder("Case and lid").nth(1).fill("Inserts");
  await page.getByRole("button", { name: "Create project" }).click();
  await expect(page.getByRole("alert")).toHaveText("there is already a project named 'Pocket Case'");
  await expect(name).toHaveValue("pocket case");
  await expect(name).toBeFocused();
  await expect(name).toHaveAttribute("aria-invalid", "true");
  if (process.env.PRINTDESK_SHOTS) await page.screenshot({ path: `${process.env.PRINTDESK_SHOTS}/web-import-name-taken.png` });
  await name.fill("Pocket Case 3");
  await expect(page.getByRole("alert")).toHaveCount(0);

  await page.getByLabel("Import as").selectOption({ label: "Version 2 of Pocket Case" });
  await expect(page.getByPlaceholder("Case and lid").first()).toHaveValue("Case and lid");
  await expect(page.getByPlaceholder("Slot name, such as Body").first()).toHaveValue("Body");

  await page.getByRole("button", { name: "Add as version 2" }).click();
  await expect(page.getByText(/^Version 2 ·/)).toBeVisible();
  await expect(page.getByText("These no longer line up")).toHaveCount(0);
  await expect(page.locator("section[aria-labelledby=ready]").getByText("Everything this needs is set up.")).toBeVisible();
  await expect(page.getByRole("button", { name: "Colorway Royal", exact: true })).toBeVisible();
});

// Renamed back at the end, since the tests above find the project by its name and share one server.
test("a project is renamed in place, and an empty name is refused", async ({ page }) => {
  await signedIn(page, "/projects");
  await page.getByRole("link", { name: /Pocket Case/ }).click();
  const field = page.getByLabel("Project name");
  const pencil = page.getByRole("button", { name: "Rename project" });

  await pencil.click();
  await expect(field).toHaveValue("Pocket Case");
  await field.fill("Not this one");
  await field.press("Escape");
  await expect(field).toHaveCount(0);
  await expect(page.getByRole("heading", { name: "Pocket Case" })).toBeVisible();

  await pencil.click();
  await field.fill("  ");
  await page.getByRole("button", { name: "Save", exact: true }).click();
  await expect(page.getByRole("alert")).toHaveText("the project needs a name");
  if (process.env.PRINTDESK_SHOTS) await page.screenshot({ path: `${process.env.PRINTDESK_SHOTS}/web-rename.png` });
  await field.fill("Travel Case");
  await field.press("Enter");
  await expect(page.getByRole("heading", { name: "Travel Case" })).toBeVisible();
  await expect(field).toHaveCount(0);
  await page.getByRole("navigation").getByRole("link", { name: "Projects", exact: true }).click();
  await expect(page.getByRole("link", { name: /Travel Case/ })).toBeVisible();

  await page.getByRole("link", { name: /Travel Case/ }).click();
  await pencil.click();
  await field.fill("Pocket Case");
  await page.getByRole("button", { name: "Save", exact: true }).click();
  await expect(page.getByRole("heading", { name: "Pocket Case" })).toBeVisible();
});

test("a reading from before a rename that ends after it does not bring the old name back", async ({ page }) => {
  await signedIn(page, "/projects");
  await page.getByRole("link", { name: /Pocket Case/ }).click();
  const heading = (name: string) => page.getByRole("heading", { name, level: 1 });
  await expect(heading("Pocket Case")).toBeVisible();
  const address = new URL(page.url()).pathname;
  await page.getByRole("navigation").getByRole("link", { name: "Projects", exact: true }).click();

  // The server answers the page's next reading at once, but the answer is long on its way.
  let arrive = () => {};
  const arrived = new Promise<void>((resolve) => { arrive = resolve; });
  let held = 0;
  let delivered = 0;
  await page.route(`**/api/v1${address}`, async (route) => {
    if (held++ > 0) return route.continue();
    const old = await route.fetch();
    await arrived;
    await route.fulfill({ response: old });
    delivered++;
  });
  await page.getByRole("link", { name: /Pocket Case/ }).click();
  await expect.poll(() => held).toBe(1);
  await page.getByRole("button", { name: "Rename project" }).click();
  await page.getByLabel("Project name").fill("Travel Case");
  await page.getByLabel("Project name").press("Enter");
  await expect(heading("Travel Case")).toBeVisible();
  const landed = page.waitForResponse((response) => response.url().endsWith(address) && response.request().method() === "GET");
  arrive();
  await (await landed).finished();
  await expect.poll(() => delivered).toBe(1);
  await page.waitForTimeout(300); // for the page to have taken it, had it been going to
  await expect(heading("Travel Case")).toBeVisible();

  await page.getByRole("button", { name: "Rename project" }).click();
  await page.getByLabel("Project name").fill("Pocket Case");
  await page.getByLabel("Project name").press("Enter");
  await expect(heading("Pocket Case")).toBeVisible();
});

// The order is put back and the projects made for it deleted, since the tests below share the server.
test("projects are put in order by keyboard and by dragging, for everyone", async ({ page, request }) => {
  for (const name of ["Travel Case", "Desk Stand"]) {
    const draft = await (await request.post(`/api/v1/imports?name=${encodeURIComponent(name)}.3mf`, { data: slicerFile(), headers: { Authorization: `Bearer ${token()}` } })).json();
    const made = await api(request).post(`/imports/${draft.id}/confirm`, {
      projectName: name,
      slots: [{ filamentSlot: 1, name: "Body" }, { filamentSlot: 2, name: "Logo" }, { filamentSlot: 3, name: "Insert" }],
      jobs: [{ plateIndex: 1, name: "Case" }],
    });
    expect(made.status()).toBe(201);
  }
  await signedIn(page, "/projects");
  const cards = page.getByRole("main").getByRole("listitem");
  const shows = (...names: string[]) => expect(cards).toContainText(names);
  const handle = (name: string) => page.getByRole("button", { name: `Move ${name}` });
  const saved = () => page.waitForResponse((response) => response.url().endsWith("/projects/order") && response.ok());
  // New ones are last.
  await shows("Pocket Case", "Travel Case", "Desk Stand");

  // By keyboard: picked up, moved twice, dropped.
  await handle("Desk Stand").focus();
  await page.keyboard.press("Space");
  await expect(page.getByText("Desk Stand picked up, 3 of 3.")).toBeAttached();
  await page.keyboard.press("ArrowLeft");
  await expect(page.getByText("Desk Stand, 2 of 3.")).toBeAttached();
  await page.keyboard.press("ArrowUp");
  await shows("Desk Stand", "Pocket Case", "Travel Case");
  await expect(handle("Desk Stand")).toBeFocused();
  const first = saved();
  await page.keyboard.press("Space");
  await first;
  await expect(page.getByText("Desk Stand dropped, 1 of 3.")).toBeAttached();
  await page.reload();
  await shows("Desk Stand", "Pocket Case", "Travel Case");

  // Escape puts it back, and so does going elsewhere.
  await handle("Desk Stand").press("Enter");
  await page.keyboard.press("ArrowRight");
  await shows("Pocket Case", "Desk Stand", "Travel Case");
  await page.keyboard.press("Escape");
  await shows("Desk Stand", "Pocket Case", "Travel Case");
  await handle("Desk Stand").press("Enter");
  await page.keyboard.press("ArrowRight");
  await page.keyboard.press("Tab");
  await shows("Desk Stand", "Pocket Case", "Travel Case");

  // By dragging the handle: the others make room on the way, and it is saved where it is let go.
  const grab = async (name: string, onto: string) => {
    const from = (await handle(name).boundingBox())!;
    const to = (await page.getByRole("link", { name: new RegExp(onto) }).boundingBox())!;
    await page.mouse.move(from.x + from.width / 2, from.y + from.height / 2);
    await page.mouse.down();
    await page.mouse.move(to.x + to.width / 2, to.y + to.height / 2, { steps: 8 });
  };
  await grab("Desk Stand", "Travel Case");
  await shows("Pocket Case", "Travel Case", "Desk Stand");
  if (process.env.PRINTDESK_SHOTS) await page.screenshot({ path: `${process.env.PRINTDESK_SHOTS}/projects-reorder.png` });
  const second = saved();
  await page.mouse.up();
  await second;
  await expect(page).toHaveURL(/\/projects$/);
  await page.reload();
  await shows("Pocket Case", "Travel Case", "Desk Stand");
  // Given up halfway, it goes back.
  await grab("Desk Stand", "Pocket Case");
  await shows("Desk Stand", "Pocket Case", "Travel Case");
  await page.keyboard.press("Escape");
  await page.mouse.up();
  await shows("Pocket Case", "Travel Case", "Desk Stand");

  // Somebody deletes one meanwhile: the order is refused with the server's reason, and the list is the one there is.
  const projects: { id: string; name: string }[] = await (await api(request).get("/projects")).json();
  const remove = (name: string) => request.delete(`/api/v1/projects/${projects.find((each) => each.name === name)!.id}`, { headers: { Authorization: `Bearer ${token()}` } });
  await remove("Travel Case");
  await handle("Desk Stand").press("Space");
  await page.keyboard.press("ArrowLeft");
  await page.keyboard.press("Space");
  await expect(page.getByRole("alert")).toHaveText("the list of projects has changed since, so the new order was not saved");
  await shows("Pocket Case", "Desk Stand");
  await expect(cards).toHaveCount(2);

  // A project alone has nowhere to go, so it has no handle.
  await remove("Desk Stand");
  await page.reload();
  await shows("Pocket Case");
  await expect(handle("Pocket Case")).toHaveCount(0);
});

test("deleting: refused while something depends on it, with the reason; done once nothing does", async ({ page }) => {
  await signedIn(page, "/materials");
  const remove = async (what: string) => {
    await page.getByRole("button", { name: `Delete ${what}` }).click();
    await page.getByRole("button", { name: `Really delete ${what}?` }).click();
  };

  // Gold is the Logo slot's default color, and the Royal colorway's logo.
  await page.getByRole("button", { name: "Material PLA" }).click();
  await page.getByRole("button", { name: "Edit Gold" }).click();
  await remove("Gold");
  await expect(page.getByRole("alert")).toHaveText("'Gold' is used by colorway 'Royal' in Pocket Case");

  // A color that is merely offered goes; pressing Delete once does nothing by itself.
  await page.getByLabel("Name of new color").fill("Scrap");
  await page.getByRole("button", { name: "Add color" }).click();
  await page.getByRole("button", { name: "Delete Scrap" }).click();
  await expect(page.getByLabel("Name of Scrap")).toBeVisible();
  await page.getByRole("button", { name: "Really delete Scrap?" }).click();
  await expect(page.getByLabel("Name of Scrap")).toHaveCount(0);

  const nav = (name: string) => page.getByRole("navigation").getByRole("link", { name, exact: true }).click();
  await page.getByRole("button", { name: "Material TPU" }).click();
  await remove("TPU");
  await expect(page.getByRole("alert")).toHaveText("color 'Hot Pink' is made of 'TPU'; give it another material first");

  await nav("Recipes");
  await remove("Case");
  await expect(page.getByRole("alert")).toHaveText("plate 'Case and lid' of Pocket Case prints with 'Case'; give it another recipe first");

  // Deleting a printer takes its presets off materials and recipes, so the project is no longer ready.
  await nav("Printers");
  await remove("P1S");
  await expect(page.getByLabel("Name of P1S")).toHaveCount(0);
  await nav("Materials");
  await page.getByRole("button", { name: "Material TPU" }).click();
  await expect(page.getByLabel("Name of TPU")).toBeVisible();
  await expect(page.getByLabel("Filament preset for TPU on P1S")).toHaveCount(0);
  await nav("Projects");
  await page.getByRole("link", { name: /Pocket Case/ }).click();
  await expect(page.locator("section[aria-labelledby=ready]").getByText("Not ready yet.")).toBeVisible();
});

test("API tokens are listed, and making one needs a person signed in through the provider", async ({ page }) => {
  await signedIn(page, "/tokens");
  // The token's own row, by its delete control: the name alone also shows as who is signed in.
  await expect(page.getByRole("button", { name: "Delete e2e" })).toBeVisible();

  // These tests sign in with a token, and a token may not make tokens.
  await page.getByLabel("Name of the new token").fill("Desktop app");
  await page.getByRole("button", { name: "Make token" }).click();
  await expect(page.getByRole("alert")).toContainText("only a signed-in person can manage tokens");
  await expect(page.getByTestId("secret")).toHaveCount(0);
});

test("a project is deleted from its own page, after a second press", async ({ page }) => {
  await signedIn(page, "/");
  await page.getByRole("link", { name: /Pocket Case/ }).click();
  await page.getByRole("button", { name: "Delete this project…" }).click();
  await page.getByRole("button", { name: "Delete Pocket Case" }).click();
  await expect(page.getByRole("heading", { name: "Pocket Case" })).toBeVisible(); // one press does nothing by itself
  await page.getByRole("button", { name: "Really delete Pocket Case?" }).click();

  await expect(page.getByRole("heading", { name: "Projects" })).toBeVisible();
  await expect(page.getByText("No projects yet.")).toBeVisible();
});

test("the catalog: browse makers and lines, add a line's colors, and let two materials share a name", async ({ page }) => {
  await signedIn(page, "/materials");
  await page.getByRole("button", { name: "Add from the catalog" }).click();

  // It opens on Bambu Lab's PLA Basic, with every color ticked.
  await expect(page.getByRole("heading", { name: "Bambu PLA Basic" })).toBeVisible();
  await expect(page.getByText("Adding makes a material named Bambu PLA Basic, of type PLA.")).toBeVisible();
  await expect(page.getByText("Filament data from the Open Filament Database")).toBeVisible();
  await page.getByRole("checkbox", { name: "Orange" }).click();
  await page.getByRole("button", { name: "Add 2 colors" }).click();
  await expect(page.getByRole("status")).toContainText("Added 2 colors to Bambu PLA Basic.");
  await expect(page.getByRole("checkbox", { name: "Jade White" })).toBeDisabled();
  await expect(page.getByRole("button", { name: "Nothing to add" })).toBeDisabled();

  // Another maker, found by name, narrowed by plastic. Its Black does not clash with Bambu's.
  await page.getByRole("button", { name: "PETG", exact: true }).click();
  await expect(page.getByRole("list", { name: "Makers" }).getByRole("button")).toHaveCount(1);
  await page.getByLabel("Find a maker").fill("over");
  await page.getByRole("list", { name: "Makers" }).getByRole("button", { name: /Overture/ }).click();
  await expect(page.getByRole("heading", { name: "Overture PETG" })).toBeVisible();
  await page.getByRole("button", { name: "Add 1 color" }).click();
  await expect(page.getByRole("status")).toContainText("Added 1 color to Overture PETG.");

  await page.getByRole("button", { name: "Open the material" }).click();
  await expect(page.getByLabel("Name of Overture PETG")).toHaveValue("Overture PETG");
  await expect(page.getByRole("region", { name: "Colors of Overture PETG" }).getByRole("button", { name: "Edit Black" })).toBeVisible();
  await page.getByRole("button", { name: "Material Bambu PLA Basic" }).click();
  await expect(page.getByRole("region", { name: "Colors of Bambu PLA Basic" }).getByRole("button", { name: /^Edit / })).toHaveCount(2);
  await expect(page.getByRole("region", { name: "Colors of Bambu PLA Basic" }).getByRole("button", { name: "Edit Black" })).toBeVisible();
});

test("the sidebar stays on screen while a long page scrolls", async ({ page }) => {
  // Short enough that both the page and the sidebar's own links are taller than the window.
  await page.setViewportSize({ width: 1280, height: 360 });
  await signedIn(page, "/materials");
  await expect(page.getByRole("button", { name: "Add from the catalog" })).toBeVisible();
  await page.waitForLoadState("networkidle"); // the lists make the page long, so wait for them

  // In view before any scrolling, not only once the end of the page is reached.
  await expect(page.getByRole("button", { name: "Sign out" })).toBeInViewport({ ratio: 1 });
  await page.evaluate(() => window.scrollTo(0, document.documentElement.scrollHeight));
  await expect.poll(() => page.evaluate(() => window.scrollY)).toBeGreaterThan(0);
  await expect.poll(() => page.evaluate(() => Math.ceil(window.scrollY + window.innerHeight) >= document.documentElement.scrollHeight)).toBe(true);
  await expect(page.getByRole("button", { name: "Sign out" })).toBeInViewport({ ratio: 1 });
  await expect(page.getByText("Printdesk", { exact: true })).toBeInViewport({ ratio: 1 });
  await expect.poll(() => page.locator("aside").evaluate((aside) => [aside.getBoundingClientRect().top, aside.getBoundingClientRect().height])).toEqual([0, 360]);

  if (process.env.PRINTDESK_SHOTS) await page.screenshot({ path: `${process.env.PRINTDESK_SHOTS}/web-sidebar.png` });

  // The last link is reached by scrolling the links alone.
  await page.getByRole("link", { name: "API tokens" }).scrollIntoViewIfNeeded();
  await expect(page.getByRole("link", { name: "API tokens" })).toBeInViewport({ ratio: 1 });
  await expect(page.getByRole("button", { name: "Sign out" })).toBeInViewport({ ratio: 1 });
});

test("machines: none to begin with, and one that cannot be reached is not saved", async ({ page }) => {
  await signedIn(page, "/printers");
  await page.getByRole("navigation").getByRole("link", { name: "Machines", exact: true }).click();
  await expect(page.getByText("No machines yet.")).toBeVisible();

  await page.getByRole("button", { name: "Add machine" }).click();
  const dialog = page.getByRole("dialog", { name: "Add a machine" });
  await dialog.getByLabel("Name").fill("Bench");
  await dialog.getByLabel("Printer").selectOption({ label: "P2S" });
  // Nothing listens for a printer on this computer, so the connection is refused.
  await dialog.getByLabel("Address").fill("127.0.0.1");
  await dialog.getByLabel("Serial number").fill("01P00A000000000");
  await expect(dialog.getByLabel("Access code")).toHaveAttribute("type", "password");
  await expect(dialog.getByLabel("Access code")).toHaveAttribute("autocomplete", "off");
  await dialog.getByLabel("Access code").fill("12345678");

  const result = dialog.getByRole("status", { name: "Test result" });
  await dialog.getByRole("button", { name: "Test" }).click();
  await expect(result.getByRole("listitem").filter({ hasText: "Reachable: failed" })).toContainText("Connection refused");
  await expect(result.getByRole("listitem").filter({ hasText: "Signed in: not reached" })).toBeVisible();

  await dialog.getByRole("button", { name: "Save" }).click();
  await expect(dialog.getByRole("alert")).toContainText("Connection refused");
  await expect(result.getByRole("listitem").filter({ hasText: "Reachable: failed" })).toBeVisible();
  await dialog.getByRole("button", { name: "Cancel" }).click();
  await expect(page.getByText("No machines yet.")).toBeVisible();
});

// No printer can be reached from a test, so the server's answers about machines are made up here.
test("machines: what each has loaded, grouped under its printer", async ({ page, request }) => {
  await page.setViewportSize({ width: 1280, height: 900 });
  expect((await api(request).post("/printers", { name: "P1S", model: "Bambu Lab P1S", machinePreset: null })).ok()).toBeTruthy();
  const printers: { id: string; name: string }[] = await (await api(request).get("/printers")).json();
  const id = (name: string) => printers.find((printer) => printer.name === name)!.id;

  const machine = (key: string, name: string, printer: string, host: string) =>
    ({ id: key, name, printerId: id(printer), host, serial: "01P00A000000000", fingerprint: "00".repeat(32), hasCode: true, issuerVerified: key === "c" ? null : true });
  const machines = [machine("a", "Left P1S", "P1S", "192.0.2.10"), machine("b", "Right P1S", "P1S", "192.0.2.11"), machine("c", "Desk P2S", "P2S", "192.0.2.12")];
  const tray = (unit: number | null, position: number, material?: string, colorHex?: string, remainingPercent: number | null = null) =>
    ({ unit, position, isEmpty: !material, materialType: material?.split(" ")[0] ?? null, subBrand: material ?? null, colorHex: colorHex ?? null, filamentId: null, remainingPercent });
  const state = {
    activity: "PRINTING", activityName: "RUNNING", progressPercent: 6, remainingMinutes: 247, layer: 4, totalLayers: 220, jobName: "Case and lid",
    nozzles: [{ id: 0, diameterMm: 0.4, type: "HS01" }],
    amsUnits: [
      { id: 0, humidity: 2, temperatureCelsius: 25.4, trays: [tray(0, 0, "PLA Matte", "#FFFFFF", 0), tray(0, 1, "PLA", "#0D6284"), tray(0, 2, "PLA Matte", "#E8DBB7", 54), tray(0, 3)] },
      { id: 1, humidity: 2, temperatureCelsius: 27.2, trays: [tray(1, 0, "PLA Basic", "#9D432C", 95), tray(1, 1, "PLA Matte", "#0078BF", 79), tray(1, 2, "PLA Glow", "#F17B8F"), tray(1, 3, "PLA Basic", "#000000", 88)] },
    ],
    externalSpools: [tray(null, 255)],
    updatedAtEpochMillis: Date.now(),
  };
  const problem = { kind: "UNREACHABLE", message: "Could not reach port 8883 of 192.0.2.11. The printer is off, the address is wrong, or the network does not let this machine through to it." };
  const read = { reachable: true, secure: true, certificateMatches: true, fingerprint: "00".repeat(32), signedIn: true, fullReport: false, state, problem: null, issuer: "CN=Made-up CA", issuerVerified: true, certificateCount: 2 };
  let reads = 0;
  let statusUnavailable: string | null = null;
  const sent: unknown[] = [];
  await page.route(/\/api\/v1\/machines(\/|$)/, async (route) => {
    const path = new URL(route.request().url()).pathname.replace("/api/v1/machines", "");
    if (path === "") return route.fulfill({ json: { machines, statusUnavailable } });
    if (path === "/test") return route.fulfill({ json: read });
    if (path === "/ended-prints") return route.fulfill({ json: [] });
    // As a server from before it could send prints (D116) or show cameras (D121).
    if (path.endsWith("/camera")) return route.fulfill({ status: 404, json: { error: "not found" } });
    if (path.endsWith("/lan-send")) return route.fulfill({ status: 404, json: { error: "not found" } });
    if (path.endsWith("/status")) {
      const key = path.split("/")[1];
      if (key === "a") reads++;
      return route.fulfill({ json: { machineId: key, machineName: key, readAtEpochMillis: Date.now(), state: key === "b" ? null : state, problem: key === "b" ? problem : null } });
    }
    sent.push(route.request().postDataJSON());
    return route.fulfill({ status: 409, json: { error: "The access code must be entered again." } });
  });

  await signedIn(page, "/machines");
  // How they are comes first, and how they were added is a press away.
  await expect(page.getByRole("list", { name: "Machines" }).getByRole("listitem", { name: "Left P1S" })).toContainText("Not from Printdesk");
  await expect(page.getByText("192.0.2")).toHaveCount(0);
  await expect(page.getByText("01P00")).toHaveCount(0);
  await page.getByRole("button", { name: "Setup", exact: true }).click();
  const p1s = page.getByRole("region", { name: "P1S machines" });
  await expect(p1s.getByRole("heading", { level: 3 })).toHaveText(["Left P1S", "Right P1S"]);
  await expect(page.getByRole("region", { name: "P2S machines" }).getByRole("heading", { level: 3 })).toHaveText(["Desk P2S"]);
  const left = p1s.getByRole("listitem", { name: "Left P1S" });
  await expect(left).toContainText("Printing · 6% · 4h 07m left · layer 4 of 220");
  await expect(left).toContainText("01P00…0000");
  await expect(left.getByRole("list", { name: "AMS 1" }).getByRole("listitem")).toContainText(["PLA Matte", "PLA", "PLA Matte", "Empty"]);
  await expect(left.getByRole("list", { name: "AMS 2" }).getByRole("listitem")).toHaveCount(4);
  await expect(left.getByRole("list", { name: "External spool" })).toContainText("Empty");
  const right = p1s.getByRole("listitem", { name: "Right P1S" });
  await expect(right).toContainText(problem.message);
  await expect(right.getByRole("button", { name: "Edit Right P1S" })).toBeEnabled();
  const before = reads;
  await left.getByRole("button", { name: "Refresh Left P1S" }).click();
  await expect.poll(() => reads).toBe(before + 1);
  await expect(left.getByRole("button", { name: "Refresh Left P1S" })).toBeEnabled();
  if (process.env.PRINTDESK_SHOTS) await page.screenshot({ path: `${process.env.PRINTDESK_SHOTS}/machines.png`, fullPage: true });

  // An access code the server can no longer read has to be typed again.
  await right.getByRole("button", { name: "Edit Right P1S" }).click();
  const edit = page.getByRole("dialog", { name: "Edit Right P1S" });
  await expect(edit.getByLabel("Access code")).toHaveValue("");
  await expect(edit).toContainText("Leave empty to keep the current one.");
  await edit.getByRole("button", { name: "Save" }).click();
  await expect(edit).toContainText("The access code must be entered again.");
  await expect(edit.getByLabel("Access code")).toHaveAttribute("required", "");
  await expect(edit.getByRole("button", { name: "Save" })).toBeDisabled();
  expect(sent).toEqual([{ name: "Right P1S", printerId: id("P1S"), host: "192.0.2.11", serial: "01P00A000000000", code: null, acceptFingerprint: null }]);
  await page.keyboard.press("Escape");
  await expect(edit).toHaveCount(0);

  await page.setViewportSize({ width: 1280, height: 1100 });
  await page.getByRole("button", { name: "Add machine" }).click();
  const add = page.getByRole("dialog", { name: "Add a machine" });
  await add.getByLabel("Name").fill("Spare P1S");
  await add.getByLabel("Printer").selectOption({ label: "P1S" });
  await add.getByLabel("Address").fill("192.0.2.13");
  await add.getByLabel("Serial number").fill("01P00A000000000");
  await add.getByLabel("Access code").fill("12345678");
  await add.getByRole("button", { name: "Test" }).click();
  const result = add.getByRole("status", { name: "Test result" });
  await expect(result).toContainText("Status received: passed");
  await expect(result.getByRole("listitem").filter({ hasText: "Issued by a known Bambu authority: passed" })).toContainText("Issued by CN=Made-up CA. 2 certificates presented.");
  await expect(result).toContainText("some spools may be missing");
  await expect(result.getByRole("list", { name: "AMS 2" })).toBeVisible();
  if (process.env.PRINTDESK_SHOTS) await page.screenshot({ path: `${process.env.PRINTDESK_SHOTS}/machine-add.png` });
  await add.getByRole("button", { name: "Close" }).click();

  // The Printers page counts them, and passes on why one with machines stays.
  await page.route(/\/api\/v1\/printers\/[^/]+$/, (route) =>
    route.request().method() === "DELETE" ? route.fulfill({ status: 409, json: { error: "machine 'Desk P2S' is of printer 'P2S'; delete it or give it another printer first" } }) : route.continue());
  await page.getByRole("navigation").getByRole("link", { name: "Printers", exact: true }).click();
  await expect(page.getByRole("link", { name: "2 machines" })).toBeVisible();
  await page.getByRole("button", { name: "Delete P2S" }).click();
  await page.getByRole("button", { name: "Really delete P2S?" }).click();
  await expect(page.getByRole("alert")).toContainText("Desk P2S");

  await page.getByRole("link", { name: "1 machine", exact: true }).click();
  await expect(page.getByRole("heading", { name: "Machines" })).toBeVisible();
  await page.waitForLoadState("networkidle");

  // Without its secret key the server can neither save a machine nor read one.
  statusUnavailable = "The server has no PRINTDESK_SECRET_KEY.";
  const readsBefore = reads;
  await page.goto("/machines");
  await expect(page.getByText(statusUnavailable)).toBeVisible();
  await expect(page.getByRole("button", { name: "Add machine" })).toBeDisabled();
  await expect(page.getByRole("button", { name: "Edit Left P1S" })).toBeDisabled();
  await expect(page.getByRole("button", { name: "Refresh Left P1S" })).toHaveCount(0);
  expect(reads).toBe(readsBefore);
});

test("machines: a certificate from an unknown issuer is accepted only by saying so twice", async ({ page, request }) => {
  await page.setViewportSize({ width: 1280, height: 1100 });
  const printers: { id: string; name: string }[] = await (await api(request).get("/printers")).json();
  const fingerprint = "ab".repeat(32);
  const unknown = {
    reachable: true, secure: false, certificateMatches: true, fingerprint, signedIn: false, fullReport: false, state: null,
    problem: { kind: "UNKNOWN_ISSUER", message: "This device's certificate was not issued by a Bambu Lab authority this version of Printdesk knows. The access code was not sent." },
    issuer: "CN=Somebody", issuerVerified: false, certificateCount: 1,
  };
  const state = { activity: "IDLE", activityName: "IDLE", progressPercent: null, remainingMinutes: null, layer: null, totalLayers: null, jobName: null, nozzles: [], amsUnits: [], externalSpools: [], updatedAtEpochMillis: Date.now() };
  const machines: unknown[] = [];
  const sent: { to: string; acceptFingerprint: string | null }[] = [];
  await page.route(/\/api\/v1\/machines(\/|$)/, async (route) => {
    const path = new URL(route.request().url()).pathname.replace("/api/v1/machines", "");
    if (path === "/ended-prints") return route.fulfill({ json: [] });
    // As a server from before it could send prints (D116) or show cameras (D121).
    if (path.endsWith("/camera")) return route.fulfill({ status: 404, json: { error: "not found" } });
    if (path.endsWith("/lan-send")) return route.fulfill({ status: 404, json: { error: "not found" } });
    if (path.endsWith("/status")) return route.fulfill({ json: { machineId: "n", machineName: "New one", readAtEpochMillis: Date.now(), state, problem: null } });
    if (route.request().method() === "GET") return route.fulfill({ json: { machines, statusUnavailable: null } });
    const body = route.request().postDataJSON();
    sent.push({ to: path || "/", acceptFingerprint: body.acceptFingerprint });
    const accepted = body.acceptFingerprint === fingerprint;
    if (path === "/test") return route.fulfill({ json: accepted ? { ...unknown, secure: true, signedIn: true, fullReport: true, state, problem: null } : unknown });
    if (!accepted) return route.fulfill({ status: 502, json: { error: unknown.problem.message, test: unknown } });
    const machine = { id: "n", name: body.name, printerId: body.printerId, host: body.host, serial: body.serial, fingerprint, hasCode: true, issuerVerified: false };
    machines.push(machine);
    return route.fulfill({ status: 201, json: machine });
  });

  await signedIn(page, "/machines");
  await page.getByRole("button", { name: "Add machine" }).click();
  const dialog = page.getByRole("dialog", { name: "Add a machine" });
  await dialog.getByLabel("Name").fill("New one");
  await dialog.getByLabel("Printer").selectOption(printers[0].id);
  await dialog.getByLabel("Address").fill("192.0.2.14");
  await dialog.getByLabel("Serial number").fill("01P00A000000000");
  await dialog.getByLabel("Access code").fill("12345678");

  // A test that is let past shows that the issuer was not verified.
  const result = dialog.getByRole("status", { name: "Test result" });
  await dialog.getByRole("button", { name: "Test", exact: true }).click();
  await expect(result.getByRole("listitem").filter({ hasText: "Certificate matches the serial: passed" })).toBeVisible();
  await expect(result.getByRole("listitem").filter({ hasText: "Issued by a known Bambu authority: failed" })).toContainText("Issued by CN=Somebody. 1 certificate presented.");
  await expect(result.getByRole("listitem").filter({ hasText: "Signed in: not reached" })).toBeVisible();
  await result.getByRole("button", { name: "Test anyway" }).click();
  await result.getByRole("button", { name: "Really send the access code?" }).click();
  await expect(result).toContainText("Issued by a known Bambu authority: not verified, accepted anyway");
  await expect(result).toContainText("Status received: passed");

  // Another address is another device, so what was agreed to no longer holds.
  await dialog.getByLabel("Address").fill("192.0.2.15");
  await dialog.getByRole("button", { name: "Save" }).click();
  const warning = result.getByRole("group", { name: "Unknown issuer" });
  await expect(warning).toContainText("pretending to be the printer");
  await expect(warning).toContainText(fingerprint);
  await expect(warning).not.toContainText("Your access code will be sent");
  await warning.getByRole("button", { name: "Add anyway" }).click();
  await expect(warning).toContainText("Your access code will be sent to this unverified device.");
  expect(sent).toHaveLength(3);
  if (process.env.PRINTDESK_SHOTS) await page.screenshot({ path: `${process.env.PRINTDESK_SHOTS}/machine-unknown-issuer.png` });
  await warning.getByRole("button", { name: "Really send the access code?" }).click();
  await expect(dialog).toHaveCount(0);
  // With a machine there, the page opens on how it is now.
  await page.getByRole("button", { name: "Setup", exact: true }).click();
  await expect(page.getByRole("listitem", { name: "New one" })).toContainText("Issuer not verified");
  if (process.env.PRINTDESK_SHOTS) await page.screenshot({ path: `${process.env.PRINTDESK_SHOTS}/machine-not-verified.png` });
  expect(sent).toEqual([
    { to: "/test", acceptFingerprint: null }, { to: "/test", acceptFingerprint: fingerprint },
    { to: "/", acceptFingerprint: null }, { to: "/", acceptFingerprint: fingerprint },
  ]);
});
