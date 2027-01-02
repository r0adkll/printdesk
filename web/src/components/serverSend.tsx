// Sending a print from the server (D118): switching it on for a machine, the check before, and how far it is.
// The desktop app's `ServerSend.kt` says the same.
import { useEffect, useState } from "react";
import type { ReactNode } from "react";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import clsx from "clsx";
import { Check, CircleDashed, TriangleAlert, X } from "lucide-react";
import { api } from "@/lib/api";
import type { FilamentTray, JobPrint, LanSending, Machine, PlannedFilament, PrintJob, SendOverLan, TrayOption } from "@/lib/api";
import { keep, reread } from "@/lib/fresh";
import { Button, Notice, Swatch } from "@/components/ui";
import { StandPill } from "@/components/machineCards";
import { grams, partsLine, plateWords } from "@/lib/jobs";
import { useLive } from "@/lib/live";
import { problemWords, standOf, useMachineStatuses } from "@/lib/machines";
import { duration, timeOf } from "@/lib/times";

export function Panel({ title, onClose, children, buttons, wide }: { title: string; onClose: () => void; children: ReactNode; buttons: ReactNode; wide?: boolean }) {
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => { if (e.key === "Escape") { e.preventDefault(); onClose(); } };
    document.addEventListener("keydown", onKey);
    return () => document.removeEventListener("keydown", onKey);
  }, [onClose]);
  return (
    <>
      <div className="fixed inset-0 z-40 bg-black/50" />
      <div role="dialog" aria-modal aria-label={title} className={clsx("fixed inset-x-0 top-6 z-50 mx-auto flex max-h-[calc(100dvh-3rem)] flex-col rounded-2xl border border-border bg-bg shadow-2xl sm:top-12 sm:max-h-[calc(100dvh-6rem)]", wide ? "w-[min(960px,94vw)]" : "w-[min(620px,94vw)]")}>
        <div className="flex items-center gap-3 border-b border-border px-5 py-3.5">
          <h2 className="min-w-0 flex-1 font-display font-semibold">{title}</h2>
          <button type="button" autoFocus onClick={onClose} aria-label="Close" className="rounded-md border border-border p-1 text-muted hover:text-fg"><X className="size-4" /></button>
        </div>
        <div className="flex min-h-0 flex-col gap-4 overflow-y-auto px-5 py-4 text-sm">{children}</div>
        <div className="flex flex-wrap items-center justify-end gap-2 border-t border-border px-5 py-3">{buttons}</div>
      </div>
    </>
  );
}

/** On a machine's card, where that is on. */
export const SendsBadge = () => <span className="rounded border border-border px-1.5 whitespace-nowrap">Sends from server</span>;

const readinessLook = {
  ACCEPTS: { words: "Accepts prints", icon: Check, tone: "text-ok" },
  REFUSES: { words: "Refuses prints", icon: TriangleAlert, tone: "text-warn" },
  UNKNOWN: { words: "Can't tell whether it accepts prints", icon: CircleDashed, tone: "text-muted" },
};

function Readiness({ sending }: { sending: LanSending }) {
  const { words, icon: Icon, tone } = readinessLook[sending.readiness];
  return (
    <>
      <p className={clsx("flex items-center gap-1.5", tone)}><Icon aria-hidden className="size-3.5 shrink-0" />{words}</p>
      <p className="text-muted">{sending.explanation}</p>
    </>
  );
}

