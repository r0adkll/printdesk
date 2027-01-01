// A project, edited part by part: its slots, jobs, choices and colorways on the left, the one in
// hand in the middle, and what would print on the right (D77).
import clsx from "clsx";
import { useRef, useState } from "react";
import type { ReactNode } from "react";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { Link, useLocation, useNavigate, useParams } from "react-router";
import { Check, CircleCheck, Pencil, Plus, Trash2 } from "lucide-react";
import { api, BAMBU, offeredBy, slicerName } from "@/lib/api";
import type { Color, Colorway, Job, JobObject, Material, Project, ProjectOption, ProjectVersion, Recipe, Resolution, SeamCorner } from "@/lib/api";
import { ModelView } from "@/components/ModelView";
import { ColorPick, MaterialPickerDialog, matchesColor } from "@/components/ColorPicker";
import { ProjectJobs } from "@/components/ProjectJobs";
import { jobKeys } from "@/lib/jobs";
import { Button, Card, DeleteButton, Input, Notice, PageHeader, Preview, Select, Swatch } from "@/components/ui";

const DEFAULTS = "";
type Picked =
  | { kind: "slot" | "job" | "choice" | "colorway"; key: string }
  | { kind: "new-choice" }
  | { kind: "new-colorway" }
  | { kind: "project" };

const count = (n: number, one: string) => `${n} ${one}${n === 1 ? "" : "s"}`;
const colorOption = (options: ProjectOption[], slot: string) => options.find((option) => option.kind === "COLOR" && option.slot === slot);
const shapeOf = (options: ProjectOption[], job: string) => options.find((option) => option.kind === "SHAPE" && option.choices.some((choice) => choice.jobs.includes(job)));
/** A change to the options, given the latest ones: the new options, why it cannot be done, or null for none. */
type Edit = (options: ProjectOption[]) => ProjectOption[] | string | null;
/** More than this many, and a list gets a search instead of showing everything. */
const MANY = 8;
const blank = { slot: null, materials: [], excludedColors: [], allowedColors: [], defaultColor: null, choices: [], defaultChoice: null };

