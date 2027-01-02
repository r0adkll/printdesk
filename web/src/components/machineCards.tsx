// The machines as they are now (D117): one card each. Addresses, serials and codes are under Setup.
import type { ReactNode } from "react";
import { useQuery } from "@tanstack/react-query";
import type { UseQueryResult } from "@tanstack/react-query";
import clsx from "clsx";
import { Check, CircleDashed, CircleDot, LoaderCircle, Pause, Printer as PrinterIcon, RefreshCw, Settings2, TriangleAlert, Unplug } from "lucide-react";
import { Link } from "react-router";
import { api } from "@/lib/api";
import type { Machine, MachineStatus, Printer, PrinterState, Tray } from "@/lib/api";
import { Button, Card, Notice, Swatch } from "@/components/ui";
import { CameraStill } from "@/components/camera";
import { SendsBadge } from "@/components/serverSend";
import { StatusPill, pillShape } from "@/components/jobs";
import { age, jobKeys, statusWords, useActiveJobs, useRefreshInterval } from "@/lib/jobs";
import { useLive } from "@/lib/live";
import { errorWords, heatWords, isBusy, problemWords, standOf, workOf } from "@/lib/machines";
import type { Stand, Work } from "@/lib/machines";
import { endWords, moment, timeOf, useNow } from "@/lib/times";

/** Each has its own word and shape, in the colors a job's status has. */
const standLook: Record<Stand, { words: string; icon: typeof Check; tone: string }> = {
  idle: { words: "Idle", icon: CircleDot, tone: "border-ok/40 bg-ok/10 text-ok" },
  preparing: { words: "Preparing", icon: LoaderCircle, tone: "border-fg/30 bg-hover text-fg" },
  printing: { words: "Printing", icon: PrinterIcon, tone: "border-fg/30 bg-hover text-fg" },
  paused: { words: "Paused", icon: Pause, tone: "border-warn/40 bg-warn/10 text-warn" },
  finished: { words: "Finished", icon: Check, tone: "border-accent/40 bg-accent/10 text-accent" },
  attention: { words: "Needs attention", icon: TriangleAlert, tone: "border-warn/40 bg-warn/10 text-warn" },
  offline: { words: "Offline", icon: Unplug, tone: "border-border bg-bg text-muted" },
  setup: { words: "Needs setup", icon: Settings2, tone: "border-warn/40 bg-warn/10 text-warn" },
  reading: { words: "Reading…", icon: CircleDashed, tone: "border-border bg-bg text-muted" },
  unknown: { words: "Not known", icon: CircleDashed, tone: "border-border bg-bg text-muted" },
};

export function StandPill({ stand, percent }: { stand: Stand; percent?: number | null }) {
  const { words, icon: Icon, tone } = standLook[stand];
  return <span className={clsx(pillShape, tone)}><Icon aria-hidden className="size-3" />{words}{(stand === "printing" || stand === "paused") && percent != null && ` ${percent}%`}</span>;
}

/** How many machines stand at each thing, those that want someone last. */
function inShort(stands: Stand[]) {
  const of = (...which: Stand[]) => stands.filter((stand) => which.includes(stand)).length;
  const wanting = of("paused", "attention", "setup");
  return [
    ...([[of("printing", "preparing"), "printing"], [of("idle"), "idle"], [of("finished"), "finished"], [of("offline"), "offline"]] as const).filter(([count]) => count > 0).map(([count, words]) => `${count} ${words}`),
    ...(wanting ? [wanting === 1 ? "1 needs you" : `${wanting} need you`] : []),
  ].join(" · ");
}

const Section = ({ title, children }: { title: string; children: ReactNode }) => (
  <section aria-label={title} className="flex flex-col gap-2 border-t border-border px-4 py-3">
    <h4 className="text-xs font-medium tracking-wider text-subtle uppercase">{title}</h4>
    {children}
  </section>
);

function Trays({ name, shown, trays }: { name: string; shown: boolean; trays: Tray[] }) {
  return (
    <div>
      {shown && <div aria-hidden className="mb-1 text-xs text-subtle">{name}</div>}
      <ul aria-label={name} className="grid grid-cols-4 gap-x-1 gap-y-2">
        {trays.map((tray) => {
          const material = tray.subBrand || tray.materialType || "Unknown";
          return (
            <li key={tray.position} className="flex min-w-0 flex-col items-center gap-1 text-center" title={!tray.isEmpty && tray.colorHex ? `${material}, ${tray.colorHex}` : undefined}>
              {tray.isEmpty ? <span aria-hidden className="size-5 rounded-full border border-dashed border-subtle" /> : <Swatch colour={tray.colorHex} className="size-5" />}
              <span className={clsx("w-full text-xs leading-tight", tray.isEmpty && "text-subtle")}>{tray.isEmpty ? "Empty" : material}</span>
            </li>
          );
        })}
      </ul>
    </div>
  );
}

