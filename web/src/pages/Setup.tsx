// The things projects are printed with: presets (from the slicer), printers and recipes. Materials have their own page.
import { useState } from "react";
import type { FormEvent, ReactNode } from "react";
import clsx from "clsx";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { Link } from "react-router";
import { api, BAMBU, slicerName, slicers } from "@/lib/api";
import type { Preset, PresetKind, Printer, Recipe } from "@/lib/api";
import { Button, Card, DeleteButton, Input, Notice, PageHeader, SectionTitle, Select } from "@/components/ui";

const NONE = "";
/** The slicers besides the usual one. */
const others = slicers.filter((slicer) => slicer.id !== BAMBU);
const ofSlicer = (presets: Preset[], slicer: string) => presets.filter((preset) => preset.flavor === slicer);
/** The machine preset a printer has of a slicer. */
const machineOf = (printer: Printer, slicer: string) => (slicer === BAMBU ? printer.machinePreset : printer.enginePresets[slicer]) ?? undefined;
/** The slicers besides the usual one that there is something of: until then, nothing is said of them. */
export const othersIn = (presets: Preset[], kind: PresetKind, held: Record<string, unknown> = {}) =>
  others.filter((slicer) => slicer.id in held || presets.some((preset) => preset.kind === kind && preset.flavor === slicer.id));
const ofKind = (presets: Preset[], kind: PresetKind) => presets.filter((preset) => preset.kind === kind);

/**
 * Whether a preset says it is for this printer. A preset that names no printers fits any; so does
 * every preset when the printer has no machine preset to go by.
 */
function fits(preset: Preset, machine: Preset | undefined) {
  if (!machine || preset.compatiblePrinters.length === 0) return true;
  return preset.compatiblePrinters.some((name) => machine.answersTo.includes(name));
}

/** Presets of one kind. With a printer's machine preset, the ones made for it come first and the rest are set apart, not hidden. */
function PresetSelect({ presets, kind, value, onChange, label, machine }: { presets: Preset[]; kind: PresetKind; value: string; onChange: (id: string) => void; label: string; machine?: Preset }) {
  const all = ofKind(presets, kind);
  const fitting = all.filter((preset) => fits(preset, machine));
  const rest = all.filter((preset) => !fits(preset, machine));
  return (
    <Select value={value} onChange={(e) => onChange(e.target.value)} aria-label={label} className="w-full min-w-0">
      <option value={NONE}>None</option>
      {fitting.map((preset) => <option key={preset.id} value={preset.id}>{preset.name}</option>)}
      {rest.length > 0 && (
        <optgroup label="Made for other printers">
          {rest.map((preset) => <option key={preset.id} value={preset.id}>{preset.name}</option>)}
        </optgroup>
      )}
    </Select>
  );
}

/** Wraps one editable thing: its fields, a save button that is live only when something changed, and the server's refusal. */
export function EditCard({ isNew, changed, valid, onSave, remove, children }: {
  isNew: boolean; changed: boolean; valid: boolean; onSave: () => Promise<unknown>; children: ReactNode;
  /** Present on things that exist: how to delete this one, and what goes with it. */
  remove?: { what: string; consequence?: string; run: () => Promise<unknown> };
}) {
  const [refusal, setRefusal] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const attempt = async (action: () => Promise<unknown>) => {
    setBusy(true);
    setRefusal(null);
    try {
      await action();
    } catch (e) {
      setRefusal((e as Error).message);
    } finally {
      setBusy(false);
    }
  };
  const submit = (event: FormEvent) => {
    event.preventDefault();
    void attempt(onSave);
  };
  return (
    <Card className="p-4">
      <form onSubmit={submit} className="flex flex-col gap-3">
        {children}
        {refusal && <Notice tone="danger">{refusal}</Notice>}
        <div className="flex flex-wrap items-center justify-between gap-3">
          <Button type="submit" variant={isNew ? "primary" : "secondary"} disabled={busy || !changed || !valid}>{isNew ? "Add" : "Save"}</Button>
          {remove && <DeleteButton what={remove.what} consequence={remove.consequence} onDelete={() => void attempt(remove.run)} />}
        </div>
      </form>
    </Card>
  );
}