/** Whether the server sends prints to a machine, and what the machine says to that. Switching it on explains first what it takes. */
export function SendSwitch({ machine }: { machine: Machine }) {
  const client = useQueryClient();
  const queryKey = ["lan-sending", machine.id];
  // What the machine says of itself can change while someone stands at it with this open. The server answers from what it has heard.
  const sending = useQuery({ queryKey, queryFn: () => api.lanSending(machine.id), refetchInterval: 15_000 }).data;
  const [explaining, setExplaining] = useState(false);
  const [busy, setBusy] = useState(false);
  const [refusal, setRefusal] = useState<string | null>(null);
  if (!sending) return null;
  const change = async (on: boolean) => {
    setExplaining(false);
    setBusy(true);
    setRefusal(null);
    try {
      const saved = await api.switchLanSending(machine.id, on);
      await keep(client, queryKey, saved);
      await reread(client, ["machines"]);
    } catch (e) {
      setRefusal((e as Error).message);
    } finally {
      setBusy(false);
    }
  };
  return (
    <div className="text-sm">
      <div className="flex gap-2.5">
        <input
          id={`send-${machine.id}`} type="checkbox" role="switch" checked={sending.enabled} disabled={busy} aria-label={`Send from the server to ${machine.name}`}
          onChange={(e) => (e.target.checked ? setExplaining(true) : void change(false))} className="mt-0.5 size-4 shrink-0 accent-accent"
        />
        <div className="min-w-0">
          <label htmlFor={`send-${machine.id}`}>Send from the server</label>
          {sending.enabled ? <Readiness sending={sending} />
            : sending.offSinceMachineChanged ? <p className="text-warn">The server switched this off, because the machine's serial number or certificate changed. Switch it on again if this is still the printer you want prints sent to.</p>
            : <p className="text-muted">Off. Prints for it are sent from the desktop app.</p>}
        </div>
      </div>
      {refusal && <div className="mt-2"><Notice tone="danger">{refusal}</Notice></div>}
      {explaining && <SwitchOn machine={machine} sending={sending} onConfirm={() => void change(true)} onClose={() => setExplaining(false)} />}
    </div>
  );
}

const Part = ({ title, children }: { title: string; children: ReactNode }) => (
  <section>
    <h3 className="mb-1 text-xs font-medium tracking-wider text-subtle uppercase">{title}</h3>
    {children}
  </section>
);

/** What it takes and what it costs, from `docs/LAN-SENDING.md`. */
function SwitchOn({ machine, sending, onConfirm, onClose }: { machine: Machine; sending: LanSending; onConfirm: () => void; onClose: () => void }) {
  return (
    <Panel
      title={`Send prints to ${machine.name} from the server?`} onClose={onClose}
      buttons={<><Button variant="ghost" onClick={onClose}>Cancel</Button><Button variant="primary" onClick={onConfirm}>Switch on</Button></>}
    >
      <p>The server then puts a print's file on this printer over your network and starts it, without Bambu Connect. Every print is still started by a person, after a check.</p>
      <Part title="The printer needs Developer Mode">In the printer's own settings, switch on LAN Only Mode and then Developer Mode. Without it the printer refuses prints from Printdesk.</Part>
      <Part title="It also needs a place for the files">A USB drive plugged into a P2S, or the SD card in a P1S. A P2S's built-in storage cannot be reached this way.</Part>
      <Part title="What that turns off for this printer">
        <ul className="list-disc pl-4">
          <li>The Handy app, and watching or controlling the printer from away.</li>
          <li>Bambu's cloud: cloud printing, print history, notifications and updates over the internet.</li>
          <li>Sending through Bambu Connect.</li>
        </ul>
      </Part>
      <p className="text-warn">Anyone on your network who has the printer's access code can then control it.</p>
      <Part title="What the server does">Uploads the file, starts the print, and deletes the file again if the print did not start. Files of prints that began stay on the printer.</Part>
      <Part title="What it never does">Pause or stop a print, change the printer's settings, update it, or use Bambu's cloud. To stop a print, use the printer's own screen.</Part>
      <p className="text-muted">It has worked on one P2S so far, and no P1S has been tried yet. Stand at the printer for the first print.</p>
      <Part title={`${machine.name} now`}><Readiness sending={sending} /></Part>
    </Panel>
  );
}

/** How far the server is with sending a print. */
export function SendingNote({ print }: { print: JobPrint }) {
  const machine = print.machineName ?? "the machine";
  const percent = print.lanSend?.stage === "UPLOADING" ? print.lanSend.percent : null;
  return (
    <div role="status">
      {percent != null && (
        <div role="progressbar" aria-label="Uploaded" aria-valuemin={0} aria-valuemax={100} aria-valuenow={percent} className="mb-1 h-1.5 overflow-hidden rounded-full bg-hover">
          <div className="h-full bg-fg" style={{ width: `${Math.min(100, Math.max(0, percent))}%` }} />
        </div>
      )}
      {!print.lanSend ? "Asking the server to send it" : percent != null ? `Uploading to ${machine} · ${percent}%` : `Starting · waiting for ${machine} to begin`}
    </div>
  );
}