export function ProjectDetail() {
  const { id = "" } = useParams();
  // Set by the import page when a new version left something that no longer lines up.
  const toFix = (useLocation().state as { toFix?: string[] } | null)?.toFix ?? [];
  const queryClient = useQueryClient();
  const [checked, setChecked] = useState(DEFAULTS);
  const [picked, setPicked] = useState<Picked | null>(null);
  const [refusal, setRefusal] = useState<string | null>(null);
  const [model, setModel] = useState(false);
  const project = useQuery({ queryKey: ["project", id], queryFn: () => api.project(id) });
  const colors = useQuery({ queryKey: ["colors"], queryFn: api.colors });
  const recipes = useQuery({ queryKey: ["recipes"], queryFn: api.recipes });
  const materials = useQuery({ queryKey: ["materials"], queryFn: api.materials });
  const check = useQuery({ queryKey: ["project", id, "resolve", checked], queryFn: () => api.resolve(id, checked === DEFAULTS ? {} : { colorway: checked }) });
  const refresh = () => queryClient.invalidateQueries({ queryKey: ["project", id] });
  // Changes are sent one after another, each starting from what the last one left.
  const queue = useRef<Promise<boolean>>(Promise.resolve(true));

  if (project.error) return <Notice tone="danger">{project.error.message}</Notice>;
  if (!project.data || !colors.data || !recipes.data || !materials.data) return null;
  const data = project.data;
  const version = data.versions[data.versions.length - 1];

  // A colorway that was just deleted is no longer a valid thing to check.
  const viewing = data.colorways.some((saved) => saved.id === checked) ? checked : DEFAULTS;
  if (viewing !== checked) setChecked(viewing);
  // Changes whenever a picture of this project might: its geometry, options, colorways or any color's shade.
  const stamp = JSON.stringify([version.id, data.options, data.colorways, colors.data.map((color) => color.hex)]);

  /** Does one change on the server and looks again. A refusal is shown in the server's own words, and the answer is false. */
  const change = (action: () => Promise<unknown>) => {
    queue.current = queue.current.then(async () => {
      setRefusal(null);
      try {
        await action();
        await refresh();
        return true;
      } catch (e) {
        setRefusal((e as Error).message);
        return false;
      }
    });
    return queue.current;
  };
  /**
   * Changes the options, worked out from what the server has now and not from what this page last
   * drew: two quick changes must not undo each other. [edit] answers the new options, a reason it
   * cannot be done, or null for no change.
   */
  const editOptions = (edit: Edit) => change(async () => {
    const result = edit((await api.project(id)).options);
    if (typeof result === "string") throw new Error(result);
    if (result) await api.saveOptions(id, result);
  });
  const pick = (next: Picked) => { setRefusal(null); setPicked(next); if (next.kind === "colorway") setChecked(next.key); };

  const first: Picked = version.slots.length > 0 ? { kind: "slot", key: version.slots[0].name } : { kind: "project" };
  const stillThere = (at: Picked) =>
    at.kind === "slot" ? version.slots.some((slot) => slot.name === at.key)
      : at.kind === "job" ? version.jobs.some((job) => job.name === at.key)
        : at.kind === "choice" ? data.options.some((option) => option.kind === "SHAPE" && option.name === at.key)
          : at.kind === "colorway" ? data.colorways.some((colorway) => colorway.id === at.key)
            : true;
  const showing = picked && stillThere(picked) ? picked : first;
  const on = (kind: Picked["kind"], key?: string) => showing.kind === kind && (key === undefined || ("key" in showing && showing.key === key));
  const shapes = data.options.filter((option) => option.kind === "SHAPE");
  const hex = (colorId: string | undefined) => colors.data.find((color) => color.id === colorId)?.hex;

  return (
    <>
      <PageHeader title={data.name} heading={<ProjectName key={data.id} project={data} />} detail={`Version ${version.number} · imported ${new Date(version.createdAtEpochMillis).toLocaleDateString()}`} />
      {toFix.length > 0 && (
        <div className="mb-5">
          <Notice tone="warn">
            <p className="font-medium">The new version changed some names. These no longer line up:</p>
            <ul className="mt-1 list-disc pl-5">{toFix.map((line) => <li key={line}>{line}</li>)}</ul>
          </Notice>
        </div>
      )}
      {/* The model wants room, so in 3D the last column takes the larger share. */}
      <div className={clsx("grid items-start gap-6 lg:grid-cols-[18rem_minmax(0,1fr)]", model ? "xl:grid-cols-[18rem_minmax(17rem,1fr)_minmax(0,1.6fr)]" : "xl:grid-cols-[18rem_minmax(0,1fr)_20rem]")}>
        <nav aria-label="Parts of the project" className="flex flex-col gap-1.5">
          <Heading>Slots</Heading>
          {version.slots.map((slot) => {
            const option = colorOption(data.options, slot.name);
            const offered = option ? offeredBy(option, colors.data) : [];
            const names = option?.materials.map((materialId) => materials.data.find((material) => material.id === materialId)?.name).filter(Boolean) ?? [];
            return (
              <Entry
                key={slot.id} label={`Slot ${slot.name}`} selected={on("slot", slot.name)} onClick={() => pick({ kind: "slot", key: slot.name })} title={slot.name}
                detail={names.length > 0 ? names.join(", ") : offered.length > 0 ? "colors picked one by one" : "no material yet"}
                note={offered.length > 0 ? count(offered.length, "color") : "needs a material"} warn={offered.length === 0}
              />
            );
          })}
          <Heading>Plates</Heading>
          {version.jobs.map((job) => {
            const recipe = recipes.data.find((each) => each.id === data.jobRecipes[job.name]);
            return (
              <Entry
                key={job.id} label={`Plate ${job.name}`} selected={on("job", job.name)} onClick={() => pick({ kind: "job", key: job.name })} title={job.name}
                detail={`Plate ${job.plateIndex}${shapeOf(data.options, job.name) ? " · not always printed" : ""}`}
                note={recipe ? recipe.name : "needs a recipe"} warn={!recipe}
              />
            );
          })}
          {shapes.length > 0 && <Heading>Choices between plates</Heading>}
          {shapes.map((option) => (
            <Entry key={option.name} label={`Choice ${option.name}`} selected={on("choice", option.name)} onClick={() => pick({ kind: "choice", key: option.name })} title={option.name} detail={option.choices.map((choice) => choice.name).join(" or ")} />
          ))}
          <button type="button" onClick={() => pick({ kind: "new-choice" })} className={clsx("rounded-lg px-3 py-1.5 text-left text-sm", on("new-choice") ? "text-accent" : "text-muted hover:text-fg")}>+ Choice between plates</button>
          <Heading>Colorways</Heading>
          {data.colorways.map((colorway) => (
            <Entry
              key={colorway.id} label={`Colorway ${colorway.name}`} selected={on("colorway", colorway.id)} onClick={() => pick({ kind: "colorway", key: colorway.id })} title={colorway.name}
              swatches={data.options.filter((option) => option.kind === "COLOR").map((option) => hex(colorway.choices[option.name]))}
            />
          ))}
          <button type="button" onClick={() => pick({ kind: "new-colorway" })} disabled={data.options.length === 0} className={clsx("rounded-lg px-3 py-1.5 text-left text-sm disabled:opacity-50", on("new-colorway") ? "text-accent" : "text-muted hover:text-fg")}>+ New colorway</button>
          <button type="button" onClick={() => pick({ kind: "project" })} className={clsx("mt-4 rounded-lg px-3 py-1.5 text-left text-sm", on("project") ? "text-accent" : "text-subtle hover:text-fg")}>Delete this project…</button>
        </nav>

        <div className="flex min-w-0 flex-col gap-4">
          {refusal && <Notice tone="danger">{refusal}</Notice>}
          {showing.kind === "slot" && (
            <SlotPane key={showing.key} slot={showing.key} options={data.options} colors={colors.data} materials={materials.data} onEdit={editOptions} />
          )}
          {showing.kind === "job" && (
            <JobPane
              job={version.jobs.find((job) => job.name === showing.key)!} project={data} version={version} recipes={recipes.data} resolution={check.data} stamp={stamp} viewing={viewing}
              onRecipe={(recipeId) => change(async () => {
                const next = { ...(await api.project(id)).jobRecipes };
                if (recipeId === "") delete next[showing.key];
                else next[showing.key] = recipeId;
                await api.saveJobRecipes(id, next);
              })}
              onOpenChoice={(name) => pick({ kind: "choice", key: name })}
            />
          )}
          {(showing.kind === "choice" || showing.kind === "new-choice") && (
            <ChoicePane
              key={showing.kind === "choice" ? showing.key : "new"} option={showing.kind === "choice" ? shapes.find((option) => option.name === showing.key) : undefined} version={version} options={data.options}
              onSave={async (option, replacing) => {
                // Turn to it only once it is really there; a refused one stays in the form as typed.
                if (await editOptions((options) => (replacing ? options.map((each) => (each.name === replacing ? option : each)) : [...options, option]))) setPicked({ kind: "choice", key: option.name });
              }}
              onDelete={(name) => editOptions((options) => options.filter((each) => each.name !== name))}
            />
          )}
          {(showing.kind === "colorway" || showing.kind === "new-colorway") && (
            <ColorwayPane
              key={showing.kind === "colorway" ? showing.key : "new"} project={data} colors={colors.data} materials={materials.data} stamp={stamp}
              colorway={showing.kind === "colorway" ? data.colorways.find((each) => each.id === showing.key) : undefined}
              onSave={async (name, choices, existing) => {
                let saved: Colorway | undefined;
                const done = await change(async () => { saved = existing ? await api.updateColorway(id, existing.id, name, choices) : await api.createColorway(id, name, choices); });
                // Once it is there, it is the one in hand and the one being checked.
                if (done && saved) { setPicked({ kind: "colorway", key: saved.id }); setChecked(saved.id); }
              }}
              onDelete={(colorway) => change(() => api.deleteColorway(id, colorway.id))}
            />
          )}
          {showing.kind === "project" && <DeletePane project={data} />}
        </div>

        <section aria-labelledby="ready" className="flex flex-col gap-3 lg:col-span-2 xl:col-span-1">
          <Card className="flex flex-col gap-3 p-4">
            <div role="group" aria-label="How the project is shown" className="inline-flex self-start rounded-lg border border-border bg-bg p-0.5 text-sm">
              <button type="button" aria-pressed={!model} onClick={() => setModel(false)} className={clsx("rounded-md px-3 py-0.5", !model ? "bg-hover text-fg" : "text-muted")}>Picture</button>
              <button type="button" aria-pressed={model} onClick={() => setModel(true)} className={clsx("rounded-md px-3 py-0.5", model ? "bg-hover text-fg" : "text-muted")}>3D</button>
            </div>
            {model ? (
              <ModelView projectId={data.id} jobs={check.data?.jobs ?? []} colors={Object.fromEntries((check.data?.slots ?? []).map((slot) => [slot.slotId, slot.color?.hex]))} stamp={version.id} className="h-[min(max(60vh,420px),calc(100vh-8rem))] w-full" />
            ) : (
              <Preview projectId={data.id} colorway={viewing === DEFAULTS ? null : viewing} stamp={stamp} alt={`${data.name} in these colors`} className="aspect-square w-full" />
            )}
            <label className="flex items-center justify-between gap-2 text-sm text-muted">
              <span id="ready" className="font-display text-base font-semibold text-fg">Ready to print?</span>
              <span className="flex items-center gap-2">
                Check
                <Select value={viewing} onChange={(e) => setChecked(e.target.value)} aria-label="Check">
                  <option value={DEFAULTS}>the defaults</option>
                  {data.colorways.map((saved) => <option key={saved.id} value={saved.id}>{saved.name}</option>)}
                </Select>
              </span>
            </label>
            {check.error && <Notice tone="danger">{check.error.message}</Notice>}
            {check.data && <Readiness resolution={check.data} />}
          </Card>
        </section>
      </div>
      <ProjectJobs projectId={data.id} />
    </>
  );
}

