// One way to pick a color wherever one is picked: a button that shows the color in hand and opens
// a dialog with search, material chips and a grid of swatches, made for a shop's worth of colors (D81).
import clsx from "clsx";
import { useEffect, useMemo, useRef, useState } from "react";
import { ChevronDown, X } from "lucide-react";
import type { Color, Material } from "@/lib/api";

type Sort = "name" | "shade";

/** Where a shade sits around the color wheel, greys after every hue, each from dark to light. */
function shadeOrder(hex: string): number {
  const n = parseInt(hex.replace("#", ""), 16);
  const [r, g, b] = [(n >> 16) & 255, (n >> 8) & 255, n & 255].map((each) => each / 255);
  const max = Math.max(r, g, b);
  const min = Math.min(r, g, b);
  const light = (max + min) / 2;
  if (max - min < 0.08) return 1000 + light;
  const d = max - min;
  const hue = max === r ? ((g - b) / d + 6) % 6 : max === g ? (b - r) / d + 2 : (r - g) / d + 4;
  return Math.round(hue * 4) * 10 + light;
}

/** Every word typed must be found in the color's name, its material's name or type, or its shade. */
export function matchesColor(color: Color, material: Material | undefined, query: string): boolean {
  const hay = `${color.name} ${material?.name ?? ""} ${material?.type ?? ""} ${color.hex}`.toLowerCase();
  return query.toLowerCase().split(/\s+/).filter(Boolean).every((word) => hay.includes(word));
}

/** The button that shows the color in hand; pressing it opens the picker over [colors]. */
export function ColorPick({ label, colors, materials, chosen, onPick, className }: { label: string; colors: Color[]; materials: Material[]; chosen: string | null | undefined; onPick: (colorId: string) => void; className?: string }) {
  const [open, setOpen] = useState(false);
  const color = colors.find((each) => each.id === chosen);
  const material = materials.find((each) => each.id === color?.materialId);
  return (
    <>
      <button
        type="button" aria-label={label} aria-haspopup="dialog" onClick={() => setOpen(true)}
        className={clsx("flex h-9 min-w-48 items-center gap-2 rounded-lg border border-border bg-bg px-2.5 text-left text-sm font-normal hover:border-subtle", className)}
      >
        <span aria-hidden className="size-4 shrink-0 rounded-full border border-white/25" style={{ background: color?.hex ?? "transparent" }} />
        <span className="min-w-0 flex-1 truncate">{color?.name ?? "Choose a color"}{material && <span className="ml-1.5 text-xs text-subtle">{material.name}</span>}</span>
        <ChevronDown className="size-4 shrink-0 text-muted" />
      </button>
      {open && <ColorPickerDialog title={label} colors={colors} materials={materials} chosen={chosen} onPick={(id) => { setOpen(false); onPick(id); }} onClose={() => setOpen(false)} />}
    </>
  );
}