type Picked = Record<number, FilamentTray>;
const same = (option: TrayOption, tray: PlannedFilament["tray"]) => !!tray && option.tray.unit === tray.unit && option.tray.position === tray.position;
const capital = (text: string) => text.charAt(0).toUpperCase() + text.slice(1);
const holds = (option: TrayOption) => (option.isEmpty ? "Empty" : option.material ?? "Not known what it holds");

function TrayLine({ option }: { option: TrayOption }) {
  return (
    <>
      {option.isEmpty ? <span aria-hidden className="size-4 shrink-0 rounded-full border border-dashed border-subtle" /> : <Swatch colour={option.colorHex} />}
      <span className="font-medium whitespace-nowrap">{capital(option.name)}</span>
      <span className="min-w-0 truncate text-muted">{holds(option)}</span>
    </>
  );
}

/** A filament, and the tray it is taken from. The trays are listed when there is one to choose, or someone wants another. */
function Needed({ job, filament, disabled, onPick }: { job: PrintJob; filament: PlannedFilament; disabled: boolean; onPick: (tray: TrayOption["tray"]) => void }) {
  const [changing, setChanging] = useState(false);
  // The sliced file knows a shade only by its number. The job has the name.
  const name = job.slots.find((slot) => slot.hex.toLowerCase() === filament.colorHex.toLowerCase())?.colorName ?? filament.colorHex;
  const chosen = filament.options.find((option) => same(option, filament.tray));
  const open = changing || !chosen;
  return (
    <li aria-label={name} className="flex flex-col gap-2 rounded-lg border border-border px-3 py-2.5">
      <div className="flex flex-wrap items-center gap-x-4 gap-y-2">
        <span className="flex min-w-0 flex-1 basis-48 items-center gap-2"><Swatch colour={filament.colorHex} /><span>{name}</span><span className="truncate text-muted">{filament.materialType} · filament {filament.number}</span></span>
        {chosen && (
          <span className="flex min-w-0 flex-1 basis-48 items-center gap-2">
            <span className="text-muted">from</span><TrayLine option={chosen} />
            <Button className="ml-auto h-7 px-2.5" disabled={disabled} aria-expanded={open} aria-label={`Change the tray for ${name}`} onClick={() => setChanging(!changing)}>Change</Button>
          </span>
        )}
        {!chosen && <span className="text-warn">{filament.options.length === 0 ? "No trays known" : "Choose a tray"}</span>}
      </div>
      {chosen?.warning && <p className="text-warn">{chosen.warning}</p>}
      {open && filament.options.length > 0 && (
        <fieldset disabled={disabled} className="grid gap-1.5 sm:grid-cols-2">
          <legend className="sr-only">Tray for {name}</legend>
          {filament.options.map((option) => (
            <label
              key={option.name}
              className={clsx("flex min-w-0 items-center gap-2 rounded-md border px-2.5 py-1.5 has-focus-visible:outline-2 has-focus-visible:outline-accent", same(option, filament.tray) ? "border-accent/60 bg-accent/10" : "border-border", option.canUse ? "cursor-pointer hover:bg-hover" : "opacity-45")}
            >
              <input type="radio" name={`tray-${filament.number}`} disabled={!option.canUse} checked={same(option, filament.tray)} onChange={() => { setChanging(false); onPick(option.tray); }} className="sr-only" />
              <TrayLine option={option} />
              {option.warning && option.material && <span className="ml-auto text-xs whitespace-nowrap text-warn">another color</span>}
            </label>
          ))}
        </fieldset>
      )}
    </li>
  );
}

/**
 * The check before the server sends a print: what the server would do, with a tray for each filament
 * that can be changed. The server says what speaks against it, and looks at all of it again itself.
 */
