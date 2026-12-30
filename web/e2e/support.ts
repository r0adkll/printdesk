import fs from "node:fs";
import path from "node:path";
import { fileURLToPath } from "node:url";
import { strToU8, zipSync } from "fflate";
import type { APIRequestContext, Page } from "@playwright/test";

const here = path.dirname(fileURLToPath(import.meta.url));
export const token = () => fs.readFileSync(path.join(here, ".token"), "utf8").trim();

/** Opens the app already signed in, the way a tab that had pasted the token would be. */
export async function signedIn(page: Page, to = "/") {
  await page.addInitScript((value) => sessionStorage.setItem("printdesk.token", value), token());
  await page.goto(to);
}

export const api = (request: APIRequestContext) => ({
  post: (url: string, data: unknown) => request.post(`/api/v1${url}`, { data, headers: { Authorization: `Bearer ${token()}` } }),
});

// A 1x1 PNG, standing in for the picture a slicer saves of each plate.
const png = Uint8Array.from(atob("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNkYPhfDwAChwGA60e6kgAAAABJRU5ErkJggg=="), (c) => c.charCodeAt(0));

/**
 * A made-up slicer project shaped like a real one: a case plate printing in two filaments, an
 * insert plate printing in a third, and an empty plate. [logoPart] changes the geometry's ids, as
 * a redrawn part would.
 */
export function slicerFile(logoPart = "11"): Buffer {
  const model = `<?xml version="1.0" encoding="UTF-8"?>
<config>
  <object id="1"><metadata key="name" value="Case"/><metadata key="extruder" value="1"/>
    <part id="10" subtype="normal_part"><metadata key="name" value="Case_Body.stl"/></part>
    <part id="${logoPart}" subtype="normal_part"><metadata key="name" value="Logo"/><metadata key="extruder" value="2"/></part>
  </object>
  <object id="3"><metadata key="name" value="Insert"/><metadata key="extruder" value="3"/>
    <part id="30" subtype="normal_part"><metadata key="name" value="Insert"/></part>
  </object>
  <plate><metadata key="plater_id" value="1"/><metadata key="plater_name" value="Case plate"/><model_instance><metadata key="object_id" value="1"/></model_instance></plate>
  <plate><metadata key="plater_id" value="2"/><metadata key="plater_name" value=""/><model_instance><metadata key="object_id" value="3"/></model_instance></plate>
  <plate><metadata key="plater_id" value="3"/><metadata key="plater_name" value=""/></plate>
</config>`;
  const settings = {
    filament_settings_id: ["PLA Basic", "PLA Matte", "TPU 95A"],
    filament_colour: ["#FEC600", "#FFFFFF", "#F930F3"],
    filament_type: ["PLA", "PLA", "TPU"],
    printer_settings_id: "Test Printer 0.4",
    print_settings_id: "0.20mm Test",
    curr_bed_type: "Textured PEI Plate",
    wipe_tower_x: ["165", "165", "165"],
    wipe_tower_y: ["200", "200", "200"],
    version: "02.09.02.65",
  };
  return Buffer.from(
    zipSync({
      "3D/3dmodel.model": strToU8("<model/>"),
      "Metadata/model_settings.config": strToU8(model),
      "Metadata/project_settings.config": strToU8(JSON.stringify(settings)),
      "Metadata/plate_1.png": png,
      "Metadata/plate_2.png": png,
    }),
  );
}

/** A flattened preset as the sync tool would send it; small, but with the keys a job file is built from. */
export const preset = (kind: "MACHINE" | "PROCESS" | "FILAMENT", name: string) => ({
  kind,
  name,
  flavor: "bambu",
  systemBase: "BBL 02.09.00.89",
  document: { name },
  flattened:
    kind === "FILAMENT"
      ? { name, type: "filament", filament_id: "GFA00", filament_extruder_variant: ["Direct Drive Standard"], nozzle_temperature: ["220"] }
      : { name, type: kind.toLowerCase(), version: "2.5.0.5", layer_height: "0.2" },
});
