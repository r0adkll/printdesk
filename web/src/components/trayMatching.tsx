// Which tray each filament of a print comes from (D123): a card for each, and the machine's AMS drawn
// once below, which becomes the picker. The desktop app's `TrayMatching.kt` is the same.
// What can be used for what is the server's to say; nothing here works it out.
import { useEffect, useId, useRef, useState } from "react";
import type { KeyboardEvent, ReactNode } from "react";
import clsx from "clsx";
import { ArrowDown, ArrowRight } from "lucide-react";
import type { LanSendPlan, LoadedSlot, LoadedUnit, PlannedFilament, TrayOption } from "@/lib/api";
import { Button, Notice } from "@/components/ui";
import { grams } from "@/lib/jobs";

type Place = TrayOption["tray"];
export const same = (a: Place, b?: Place | null) => !!b && a.unit === b.unit && a.position === b.position;
export const nameOf = (filament: PlannedFilament) => filament.colorName ?? filament.colorHex;
export const chosenOf = (filament: PlannedFilament) => filament.options.find((option) => same(option.tray, filament.tray));

const canPick = (option?: TrayOption) => !!option && (option.canUse || option.swapWith != null);
/** A known material in another color, and not a spool nothing is known of. */
const isOtherColor = (option: TrayOption) => option.canUse && !!option.warning && !!option.material;
/** Why it cannot be used, or what choosing it does to another. */
const why = (option?: TrayOption) => (!option?.reason ? null : option.swapWith != null ? `${option.reason} Choosing it swaps the two.` : option.reason);
const left = (slot?: LoadedSlot) => (slot?.remainingPercent != null && !slot.isEmpty ? `${slot.remainingPercent}% left` : null);

/** Dark words on a light color, and light ones on a dark color. */
function ink(hex?: string | null) {
  const digits = /^#?([0-9a-f]{6})/i.exec(hex ?? "")?.[1];
  if (!digits) return "var(--fg)";
  const [r, g, b] = [0, 2, 4].map((at) => (parseInt(digits.slice(at, at + 2), 16) / 255) ** 2.2);
  return 0.2126 * r + 0.7152 * g + 0.0722 * b > 0.35 ? "var(--accent-fg)" : "var(--fg)";
}
const filled = (hex?: string | null) => ({ background: hex ?? "var(--hover)", color: ink(hex) });

/** What has to be put in the machine, if anything. */
function ToLoad({ filaments, machine }: { filaments: PlannedFilament[]; machine: string }) {
  const missing = filaments.filter((each) => each.needsLoading);
  if (!missing.length) return null;
  const has = filaments.length - missing.length;
  const all = missing.map((each) => `${each.materialType} in ${nameOf(each)}`);
  const words = all.length < 2 ? all[0] : `${all.slice(0, -1).join(", ")} and ${all.at(-1)}`;
  return (
    <Notice tone="warn">
      {filaments.length > 1 && <p>The print needs {filaments.length} filaments, and {machine} has trays for {has || "none"} of them.</p>}
      <p>Load {words}, then Check again.</p>
    </Notice>
  );
}