function Heading({ children }: { children: ReactNode }) {
  return <div className="px-3 pb-0.5 pt-3 text-xs font-medium text-subtle first:pt-0">{children}</div>;
}

/** One part of the project in the left-hand list, with what it still needs. */
function Entry({ label, title, detail, note, warn, swatches, selected, onClick }: { label: string; title: string; detail?: string; note?: string; warn?: boolean; swatches?: (string | undefined)[]; selected: boolean; onClick: () => void }) {
  return (
    <button
      type="button" aria-label={label} aria-current={selected} onClick={onClick}
      className={clsx("flex flex-col gap-0.5 rounded-xl border px-3 py-2 text-left", selected ? "border-accent bg-accent/5" : "border-transparent hover:bg-hover")}
    >
      <span className="flex items-baseline justify-between gap-3">
        <span className="truncate font-medium">{title}</span>
        {note && <span className={clsx("shrink-0 text-xs", warn ? "text-warn" : "text-muted")}>{note}</span>}
        {swatches && <span className="flex shrink-0 items-center gap-1">{swatches.map((each, index) => <Swatch key={index} colour={each} className="size-3.5" />)}</span>}
      </span>
      {detail && <span className="truncate text-xs text-muted">{detail}</span>}
    </button>
  );
}

/** What would print with the choices being checked, and anything still missing. */
function Readiness({ resolution }: { resolution: Resolution }) {
  const missing = [...resolution.problems, ...resolution.settingsProblems];
  return (
    <>
      <div>
        <div className="mb-1 text-xs font-medium text-subtle">Plates that print</div>
        <ul className="space-y-1 text-sm">
          {resolution.jobs.map((job) => (
            <li key={job.jobId}>
              {job.name}
              {job.printer && <span className="text-muted"> on {job.printer.name}{job.engine !== BAMBU && `, sliced with ${slicerName(job.engine)}`}</span>}
            </li>
          ))}
        </ul>
        {resolution.jobs.length === 0 && <span className="text-sm text-muted">None</span>}
      </div>
      <div>
        <div className="mb-1 text-xs font-medium text-subtle">Slots</div>
        <ul className="space-y-0.5 text-sm">
          {resolution.slots.map((slot) => (
            <li key={slot.slotId} className="flex items-center gap-2">
              <Swatch colour={slot.color?.hex} className="size-3.5" />
              {slot.name}
              <span className="text-muted">{slot.color?.name ?? "no color"}</span>
            </li>
          ))}
        </ul>
      </div>
      {resolution.ready ? (
        <Notice tone="ok"><span className="inline-flex items-center gap-2"><CircleCheck className="size-4" /> Everything this needs is set up.</span></Notice>
      ) : (
        <div>
          <p className="text-sm text-muted">Not ready yet. Still to set up:</p>
          <ul className="mt-1 list-disc space-y-0.5 pl-5 text-sm">{missing.map((line) => <li key={line}>{line}</li>)}</ul>
          <p className="mt-2 text-xs text-subtle">
            <Link to="/materials" className="underline">Materials</Link>, <Link to="/recipes" className="underline">recipes</Link> and <Link to="/printers" className="underline">printers</Link> are under Setup.
          </p>
        </div>
      )}
    </>
  );
}