export function ColorPickerDialog({ title, colors, materials, chosen, onPick, onClose }: { title: string; colors: Color[]; materials: Material[]; chosen: string | null | undefined; onPick: (colorId: string) => void; onClose: () => void }) {
  const [query, setQuery] = useState("");
  const [material, setMaterial] = useState<string | null>(null);
  const [sort, setSort] = useState<Sort>("name");
  const [at, setAt] = useState(0);
  const grid = useRef<HTMLDivElement>(null);
  const materialOf = (color: Color) => materials.find((each) => each.id === color.materialId);
  const among = useMemo(() => materials.filter((each) => colors.some((color) => color.materialId === each.id)), [materials, colors]);
  const shown = colors
    .filter((color) => (!material || color.materialId === material) && matchesColor(color, materialOf(color), query))
    .sort((a, b) => (sort === "shade" ? shadeOrder(a.hex) - shadeOrder(b.hex) : 0) || a.name.localeCompare(b.name));

  // Arrows walk what is shown; the mark goes back to the first when that changes.
  useEffect(() => { setAt(0); }, [query, material, sort]);
  useEffect(() => { grid.current?.children[at]?.scrollIntoView({ block: "nearest" }); }, [at]);
  const onKey = (e: React.KeyboardEvent) => {
    if (e.key === "ArrowRight" || e.key === "ArrowDown") { e.preventDefault(); setAt((now) => Math.min(now + 1, shown.length - 1)); }
    else if (e.key === "ArrowLeft" || e.key === "ArrowUp") { e.preventDefault(); setAt((now) => Math.max(now - 1, 0)); }
    else if (e.key === "Enter") { e.preventDefault(); if (shown[at]) onPick(shown[at].id); }
    else if (e.key === "Escape") { e.preventDefault(); onClose(); }
  };
  const chip = (on: boolean) => clsx("rounded-full border px-2.5 py-0.5 text-xs", on ? "border-accent text-accent" : "border-border text-muted hover:text-fg");

  return (
    <>
      <div className="fixed inset-0 z-40 bg-black/50" onClick={onClose} />
      <div role="dialog" aria-modal aria-label={title} className="fixed inset-x-0 bottom-12 top-12 z-50 mx-auto flex w-[min(720px,94vw)] flex-col rounded-2xl border border-border bg-bg shadow-2xl">
        <div className="flex items-center gap-3 border-b border-border px-5 py-3.5">
          <span className="min-w-0 flex-1 truncate font-display font-semibold">{title}</span>
          <button type="button" onClick={onClose} aria-label="Close" className="rounded-md border border-border p-1 text-muted hover:text-fg"><X className="size-4" /></button>
        </div>
        <div className="flex flex-wrap items-center gap-2 border-b border-border px-5 py-3">
          <input
            autoFocus value={query} onChange={(e) => setQuery(e.target.value)} onKeyDown={onKey} aria-label="Search colors" placeholder="Search: name, material, shade…"
            className="h-9 min-w-40 flex-1 rounded-lg border border-border bg-raised px-3 text-sm outline-none placeholder:text-subtle focus:border-accent"
          />
          <select value={sort} onChange={(e) => setSort(e.target.value as Sort)} aria-label="Sort colors" className="h-9 rounded-lg border border-border bg-raised px-2 text-sm text-fg">
            <option value="name">Sort: name</option>
            <option value="shade">Sort: shade</option>
          </select>
          {among.length > 1 && (
            <div role="group" aria-label="Material" className="flex w-full flex-wrap gap-1.5">
              <button type="button" aria-pressed={material === null} onClick={() => setMaterial(null)} className={chip(material === null)}>All</button>
              {among.map((each) => (
                <button key={each.id} type="button" aria-pressed={material === each.id} onClick={() => setMaterial(material === each.id ? null : each.id)} className={chip(material === each.id)}>{each.name}</button>
              ))}
            </div>
          )}
        </div>
        <div className="flex-1 overflow-y-auto px-4 py-3">
          {shown.length === 0 && <p className="px-2 py-6 text-center text-sm text-muted">Nothing matches.</p>}
          <div ref={grid} role="listbox" aria-label="Colors" className="grid grid-cols-[repeat(auto-fill,minmax(9rem,1fr))] gap-2">
            {shown.map((color, index) => (
              <button
                key={color.id} type="button" role="option" aria-selected={color.id === chosen} aria-label={color.name} onClick={() => onPick(color.id)} onMouseEnter={() => setAt(index)}
                className={clsx("flex flex-col overflow-hidden rounded-xl border text-left", color.id === chosen ? "border-accent" : index === at ? "border-subtle" : "border-border")}
              >
                <span aria-hidden className="h-9 w-full border-b border-border" style={{ background: color.hex }} />
                <span className={clsx("flex flex-col px-2.5 py-1.5", index === at ? "bg-hover" : "bg-raised")}>
                  <span className="truncate text-sm">{color.name}</span>
                  <span className="truncate text-xs text-subtle">{materialOf(color)?.name ?? "no material"}</span>
                </span>
              </button>
            ))}
          </div>
        </div>
        <div className="border-t border-border px-5 py-2.5 text-xs text-subtle">{shown.length} of {colors.length} colors · Enter picks the marked one</div>
      </div>
    </>
  );
}

/**
 * Picks several materials: the same dialog, with a row a material and a tick on the ones chosen.
 * It stays open while materials are ticked and unticked.
 */