/** `byHand` are the filaments whose tray a person picked. A swap picks two at once. */
export function TrayMatching({ plan, machine, byHand, lost, disabled, onPick, onReset }: {
  plan: LanSendPlan; machine: string; byHand: number[]; lost: string | null; disabled: boolean; onPick: (trays: Record<number, Place>) => void; onReset: () => void;
}) {
  const { filaments, loaded } = plan;
  // Until someone says otherwise it is the first that has no tray yet and could have one.
  const [asked, setAsked] = useState<number | "nobody" | null>(null);
  const open = disabled ? undefined : filaments.find((each) => (asked === null ? !each.tray && each.options.some(canPick) : each.number === asked));
  const cards = useRef(new Map<number, HTMLButtonElement>());
  const picture = useRef<HTMLDivElement>(null);
  useEffect(() => {
    if (typeof asked === "number") picture.current?.querySelector<HTMLElement>("[data-start]")?.focus();
  }, [asked]);
  const close = () => {
    if (open) cards.current.get(open.number)?.focus();
    setAsked("nobody");
  };
  const pick = (option: TrayOption) => {
    if (!open) return;
    cards.current.get(open.number)?.focus();
    setAsked(null);
    onPick(option.swapWith != null && open.tray ? { [open.number]: option.tray, [option.swapWith]: open.tray } : { [open.number]: option.tray });
  };
  // The dialog listens further out, and would close itself.
  const onKeyDown = (e: KeyboardEvent) => { if (e.key === "Escape" && open) { e.stopPropagation(); close(); } };
  const slots = loaded.flatMap((unit) => unit.slots);
  const title = useId();
  return (
    <div className="flex flex-col gap-3" onKeyDown={onKeyDown}>
      <div className="flex min-h-8 items-center gap-3">
        <h3 className="flex-1 text-xs font-medium tracking-wider text-subtle uppercase">Filaments and their trays</h3>
        {byHand.length > 0 && <Button className="h-8" disabled={disabled} onClick={() => { setAsked(null); onReset(); }}>Reset to automatic</Button>}
      </div>
      <ToLoad filaments={filaments} machine={machine} />
      <ul aria-label="Filaments and their trays" className="grid gap-3 sm:grid-cols-4">
        {filaments.map((filament) => (
          <li key={filament.number} aria-label={nameOf(filament)}>
            <FilamentCard
              filament={filament} slot={slots.find((slot) => same(slot.tray, filament.tray))} byHand={byHand.includes(filament.number)} open={filament === open} disabled={disabled}
              hold={(element) => { if (element) cards.current.set(filament.number, element); else cards.current.delete(filament.number); }}
              onClick={() => setAsked(filament === open ? "nobody" : filament.number)}
            />
          </li>
        ))}
      </ul>
      {filaments.map((each) => {
        const said = (!each.needsLoading && each.problem) || chosenOf(each)?.warning;
        return said ? <p key={each.number} className="text-warn">{said}</p> : null;
      })}
      {lost && <p role="status" className="text-warn">{lost}</p>}
      {loaded.length > 0 && (
        <div role="group" aria-labelledby={title} ref={picture} className="flex flex-col gap-3">
          <div className="flex min-h-8 items-center gap-3">
            <h3 id={title} className={clsx("min-w-0 flex-1", open ? "font-medium" : "text-xs font-medium tracking-wider text-subtle uppercase")}>
              {open ? `Choose the tray for ${nameOf(open)} (filament ${open.number}, ${open.materialType})` : `Loaded in ${machine}`}
            </h3>
            {open && <Button className="h-8" onClick={close}>Close trays</Button>}
          </div>
          <AmsPicture units={loaded} usedBy={(place) => filaments.filter((each) => same(place, each.tray)).map((each) => each.number)} picking={open} onPick={pick} />
        </div>
      )}
      {/* On a phone each tray says it on its own line. */}
      {open && (
        <ul aria-label="Why some trays cannot be used" className="hidden text-muted sm:block">
          {open.options.map((option) => why(option) && <li key={option.name}>{why(option)}</li>)}
        </ul>
      )}
    </div>
  );
}

const Band = ({ hex, dashed, children }: { hex?: string | null; dashed?: boolean; children: ReactNode }) => (
  <span className={clsx("flex h-10 w-full items-center justify-center rounded-md border px-1 font-semibold", dashed ? "border-dashed border-warn text-warn" : "border-white/25")} style={dashed ? undefined : filled(hex)}>{children}</span>
);

/** A filament above the tray it comes from, or beside it on a phone. */
function FilamentCard({ filament, slot, byHand, open, disabled, hold, onClick }: {
  filament: PlannedFilament; slot?: LoadedSlot; byHand: boolean; open: boolean; disabled: boolean; hold: (element: HTMLButtonElement | null) => void; onClick: () => void;
}) {
  const option = chosenOf(filament);
  const none = filament.options.length === 0;
  const how = byHand ? "Chosen by you" : "Matched automatically";
  return (
    <button
      ref={hold} type="button" disabled={disabled || none} aria-expanded={open} onClick={onClick}
      className={clsx("flex w-full items-start gap-2 rounded-xl border p-2 text-left sm:flex-col sm:gap-1", open ? "border-accent bg-accent/10" : "border-border bg-raised enabled:hover:bg-hover")}
    >
      <span className="w-0 min-w-0 flex-1 sm:w-full sm:flex-none">
        <Band hex={filament.colorHex}>{filament.number}</Band>
        <span className="mt-1 block truncate font-medium">{nameOf(filament)}</span>
        <span className="block truncate text-xs text-muted">{[filament.materialType, filament.grams != null && grams(filament.grams)].filter(Boolean).join(" · ")}</span>
      </span>
      <ArrowRight aria-hidden className={clsx("mt-3 size-4 shrink-0 sm:hidden", option ? "text-muted" : "text-warn")} />
      <ArrowDown aria-hidden className={clsx("hidden size-4 shrink-0 self-center sm:block", option ? "text-muted" : "text-warn")} />
      <span className="sr-only">comes from</span>
      <span className="w-0 min-w-0 flex-1 text-xs sm:w-full sm:flex-none">
        {option ? (
          <>
            <Band hex={option.colorHex}><span className="text-sm">{option.tray.unit == null ? "External" : option.name}</span></Band>
            <span className="mt-1 block truncate">{[option.material ?? "Unknown spool", left(slot)].filter(Boolean).join(" · ")}</span>
            {isOtherColor(option) ? (
              <span className="flex items-center gap-1.5 text-warn">
                <span aria-hidden className="flex overflow-hidden rounded-sm border border-white/35">{[filament.colorHex, option.colorHex].map((hex, at) => <span key={at} className="size-3" style={filled(hex)} />)}</span>
                Another color
              </span>
            ) : <span className="block truncate text-muted">{how}</span>}
          </>
        ) : (
          <>
            <Band dashed>{none ? "No trays known" : filament.needsLoading ? `Load ${filament.materialType}` : "Choose a tray"}</Band>
            {!none && <span className="mt-1 block text-warn">{filament.needsLoading ? "No tray for it" : "Not matched"}</span>}
          </>
        )}
      </span>
    </button>
  );
}

