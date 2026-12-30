// One journey, in order, on one server: from an empty library to a project that is ready to print.
import { expect, test } from "@playwright/test";
import type { Locator } from "@playwright/test";
import { api, preset, signedIn, slicerFile, token } from "./support";

/** A line of the "Ready to print?" card, such as a slot with its color or a job with its printer. */
const line = (ready: Locator, ...words: string[]) => ready.getByRole("listitem").filter({ hasText: new RegExp("^" + words.join("\\s*")) });

test.describe.configure({ mode: "serial" });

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
  await expect(page.getByRole("alert")).toHaveText("Give every kept plate a job name.");
  await slots.first().fill("");
  await jobs.nth(1).fill("Inserts");
  await expect(page.getByRole("alert")).toHaveText("Name every slot the kept plates print with.");
  await slots.first().fill("Body");
  await expect(page.getByRole("alert")).toHaveCount(0);
  await jobs.first().fill("Case and lid");
  await page.getByLabel("Project name").fill("Pocket Case");

  await page.getByRole("button", { name: "Create project" }).click();
  await expect(page.getByRole("heading", { name: "Pocket Case" })).toBeVisible();
  await expect(page.getByText("slot 'Body' has no color: add a color option for it")).toBeVisible();
  await expect(page.getByLabel("Recipe for Case and lid")).toBeVisible();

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

test("options and colorways: what each slot offers, an optional job, a saved colorway", async ({ page }) => {
  await signedIn(page, "/projects");
  await page.getByRole("link", { name: /Pocket Case/ }).click();
  const offer = async (slot: string, ...names: string[]) => {
    for (const name of names) await page.getByRole("group", { name: `Colors offered for ${slot}` }).getByRole("button", { name }).click();
  };
  await offer("Body", "Black", "Purple");
  await offer("Logo", "Gold");
  await offer("Insert", "Hot Pink");
  await page.getByRole("button", { name: "Add a choice" }).click();
  await page.getByLabel("Name of the choice").fill("Inserts");
  await page.getByLabel("Name of the alternative").fill("With inserts");
  await page.getByRole("group", { name: "Jobs printed for With inserts" }).getByLabel("Inserts").check();
  await page.getByRole("button", { name: "Add an alternative" }).click();
  await page.getByLabel("Name of the alternative").nth(1).fill("Case only");
  await page.getByRole("button", { name: "Save options" }).click();
  await expect(page.getByText("Saved", { exact: true })).toBeVisible();

  const ready = page.locator("section[aria-labelledby=ready]");
  await expect(line(ready, "Body", "Black")).toBeVisible();
  await expect(line(ready, "Inserts")).toBeVisible();
  await expect(line(ready, "Insert", "Hot Pink")).toBeVisible();

  const colorways = page.locator("section[aria-labelledby=colorways]");
  await page.getByRole("button", { name: "Add a colorway" }).click();
  await page.getByLabel("Colorway name").fill("Royal");
  await colorways.getByLabel(/^Body color/).selectOption({ label: "Purple" });
  await colorways.getByLabel(/^Inserts/).selectOption({ label: "Case only" });
  await page.getByRole("button", { name: "Add colorway" }).click();
  await expect(page.getByRole("button", { name: "Edit Royal" })).toBeVisible();

  // Checking the colorway: purple body, and no inserts job or Insert slot.
  await ready.getByLabel("Check").selectOption({ label: "Royal" });
  await expect(line(ready, "Body", "Purple")).toBeVisible();
  await expect(line(ready, "Insert")).toHaveCount(0);

  // An option change that would leave the colorway meaningless is refused, and can be discarded.
  await page.getByRole("group", { name: "Colors offered for Body" }).getByRole("button", { name: "Purple" }).click();
  await page.getByRole("button", { name: "Save options" }).click();
  await expect(page.getByRole("alert")).toHaveText("colorway 'Royal' would no longer work: 'Body color' does not offer that color");
  await page.getByRole("button", { name: "Discard changes" }).click();
  await expect(page.getByRole("alert")).toHaveCount(0);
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

  await nav("Materials");
  for (const [name, type, printer, filament] of [["PLA", "PLA", "P2S", "PLA tuned"], ["TPU", "TPU", "P1S", "TPU tuned"]]) {
    await page.getByRole("button", { name: "New material" }).click();
    await page.getByLabel("Name of new material").fill(name);
    await page.getByLabel("Type of new material").fill(type);
    await page.getByLabel(`Filament preset for new material on ${printer}`).selectOption({ label: filament });
    await page.getByRole("button", { name: "Add", exact: true }).click();
    await expect(page.getByLabel(`Name of ${name}`)).toBeVisible();
  }

  await nav("Recipes");
  for (const [name, printer, process] of [["Case", "P2S", "Case 0.20"], ["TPU insert", "P1S", "TPU 0.20"]]) {
    await page.getByLabel("Name of new recipe").fill(name);
    await page.getByLabel(`Process preset for new recipe on ${printer}`).selectOption({ label: process });
    await page.getByRole("button", { name: "Add" }).click();
    await expect(page.getByLabel(`Name of ${name}`)).toBeVisible();
  }

  // Each color is given its material; it then leaves the ones that have none and joins the material's own.
  await nav("Materials");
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

  await nav("Projects");
  await page.getByRole("link", { name: /Pocket Case/ }).click();
  const ready = page.locator("section[aria-labelledby=ready]");
  // Chosen back to back, without waiting: both must stick.
  await page.getByLabel("Recipe for Case and lid").selectOption({ label: "Case" });
  await page.getByLabel("Recipe for Inserts").selectOption({ label: "TPU insert" });
  await expect(ready.getByText("Everything this needs is set up.")).toBeVisible();
  // Each job lands on the one printer that has all of its settings.
  await expect(line(ready, "Case and lid", "on P2S")).toBeVisible();
  await expect(line(ready, "Inserts", "on P1S")).toBeVisible();
});