export function ServerSendDialog({ job, print, name, asking, refusal, onSend, onClose }: {
  job: PrintJob; print: JobPrint; name: string; asking: boolean; refusal: string | null; onSend: (how: Partial<SendOverLan>) => void; onClose: () => void;
}) {
  const live = useLive() === "live";
  const machine = print.machineName ?? print.printerName;
  const [status] = useMachineStatuses([print.machineId!]);
  const state = status.data?.problem ? null : status.data?.state;
  const [picked, setPicked] = useState<Picked>({});
  const [levelBed, setLevelBed] = useState(true);
  const [timelapse, setTimelapse] = useState(false);
  const [clear, setClear] = useState(false);
  const trays = Object.values(picked);
  // Asked again when what is loaded or what the machine is doing changes, and not for its temperatures.
  const seen = JSON.stringify([status.data?.problem?.kind, state?.activity, state?.amsUnits.map((unit) => unit.trays), state?.externalSpools]);
  const check = useQuery({
    queryKey: ["send-check", print.id, trays, seen, refusal], queryFn: () => api.checkSend(job.id, print.id, { trays }),
    // What was found for other trays stays up meanwhile, and nothing is sent by it.
    placeholderData: (before) => before, gcTime: 0, staleTime: 0, retry: false,
  });
  const plan = check.error ? undefined : check.data;
  const ready = !!plan?.canSend && !check.isPlaceholderData && clear && !asking;
  const option = (label: string, on: boolean, set: (on: boolean) => void) => (
    <label className="flex items-start gap-2.5"><input type="checkbox" checked={on} disabled={asking} onChange={(e) => set(e.target.checked)} className="mt-0.5 size-4 shrink-0 accent-accent" />{label}</label>
  );
  const shownWarnings = plan?.warnings.filter((said) => !plan.filaments.some((filament) => filament.options.find((each) => same(each, filament.tray))?.warning === said)) ?? [];
  return (
    <Panel
      title={`Before you send ${name}`} onClose={onClose}
      buttons={(
        <>
          <Button variant="ghost" onClick={onClose}>Cancel</Button>
          <Button variant="primary" disabled={!ready} onClick={() => onSend({ trays, levelBed, timelapse })}>{asking ? "Sending…" : `Send to ${machine}`}</Button>
        </>
      )}
    >
      <div className="flex flex-wrap items-center gap-x-3 gap-y-2">
        <h3 className="text-base font-medium">{machine}</h3>
        <StandPill stand={standOf(status.data, status.isError)} percent={state?.progressPercent} />
        {status.data && <span className="text-xs text-muted">{live ? "live" : `read at ${timeOf(status.data.readAtEpochMillis)}`}</span>}
        <Button className="ml-auto h-8" disabled={check.isFetching || asking} onClick={() => { void status.refetch(); void check.refetch(); }}>{check.isFetching ? "Checking…" : "Check again"}</Button>
      </div>
      {status.data?.problem && <p className="text-muted">{problemWords[status.data.problem.kind]}</p>}
      <p>{[plateWords(print), `sliced for ${print.printerName}`, print.slice && duration(print.slice.seconds), print.slice && grams(print.slice.grams)].filter(Boolean).join(" · ")}</p>
      {print.parts && <p>{partsLine(print)}</p>}
      {/* Most often the plan says the same by now. */}
      {refusal && refusal !== plan?.problems.join(" ") && <Notice tone="danger">{refusal}</Notice>}
      {check.error && <Notice tone="danger">The server could not check this print: {check.error.message}</Notice>}
      {plan && plan.problems.length > 0 && <Notice tone="warn">{plan.problems.map((problem) => <p key={problem}>{problem}</p>)}</Notice>}
      {check.isPending && <p className="text-muted">Asking the server which trays it would use…</p>}
      {plan && plan.filaments.length > 0 && (
        <ul aria-label="Filaments and their trays" className="flex flex-col gap-2">
          {plan.filaments.map((filament) => (
            <Needed
              key={filament.number} job={job} filament={filament} disabled={asking}
              onPick={(tray) => setPicked({ ...picked, [filament.number]: { filament: filament.number, ...tray } })}
            />
          ))}
        </ul>
      )}
      {shownWarnings.map((warning) => <p key={warning} className="text-warn">{warning}</p>)}
      <div className="flex flex-col gap-2">
        {option("Level the bed first", levelBed, setLevelBed)}
        {option("Record a timelapse", timelapse, setTimelapse)}
      </div>
      <div className="border-t border-border pt-4">{option(`The plate on ${machine} is clear. Printing starts as soon as the file is there.`, clear, setClear)}</div>
    </Panel>
  );
}