/** One of a slicer's presets per printer, as materials and recipes both have. */
export function PerPrinter({ printers, presets, kind, slicer = BAMBU, value, onChange, what }: { printers: Printer[]; presets: Preset[]; kind: PresetKind; slicer?: string; value: Record<string, string>; onChange: (next: Record<string, string>) => void; what: string }) {
  if (printers.length === 0) {
    return <p className="text-sm text-muted">Add a <Link to="/printers" className="text-fg underline">printer</Link> to choose its {what}.</p>;
  }
  return (
    <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-3">
      {printers.map((printer) => (
        <label key={printer.id} className="flex min-w-0 flex-col gap-1 text-xs font-medium text-muted">
          On {printer.name}
          <PresetSelect
            presets={ofSlicer(presets, slicer)}
            kind={kind}
            machine={presets.find((preset) => preset.id === machineOf(printer, slicer))}
            value={value[printer.id] ?? NONE}
            label={`${what} on ${printer.name}`}
            onChange={(id) => {
              const next = { ...value };
              if (id === NONE) delete next[printer.id];
              else next[printer.id] = id;
              onChange(next);
            }}
          />
        </label>
      ))}
    </div>
  );
}

/** `all` with `id` for `key`, or without `key` when nothing is chosen. */
const without = (all: Record<string, string>, key: string, id: string) => {
  const next = { ...all, [key]: id };
  if (id === NONE) delete next[key];
  return next;
};

/** What each slicer is given per printer, less the slicers that are given nothing. */
export const filled = (all: Record<string, Record<string, string>>) => Object.fromEntries(Object.entries(all).filter(([, presets]) => Object.keys(presets).length > 0));
export const sameOfAll = (a: Record<string, Record<string, string>>, b: Record<string, Record<string, string>>) => slicers.every(({ id }) => same(a[id] ?? {}, b[id] ?? {}));

export const same = (a: Record<string, string>, b: Record<string, string>) => JSON.stringify(Object.entries(a).sort()) === JSON.stringify(Object.entries(b).sort());

export function useSetup() {
  const presets = useQuery({ queryKey: ["presets"], queryFn: api.presets });
  const printers = useQuery({ queryKey: ["printers"], queryFn: api.printers });
  return { presets: presets.data, printers: printers.data, error: presets.error ?? printers.error };
}

export function NoPresets({ presets, kind, what }: { presets: Preset[]; kind: PresetKind; what: string }) {
  if (ofKind(presets, kind).length > 0) return null;
  return (
    <div className="mb-4">
      <Notice tone="warn">There are no {what} presets yet, so there is nothing to choose below. <Link to="/presets" className="underline">How presets get here</Link></Notice>
    </div>
  );
}

// Printers

