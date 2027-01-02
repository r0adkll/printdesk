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
  get: (url: string) => request.get(`/api/v1${url}`, { headers: { Authorization: `Bearer ${token()}` } }),
  post: (url: string, data: unknown) => request.post(`/api/v1${url}`, { data, headers: { Authorization: `Bearer ${token()}` } }),
});

// A 1x1 PNG, standing in for the picture a slicer saves of each plate.
const png = Uint8Array.from(atob("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNkYPhfDwAChwGA60e6kgAAAABJRU5ErkJggg=="), (c) => c.charCodeAt(0));

/**
 * A made-up slicer project shaped like a real one: a case plate printing in two filaments, an
 * insert plate printing in a third, and an empty plate. [logoPart] changes the geometry's ids, as
 * a redrawn part would, and [lidInsert] puts a second thing on the insert plate, in the first filament.
 */
/** A box from the origin to (x, y, z) as a 3mf mesh object, so that the project has geometry to draw. */
function box(id: number, x: number, y: number, z: number): string {
  const corners = [[0, 0], [x, 0], [x, y], [0, y]].flatMap(([cx, cy]) => [[cx, cy, 0], [cx, cy, z]]);
  const faces = [[0, 2, 4], [0, 4, 6], [1, 5, 3], [1, 7, 5], [0, 1, 3], [0, 3, 2], [2, 3, 5], [2, 5, 4], [4, 5, 7], [4, 7, 6], [6, 7, 1], [6, 1, 0]];
  return `<object id="${id}" type="model"><mesh><vertices>${corners.map(([vx, vy, vz]) => `<vertex x="${vx}" y="${vy}" z="${vz}"/>`).join("")}</vertices>` +
    `<triangles>${faces.map(([a, b, c]) => `<triangle v1="${a}" v2="${b}" v3="${c}"/>`).join("")}</triangles></mesh></object>`;
}

export function slicerFile(logoPart = "11", lidInsert = false): Buffer {
  const lid = (text: string) => (lidInsert ? text : "");
  const model = `<?xml version="1.0" encoding="UTF-8"?>
<config>
  <object id="1"><metadata key="name" value="Case"/><metadata key="extruder" value="1"/>
    <part id="10" subtype="normal_part"><metadata key="name" value="Case_Body.stl"/></part>
    <part id="${logoPart}" subtype="normal_part"><metadata key="name" value="Logo"/><metadata key="extruder" value="2"/></part>
  </object>
  <object id="3"><metadata key="name" value="Insert"/><metadata key="extruder" value="3"/>
    <part id="30" subtype="normal_part"><metadata key="name" value="Insert"/></part>
  </object>${lid(`<object id="4"><metadata key="name" value="Lid insert"/><metadata key="extruder" value="1"/><part id="40" subtype="normal_part"><metadata key="name" value="Lid insert"/></part></object>`)}
  <plate><metadata key="plater_id" value="1"/><metadata key="plater_name" value="Case plate"/><model_instance><metadata key="object_id" value="1"/></model_instance></plate>
  <plate><metadata key="plater_id" value="2"/><metadata key="plater_name" value=""/><model_instance><metadata key="object_id" value="3"/></model_instance>${lid(`<model_instance><metadata key="object_id" value="4"/></model_instance>`)}</plate>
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
      "3D/3dmodel.model": strToU8(`<model xmlns:p="x"><resources>
        <object id="1" type="model"><components>
          <component p:path="/3D/Objects/parts.model" objectid="10" transform="1 0 0 0 1 0 0 0 1 0 0 0"/>
          <component p:path="/3D/Objects/parts.model" objectid="${logoPart}" transform="1 0 0 0 1 0 0 0 1 20 12 8"/>
        </components></object>
        <object id="3" type="model"><components><component p:path="/3D/Objects/parts.model" objectid="30" transform="1 0 0 0 1 0 0 0 1 0 0 0"/></components></object>
        ${lid(`<object id="4" type="model"><components><component p:path="/3D/Objects/parts.model" objectid="40" transform="1 0 0 0 1 0 0 0 1 0 0 0"/></components></object>`)}
      </resources><build><item objectid="1" transform="1 0 0 0 1 0 0 0 1 100 100 0"/><item objectid="3" transform="1 0 0 0 1 0 0 0 1 100 100 0"/>${lid(`<item objectid="4" transform="1 0 0 0 1 0 0 0 1 150 100 0"/>`)}</build></model>`),
      "3D/Objects/parts.model": strToU8(`<model><resources>${box(10, 60, 40, 8)}${box(Number(logoPart), 20, 16, 2)}${box(30, 30, 30, 4)}${lid(box(40, 30, 20, 4))}</resources></model>`),
      "Metadata/model_settings.config": strToU8(model),
      "Metadata/project_settings.config": strToU8(JSON.stringify(settings)),
      "Metadata/plate_1.png": png,
      "Metadata/plate_2.png": png,
    }),
  );
}

/** A flattened preset as the sync tool would send it; small, but with the keys a job file is built from. */
export const preset = (kind: "MACHINE" | "PROCESS" | "FILAMENT", name: string, flavor = "bambu") => ({
  kind,
  name,
  flavor,
  systemBase: flavor === "bambu" ? "BBL 02.09.00.89" : "BBL 2.8.0.17",
  document: { name },
  flattened:
    kind === "FILAMENT"
      ? { name, type: "filament", filament_id: "GFA00", filament_extruder_variant: ["Direct Drive Standard"], nozzle_temperature: ["220"] }
      : { name, type: kind.toLowerCase(), version: "2.5.0.5", layer_height: "0.2" },
});
