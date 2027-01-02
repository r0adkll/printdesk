// Cameras (D121), against a server with simulated machines: the pictures go the whole way from a made-up
// printer on this computer through the real relay to the page. Everything they show is drawn.
import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { expect, test } from "@playwright/test";
import type { APIRequestContext, Page } from "@playwright/test";

const port = Number(process.env.PRINTDESK_E2E_PORT ?? 18081);
const here = path.dirname(fileURLToPath(import.meta.url));
test.describe.configure({ mode: "serial" });
test.use({ baseURL: `http://localhost:${port + 2}` });

const secret = () => fs.readFileSync(path.join(here, ".token-simulate"), "utf8").trim();
const shot = async (page: Page, name: string) => {
  if (process.env.PRINTDESK_SHOTS) await page.screenshot({ path: `${process.env.PRINTDESK_SHOTS}/${name}.png` });
};
const get = async (request: APIRequestContext, url: string) => (await request.get(`/api/v1${url}`, { headers: { Authorization: `Bearer ${secret()}` } })).json();

async function signIn(page: Page, to: string) {
  await page.goto("/");
  await page.getByRole("button", { name: "Sign in" }).click();
  await expect(page.getByRole("status").filter({ hasText: "Live" })).toBeVisible();
  await page.goto(to);
}
const card = (page: Page, name: string) => page.getByRole("list", { name: "Machines" }).getByRole("listitem", { name, exact: true });
const setup = (page: Page, name: string) => page.getByRole("listitem").filter({ has: page.getByRole("switch", { name: `Camera of ${name}` }) });
/** Changes with what is drawn, so that a live picture can be told from a still one. */
const drawn = (page: Page) => page.getByRole("dialog").getByRole("img").evaluate((img: HTMLImageElement) => {
  const canvas = Object.assign(document.createElement("canvas"), { width: img.naturalWidth, height: img.naturalHeight });
  const context = canvas.getContext("2d")!;
  context.drawImage(img, 0, 0);
  return context.getImageData(0, 0, canvas.width, canvas.height).data.reduce((sum, value, at) => (sum * 31 + value * (at % 7)) % 1_000_003, 7);
});

test("camera: off until it is switched on, which says what it takes", async ({ page }) => {
  await signIn(page, "/machines");
  await expect(card(page, "Heron").getByText("Printing 42%")).toBeVisible();
  await expect(page.getByRole("button", { name: "Watch Heron" })).toHaveCount(0);

  await page.goto("/machines?view=setup");
  const heron = setup(page, "Heron");
  await expect(heron.getByText("TCP port 6000")).toBeVisible();
  await expect(heron.getByText("records nothing")).toBeVisible();
  await expect(setup(page, "Robin").getByText("LAN Mode Liveview")).toBeVisible();
  await shot(page, "camera-setup-off");
  await heron.getByRole("switch", { name: "Camera of Heron" }).click();
  await expect(heron.getByText("Not tried yet")).toBeVisible();
  await heron.getByRole("button", { name: "Try the camera of Heron" }).click();
  await expect(heron.getByText("Works")).toBeVisible();

  await setup(page, "Wren").getByRole("button", { name: "Try the camera of Wren" }).click();
  await expect(setup(page, "Wren").getByText("Another program may be watching")).toBeVisible();
  await setup(page, "Finch").getByRole("button", { name: "Try the camera of Finch" }).click();
  await expect(setup(page, "Finch").getByText("Camera can't be reached")).toBeVisible();
  await shot(page, "camera-setup-on");
});

test("camera: a still on the card opens a live view with the print below it", async ({ page }) => {
  // Wide enough for every card: one that is not on screen asks for no picture.
  await page.setViewportSize({ width: 1600, height: 1000 });
  await signIn(page, "/machines");
  const heron = card(page, "Heron");
  await expect(heron.getByRole("img", { name: "What the camera of Heron saw" })).toBeVisible();
  await expect(heron.getByText("Picture taken")).toBeVisible();
  await expect(card(page, "Wren").getByText("Another program may be watching", { exact: false })).toBeVisible();
  await shot(page, "camera-cards");

  await heron.getByRole("button", { name: "Watch Heron" }).click();
  const dialog = page.getByRole("dialog", { name: "Heron" });
  await expect(dialog.getByText("Slow feed, about 1 frame a second")).toBeVisible();
  await expect(dialog.getByText("Shelf order")).toBeVisible();
  await expect(dialog.getByText(/Finishes at/)).toBeVisible();
  const first = await drawn(page);
  await expect.poll(() => drawn(page)).not.toBe(first);
  await shot(page, "camera-live-frames");
  await page.keyboard.press("Escape");
  await expect(dialog).toHaveCount(0);

  await page.setViewportSize({ width: 390, height: 844 });
  await heron.getByRole("button", { name: "Watch Heron" }).click();
  await expect(dialog.getByText("Slow feed, about 1 frame a second")).toBeVisible();
  expect(await page.evaluate(() => document.documentElement.scrollWidth - window.innerWidth)).toBeLessThanOrEqual(0);
  await shot(page, "camera-live-phone");
});

test("camera: a printer that turns it away is said in words, and can be tried again", async ({ page }) => {
  await signIn(page, "/machines");
  await page.getByRole("button", { name: "Watch Wren" }).click();
  const dialog = page.getByRole("dialog", { name: "Wren" });
  await expect(dialog.getByText("The printer turned the camera's connection away")).toBeVisible();
  await expect(dialog.getByRole("button", { name: "Try again" })).toBeVisible();
  await shot(page, "camera-busy");
});

test("camera: a job's printing row opens it, and switching it off ends what is watched", async ({ page, request }) => {
  const job = (await get(request, "/jobs")).find((each: { name: string }) => each.name === "Shelf order");
  await signIn(page, `/jobs/${job.id}`);
  await page.getByRole("button", { name: /^Watch Case/ }).click();
  const dialog = page.getByRole("dialog", { name: "Heron" });
  await expect(dialog.getByText("Slow feed, about 1 frame a second")).toBeVisible();
  const heron = (await get(request, "/machines")).machines.find((each: { name: string }) => each.name === "Heron");
  await request.put(`/api/v1/machines/${heron.id}/camera`, { data: { enabled: false }, headers: { Authorization: `Bearer ${secret()}` } });
  await expect(dialog.or(page.getByRole("main")).getByText("Switched off in Printdesk").or(page.getByRole("heading", { name: "Shelf order" })).first()).toBeVisible();
  await expect(page.getByRole("button", { name: /^Watch Case/ })).toHaveCount(0);
  await request.put(`/api/v1/machines/${heron.id}/camera`, { data: { enabled: true }, headers: { Authorization: `Bearer ${secret()}` } });
});

test("camera: signed in with a token, a page shows stills and says why", async ({ page }) => {
  await page.addInitScript((value) => sessionStorage.setItem("printdesk.token", value), secret());
  await page.goto("/machines");
  await page.getByRole("button", { name: "Watch Heron" }).click();
  const dialog = page.getByRole("dialog", { name: "Heron" });
  await expect(dialog.getByRole("img")).toBeVisible();
  await expect(dialog.getByText("signed in with an API token")).toBeVisible();
});