function PrinterCard({ printer, presets, machines = 0, onSaved }: { printer?: Printer; presets: Preset[]; machines?: number; onSaved: () => Promise<unknown> }) {
  const [name, setName] = useState(printer?.name ?? "");
  const [model, setModel] = useState(printer?.model ?? "");
  const [machine, setMachine] = useState(printer?.machinePreset ?? NONE);
  const [other, setOther] = useState<Record<string, string>>(printer?.enginePresets ?? {});
  const more = othersIn(presets, "MACHINE", printer?.enginePresets);
  const changed = !printer || name !== printer.name || model !== printer.model || machine !== (printer.machinePreset ?? NONE) || !same(other, printer.enginePresets);
  const label = printer?.name ?? "new printer";
  const save = async () => {
    await api.savePrinter(printer?.id ?? null, { name, model, machinePreset: machine === NONE ? null : machine, enginePresets: other });
    await onSaved();
    if (!printer) { setName(""); setModel(""); setMachine(NONE); setOther({}); }
  };
  return (
    <EditCard
      isNew={!printer} changed={changed} valid={name.trim() !== "" && model.trim() !== ""} onSave={save}
      remove={printer && { what: printer.name, consequence: "Materials and recipes lose their presets for it.", run: async () => { await api.remove("printers", printer.id); await onSaved(); } }}
    >
      <div className={clsx("grid gap-3", more.length > 0 ? "sm:grid-cols-2 xl:grid-cols-4" : "sm:grid-cols-3")}>
        <label className="flex flex-col gap-1 text-xs font-medium text-muted">Name<Input value={name} onChange={(e) => setName(e.target.value)} placeholder="What you call it, such as Left P2S" aria-label={`Name of ${label}`} /></label>
        <label className="flex flex-col gap-1 text-xs font-medium text-muted">Model<Input value={model} onChange={(e) => setModel(e.target.value)} placeholder="Bambu Lab P2S" aria-label={`Model of ${label}`} /></label>
        <label className="flex min-w-0 flex-col gap-1 text-xs font-medium text-muted">Machine preset<PresetSelect presets={ofSlicer(presets, BAMBU)} kind="MACHINE" value={machine} onChange={setMachine} label={`Machine preset of ${label}`} /></label>
        {more.map((slicer) => (
          <label key={slicer.id} className="flex min-w-0 flex-col gap-1 text-xs font-medium text-muted">{slicer.name} machine preset
            <PresetSelect
              presets={ofSlicer(presets, slicer.id)} kind="MACHINE" value={other[slicer.id] ?? NONE} label={`${slicer.name} machine preset of ${label}`}
              onChange={(id) => setOther(without(other, slicer.id, id))}
            />
          </label>
        ))}
      </div>
      {machines > 0 && <Link to="/machines" className="self-start text-xs text-muted underline hover:text-fg">{machines} {machines === 1 ? "machine" : "machines"}</Link>}
    </EditCard>
  );
}

export function Printers() {
  const { presets, printers, error } = useSetup();
  // Only for the count on each printer; the page works without it.
  const machines = useQuery({ queryKey: ["machines"], queryFn: api.machines }).data?.machines ?? [];
  const queryClient = useQueryClient();
  const refresh = () => Promise.all(["printers", "materials", "recipes"].map((key) => queryClient.invalidateQueries({ queryKey: [key] })));
  return (
    <>
      <PageHeader title="Printers" detail="Each printer you dispatch to, and the machine preset it is sliced for." />
      {error && <Notice tone="danger">{error.message}</Notice>}
      {presets && printers && (
        <>
          <NoPresets presets={presets} kind="MACHINE" what="machine" />
          <div className="flex flex-col gap-4">
            {printers.map((printer) => <PrinterCard key={printer.id} printer={printer} presets={presets} machines={machines.filter((each) => each.printerId === printer.id).length} onSaved={refresh} />)}
            <div>
              <SectionTitle>Add a printer</SectionTitle>
              <PrinterCard presets={presets} onSaved={refresh} />
            </div>
          </div>
        </>
      )}
      <ServerSlicing />
    </>
  );
}