/** A slot is printed in materials; it offers their colors, less the ones this project leaves out (D76). */
function SlotPane({ slot, options, colors, materials, onEdit }: { slot: string; options: ProjectOption[]; colors: Color[]; materials: Material[]; onEdit: (edit: Edit) => Promise<unknown> }) {
  const option = colorOption(options, slot);
  const offered = option ? offeredBy(option, colors) : [];
  // Everything that could be offered: the materials' colors, left out or not, and any picked one by one.
  const shown = option ? colors.filter((color) => (color.materialId && option.materials.includes(color.materialId)) || option.allowedColors.includes(color.id)) : [];
  const materialName = (color: Color) => materials.find((material) => material.id === color.materialId)?.name;
  const [finding, setFinding] = useState(false);
  const [search, setSearch] = useState("");
  const listed = shown.filter((color) => matchesColor(color, materials.find((material) => material.id === color.materialId), search));

  /** Puts [next] in place of the slot's option, with a default still among what it offers; with nothing left to offer, the slot has no option. */
  const put = (latest: ProjectOption[], next: ProjectOption) => {
    const current = colorOption(latest, slot);
    const still = offeredBy(next, colors);
    if (still.length === 0) return latest.filter((each) => each !== current);
    const fixed = { ...next, defaultColor: still.some((color) => color.id === next.defaultColor) ? next.defaultColor : still[0].id };
    return current ? latest.map((each) => (each === current ? fixed : each)) : [...latest, fixed];
  };
  const toggleMaterial = (material: Material) => void onEdit((latest) => {
    const current = colorOption(latest, slot);
    const has = current?.materials.includes(material.id) ?? false;
    if (!has && !colors.some((color) => color.materialId === material.id)) return `${material.name} has no colors yet. Add some under Materials first.`;
    const base: ProjectOption = current ?? { ...blank, name: `${slot} color`, kind: "COLOR", slot };
    return put(latest, { ...base, materials: has ? base.materials.filter((each) => each !== material.id) : [...base.materials, material.id] });
  });
  const toggleColor = (color: Color) => void onEdit((latest) => {
    const current = colorOption(latest, slot);
    if (!current) return null;
    const now = offeredBy(current, colors);
    const isOffered = now.some((each) => each.id === color.id);
    if (isOffered && now.length === 1) return "A slot has to offer at least one color.";
    if (current.allowedColors.includes(color.id)) return put(latest, { ...current, allowedColors: current.allowedColors.filter((each) => each !== color.id) });
    return put(latest, { ...current, excludedColors: isOffered ? [...current.excludedColors, color.id] : current.excludedColors.filter((each) => each !== color.id) });
  });
  const setDefault = (colorId: string) => void onEdit((latest) => {
    const current = colorOption(latest, slot);
    return current ? put(latest, { ...current, defaultColor: colorId }) : null;
  });

  return (
    <>
      <div>
        <div className="text-xs font-medium text-subtle">Slot</div>
        <h2 className="font-display text-xl font-semibold">{slot}</h2>
      </div>
      <div>
        <div className="mb-1.5 text-sm font-medium">Printed in</div>
        {materials.length === 0 && <p className="text-sm text-muted">There are no materials yet. <Link to="/materials" className="text-fg underline">Add some</Link>, with their colors, then choose which this slot is printed in.</p>}
        <div role="group" aria-label={`Materials for ${slot}`} className="flex flex-wrap gap-2">
          {/* With many materials only the chosen ones are listed; the rest are found in the picker. */}
          {materials.filter((material) => materials.length <= MANY || option?.materials.includes(material.id)).map((material) => {
            const has = option?.materials.includes(material.id) ?? false;
            return (
              <button
                key={material.id} type="button" aria-pressed={has} onClick={() => toggleMaterial(material)}
                className={clsx("flex items-center gap-2 rounded-full border px-3 py-1 text-sm", has ? "border-accent bg-accent/10 text-fg" : "border-border text-muted hover:border-subtle")}
              >
                {has ? <Check className="size-3.5" /> : <Plus className="size-3.5" />}
                {material.name}
                <span className="text-xs text-subtle">{colors.filter((color) => color.materialId === material.id).length}</span>
              </button>
            );
          })}
          <button type="button" onClick={() => setFinding(true)} className="rounded-full border border-dashed border-border px-3 py-1 text-sm text-muted hover:border-subtle hover:text-fg">Find a material…</button>
        </div>
        {finding && <MaterialPickerDialog title={`Materials for ${slot}`} materials={materials} colors={colors} chosen={option?.materials ?? []} onToggle={toggleMaterial} onClose={() => setFinding(false)} />}
        <p className="mt-2 text-sm text-muted">
          {!option
            ? "Choose at least one material. The slot then offers every color of it."
            : `Offers ${count(offered.length, "color")}${shown.length > offered.length ? `, with ${shown.length - offered.length} left out` : ""}. Colors you add to these materials later are offered here too.`}
        </p>
      </div>
      {option && (
        <>
          <div className="flex flex-wrap items-center gap-3 text-sm font-medium">
            Default
            <ColorPick label={`Default color for ${slot}`} colors={offered} materials={materials} chosen={option.defaultColor} onPick={setDefault} />
            <span className="font-normal text-subtle">used when a colorway does not say</span>
          </div>
          <div>
            <div className="mb-2 flex flex-wrap items-baseline gap-3"><span className="text-sm font-medium">Colors offered</span><span className="text-sm text-muted">click one to leave it out of this project</span>
              {shown.length > MANY && <input value={search} onChange={(e) => setSearch(e.target.value)} aria-label={`Search the colors offered for ${slot}`} placeholder="Search…" className="ml-auto h-8 w-52 rounded-lg border border-border bg-raised px-2.5 text-sm outline-none placeholder:text-subtle focus:border-accent" />}
            </div>
            <div role="group" aria-label={`Colors offered for ${slot}`} className="grid grid-cols-[repeat(auto-fill,minmax(8.5rem,1fr))] gap-2">
              {listed.map((color) => {
                const isOffered = offered.some((each) => each.id === color.id);
                const byHand = option.allowedColors.includes(color.id) && !(color.materialId && option.materials.includes(color.materialId));
                return (
                  <button
                    key={color.id} type="button" role="checkbox" aria-checked={isOffered} aria-label={color.name} onClick={() => toggleColor(color)}
                    className={clsx("flex flex-col overflow-hidden rounded-xl border text-left", isOffered ? "border-border hover:border-subtle" : "border-border opacity-40 hover:opacity-80")}
                  >
                    <span aria-hidden className="h-9 w-full border-b border-border" style={{ background: color.hex }} />
                    <span className="flex flex-col bg-raised px-2.5 py-1.5">
                      <span className="truncate text-sm">{color.name}</span>
                      <span className="truncate text-xs text-subtle">{!isOffered ? "left out" : byHand ? "picked by hand" : materialName(color)}</span>
                    </span>
                  </button>
                );
              })}
            </div>
          </div>
        </>
      )}
    </>
  );
}