export function MaterialPickerDialog({ title, materials, colors, chosen, onToggle, onClose }: { title: string; materials: Material[]; colors: Color[]; chosen: string[]; onToggle: (material: Material) => void; onClose: () => void }) {
  const [query, setQuery] = useState("");
  const [type, setType] = useState<string | null>(null);
  const types = useMemo(() => [...new Set(materials.map((each) => each.type))].sort(), [materials]);
  const shown = materials
    .filter((each) => (!type || each.type === type) && query.toLowerCase().split(/\s+/).filter(Boolean).every((word) => `${each.name} ${each.type}`.toLowerCase().includes(word)))
    .sort((a, b) => a.name.localeCompare(b.name));
  const chip = (on: boolean) => clsx("rounded-full border px-2.5 py-0.5 text-xs", on ? "border-accent text-accent" : "border-border text-muted hover:text-fg");
  return (
    <>
      <div className="fixed inset-0 z-40 bg-black/50" onClick={onClose} />
      <div role="dialog" aria-modal aria-label={title} className="fixed inset-x-0 bottom-12 top-12 z-50 mx-auto flex w-[min(560px,94vw)] flex-col rounded-2xl border border-border bg-bg shadow-2xl">
        <div className="flex items-center gap-3 border-b border-border px-5 py-3.5">
          <span className="min-w-0 flex-1 truncate font-display font-semibold">{title}</span>
          <button type="button" onClick={onClose} className="rounded-md border border-border px-2.5 py-1 text-sm text-muted hover:text-fg">Done</button>
        </div>
        <div className="flex flex-wrap items-center gap-2 border-b border-border px-5 py-3">
          <input
            autoFocus value={query} onChange={(e) => setQuery(e.target.value)} onKeyDown={(e) => { if (e.key === "Escape") onClose(); }} aria-label="Search materials" placeholder="Search: name, type…"
            className="h-9 w-full rounded-lg border border-border bg-raised px-3 text-sm outline-none placeholder:text-subtle focus:border-accent"
          />
          {types.length > 1 && (
            <div role="group" aria-label="Type" className="flex w-full flex-wrap gap-1.5">
              <button type="button" aria-pressed={type === null} onClick={() => setType(null)} className={chip(type === null)}>All</button>
              {types.map((each) => <button key={each} type="button" aria-pressed={type === each} onClick={() => setType(type === each ? null : each)} className={chip(type === each)}>{each}</button>)}
            </div>
          )}
        </div>
        <div role="listbox" aria-multiselectable aria-label="Materials" className="flex-1 overflow-y-auto px-3 py-2">
          {shown.length === 0 && <p className="px-2 py-6 text-center text-sm text-muted">Nothing matches.</p>}
          {shown.map((each) => {
            const on = chosen.includes(each.id);
            const has = colors.filter((color) => color.materialId === each.id);
            return (
              <button key={each.id} type="button" role="option" aria-selected={on} aria-label={each.name} onClick={() => onToggle(each)} className={clsx("flex w-full items-center gap-3 rounded-lg px-2.5 py-2 text-left text-sm hover:bg-hover", on && "bg-accent/10")}>
                <span className={clsx("flex size-4 shrink-0 items-center justify-center rounded border text-[10px]", on ? "border-accent bg-accent text-bg" : "border-border")}>{on ? "✓" : ""}</span>
                <span className="min-w-0 flex-1 truncate">{each.name}</span>
                <span className="flex shrink-0 items-center gap-0.5">{has.slice(0, 8).map((color) => <span key={color.id} className="size-3 rounded-full border border-white/20" style={{ background: color.hex }} />)}</span>
                <span className="w-20 shrink-0 text-right text-xs text-subtle">{has.length} color{has.length === 1 ? "" : "s"}</span>
                <span className="w-12 shrink-0 text-right text-xs text-muted">{each.type}</span>
              </button>
            );
          })}
        </div>
        <div className="border-t border-border px-5 py-2.5 text-xs text-subtle">{chosen.length} chosen · {shown.length} of {materials.length} materials</div>
      </div>
    </>
  );
}