function Loaded({ state }: { state: PrinterState }) {
  // An external spool beside an AMS is most often none at all.
  const outside = state.externalSpools.filter((tray) => !tray.isEmpty && (state.amsUnits.length === 0 || tray.materialType));
  return (
    <Section title="Loaded">
      {state.amsUnits.map((unit) => (
        <Trays key={unit.id} name={unit.id >= 128 ? `AMS HT ${unit.id - 127}` : `AMS ${unit.id + 1}`} shown={state.amsUnits.length > 1 || unit.trays.length === 1} trays={unit.trays} />
      ))}
      {outside.length > 0 && <Trays name="External spool" shown trays={outside} />}
      {state.amsUnits.length === 0 && outside.length === 0 && <p className="text-sm text-muted">No spools reported.</p>}
      {heatWords(state) && <p className="text-xs text-muted">{heatWords(state)}</p>}
    </Section>
  );
}

const JobLink = ({ work, className }: { work: Work; className?: string }) => (
  <Link to={`/jobs/${work.jobId}`} className={clsx("min-w-0 truncate font-medium hover:underline", className)}>{work.jobName}</Link>
);

/** What is being printed, how far it is and when it ends. */
export function Running({ status, state, work, known, now, live }: { status: MachineStatus; state: PrinterState; work?: Work; known: boolean; now: number; live: boolean }) {
  return (
    <div className="flex flex-col gap-1">
      {work ? (
        <>
          <JobLink work={work} className="text-base" />
          <p className="text-sm text-muted">{work.projectName} · {work.printName}</p>
          <p className="font-mono text-xs text-muted">{work.print.code}</p>
        </>
      ) : (
        <>
          <p className="text-base font-medium break-words">{state.jobName || state.fileName || "A file without a name"}</p>
          <p className="text-sm text-muted">{!status.printCode ? "Not from Printdesk: there is no print code in its name." : known ? "Its job is no longer in Printdesk." : "Looking for its job…"}</p>
        </>
      )}
      {state.progressPercent != null && (
        <div role="progressbar" aria-label="Printed" aria-valuemin={0} aria-valuemax={100} aria-valuenow={state.progressPercent} className="my-1 h-1.5 overflow-hidden rounded-full bg-hover">
          <div className={clsx("h-full", state.activity === "PAUSED" ? "bg-warn" : "bg-fg")} style={{ width: `${Math.min(100, Math.max(0, state.progressPercent))}%` }} />
        </div>
      )}
      <p className="text-sm">{endWords(status, now, live, work?.print.slice?.seconds) ?? "The printer doesn't say when it ends"}</p>
      {state.layer != null && !!state.totalLayers && <p className="text-xs text-muted">Layer {state.layer} of {state.totalLayers}</p>}
    </div>
  );
}

const resting = (stand: Stand, state: PrinterState) =>
  stand === "finished" ? "Its last print is finished. Clear the plate before the next one, if nobody has yet."
  : stand === "attention" ? "Nothing printing. Look at the printer before the next print."
  : stand === "unknown" ? (state.activityName ? `It says it is at “${state.activityName}”, which Printdesk does not know.` : "It doesn't say what it is doing.")
  : "Nothing printing.";

const SHOWN = 3;

function PrintLine({ work, children }: { work: Work; children: ReactNode }) {
  return (
    <li className="flex items-center justify-between gap-3">
      <div className="flex min-w-0 flex-col">
        <JobLink work={work} className="text-sm" />
        <span className="truncate text-xs text-muted">{work.printName}</span>
      </div>
      {children}
    </li>
  );
}

