// Typed client for the Printdesk API. Types are generated from docs/openapi.json (`npm run gen`).
import type { components } from "./api.gen";

type Schemas = components["schemas"];
export type Me = Schemas["Me"];
export type PrintJob = Schemas["PrintJob"];
export type Adjustment = Schemas["Adjustment"];
export type JobPrint = Schemas["JobPrint"];
export type PrintStatus = Schemas["PrintStatus"];
export type Slicing = Schemas["Slicing"];
export type SaveSlicing = Schemas["SaveSlicing"];
export type SavePrintJob = Schemas["SavePrintJob"];
export type SignInOptions = Schemas["SignInOptions"];
export type ImportDraft = Schemas["ImportDraft"];
export type DraftPlate = Schemas["DraftPlate"];
export type DraftFilament = Schemas["DraftFilament"];
export type Project = Schemas["Project"];
export type ProjectVersion = Schemas["ProjectVersion"];
export type Job = Schemas["Job"];
export type JobObject = Schemas["JobObject"];
export type SeamCorner = Schemas["SeamCorner"];
export type JobSeam = Schemas["JobSeam"];
export type ObjectShape = Schemas["ObjectShape"];
export type SaveJobSeam = Schemas["SaveJobSeam"];
export type Slot = Schemas["Slot"];
export type SlotChoice = Schemas["SlotChoice"];
export type JobChoice = Schemas["JobChoice"];
export type Resolution = Schemas["Resolution"];
export type AddedVersion = Schemas["AddedVersion"];
export type Color = Schemas["Color"];
export type Material = Schemas["Material"];
export type ProjectOption = Schemas["ProjectOption"];
export type ShapeChoice = Schemas["ShapeChoice"];
export type Colorway = Schemas["Colorway"];
export type ResolveRequest = Partial<Schemas["ResolveRequest"]>;
export type SaveColor = Schemas["SaveColor"];
export type Preset = Schemas["Preset"];
export type PresetKind = Schemas["PresetKind"];
export type Printer = Schemas["Printer"];
export type Recipe = Schemas["Recipe"];
export type ResolvedJob = Schemas["ResolvedJob"];
export type ApiToken = Schemas["ApiToken"];
export type CreatedToken = Schemas["CreatedToken"];
export type Machine = Schemas["Machine"];
export type Machines = Schemas["Machines"];
export type SaveMachine = Schemas["SaveMachine"];
export type TestMachine = Schemas["TestMachine"];
export type MachineTest = Schemas["MachineTest"];
export type MachineStatus = Schemas["MachineStatus"];
export type Camera = Schemas["Camera"];
export type LanSending = Schemas["LanSending"];
export type LanSendPlan = Schemas["LanSendPlan"];
export type PlannedFilament = Schemas["PlannedFilament"];
export type TrayOption = Schemas["TrayOption"];
export type LoadedUnit = Schemas["LoadedUnit"];
export type LoadedSlot = Schemas["LoadedSlot"];
export type FilamentTray = Schemas["FilamentTray"];
export type SendOverLan = Schemas["SendOverLan"];
export type PrinterState = Schemas["PrinterState"];
export type MachinePrint = Schemas["MachinePrint"];
export type Tray = Schemas["Tray"];
export type CatalogStatus = Schemas["CatalogStatus"];
export type CatalogBrand = Schemas["CatalogBrand"];
export type CatalogType = Schemas["CatalogType"];
export type CatalogLine = Schemas["CatalogLine"];
export type CatalogLinePlan = Schemas["CatalogLinePlan"];
export type AddedCatalogColors = Schemas["AddedCatalogColors"];

/** The slicers there are, by the word their presets, recipes and prints have for them (D114). The first is the usual one. */
export const slicers = [{ id: "bambu", name: "Bambu Studio" }, { id: "orca", name: "OrcaSlicer" }] as const;
export const BAMBU = slicers[0].id;
export const slicerName = (id: string) => slicers.find((slicer) => slicer.id === id)?.name ?? id;
/** Bambu Studio's presets have a place of their own on a printer, material or recipe; those of the others are kept by slicer. */
type PresetsBySlicer = Record<string, Record<string, string>>;

/** The server said no. `message` is its own explanation, written to be shown as it is. */
export class ApiFailure extends Error {
  /** `body` is everything the server said, for refusals that carry more than a sentence. */
  constructor(public status: number, message: string, public body?: unknown) {
    super(message);
  }
}

