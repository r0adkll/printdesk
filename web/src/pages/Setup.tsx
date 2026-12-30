// The things projects are printed with: presets (from the slicer), printers, materials and recipes.
import { useState } from "react";
import type { FormEvent, ReactNode } from "react";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { Link } from "react-router";
import { api } from "@/lib/api";
import type { Material, Preset, PresetKind, Printer, Recipe } from "@/lib/api";
import { Button, Card, DeleteButton, Input, Notice, PageHeader, SectionTitle, Select } from "@/components/ui";

const NONE = "";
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
  const others = all.filter((preset) => !fits(preset, machine));
  return (
    <Select value={value} onChange={(e) => onChange(e.target.value)} aria-label={label} className="w-full min-w-0">
      <option value={NONE}>None</option>
      {fitting.map((preset) => <option key={preset.id} value={preset.id}>{preset.name}</option>)}
      {others.length > 0 && (
        <optgroup label="Made for other printers">
          {others.map((preset) => <option key={preset.id} value={preset.id}>{preset.name}</option>)}
        </optgroup>
      )}
    </Select>
  );
}

/** Wraps one editable thing: its fields, a save button that is live only when something changed, and the server's refusal. */
function EditCard({ isNew, changed, valid, onSave, remove, children }: {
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

/** One preset per printer, as materials and recipes both have. */
function PerPrinter({ printers, presets, kind, value, onChange, what }: { printers: Printer[]; presets: Preset[]; kind: PresetKind; value: Record<string, string>; onChange: (next: Record<string, string>) => void; what: string }) {
  if (printers.length === 0) {
    return <p className="text-sm text-muted">Add a <Link to="/printers" className="text-fg underline">printer</Link> to choose its {what}.</p>;
  }
  return (
    <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-3">
      {printers.map((printer) => (
        <label key={printer.id} className="flex min-w-0 flex-col gap-1 text-xs font-medium text-muted">
          On {printer.name}
          <PresetSelect
            presets={presets}
            kind={kind}
            machine={presets.find((preset) => preset.id === printer.machinePreset)}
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

const same = (a: Record<string, string>, b: Record<string, string>) => JSON.stringify(Object.entries(a).sort()) === JSON.stringify(Object.entries(b).sort());

function useSetup() {
  const presets = useQuery({ queryKey: ["presets"], queryFn: api.presets });
  const printers = useQuery({ queryKey: ["printers"], queryFn: api.printers });
  return { presets: presets.data, printers: printers.data, error: presets.error ?? printers.error };
}

function NoPresets({ presets, kind, what }: { presets: Preset[]; kind: PresetKind; what: string }) {
  if (ofKind(presets, kind).length > 0) return null;
  return (
    <div className="mb-4">
      <Notice tone="warn">There are no {what} presets yet, so there is nothing to choose below. <Link to="/presets" className="underline">How presets get here</Link></Notice>
    </div>
  );
}

// Printers

function PrinterCard({ printer, presets, onSaved }: { printer?: Printer; presets: Preset[]; onSaved: () => Promise<unknown> }) {
  const [name, setName] = useState(printer?.name ?? "");
  const [model, setModel] = useState(printer?.model ?? "");
  const [machine, setMachine] = useState(printer?.machinePreset ?? NONE);
  const changed = !printer || name !== printer.name || model !== printer.model || machine !== (printer.machinePreset ?? NONE);
  const label = printer?.name ?? "new printer";
  const save = async () => {
    await api.savePrinter(printer?.id ?? null, { name, model, machinePreset: machine === NONE ? null : machine });
    await onSaved();
    if (!printer) { setName(""); setModel(""); setMachine(NONE); }
  };
  return (
    <EditCard
      isNew={!printer} changed={changed} valid={name.trim() !== "" && model.trim() !== ""} onSave={save}
      remove={printer && { what: printer.name, consequence: "Materials and recipes lose their presets for it.", run: async () => { await api.remove("printers", printer.id); await onSaved(); } }}
    >
      <div className="grid gap-3 sm:grid-cols-3">
        <label className="flex flex-col gap-1 text-xs font-medium text-muted">Name<Input value={name} onChange={(e) => setName(e.target.value)} placeholder="What you call it, such as Left P2S" aria-label={`Name of ${label}`} /></label>
        <label className="flex flex-col gap-1 text-xs font-medium text-muted">Model<Input value={model} onChange={(e) => setModel(e.target.value)} placeholder="Bambu Lab P2S" aria-label={`Model of ${label}`} /></label>
        <label className="flex min-w-0 flex-col gap-1 text-xs font-medium text-muted">Machine preset<PresetSelect presets={presets} kind="MACHINE" value={machine} onChange={setMachine} label={`Machine preset of ${label}`} /></label>
      </div>
    </EditCard>
  );
}

export function Printers() {
  const { presets, printers, error } = useSetup();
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
            {printers.map((printer) => <PrinterCard key={printer.id} printer={printer} presets={presets} onSaved={refresh} />)}
            <div>
              <SectionTitle>Add a printer</SectionTitle>
              <PrinterCard presets={presets} onSaved={refresh} />
            </div>
          </div>
        </>
      )}
    </>
  );
}

// Materials

function MaterialCard({ material, presets, printers, onSaved }: { material?: Material; presets: Preset[]; printers: Printer[]; onSaved: () => Promise<unknown> }) {
  const [name, setName] = useState(material?.name ?? "");
  const [type, setType] = useState(material?.type ?? "");
  const [assigned, setAssigned] = useState<Record<string, string>>(material?.presets ?? {});
  const changed = !material || name !== material.name || type !== material.type || !same(assigned, material.presets);
  const label = material?.name ?? "new material";
  const save = async () => {
    await api.saveMaterial(material?.id ?? null, { name, type, presets: assigned });
    await onSaved();
    if (!material) { setName(""); setType(""); setAssigned({}); }
  };
  return (
    <EditCard
      isNew={!material} changed={changed} valid={name.trim() !== "" && type.trim() !== ""} onSave={save}
      remove={material && { what: material.name, run: async () => { await api.remove("materials", material.id); await onSaved(); } }}
    >
      <div className="grid gap-3 sm:grid-cols-3">
        <label className="flex flex-col gap-1 text-xs font-medium text-muted sm:col-span-2">Name<Input value={name} onChange={(e) => setName(e.target.value)} placeholder="Bambu PLA Matte" aria-label={`Name of ${label}`} /></label>
        <label className="flex flex-col gap-1 text-xs font-medium text-muted">Type<Input value={type} onChange={(e) => setType(e.target.value)} placeholder="PLA" aria-label={`Type of ${label}`} /></label>
      </div>
      <PerPrinter printers={printers} presets={presets} kind="FILAMENT" value={assigned} onChange={setAssigned} what={`Filament preset for ${label}`} />
    </EditCard>
  );
}

export function Materials() {
  const { presets, printers, error } = useSetup();
  const materials = useQuery({ queryKey: ["materials"], queryFn: api.materials });
  const queryClient = useQueryClient();
  const refresh = () => queryClient.invalidateQueries({ queryKey: ["materials"] });
  return (
    <>
      <PageHeader title="Materials" detail="The filaments you stock, each with its tuned filament preset for every printer it runs on." />
      {(error ?? materials.error) && <Notice tone="danger">{(error ?? materials.error)!.message}</Notice>}
      {presets && printers && materials.data && (
        <>
          <NoPresets presets={presets} kind="FILAMENT" what="filament" />
          <div className="flex flex-col gap-4">
            {materials.data.map((material) => <MaterialCard key={material.id} material={material} presets={presets} printers={printers} onSaved={refresh} />)}
            <div>
              <SectionTitle>Add a material</SectionTitle>
              <MaterialCard presets={presets} printers={printers} onSaved={refresh} />
            </div>
          </div>
        </>
      )}
    </>
  );
}

// Recipes

function RecipeCard({ recipe, presets, printers, onSaved }: { recipe?: Recipe; presets: Preset[]; printers: Printer[]; onSaved: () => Promise<unknown> }) {
  const [name, setName] = useState(recipe?.name ?? "");
  const [assigned, setAssigned] = useState<Record<string, string>>(recipe?.presets ?? {});
  const changed = !recipe || name !== recipe.name || !same(assigned, recipe.presets);
  const label = recipe?.name ?? "new recipe";
  const save = async () => {
    await api.saveRecipe(recipe?.id ?? null, { name, presets: assigned });
    await onSaved();
    if (!recipe) { setName(""); setAssigned({}); }
  };
  return (
    <EditCard
      isNew={!recipe} changed={changed} valid={name.trim() !== ""} onSave={save}
      remove={recipe && { what: recipe.name, run: async () => { await api.remove("recipes", recipe.id); await onSaved(); } }}
    >
      <label className="flex max-w-sm flex-col gap-1 text-xs font-medium text-muted">Name<Input value={name} onChange={(e) => setName(e.target.value)} placeholder="Case, 0.20 mm" aria-label={`Name of ${label}`} /></label>
      <PerPrinter printers={printers} presets={presets} kind="PROCESS" value={assigned} onChange={setAssigned} what={`Process preset for ${label}`} />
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
      <PageHeader title="Recipes" detail="How a kind of job is printed: one process preset per printer. A project's jobs each use one." />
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
          <code className="font-mono">printdesk-cli presets push</code> on the computer that has the slicer.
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
                      version {preset.latestVersion} · for slicer {preset.systemBase} · {new Date(preset.updatedAtEpochMillis).toLocaleDateString()}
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