/** Whether the server slices, how many plates at once, and with what (D115). */
function ServerSlicing() {
  const queryClient = useQueryClient();
  const query = useQuery({ queryKey: ["slicing"], queryFn: api.slicing });
  const slicing = query.data;
  const [refusal, setRefusal] = useState<string | null>(null);
  if (!slicing) return query.error ? <div className="mt-8"><Notice tone="danger">{query.error.message}</Notice></div> : null;
  const save = async (enabled: boolean, concurrency: number) => {
    setRefusal(null);
    // Shown as set at once, and put back if the server will not have it.
    queryClient.setQueryData(["slicing"], { ...slicing, enabled, concurrency });
    try {
      queryClient.setQueryData(["slicing"], await api.saveSlicing({ enabled, concurrency }));
    } catch (e) {
      queryClient.setQueryData(["slicing"], slicing);
      setRefusal((e as Error).message);
    }
  };
  return (
    <section aria-labelledby="server-slicing" className="mt-8">
      <SectionTitle id="server-slicing" detail="The server slices jobs as they are made. When it cannot, they are sliced in the desktop app, with Slice here.">Slicing on the server</SectionTitle>
      <Card className="flex flex-col gap-3 p-4">
        <label className="flex items-center gap-2 text-sm"><input type="checkbox" checked={slicing.enabled} onChange={(e) => void save(e.target.checked, slicing.concurrency)} className="size-4 accent-accent" /> Slice on the server</label>
        <label className="flex items-center gap-2 text-sm">Plates at once
          <Select value={slicing.concurrency} disabled={!slicing.enabled} onChange={(e) => void save(slicing.enabled, Number(e.target.value))}>{[1, 2, 3, 4].map((n) => <option key={n}>{n}</option>)}</Select>
          <span className="text-muted">Each can need 1 GB of memory.</span>
        </label>
        {slicing.engines.length > 0
          ? <p className="text-sm text-muted">It has {slicing.engines.map((has) => [slicerName(has.engine), has.version].filter(Boolean).join(" ")).join(" and ")}.</p>
          : <Notice tone="warn">This server has no slicer, so every job has to be sliced in the desktop app.</Notice>}
        {refusal && <Notice tone="danger">{refusal}</Notice>}
      </Card>
    </section>
  );
}

// Recipes

/** What has to be there before a recipe can use a slicer besides the usual one. */
function SlicerGaps({ slicer, printers, presets }: { slicer: string; printers: Printer[]; presets: Preset[] }) {
  const name = slicerName(slicer);
  if (!ofSlicer(presets, slicer).some((preset) => preset.kind === "PROCESS")) {
    return <Notice tone="warn">There are no process presets from {name} yet. <Link to="/presets" className="underline">How presets get here</Link></Notice>;
  }
  const lacking = printers.filter((printer) => !machineOf(printer, slicer));
  return (
    <p className="text-sm text-muted">
      Each material these plates use needs one of {name}'s presets too, under <Link to="/materials" className="text-fg underline">Materials</Link>.
      {lacking.length > 0 && <> {lacking.map((printer) => printer.name).join(", ")} {lacking.length === 1 ? "has" : "have"} no {name} machine preset, chosen under <Link to="/printers" className="text-fg underline">Printers</Link>.</>}
    </p>
  );
}

function RecipeCard({ recipe, presets, printers, onSaved }: { recipe?: Recipe; presets: Preset[]; printers: Printer[]; onSaved: () => Promise<unknown> }) {
  const [name, setName] = useState(recipe?.name ?? "");
  const [slicer, setSlicer] = useState(recipe?.engine ?? BAMBU);
  // What was chosen for one slicer is kept while another is looked at.
  const before = { [BAMBU]: recipe?.presets ?? {}, ...recipe?.enginePresets };
  const [assigned, setAssigned] = useState<Record<string, Record<string, string>>>(before);
  const changed = !recipe || name !== recipe.name || slicer !== recipe.engine || !sameOfAll(assigned, before);
  const label = recipe?.name ?? "new recipe";
  const save = async () => {
    const { [BAMBU]: usual = {}, ...rest } = assigned;
    await api.saveRecipe(recipe?.id ?? null, { name, presets: usual, engine: slicer, enginePresets: filled(rest) });
    await onSaved();
    if (!recipe) { setName(""); setSlicer(BAMBU); setAssigned({}); }
  };
  return (
    <EditCard
      isNew={!recipe} changed={changed} valid={name.trim() !== ""} onSave={save}
      remove={recipe && { what: recipe.name, run: async () => { await api.remove("recipes", recipe.id); await onSaved(); } }}
    >
      <div className="flex flex-wrap gap-3">
        <label className="flex w-full max-w-sm flex-col gap-1 text-xs font-medium text-muted">Name<Input value={name} onChange={(e) => setName(e.target.value)} placeholder="Case, 0.20 mm" aria-label={`Name of ${label}`} /></label>
        <label className="flex flex-col gap-1 text-xs font-medium text-muted">Slicer
          <Select value={slicer} onChange={(e) => setSlicer(e.target.value)} aria-label={`Slicer of ${label}`}>
            {slicers.map((each) => <option key={each.id} value={each.id}>{each.name}</option>)}
          </Select>
        </label>
      </div>
      <PerPrinter
        printers={printers} presets={presets} kind="PROCESS" slicer={slicer} value={assigned[slicer] ?? {}}
        onChange={(next) => setAssigned({ ...assigned, [slicer]: next })} what={`Process preset for ${label}`}
      />
      {slicer !== BAMBU && <SlicerGaps slicer={slicer} printers={printers} presets={presets} />}
    </EditCard>
  );
}