// Used only when the server has no sign-in provider (local development). Kept for the tab's
// lifetime, not on disk.
const TOKEN_KEY = "printdesk.token";
export const savedToken = () => sessionStorage.getItem(TOKEN_KEY);
export const saveToken = (token: string) => sessionStorage.setItem(TOKEN_KEY, token.trim());
export const forgetToken = () => sessionStorage.removeItem(TOKEN_KEY);

async function send(method: string, path: string, body?: BodyInit, contentType?: string): Promise<Response> {
  const headers: Record<string, string> = {};
  const token = savedToken();
  if (token) headers.Authorization = `Bearer ${token}`;
  if (contentType) headers["Content-Type"] = contentType;
  const response = await fetch(path, { method, headers, body, credentials: "same-origin" });
  if (!response.ok) {
    let message = `The server answered ${response.status}.`;
    let answer: unknown;
    try {
      answer = await response.json();
      message = (answer as { error?: string }).error ?? message;
    } catch {
      // not JSON; keep the generic message
    }
    throw new ApiFailure(response.status, message, answer);
  }
  return response;
}

async function json<T>(method: string, path: string, body?: unknown): Promise<T> {
  const response = await send(method, path, body === undefined ? undefined : JSON.stringify(body), body === undefined ? undefined : "application/json");
  return response.status === 204 ? (undefined as T) : ((await response.json()) as T);
}

const v1 = "/api/v1";