/** The machine's AMS units side by side, each with its slots in a row, and the external spool. On a phone it is a list while one is chosen. */
function AmsPicture({ units, usedBy, picking, onPick }: { units: LoadedUnit[]; usedBy: (place: Place) => number[]; picking?: PlannedFilament; onPick: (option: TrayOption) => void }) {
  const start = picking && (chosenOf(picking) ?? picking.options.find(canPick));
  return (
    <div className="flex flex-wrap items-start gap-3">
      {units.map((unit) => (
        <section key={unit.unit ?? "external"} aria-label={unit.name} className={clsx("rounded-xl border border-border bg-raised/50 p-2", picking && "w-full sm:w-auto")}>
          <h4 className="mb-1.5 text-xs text-muted">{unit.name}</h4>
          <ul className={clsx("flex gap-1.5", picking && "flex-col sm:flex-row")}>
            {unit.slots.map((slot) => (
              <li key={slot.tray.position} className={clsx(picking ? "sm:w-18" : "w-17 sm:w-18")}>
                <Slot slot={slot} usedBy={usedBy(slot.tray)} picking={picking} option={picking?.options.find((option) => same(option.tray, slot.tray))} isStart={!!start && same(slot.tray, start.tray)} onPick={onPick} />
              </li>
            ))}
          </ul>
        </section>
      ))}
    </div>
  );
}

function Slot({ slot, usedBy, picking, option, isStart, onPick }: { slot: LoadedSlot; usedBy: number[]; picking?: PlannedFilament; option?: TrayOption; isStart: boolean; onPick: (option: TrayOption) => void }) {
  const reason = why(option);
  const reasonId = useId();
  const allowed = canPick(option);
  const isMine = !!picking && same(slot.tray, picking.tray);
  const material = slot.isEmpty ? "Empty" : slot.material ?? "Unknown";
  const name = slot.tray.unit == null ? "External spool" : slot.name;
  const label = `${name}: ${[material, !slot.isEmpty && (slot.colorName ?? slot.colorHex), left(slot), usedBy.length > 0 && `used by filament ${usedBy.join(" and ")}`].filter(Boolean).join(", ")}`;
  const note = !option ? null : option.swapWith != null ? <span className="text-accent">Swap with {option.swapWith}</span> : isOtherColor(option) ? <span className="text-warn">Another color</span> : null;
  const dim = picking && !allowed && "opacity-45";
  const inside = (
    <>
      <span
        className={clsx("relative block h-13 shrink-0 overflow-hidden rounded-md border", dim, picking ? "w-16 sm:w-full" : "w-full", slot.isEmpty ? "border-dashed border-subtle text-muted" : "border-white/25")}
        style={slot.isEmpty ? undefined : filled(slot.colorHex)}
      >
        <span className="absolute top-0.5 left-1.5 text-xs font-semibold">{slot.tray.unit == null ? "Ext" : slot.name}</span>
        <span className="absolute right-1 bottom-1.5 flex gap-0.5">
          {usedBy.map((number) => <span key={number} className="flex size-4.5 items-center justify-center rounded-full border border-accent-fg bg-accent text-xs leading-none font-bold text-accent-fg">{number}</span>)}
        </span>
        {left(slot) && <span className="absolute inset-x-0 bottom-0 h-1 bg-bg/55"><span className="block h-full bg-fg" style={{ width: `${Math.min(100, Math.max(0, slot.remainingPercent!))}%` }} /></span>}
      </span>
      <span className={clsx("min-w-0 text-xs leading-tight", picking ? "flex-1 sm:w-full sm:flex-none sm:text-center" : "w-full text-center")}>
        <span className={clsx("block break-words", slot.isEmpty && "text-subtle", dim)}>{material}</span>
        {note ?? (left(slot) && <span className={clsx("text-muted", dim)}>{left(slot)}</span>)}
        {reason && <span className="mt-0.5 block text-muted sm:hidden">{reason}</span>}
      </span>
    </>
  );
  const look = "flex w-full items-center gap-2 rounded-lg border p-0.5";
  if (!picking) return <div role="img" aria-label={label} className={clsx(look, "flex-col border-transparent")}>{inside}</div>;
  return (
    <>
      {/* One that cannot be used can still be reached, so that its reason is read out. */}
      <button
        type="button" aria-label={label} aria-pressed={isMine} aria-disabled={!allowed} aria-describedby={reason || option?.warning ? reasonId : undefined} title={reason ?? undefined} data-start={isStart || undefined}
        onClick={() => { if (allowed) onPick(option!); }}
        className={clsx(look, "text-left sm:flex-col", isMine ? "border-accent bg-accent/10" : allowed ? "border-subtle hover:border-fg hover:bg-hover" : "cursor-not-allowed border-transparent")}
      >
        {inside}
      </button>
      <span id={reasonId} hidden>{reason ?? option?.warning}</span>
    </>
  );
}