const DIRECTIONS = ["right", "back right", "back", "back left", "left", "front left", "front", "front right"];
/** Which corner it is to someone looking down at the plate from its front, as the desktop app says it (D103). */
function cornerWords({ shape }: JobObject, corner: SeamCorner): string {
  if (!shape) return "chosen";
  const x = corner.startsWith("HIGH_X") ? 1 : -1;
  const y = corner.endsWith("HIGH_Y") ? 1 : -1;
  const angle = Math.atan2(x * shape.placement[1] + y * shape.placement[4], x * shape.placement[0] + y * shape.placement[3]);
  return DIRECTIONS[Math.floor((angle + 2 * Math.PI) / (Math.PI / 4) + 0.5) % 8];
}

/** A job: the recipe it prints with, and whether it prints every time. */
function JobPane({ job, project, version, recipes, resolution, stamp, viewing, onRecipe, onOpenChoice }: {
  job: Job; project: Project; version: ProjectVersion; recipes: Recipe[]; resolution?: Resolution; stamp: string; viewing: string;
  onRecipe: (recipeId: string) => void; onOpenChoice: (name: string) => void;
}) {
  const slotName = new Map(version.slots.map((slot) => [slot.id, slot.name]));
  const governing = shapeOf(project.options, job.name);
  const would = resolution?.jobs.find((each) => each.name === job.name);
  const seams = job.objects.flatMap((object) => {
    const seam = project.seams.find((each) => each.job === job.name && each.objectName === object.name && each.occurrence === object.occurrence);
    return seam ? [{ object, corner: seam.corner }] : [];
  });
  return (
    <>
      <div className="flex flex-wrap gap-5">
        <Preview projectId={project.id} jobId={job.id} colorway={viewing === DEFAULTS ? null : viewing} stamp={stamp} alt={job.name} className="size-36 shrink-0" />
        <div className="min-w-0">
          <div className="text-xs font-medium text-subtle">Plate</div>
          <h2 className="font-display text-xl font-semibold">{job.name}</h2>
          <p className="text-sm text-muted">Plate {job.plateIndex}</p>
          <ul className="mt-2 space-y-0.5 text-sm">
            {job.parts.map((part) => (
              <li key={part.id} className="flex gap-2">
                <span className="truncate text-muted">{part.name}</span>
                <span className="shrink-0 rounded bg-hover px-1.5 font-mono text-xs leading-5">{slotName.get(part.slotId)}</span>
              </li>
            ))}
          </ul>
        </div>
      </div>
      <div className="grid max-w-2xl grid-cols-[7rem_minmax(0,1fr)] items-center gap-x-4 gap-y-3 text-sm">
        <span className="font-medium">Recipe</span>
        <span className="flex flex-wrap items-center gap-3">
          <Select value={project.jobRecipes[job.name] ?? ""} onChange={(e) => onRecipe(e.target.value)} aria-label={`Recipe for ${job.name}`}>
            <option value="">None</option>
            {recipes.map((recipe) => <option key={recipe.id} value={recipe.id}>{recipe.name}{recipe.engine !== BAMBU && ` (${slicerName(recipe.engine)})`}</option>)}
          </Select>
          {recipes.length === 0 ? <span className="text-muted">There are no recipes yet. <Link to="/recipes" className="text-fg underline">Add one</Link>.</span> : <span className="text-subtle">its print settings on each printer</span>}
        </span>
        <span className="font-medium">Printed</span>
        <span className="text-muted">
          {governing ? (
            <>Only for {governing.choices.filter((choice) => choice.jobs.includes(job.name)).map((choice) => choice.name).join(" or ")}, of the choice <button type="button" className="text-fg underline" onClick={() => onOpenChoice(governing.name)}>{governing.name}</button>.</>
          ) : (
            "In every run. To print it only for some variants, add a choice between plates."
          )}
        </span>
        {seams.length > 0 && (
          <>
            <span className="font-medium">Seam</span>
            <span className="text-muted">
              {seams.map(({ object, corner }) => <span key={object.objectId} className="block">{object.name}{job.objects.filter((each) => each.name === object.name).length > 1 && ` (${object.occurrence})`}: hidden at the {cornerWords(object, corner)} corner</span>)}
              <span className="text-subtle">Corners are chosen in the desktop app.</span>
            </span>
          </>
        )}
        <span className="font-medium">Would print on</span>
        <span>{would ? would.printer?.name ?? <span className="text-warn">no printer has everything it needs yet</span> : <span className="text-muted">not printed with the choices being checked</span>}</span>
      </div>
    </>
  );
}