test("a new version starts from the project's names and keeps its options", async ({ page }) => {
  await signedIn(page, "/imports");
  await page.getByLabel("Slicer file").setInputFiles({ name: "Pocket_Case-v3.3mf", mimeType: "application/octet-stream", buffer: slicerFile("12") });
  await page.getByLabel("Import as").selectOption({ label: "Version 2 of Pocket Case" });
  await expect(page.getByPlaceholder("Case and lid").first()).toHaveValue("Case and lid");
  await expect(page.getByPlaceholder("Slot name, such as Body").first()).toHaveValue("Body");

  await page.getByRole("button", { name: "Add as version 2" }).click();
  await expect(page.getByText(/^Version 2 ·/)).toBeVisible();
  await expect(page.getByText("These no longer line up")).toHaveCount(0);
  await expect(page.locator("section[aria-labelledby=ready]").getByText("Everything this needs is set up.")).toBeVisible();
  await expect(page.getByRole("button", { name: "Edit Royal" })).toBeVisible();
});

test("deleting: refused while something depends on it, with the reason; done once nothing does", async ({ page }) => {
  await signedIn(page, "/materials");
  const remove = async (what: string) => {
    await page.getByRole("button", { name: `Delete ${what}` }).click();
    await page.getByRole("button", { name: `Really delete ${what}?` }).click();
  };

  // Gold is offered by the project's Logo option.
  await page.getByRole("button", { name: "Material PLA" }).click();
  await page.getByRole("button", { name: "Edit Gold" }).click();
  await remove("Gold");
  await expect(page.getByRole("alert")).toHaveText("'Gold' is offered by 'Logo color' in Pocket Case; take it out of that option first");

  // A color nothing uses goes; pressing Delete once does nothing by itself.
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
  await expect(page.getByRole("alert")).toHaveText("job 'Case and lid' of Pocket Case prints with 'Case'; give it another recipe first");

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