export const api = {
  signInOptions: () => json<SignInOptions>("GET", "/auth/options"),
  me: () => json<Me>("GET", `${v1}/me`),
  signOut: () => json<void>("POST", "/auth/logout"),

  projects: () => json<Project[]>("GET", `${v1}/projects`),
  /** Every project's id, in the order everyone is to have them in (D104). */
  orderProjects: (ids: string[]) => json<Project[]>("PUT", `${v1}/projects/order`, { ids }),
  project: (id: string) => json<Project>("GET", `${v1}/projects/${id}`),
  resolve: (projectId: string, request: ResolveRequest = {}) => json<Resolution>("POST", `${v1}/projects/${projectId}/resolve`, request),
  saveOptions: (projectId: string, options: ProjectOption[]) => json<Project>("PUT", `${v1}/projects/${projectId}/options`, { options }),
  createColorway: (projectId: string, name: string, choices: Record<string, string>) =>
    json<Colorway>("POST", `${v1}/projects/${projectId}/colorways`, { name, choices }),
  updateColorway: (projectId: string, id: string, name: string, choices: Record<string, string>) =>
    json<Colorway>("PUT", `${v1}/projects/${projectId}/colorways/${id}`, { name, choices }),
  renameProject: (id: string, name: string) => json<Project>("PUT", `${v1}/projects/${id}/name`, { name }),
  deleteProject: (id: string) => json<void>("DELETE", `${v1}/projects/${id}`),
  deleteColorway: (projectId: string, id: string) => json<void>("DELETE", `${v1}/projects/${projectId}/colorways/${id}`),

  // Jobs in the glossary's sense (D105). They are made in the desktop app, and sliced by the server (D115).
  printJobs: (filter: { active?: boolean; projectId?: string; limit: number; before?: string }) => {
    const query = new URLSearchParams(Object.entries(filter).flatMap(([key, value]) => (value === undefined ? [] : [[key, String(value)]])));
    return json<PrintJob[]>("GET", `${v1}/jobs?${query}`);
  },
  printJob: (id: string) => json<PrintJob>("GET", `${v1}/jobs/${id}`),
  /** What Printdesk can set on top of the presets when slicing (D112). */
  adjustments: () => json<Adjustment[]>("GET", `${v1}/adjustments`),
  savePrintJob: (id: string, details: SavePrintJob) => json<PrintJob>("PUT", `${v1}/jobs/${id}`, details),
  savePrintStatus: (jobId: string, printId: string, status: PrintStatus) =>
    json<PrintJob>("PUT", `${v1}/jobs/${jobId}/prints/${printId}/status`, { status }),
  /** Has the server slice a print anew. `anyWeight` is a person's word that it may be far lighter than before. */
  reslicePrint: (jobId: string, printId: string, anyWeight = false) =>
    json<PrintJob>("POST", `${v1}/jobs/${jobId}/prints/${printId}/reslice?on=server${anyWeight ? "&anyWeight=true" : ""}`),
  /** A print's sliced file, with the name the server gives it. */
  slicedFile: async (jobId: string, printId: string) => {
    const response = await send("GET", `${v1}/jobs/${jobId}/prints/${printId}/sliced`);
    return { name: /filename="?([^";]+)"?/.exec(response.headers.get("Content-Disposition") ?? "")?.[1] ?? "print.gcode.3mf", file: await response.blob() };
  },
  slicing: () => json<Slicing>("GET", `${v1}/slicing`),
  saveSlicing: (slicing: SaveSlicing) => json<Slicing>("PUT", `${v1}/slicing`, slicing),
  /** What sending a print straight to its machine would do now (D116). Does nothing. */
  checkSend: (jobId: string, printId: string, how: Partial<SendOverLan>) => json<LanSendPlan>("POST", `${v1}/jobs/${jobId}/prints/${printId}/send-lan/check`, how),
  /** Has the server begin to send it. How far that is comes with the print, as `lanSend`. */
  sendPrint: (jobId: string, printId: string, how: Partial<SendOverLan>) => json<PrintJob>("POST", `${v1}/jobs/${jobId}/prints/${printId}/send-lan`, how),
  deletePrintJob: (id: string) => json<void>("DELETE", `${v1}/jobs/${id}`),

  tokens: () => json<ApiToken[]>("GET", `${v1}/tokens`),
  createToken: (name: string) => json<CreatedToken>("POST", `${v1}/tokens`, { name }),
  revokeToken: (id: string) => json<void>("DELETE", `${v1}/tokens/${id}`),
  /** Deletes a color, material, recipe or printer. The server refuses, with the reason, while something still uses it. */
  remove: (kind: "colors" | "materials" | "recipes" | "printers", id: string) => json<void>("DELETE", `${v1}/${kind}/${id}`),

  colors: () => json<Color[]>("GET", `${v1}/colors`),
  createColor: (color: SaveColor) => json<Color>("POST", `${v1}/colors`, color),
  updateColor: (id: string, color: SaveColor) => json<Color>("PUT", `${v1}/colors/${id}`, color),
  materials: () => json<Material[]>("GET", `${v1}/materials`),
  saveMaterial: (id: string | null, material: { name: string; type: string; presets: Record<string, string>; enginePresets?: PresetsBySlicer }) =>
    json<Material>(id ? "PUT" : "POST", `${v1}/materials${id ? `/${id}` : ""}`, material),
  // The filament catalog: a public list of makers, their lines and colors, kept by the server (D72).
  catalog: () => json<CatalogStatus>("GET", `${v1}/catalog`),
  refreshCatalog: () => json<CatalogStatus>("POST", `${v1}/catalog/refresh`),
  catalogTypes: () => json<CatalogType[]>("GET", `${v1}/catalog/types`),
  catalogBrands: (type: string | null) => json<CatalogBrand[]>("GET", `${v1}/catalog/brands${type ? `?type=${encodeURIComponent(type)}` : ""}`),
  catalogLines: (brand: string, type: string | null) =>
    json<CatalogLine[]>("GET", `${v1}/catalog/lines?brand=${encodeURIComponent(brand)}${type ? `&type=${encodeURIComponent(type)}` : ""}`),
  catalogLine: (id: string) => json<CatalogLinePlan>("GET", `${v1}/catalog/lines/${id}`),
  addCatalogColors: (lineId: string, colors: string[]) => json<AddedCatalogColors>("POST", `${v1}/catalog/lines/${lineId}/colors`, { colors }),
  recipes: () => json<Recipe[]>("GET", `${v1}/recipes`),
  saveRecipe: (id: string | null, recipe: { name: string; presets: Record<string, string>; engine?: string; enginePresets?: PresetsBySlicer }) =>
    json<Recipe>(id ? "PUT" : "POST", `${v1}/recipes${id ? `/${id}` : ""}`, recipe),
  printers: () => json<Printer[]>("GET", `${v1}/printers`),
  savePrinter: (id: string | null, printer: { name: string; model: string; machinePreset: string | null; enginePresets?: Record<string, string> }) =>
    json<Printer>(id ? "PUT" : "POST", `${v1}/printers${id ? `/${id}` : ""}`, printer),
  // Machines: the physical printers on the network (D96).
  machines: () => json<Machines>("GET", `${v1}/machines`),
  testMachine: (machine: TestMachine) => json<MachineTest>("POST", `${v1}/machines/test`, machine),
  saveMachine: (id: string | null, machine: SaveMachine) => json<Machine>(id ? "PUT" : "POST", `${v1}/machines${id ? `/${id}` : ""}`, machine),
  deleteMachine: (id: string) => json<void>("DELETE", `${v1}/machines/${id}`),
  /** The last prints that were done or stopped on each machine, newest first. */
  endedPrints: () => json<MachinePrint[]>("GET", `${v1}/machines/ended-prints`),
  machineStatus: (id: string) => json<MachineStatus>("GET", `${v1}/machines/${id}/status`),
  /** Whether the server sends prints straight to a machine, and whether the machine would take them. */
  camera: (id: string) => json<Camera>("GET", `${v1}/machines/${id}/camera`),
  switchCamera: (id: string, enabled: boolean) => json<Camera>("PUT", `${v1}/machines/${id}/camera`, { enabled }),
  /** Has the server connect to the camera once, also where the printer had refused it. */
  testCamera: (id: string) => json<Camera>("POST", `${v1}/machines/${id}/camera/test`),
  cameraStill: async (id: string) => {
    const response = await send("GET", `${v1}/machines/${id}/camera/still`);
    return { picture: await response.blob(), takenAt: Number(response.headers.get("Printdesk-Taken-At")) };
  },
  lanSending: (id: string) => json<LanSending>("GET", `${v1}/machines/${id}/lan-send`),
  switchLanSending: (id: string, enabled: boolean) => json<LanSending>("PUT", `${v1}/machines/${id}/lan-send`, { enabled }),
  presets: () => json<Preset[]>("GET", `${v1}/presets`),
  /** Chooses the corner one object's seam is hidden at, or with none leaves it as the file has it (D103). */
  saveSeam: (projectId: string, seam: SaveJobSeam) => json<Project>("PUT", `${v1}/projects/${projectId}/seams`, seam),
  saveJobRecipes: (projectId: string, jobs: Record<string, string>) => json<Project>("PUT", `${v1}/projects/${projectId}/recipes`, { jobs }),
  addVersion: (projectId: string, draftId: string, slots: SlotChoice[], jobs: JobChoice[]) =>
    json<AddedVersion>("POST", `${v1}/projects/${projectId}/versions`, { draftId, slots, jobs }),

  imports: () => json<ImportDraft[]>("GET", `${v1}/imports`),
  importDraft: (id: string) => json<ImportDraft>("GET", `${v1}/imports/${id}`),
  upload: async (file: File) =>
    (await (await send("POST", `${v1}/imports?name=${encodeURIComponent(file.name)}`, file, "application/octet-stream")).json()) as ImportDraft,
  confirm: (draftId: string, projectName: string, slots: SlotChoice[], jobs: JobChoice[]) =>
    json<Project>("POST", `${v1}/imports/${draftId}/confirm`, { projectName, slots, jobs }),

  /**
   * A picture of a project, or of one of its jobs, drawn by the server in the colours of some
   * choices. A local address an <img> can show; the caller revokes it.
   */
  preview: async (projectId: string, jobId: string | null, request: { colorway?: string | null; choices?: Record<string, string>; face?: "top" | "bottom" }) =>
    URL.createObjectURL(await (await send("POST", `${v1}/projects/${projectId}${jobId ? `/jobs/${jobId}` : ""}/preview`, JSON.stringify(request), "application/json")).blob()),

  /** A job's geometry, packed (see lib/solid); null when the server has none for it. */
  mesh: async (projectId: string, jobId: string): Promise<ArrayBuffer | null> => {
    try {
      return await (await send("GET", `${v1}/projects/${projectId}/jobs/${jobId}/mesh`)).arrayBuffer();
    } catch (e) {
      if (e instanceof ApiFailure && e.status === 404) return null;
      throw e;
    }
  },

  /** A picture behind sign-in, as a local address an <img> can show. The caller revokes it. */
  image: async (path: string) => URL.createObjectURL(await (await send("GET", path)).blob()),
};

export const draftPlatePicture = (draftId: string, plate: number) => `${v1}/imports/${draftId}/plates/${plate}/thumbnail`;
export const jobPicture = (projectId: string, jobId: string) => `${v1}/projects/${projectId}/jobs/${jobId}/thumbnail`;

/** A color as it reads where one is chosen: its name, and its material, since two materials can each have a "Black". */
export const colorLabel = (color: Color | undefined, materials: Material[]) => {
  if (!color) return "A color that no longer exists";
  const material = materials.find((each) => each.id === color.materialId);
  return material ? `${color.name} · ${material.name}` : color.name;
};

/** The colors a color option offers: its materials' colors less the ones left out, and the ones named one by one (D76). The server's rule, kept in step with it. */
export const offeredBy = (option: ProjectOption, colors: Color[]) =>
  colors.filter((color) => (!!color.materialId && option.materials.includes(color.materialId) && !option.excludedColors.includes(color.id)) || option.allowedColors.includes(color.id));