/**
 * A choice between jobs, such as a variant, as a grid: a row a job, a column an alternative, a tick
 * where the job prints. A job ticked nowhere is no part of the choice and prints every time.
 */
function ChoicePane({ option, version, options, onSave, onDelete }: { option?: ProjectOption; version: ProjectVersion; options: ProjectOption[]; onSave: (option: ProjectOption, replacing?: string) => Promise<unknown>; onDelete: (name: string) => Promise<unknown> }) {
  const start: ProjectOption = option ?? { ...blank, name: "", kind: "SHAPE", choices: [{ name: "", jobs: [] }, { name: "", jobs: [] }] };
  const [draft, setDraft] = useState(start);
  const dirty = JSON.stringify(draft) !== JSON.stringify(start);
  const setChoice = (index: number, next: ProjectOption["choices"][number]) =>
    setDraft({ ...draft, choices: draft.choices.map((each, i) => (i === index ? next : each)), defaultChoice: draft.defaultChoice === draft.choices[index].name ? next.name : draft.defaultChoice });
  // The default is the first alternative unless one was picked.
  const ready = (): ProjectOption => (draft.choices.some((choice) => choice.name === draft.defaultChoice) ? draft : { ...draft, defaultChoice: draft.choices[0]?.name ?? null });
  // A job answers to one choice only; one that another choice decides cannot be ticked here.
  const elsewhere = (job: string) => options.find((each) => each.kind === "SHAPE" && each.name !== option?.name && each.choices.some((choice) => choice.jobs.includes(job)));
  const named = draft.name.trim() !== "" && draft.choices.every((choice) => choice.name.trim() !== "");
  return (
    <>
      <div>
        <div className="text-xs font-medium text-subtle">Choice between plates</div>
        <h2 className="font-display text-xl font-semibold">{option?.name ?? "New choice"}</h2>
        <p className="max-w-2xl text-sm text-muted">For variants of the project that print different plates. Name each alternative, then tick the plates it prints. A plate ticked nowhere prints every time; an alternative with nothing ticked prints none of them.</p>
      </div>
      <Input value={draft.name} onChange={(e) => setDraft({ ...draft, name: e.target.value })} placeholder="What is being chosen, such as Variant" aria-label="Name of the choice" className="max-w-sm" />
      <div className="overflow-x-auto rounded-xl border border-border">
        <table className="w-full border-collapse text-sm">
          <thead>
            <tr className="border-b border-border bg-raised align-top">
              <th className="px-3 py-2 text-left text-xs font-medium text-subtle">Plate</th>
              {draft.choices.map((choice, index) => (
                <th key={index} className="w-44 px-2 py-2 text-left font-normal">
                  <Input value={choice.name} onChange={(e) => setChoice(index, { ...choice, name: e.target.value })} placeholder="Such as Slim" aria-label="Name of the alternative" />
                  <span className="mt-1.5 flex items-center justify-between">
                    <label className="flex items-center gap-1.5 text-xs text-muted" title="Used when a print does not choose">
                      <input type="radio" name="default-alternative" checked={choice.name !== "" && (draft.defaultChoice === choice.name || (!draft.choices.some((each) => each.name === draft.defaultChoice) && index === 0))} onChange={() => setDraft({ ...draft, defaultChoice: choice.name })} className="accent-[var(--accent)]" />
                      Default
                    </label>
                    {draft.choices.length > 1 && (
                      <button type="button" onClick={() => setDraft({ ...draft, choices: draft.choices.filter((_, i) => i !== index) })} aria-label={`Remove ${choice.name || "this alternative"}`} className="rounded-md p-1 text-muted hover:bg-hover hover:text-danger"><Trash2 className="size-3.5" /></button>
                    )}
                  </span>
                </th>
              ))}
              <th className="px-2 py-2 text-left"><Button onClick={() => setDraft({ ...draft, choices: [...draft.choices, { name: "", jobs: [] }] })}><Plus className="size-4" /> Add an alternative</Button></th>
            </tr>
          </thead>
          <tbody>
            {version.jobs.map((job) => {
              const other = elsewhere(job.name);
              const ticks = draft.choices.filter((choice) => choice.jobs.includes(job.name)).length;
              return (
                <tr key={job.id} className="border-b border-border last:border-b-0">
                  <td className="px-3 py-2">
                    <div className={clsx(other && "text-muted")}>{job.name}</div>
                    <div className="text-xs text-subtle">{other ? `decided by the choice ${other.name}` : ticks === 0 ? "prints every time" : ticks === draft.choices.length ? "prints for every alternative" : "\u00a0"}</div>
                  </td>
                  {draft.choices.map((choice, index) => (
                    <td key={index} className="px-2 py-2">
                      <input
                        type="checkbox" disabled={!!other} checked={choice.jobs.includes(job.name)} aria-label={`${job.name} prints for ${choice.name || "this alternative"}`}
                        onChange={() => setChoice(index, { ...choice, jobs: choice.jobs.includes(job.name) ? choice.jobs.filter((name) => name !== job.name) : [...choice.jobs, job.name] })}
                        className="size-4 accent-[var(--accent)] disabled:opacity-30"
                      />
                    </td>
                  ))}
                  <td />
                </tr>
              );
            })}
          </tbody>
        </table>
      </div>
      <div className="flex flex-wrap items-center gap-3">
        <Button variant="primary" onClick={() => void onSave(ready(), option?.name)} disabled={!dirty || !named}>{option ? "Save choice" : "Add choice"}</Button>
        {option && dirty && <Button variant="ghost" onClick={() => setDraft(start)}>Discard changes</Button>}
        {option && <DeleteButton what={option.name} onDelete={() => void onDelete(option.name)} />}
        {!named && <span className="text-sm text-subtle">Name the choice and each alternative first.</span>}
      </div>
    </>
  );
}