export function Recipes() {
  const { presets, printers, error } = useSetup();
  const recipes = useQuery({ queryKey: ["recipes"], queryFn: api.recipes });
  const queryClient = useQueryClient();
  const refresh = () => queryClient.invalidateQueries({ queryKey: ["recipes"] });
  return (
    <>
      <PageHeader title="Recipes" detail="How a kind of plate is printed: the slicer, and one of its process presets per printer. A project's plates each use one." />
      {(error ?? recipes.error) && <Notice tone="danger">{(error ?? recipes.error)!.message}</Notice>}
      {presets && printers && recipes.data && (
        <>
          <NoPresets presets={presets} kind="PROCESS" what="process" />
          <div className="flex flex-col gap-4">
            {recipes.data.map((recipe) => <RecipeCard key={recipe.id} recipe={recipe} presets={presets} printers={printers} onSaved={refresh} />)}
            <div>
              <SectionTitle>Add a recipe</SectionTitle>
              <RecipeCard presets={presets} printers={printers} onSaved={refresh} />
            </div>
          </div>
        </>
      )}
    </>
  );
}

// Presets

const kinds: { kind: PresetKind; title: string }[] = [
  { kind: "MACHINE", title: "Machine" },
  { kind: "PROCESS", title: "Process" },
  { kind: "FILAMENT", title: "Filament" },
];

export function Presets() {
  const presets = useQuery({ queryKey: ["presets"], queryFn: api.presets });
  return (
    <>
      <PageHeader title="Presets" detail="Slicer settings, exactly as your slicer holds them. Printers, materials and recipes point at these." />
      {presets.error && <Notice tone="danger">{presets.error.message}</Notice>}
      <div className="mb-5">
        <Notice tone="warn">
          Presets are not edited here. They are tuned in the slicer and copied in, and each change is kept as a new version. To copy them, run{" "}
          <code className="font-mono">printdesk-cli presets push</code> on the computer that has the slicer, with <code className="font-mono">--from orca</code> for OrcaSlicer's. The desktop app does the same under Presets.
        </Notice>
      </div>
      {presets.data?.length === 0 && <p className="text-muted">No presets have been copied in yet.</p>}
      {kinds.map(({ kind, title }) => {
        const rows = ofKind(presets.data ?? [], kind);
        if (rows.length === 0) return null;
        return (
          <section key={kind} aria-label={`${title} presets`} className="mb-6">
            <SectionTitle>{title}</SectionTitle>
            <Card>
              <ul className="divide-y divide-border">
                {rows.map((preset) => (
                  <li key={preset.id} className="flex flex-wrap items-center justify-between gap-3 px-4 py-2.5">
                    <span className="min-w-0 truncate">{preset.name}</span>
                    <span className="shrink-0 text-sm text-muted">
                      version {preset.latestVersion} · for {slicerName(preset.flavor)} {preset.systemBase} · {new Date(preset.updatedAtEpochMillis).toLocaleDateString()}
                    </span>
                  </li>
                ))}
              </ul>
            </Card>
          </section>
        );
      })}
    </>
  );
}
