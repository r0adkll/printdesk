// Materials and the colors each comes in, on one page, with a catalog of makers to add from (D75).
import clsx from "clsx";
import { useState } from "react";
import type { FormEvent } from "react";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { useSearchParams } from "react-router";
import { ArrowLeft, Check, Plus, Search } from "lucide-react";
import { ApiFailure, api } from "@/lib/api";
import type { CatalogLinePlan, Color, Material, Preset, Printer } from "@/lib/api";
import { Button, Card, DeleteButton, Input, Notice, PageHeader, Select, Swatch } from "@/components/ui";
import { EditCard, filled, NoPresets, othersIn, PerPrinter, same, sameOfAll, useSetup } from "@/pages/Setup";

/** What the right-hand side shows: one material, the colors that have none, the form for a new one, or the catalog. */
type Showing = { kind: "material"; id: string } | { kind: "loose" } | { kind: "new" } | { kind: "catalog" };

const isHex = (value: string) => /^#[0-9a-f]{6}$/i.test(value);
const count = (n: number, one: string) => `${n} ${one}${n === 1 ? "" : "s"}`;

export function Materials() {
  const { presets, printers, error } = useSetup();
  const materials = useQuery({ queryKey: ["materials"], queryFn: api.materials });
  const colors = useQuery({ queryKey: ["colors"], queryFn: api.colors });
  const queryClient = useQueryClient();
  const refresh = () => Promise.all(["materials", "colors", "catalog-line"].map((key) => queryClient.invalidateQueries({ queryKey: [key] })));
  const [params] = useSearchParams();
  const [picked, setPicked] = useState<Showing | null>(params.get("view") === "loose" ? { kind: "loose" } : null);

  const failed = error ?? materials.error ?? colors.error;
  if (failed) return <Notice tone="danger">{failed.message}</Notice>;
  if (!presets || !printers || !materials.data || !colors.data) return null;

  const loose = colors.data.filter((color) => !materials.data.some((material) => material.id === color.materialId));
  const fallback: Showing = materials.data.length > 0 ? { kind: "material", id: materials.data[0].id } : { kind: "new" };
  const showing: Showing = picked === null || (picked.kind === "material" && !materials.data.some((material) => material.id === picked.id)) ? fallback : picked;
  const chosen = showing.kind === "material" ? materials.data.find((material) => material.id === showing.id) : undefined;

  if (showing.kind === "catalog") {
    return <Catalog onBack={() => setPicked(null)} onAdded={refresh} onOpen={(id) => setPicked({ kind: "material", id })} />;
  }
  return (
    <>
      <PageHeader
        title="Materials"
        detail="The filaments you stock: the preset each printer runs them with, and the colors they come in."
        actions={
          <>
            <Button onClick={() => setPicked({ kind: "new" })}><Plus className="size-4" /> New material</Button>
            <Button variant="primary" onClick={() => setPicked({ kind: "catalog" })}>Add from the catalog</Button>
          </>
        }
      />
      <NoPresets presets={presets} kind="FILAMENT" what="filament" />
      <div className="grid items-start gap-6 lg:grid-cols-[19rem_minmax(0,1fr)]">
        <nav aria-label="Materials" className="flex flex-col gap-2">
          {materials.data.length === 0 && <p className="px-1 text-sm text-muted">No materials yet. Make one, or add a maker's line with its colors from the catalog.</p>}
          {materials.data.map((material) => {
            const own = colors.data.filter((color) => color.materialId === material.id);
            const missing = printers.filter((printer) => !(printer.id in material.presets) && !Object.values(material.enginePresets).some((presets) => printer.id in presets));
            return (
              <ListEntry
                key={material.id} label={`Material ${material.name}`} selected={chosen?.id === material.id} onClick={() => setPicked({ kind: "material", id: material.id })}
                title={material.name} detail={`${material.type} · ${count(own.length, "color")}`} colors={own}
                warning={missing.length > 0 ? `no preset for ${missing.map((printer) => printer.name).join(", ")}` : undefined}
              />
            );
          })}
          <ListEntry
            label="Colors with no material" selected={showing.kind === "loose"} onClick={() => setPicked({ kind: "loose" })}
            title="Colors with no material" detail={count(loose.length, "color")} colors={loose}
            warning={loose.length > 0 ? "cannot be printed until they have one" : undefined}
          />
        </nav>
        <div className="flex min-w-0 flex-col gap-5">
          {showing.kind === "new" && (
            <MaterialEditor presets={presets} printers={printers} onSaved={async (saved) => { await refresh(); if (saved) setPicked({ kind: "material", id: saved.id }); }} />
          )}
          {chosen && (
            <>
              <MaterialEditor key={chosen.id} material={chosen} presets={presets} printers={printers} onSaved={refresh} />
              <ColorsOf key={`colors-${chosen.id}`} colors={colors.data.filter((color) => color.materialId === chosen.id)} material={chosen} materials={materials.data} onChanged={refresh} />
            </>
          )}
          {showing.kind === "loose" && <ColorsOf colors={loose} materials={materials.data} onChanged={refresh} />}
        </div>
      </div>
    </>
  );
}

/** One entry of the left-hand list, with a strip of the colors it holds. */
function ListEntry({ label, title, detail, colors, warning, selected, onClick }: { label: string; title: string; detail: string; colors: Color[]; warning?: string; selected: boolean; onClick: () => void }) {
  return (
    <button
      type="button" aria-label={label} aria-current={selected} onClick={onClick}
      className={clsx("flex flex-col gap-1.5 rounded-xl border px-3.5 py-3 text-left", selected ? "border-accent bg-accent/5" : "border-border bg-raised hover:border-subtle")}
    >
      <span className="flex items-baseline justify-between gap-3">
        <span className="truncate font-medium">{title}</span>
        <span className="shrink-0 text-xs text-muted">{detail}</span>
      </span>
      {colors.length > 0 && (
        <span className="flex items-center gap-1 overflow-hidden">
          {colors.slice(0, 11).map((color) => <Swatch key={color.id} colour={color.hex} className="size-3.5" />)}
          {colors.length > 11 && <span className="shrink-0 pl-1 text-xs text-subtle">+{colors.length - 11}</span>}
        </span>
      )}
      {warning && <span className="text-xs text-warn">{warning}</span>}
    </button>
  );
}

/** A material's name, type and the filament preset for each printer; with no `material`, the form that makes one. */
function MaterialEditor({ material, presets, printers, onSaved }: { material?: Material; presets: Preset[]; printers: Printer[]; onSaved: (saved?: Material) => Promise<unknown> }) {
  const [name, setName] = useState(material?.name ?? "");
  const [type, setType] = useState(material?.type ?? "");
  const [assigned, setAssigned] = useState<Record<string, string>>(material?.presets ?? {});
  const [other, setOther] = useState<Record<string, Record<string, string>>>(material?.enginePresets ?? {});
  const changed = !material || name !== material.name || type !== material.type || !same(assigned, material.presets) || !sameOfAll(other, material.enginePresets);
  const label = material?.name ?? "new material";
  return (
    <EditCard
      isNew={!material} changed={changed} valid={name.trim() !== "" && type.trim() !== ""}
      onSave={async () => onSaved(await api.saveMaterial(material?.id ?? null, { name, type, presets: assigned, enginePresets: filled(other) }))}
      remove={material && { what: material.name, run: async () => { await api.remove("materials", material.id); await onSaved(); } }}
    >
      {!material && <h2 className="font-display text-base font-semibold">New material</h2>}
      <div className="grid gap-3 sm:grid-cols-3">
        <label className="flex flex-col gap-1 text-xs font-medium text-muted sm:col-span-2">Name<Input value={name} onChange={(e) => setName(e.target.value)} placeholder="Overture PLA Pro" aria-label={`Name of ${label}`} /></label>
        <label className="flex flex-col gap-1 text-xs font-medium text-muted">Type<Input value={type} onChange={(e) => setType(e.target.value)} placeholder="PLA" aria-label={`Type of ${label}`} /></label>
      </div>
      <PerPrinter printers={printers} presets={presets} kind="FILAMENT" value={assigned} onChange={setAssigned} what={`Filament preset for ${label}`} />
      {printers.length > 0 && othersIn(presets, "FILAMENT", material?.enginePresets).map((slicer) => (
        <section key={slicer.id} aria-label={`${slicer.name} presets`} className="flex flex-col gap-2 border-t border-border pt-3">
          <h3 className="text-xs font-medium text-muted">For recipes that use {slicer.name}</h3>
          <PerPrinter
            printers={printers} presets={presets} kind="FILAMENT" slicer={slicer.id} value={other[slicer.id] ?? {}}
            onChange={(next) => setOther({ ...other, [slicer.id]: next })} what={`${slicer.name} filament preset for ${label}`}
          />
        </section>
      ))}
    </EditCard>
  );
}

/** The fields of one color, for adding (no `color`) or changing. */
function ColorForm({ color, materialId, materials, onSaved, onClose }: { color?: Color; materialId: string | null; materials: Material[]; onSaved: (saved?: Color) => Promise<unknown>; onClose?: () => void }) {
  const [name, setName] = useState(color?.name ?? "");
  const [hex, setHex] = useState(color?.hex ?? "#C8F250");
  const [material, setMaterial] = useState(color ? color.materialId ?? "" : materialId ?? "");
  const [refusal, setRefusal] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const changed = !color || name !== color.name || hex.toUpperCase() !== color.hex || material !== (color.materialId ?? "");
  const label = color ? color.name : "new color";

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
  const save = (event: FormEvent) => {
    event.preventDefault();
    void attempt(async () => {
      const body = { name, hex, materialId: material === "" ? null : material };
      const saved = color ? await api.updateColor(color.id, body) : await api.createColor(body);
      await onSaved(saved);
      if (!color) setName("");
    });
  };

  return (
    <div>
      <form onSubmit={save} className="flex flex-wrap items-center gap-3">
        <input
          type="color" value={isHex(hex) ? hex : "#000000"} onChange={(e) => setHex(e.target.value.toUpperCase())} aria-label={`Shade of ${label}`}
          className="size-9 shrink-0 cursor-pointer rounded-lg border border-border bg-bg p-0.5"
        />
        {/* Sized by their wrappers: the input itself always fills what it is given. */}
        <div className="min-w-44 flex-1"><Input value={name} onChange={(e) => setName(e.target.value)} placeholder="Color name, such as Matte Black" aria-label={`Name of ${label}`} /></div>
        <div className="w-28 shrink-0"><Input value={hex} onChange={(e) => setHex(e.target.value)} aria-label={`Hex value of ${label}`} className="font-mono" /></div>
        {color && (
          <Select value={material} onChange={(e) => setMaterial(e.target.value)} aria-label={`Material of ${label}`} className="w-48">
            <option value="">No material</option>
            {materials.map((each) => <option key={each.id} value={each.id}>{each.name}</option>)}
          </Select>
        )}
        <Button type="submit" variant={color ? "secondary" : "primary"} disabled={busy || !changed || name.trim() === ""}>{color ? "Save" : "Add color"}</Button>
        {color && <DeleteButton what={color.name} onDelete={() => void attempt(async () => { await api.remove("colors", color.id); await onSaved(); })} />}
        {onClose && <Button variant="ghost" onClick={onClose}>Close</Button>}
      </form>
      {refusal && <div className="mt-2"><Notice tone="danger">{refusal}</Notice></div>}
    </div>
  );
}

/** A material's colors as a grid of swatches. One is open for editing at a time; adding is always at hand. */
function ColorsOf({ colors, material, materials, onChanged }: { colors: Color[]; material?: Material; materials: Material[]; onChanged: () => Promise<unknown> }) {
  const [editing, setEditing] = useState<string | null>(null);
  const [find, setFind] = useState("");
  const open = colors.find((color) => color.id === editing);
  const words = find.trim().toLowerCase();
  const shown = colors.filter((color) => words === "" || color.name.toLowerCase().includes(words) || color.hex.toLowerCase().includes(words));
  return (
    <section aria-label={material ? `Colors of ${material.name}` : "Colors with no material"} className="flex flex-col gap-3">
      <div className="flex flex-wrap items-end justify-between gap-3">
        <div>
          <h2 className="font-display text-base font-semibold">{material ? "Colors" : "Colors with no material"} <span className="font-sans text-sm font-normal text-muted">· {colors.length}</span></h2>
          {!material && <p className="text-sm text-muted">A color needs a material before it can be printed. Open one to give it a material.</p>}
        </div>
        {colors.length > 8 && (
          <label className="relative block w-56">
            <Search className="pointer-events-none absolute left-2.5 top-2.5 size-4 text-subtle" />
            <Input value={find} onChange={(e) => setFind(e.target.value)} placeholder="Find a color" aria-label="Find a color" className="pl-8" />
          </label>
        )}
      </div>
      <Card className="p-3.5">
        <ColorForm materialId={material?.id ?? null} materials={materials} onSaved={async (saved) => { await onChanged(); if (saved) setEditing(saved.id); }} />
      </Card>
      {open && (
        <Card className="border-accent/60 p-3.5">
          <ColorForm key={open.id} color={open} materialId={open.materialId ?? null} materials={materials} onSaved={onChanged} onClose={() => setEditing(null)} />
        </Card>
      )}
      {colors.length === 0 && <p className="text-sm text-muted">{material ? "No colors yet. Add the first above, or bring in the maker's own from the catalog." : "None. Every color has a material."}</p>}
      <ul className="grid grid-cols-[repeat(auto-fill,minmax(9.5rem,1fr))] gap-2.5">
        {shown.map((color) => (
          <li key={color.id}>
            <button
              type="button" aria-label={`Edit ${color.name}`} aria-pressed={color.id === editing} onClick={() => setEditing(color.id === editing ? null : color.id)}
              className={clsx("flex w-full flex-col overflow-hidden rounded-xl border text-left", color.id === editing ? "border-accent" : "border-border hover:border-subtle")}
            >
              <span aria-hidden className="h-14 w-full border-b border-border" style={{ background: color.hex }} />
              <span className="flex flex-col gap-0.5 bg-raised px-2.5 py-2">
                <span className="truncate text-sm font-medium">{color.name}</span>
                <span className="font-mono text-xs text-muted">{color.hex}</span>
              </span>
            </button>
          </li>
        ))}
      </ul>
    </section>
  );
}

/**
 * The filament catalog, browsed left to right: makers, the chosen maker's lines, the chosen line's
 * colors with ticks. Kinds of plastic across the top narrow the makers and their lines.
 */
function Catalog({ onBack, onAdded, onOpen }: { onBack: () => void; onAdded: () => Promise<unknown>; onOpen: (materialId: string) => void }) {
  const queryClient = useQueryClient();
  const status = useQuery({ queryKey: ["catalog"], queryFn: api.catalog, retry: false });
  const ready = (status.data?.colors ?? 0) > 0;
  const [type, setType] = useState<string | null>(null);
  const [brandPick, setBrandPick] = useState<string | null>(null);
  const [linePick, setLinePick] = useState<string | null>(null);
  const [find, setFind] = useState("");
  const [busy, setBusy] = useState(false);
  const [said, setSaid] = useState<{ tone: "ok" | "warn" | "danger"; lines: string[]; materialId?: string } | null>(null);
  // Per line, the colors that have been unticked; everything else new is added.
  const [unticked, setUnticked] = useState<Record<string, string[]>>({});

  const types = useQuery({ queryKey: ["catalog", "types"], queryFn: () => api.catalogTypes(), enabled: ready });
  const brands = useQuery({ queryKey: ["catalog", "brands", type], queryFn: () => api.catalogBrands(type), enabled: ready });
  // Most shops start from Bambu's own filament.
  const brand = brands.data?.find((each) => each.id === brandPick) ?? brands.data?.find((each) => each.name === "Bambu Lab") ?? brands.data?.[0];
  const lines = useQuery({ queryKey: ["catalog", "lines", brand?.id, type], queryFn: () => api.catalogLines(brand!.id, type), enabled: !!brand });
  const line = lines.data?.find((each) => each.id === linePick) ?? lines.data?.find((each) => each.name === "PLA Basic") ?? lines.data?.[0];
  const plan = useQuery({ queryKey: ["catalog-line", line?.id], queryFn: () => api.catalogLine(line!.id), enabled: !!line });

  const fetchNow = async () => {
    setBusy(true);
    setSaid(null);
    try {
      const fetched = await api.refreshCatalog();
      await queryClient.invalidateQueries({ queryKey: ["catalog"] });
      setSaid({ tone: "ok", lines: [`Fetched the catalog: ${count(fetched.brands, "maker")} and ${count(fetched.colors, "color")}.`] });
    } catch (e) {
      setSaid({ tone: "danger", lines: [(e as Error).message] });
    } finally {
      setBusy(false);
    }
  };

  const off = (plan.data && unticked[plan.data.line.id]) || [];
  const fresh = plan.data?.colors.filter((color) => !color.colorId) ?? [];
  const toAdd = fresh.filter((color) => !off.includes(color.name)).map((color) => color.name);
  const setOff = (names: string[]) => plan.data && setUnticked({ ...unticked, [plan.data.line.id]: names });
  const add = async (of: CatalogLinePlan) => {
    setBusy(true);
    setSaid(null);
    try {
      const result = await api.addCatalogColors(of.line.id, toAdd);
      await onAdded();
      setSaid({ tone: result.failures.length > 0 ? "warn" : "ok", lines: [`Added ${count(result.added.length, "color")} to ${result.material.name}.`, ...result.failures], materialId: result.material.id });
    } catch (e) {
      setSaid({ tone: "danger", lines: [(e as Error).message] });
    } finally {
      setBusy(false);
    }
  };

  const older = status.error instanceof ApiFailure && status.error.status === 404;
  const makers = (brands.data ?? []).filter((each) => each.name.toLowerCase().includes(find.trim().toLowerCase()));
  const common = (types.data ?? []).slice(0, 8).map((each) => each.name);
  const rarer = (types.data ?? []).slice(8);
  return (
    <>
      <PageHeader
        title="Add from the catalog"
        detail="Makers, their filament lines and each line's colors with the maker's own shade. Pick a line, untick what you do not stock, and add the rest in one go."
        actions={<Button onClick={onBack}><ArrowLeft className="size-4" /> Materials</Button>}
      />
      {said && (
        <div className="mb-4">
          <Notice tone={said.tone}>
            {said.lines.map((each) => <div key={each}>{each}</div>)}
            {said.materialId && <button type="button" className="mt-1 underline" onClick={() => onOpen(said.materialId!)}>Open the material</button>}
          </Notice>
        </div>
      )}
      {status.error && <Notice tone="danger">{older ? "This server is older than this page and has no filament catalog yet. Update the server." : status.error.message}</Notice>}
      {status.data && !ready && (
        <Card className="flex flex-wrap items-center justify-between gap-4 p-4">
          <p className="max-w-2xl text-sm text-muted">The server has not fetched the filament catalog yet. It is a public list, downloaded once and refreshed weekly.</p>
          <Button variant="primary" onClick={fetchNow} disabled={busy}>Fetch the catalog</Button>
        </Card>
      )}
      {ready && (
        <>
          <div role="group" aria-label="Kind of plastic" className="mb-4 flex flex-wrap items-center gap-2">
            {[null, ...common, ...(type && !common.includes(type) ? [type] : [])].map((each) => (
              <button
                key={each ?? "all"} type="button" aria-pressed={type === each} onClick={() => setType(each)}
                className={clsx("rounded-full border px-3 py-1 text-sm", type === each ? "border-accent bg-accent/10 text-fg" : "border-border text-muted hover:border-subtle")}
              >
                {each ?? "All plastics"}
              </button>
            ))}
            {rarer.length > 0 && (
              <Select value="" onChange={(e) => e.target.value && setType(e.target.value)} aria-label="More kinds of plastic">
                <option value="">More…</option>
                {rarer.map((each) => <option key={each.name} value={each.name}>{each.name} · {each.lines}</option>)}
              </Select>
            )}
          </div>
          <Card className="grid min-h-[32rem] overflow-hidden lg:grid-cols-[15rem_17rem_minmax(0,1fr)]">
            <div className="flex max-h-[42rem] flex-col border-b border-border lg:border-b-0 lg:border-r">
              <label className="relative block p-2.5">
                <Search className="pointer-events-none absolute left-5 top-5 size-4 text-subtle" />
                <Input value={find} onChange={(e) => setFind(e.target.value)} placeholder="Find a maker" aria-label="Find a maker" className="pl-8" />
              </label>
              <ul aria-label="Makers" className="flex-1 overflow-y-auto px-2 pb-2">
                {makers.map((each) => (
                  <li key={each.id}>
                    <Row selected={each.id === brand?.id} onClick={() => { setBrandPick(each.id); setLinePick(null); }} title={each.name} detail={count(each.lines, "line")} />
                  </li>
                ))}
                {makers.length === 0 && <li className="px-2 py-1.5 text-sm text-muted">No maker by that name.</li>}
              </ul>
            </div>
            <div className="flex max-h-[42rem] flex-col border-b border-border lg:border-b-0 lg:border-r">
              <div className="px-4 pb-1 pt-3.5 text-xs font-medium text-subtle">{brand ? `${brand.name}: lines` : "Lines"}</div>
              <ul aria-label="Lines" className="flex-1 overflow-y-auto px-2 pb-2">
                {(lines.data ?? []).map((each) => (
                  <li key={each.id}>
                    <Row selected={each.id === line?.id} onClick={() => setLinePick(each.id)} title={each.name} detail={`${each.type} · ${count(each.colors, "color")}${each.discontinued ? " · no longer made" : ""}`} />
                  </li>
                ))}
                {lines.data?.length === 0 && <li className="px-2 py-1.5 text-sm text-muted">Nothing of that plastic from this maker.</li>}
              </ul>
            </div>
            <div className="flex min-w-0 flex-col gap-3 p-4">
              {!plan.data && <p className="text-sm text-muted">Pick a maker and a line to see its colors.</p>}
              {plan.data && (
                <>
                  <div className="flex flex-wrap items-center justify-between gap-3">
                    <h2 className="font-display text-lg font-semibold">{plan.data.materialName}</h2>
                    <div className="flex items-center gap-2">
                      <Button variant="ghost" onClick={() => setOff([])} disabled={off.length === 0}>Tick all</Button>
                      <Button variant="ghost" onClick={() => setOff(fresh.map((color) => color.name))} disabled={toAdd.length === 0}>Untick all</Button>
                      <Button variant="primary" onClick={() => void add(plan.data)} disabled={busy || toAdd.length === 0}>
                        {toAdd.length === 0 ? "Nothing to add" : `Add ${count(toAdd.length, "color")}`}
                      </Button>
                    </div>
                  </div>
                  <p className="text-sm text-muted">
                    {plan.data.materialId
                      ? `These go into your material ${plan.data.materialName}, which has ${count(plan.data.colors.length - fresh.length, "color")} of this line already.`
                      : `Adding makes a material named ${plan.data.materialName}, of type ${plan.data.line.type}.`}
                    {plan.data.leftOut > 0 && ` ${count(plan.data.leftOut, "color")} left out: the catalog gives no single shade for ${plan.data.leftOut === 1 ? "it" : "them"}.`}
                  </p>
                  {plan.data.printersWithoutProfile.length > 0 && (
                    <p className="text-sm text-warn">
                      The server has no {plan.data.materialName} preset for {plan.data.printersWithoutProfile.join(" or ")}. The colors can be added now; choose a preset on the material before printing them there.
                    </p>
                  )}
                  <ul className="grid grid-cols-[repeat(auto-fill,minmax(9rem,1fr))] gap-2.5">
                    {plan.data.colors.map((color) => {
                      const has = !!color.colorId;
                      const on = !has && !off.includes(color.name);
                      return (
                        <li key={color.name}>
                          <button
                            type="button" role="checkbox" aria-checked={has ? "mixed" : on} aria-label={color.name} disabled={has}
                            onClick={() => setOff(on ? [...off, color.name] : off.filter((name) => name !== color.name))}
                            className={clsx("relative flex w-full flex-col overflow-hidden rounded-xl border text-left", on ? "border-accent" : "border-border", !on && !has && "opacity-55 hover:opacity-90")}
                          >
                            <span aria-hidden className="h-12 w-full border-b border-border" style={{ background: color.hex }} />
                            <span className={clsx("absolute right-1.5 top-1.5 flex size-5 items-center justify-center rounded-md border", on ? "border-accent bg-accent text-accent-fg" : has ? "border-ok bg-bg text-ok" : "border-white/50 bg-bg/70")}>
                              {(on || has) && <Check className="size-3.5" strokeWidth={3} />}
                            </span>
                            <span className="flex flex-col gap-0.5 bg-raised px-2.5 py-1.5">
                              <span className="truncate text-sm font-medium">{color.nameHere}</span>
                              <span className="text-xs text-muted">{has ? "already yours" : color.discontinued ? "no longer made" : <span className="font-mono">{color.hex}</span>}</span>
                            </span>
                          </button>
                        </li>
                      );
                    })}
                  </ul>
                </>
              )}
            </div>
          </Card>
          <p className="mt-3 text-xs text-subtle">{status.data?.attribution}{status.data?.version && ` Release ${status.data.version}.`}</p>
        </>
      )}
    </>
  );
}

/** One maker or one line in the catalog's lists. */
function Row({ title, detail, selected, onClick }: { title: string; detail: string; selected: boolean; onClick: () => void }) {
  return (
    <button type="button" aria-current={selected} onClick={onClick} className={clsx("flex w-full flex-col rounded-lg px-2.5 py-1.5 text-left", selected ? "bg-accent/10" : "hover:bg-hover")}>
      <span className={clsx("truncate text-sm", selected ? "font-medium text-accent" : "text-fg")}>{title}</span>
      <span className="truncate text-xs text-muted">{detail}</span>
    </button>
  );
}