/** A colorway: one answer for every option, picked from what each offers. */
function ColorwayPane({ project, colors, materials, colorway, stamp, onSave, onDelete }: {
  project: Project; colors: Color[]; materials: Material[]; colorway?: Colorway; stamp: string;
  onSave: (name: string, choices: Record<string, string>, existing?: Colorway) => Promise<unknown>; onDelete: (colorway: Colorway) => Promise<unknown>;
}) {
  const defaults = Object.fromEntries(project.options.map((option) => [option.name, (option.kind === "COLOR" ? option.defaultColor : option.defaultChoice) ?? ""]));
  const [name, setName] = useState(colorway?.name ?? "");
  const [choices, setChoices] = useState<Record<string, string>>({ ...defaults, ...colorway?.choices });
  const dirty = !colorway || name !== colorway.name || JSON.stringify(choices) !== JSON.stringify({ ...defaults, ...colorway.choices });
  return (
    <>
      <div className="flex flex-wrap gap-5">
        <Preview projectId={project.id} choices={choices} stamp={stamp} alt={`${project.name} in ${name || "these colors"}`} className="size-36 shrink-0" />
        <div className="min-w-0 flex-1">
          <div className="text-xs font-medium text-subtle">Colorway</div>
          <h2 className="font-display text-xl font-semibold">{colorway?.name ?? "New colorway"}</h2>
          <p className="mb-2 text-sm text-muted">One color for each slot, from what the slot offers. The picture follows as you pick.</p>
          <Input value={name} onChange={(e) => setName(e.target.value)} placeholder="Colorway name, such as Volt" aria-label="Colorway name" className="max-w-sm" />
        </div>
      </div>
      {project.options.map((option) => {
        const offered = offeredBy(option, colors);
        return option.kind === "COLOR" ? (
          <div key={option.name} className="flex flex-wrap items-center gap-3 text-sm font-medium">
            <span className="w-28 truncate">{option.slot}</span>
            <ColorPick label={option.name} colors={offered} materials={materials} chosen={choices[option.name]} onPick={(colorId) => setChoices({ ...choices, [option.name]: colorId })} />
            <span className="font-normal text-subtle">{offered.length === 1 ? "the only color it offers" : `one of ${offered.length}`}</span>
          </div>
        ) : (
          <label key={option.name} className="flex flex-wrap items-center gap-3 text-sm font-medium">
            {option.name}
            <Select value={choices[option.name] ?? ""} onChange={(e) => setChoices({ ...choices, [option.name]: e.target.value })} aria-label={option.name} className="font-normal">
              {option.choices.map((choice) => <option key={choice.name} value={choice.name}>{choice.name}</option>)}
            </Select>
          </label>
        );
      })}
      <div className="flex flex-wrap items-center gap-3">
        <Button variant="primary" onClick={() => void onSave(name, choices, colorway)} disabled={!dirty || name.trim() === ""}>{colorway ? "Save colorway" : "Add colorway"}</Button>
        {colorway && <DeleteButton what={colorway.name} onDelete={() => void onDelete(colorway)} />}
      </div>
    </>
  );
}