function MachineCard({ machine, kind, query, work, known, now, live, onSetup }: {
  machine: Machine; kind: string; query: UseQueryResult<MachineStatus>; work: ReturnType<typeof workOf>; known: boolean; now: number; live: boolean; onSetup: () => void;
}) {
  const status = query.data;
  const state = status?.problem ? null : status?.state;
  const stand = standOf(status, query.isError);
  const error = state && errorWords(state);
  return (
    <li aria-label={machine.name}>
      <Card className="flex h-full flex-col">
        <div className="flex items-center justify-between gap-3 px-4 py-3">
          <div className="min-w-0">
            <h3 className="truncate font-medium">{machine.name}</h3>
            <p className="flex flex-wrap items-center gap-x-2 gap-y-1 text-xs text-muted"><span className="truncate">{kind}</span>{machine.lanSend && <SendsBadge />}</p>
          </div>
          <StandPill stand={stand} percent={state?.progressPercent} />
        </div>
        {machine.camera && <CameraStill machine={machine} />}
        <div className="flex flex-col gap-2 border-t border-border px-4 py-3">
          {status && state ? (
            <>
              {isBusy(state) ? <Running status={status} state={state} work={work.running} known={known} now={now} live={live} /> : <p className="text-sm text-muted">{resting(stand, state)}</p>}
              {error ? <Notice tone="warn">{error}</Notice> : stand === "attention" && <Notice tone="warn">Its last print failed or was stopped.</Notice>}
            </>
          ) : (
            <>
              <p className="text-sm text-muted">{status?.problem ? problemWords[status.problem.kind] : query.isError ? "The server could not be asked how it is." : "Asking how it is…"}</p>
              {status?.problem && status.lastHeardAtEpochMillis != null && <p className="text-xs text-muted">Last heard from {moment(status.lastHeardAtEpochMillis, now)}</p>}
              {stand !== "reading" && (
                <div className="flex flex-wrap gap-2">
                  {stand !== "setup" && <Button disabled={query.isFetching} onClick={() => void query.refetch()} aria-label={`Try ${machine.name} again`}><RefreshCw aria-hidden className={clsx("size-4", query.isFetching && "animate-spin")} /> Try again</Button>}
                  <Button onClick={onSetup} aria-label={`Open setup for ${machine.name}`}>Open setup</Button>
                </div>
              )}
            </>
          )}
        </div>
        {state && <Loaded state={state} />}
        <div className="mt-auto">
          {known && (
            <Section title="Up next">
              {work.next.length === 0 && <p className="text-sm text-muted">No prints waiting for it.</p>}
              {work.next.length > 0 && <ul className="flex flex-col gap-2">{work.next.slice(0, SHOWN).map((each) => <PrintLine key={each.print.id} work={each}><StatusPill status={each.print.status} label={each.print.lanSend ? "Sending" : statusWords[each.print.status]} /></PrintLine>)}</ul>}
              {work.next.length > SHOWN && <p className="text-xs text-muted">and {work.next.length - SHOWN} more</p>}
            </Section>
          )}
          {work.ended.length > 0 && (
            <Section title="Last prints">
              <ul className="flex flex-col gap-2">
                {work.ended.map((each) => {
                  const done = each.print.status === "DONE";
                  const Icon = done ? Check : TriangleAlert;
                  return (
                    <PrintLine key={each.print.id} work={each}>
                      <span className="flex items-center gap-1.5 text-xs whitespace-nowrap text-muted"><Icon aria-hidden className={clsx("size-3.5", done ? "text-ok" : "text-warn")} />{!done && "Stopped "}{each.print.finishedAtEpochMillis != null && age(each.print.finishedAtEpochMillis)}</span>
                    </PrintLine>
                  );
                })}
              </ul>
            </Section>
          )}
        </div>
      </Card>
    </li>
  );
}

export function MachineCards({ machines, printers, statuses, onSetup }: { machines: Machine[]; printers: Printer[]; statuses: UseQueryResult<MachineStatus>[]; onSetup: () => void }) {
  const live = useLive();
  const now = useNow();
  const active = useActiveJobs();
  const ended = useQuery({ queryKey: jobKeys.ended, queryFn: () => api.endedPrints(), refetchInterval: useRefreshInterval() });
  const readAt = Math.min(...statuses.flatMap((each) => (each.data ? [each.data.readAtEpochMillis] : [])));
  return (
    <>
      <div className="mb-3 flex flex-wrap items-baseline justify-between gap-x-4 gap-y-1 text-sm">
        <p className="text-muted">{inShort(statuses.map((each) => standOf(each.data, each.isError)))}</p>
        <p className="text-xs text-muted">{live === "live" ? "Live" : Number.isFinite(readAt) ? `Not live, read at ${timeOf(readAt)}` : "Not live"}</p>
      </div>
      <ul aria-label="Machines" className="grid grid-cols-[repeat(auto-fill,minmax(min(100%,18rem),1fr))] gap-3">
        {machines.map((machine, at) => (
          <MachineCard
            key={machine.id} machine={machine} kind={printers.find((printer) => printer.id === machine.printerId)?.name ?? ""} query={statuses[at]}
            work={workOf(machine.id, statuses[at].data, active.data ?? [], ended.data ?? [])} known={active.data !== undefined} now={now} live={live === "live"} onSetup={onSetup}
          />
        ))}
      </ul>
    </>
  );
}