/** The page's title, with a pencil that turns it into a field. Enter saves, Escape cancels. */
function ProjectName({ project }: { project: Project }) {
  const queryClient = useQueryClient();
  const [name, setName] = useState<string | null>(null);
  const [refusal, setRefusal] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);
  const close = () => { setName(null); setRefusal(null); };
  const save = async (typed: string) => {
    if (typed.trim() === project.name) return close();
    setSaving(true);
    setRefusal(null);
    try {
      queryClient.setQueryData(["project", project.id], await api.renameProject(project.id, typed));
      await queryClient.invalidateQueries({ queryKey: ["projects"] });
      close();
    } catch (e) {
      setRefusal((e as Error).message);
    } finally {
      setSaving(false);
    }
  };
  if (name === null) {
    return (
      <div className="flex items-center gap-1">
        <h1 className="font-display text-2xl font-semibold tracking-tight">{project.name}</h1>
        <Button variant="ghost" className="px-2" aria-label="Rename project" onClick={() => setName(project.name)}><Pencil className="size-4" /></Button>
      </div>
    );
  }
  return (
    <form className="flex flex-wrap items-center gap-2" onSubmit={(e) => { e.preventDefault(); void save(name); }} onKeyDown={(e) => e.key === "Escape" && close()}>
      {/* A width of its own: the header is only as wide as what is in it. */}
      <div className="w-80 max-w-full">
        <Input value={name} onChange={(e) => setName(e.target.value)} aria-label="Project name" aria-invalid={refusal !== null} autoFocus onFocus={(e) => e.target.select()} />
      </div>
      <Button variant="primary" type="submit" disabled={saving}>Save</Button>
      <Button variant="ghost" type="button" onClick={close}>Cancel</Button>
      {refusal && <span role="alert" className="text-sm text-danger">{refusal}</span>}
    </form>
  );
}

function DeletePane({ project }: { project: Project }) {
  const queryClient = useQueryClient();
  const navigate = useNavigate();
  const [refusal, setRefusal] = useState<string | null>(null);
  const remove = async () => {
    try {
      await api.deleteProject(project.id);
      queryClient.removeQueries({ queryKey: jobKeys.all });
      await queryClient.invalidateQueries({ queryKey: ["projects"] });
      navigate("/");
    } catch (e) {
      setRefusal(e instanceof Error ? e.message : "The project was not deleted.");
    }
  };
  return (
    <>
      <h2 className="font-display text-xl font-semibold">Delete this project</h2>
      <p className="max-w-xl text-sm text-muted">Deletes {project.name} with every version, its options, its colorways and every job made from it. Colors, materials, recipes and printers stay.</p>
      {refusal && <Notice tone="danger">{refusal}</Notice>}
      <div><DeleteButton what={project.name} consequence="Its jobs are deleted too. This cannot be undone." onDelete={() => void remove()} /></div>
    </>
  );
}
