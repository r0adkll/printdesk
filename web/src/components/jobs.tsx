// How a job and its status are drawn, wherever jobs are listed.
import clsx from "clsx";
import { Ban, Check, CircleDashed, CircleDot, CircleX, Printer, Send, TriangleAlert } from "lucide-react";
import { Link } from "react-router";
import type { PrintJob, PrintStatus } from "@/lib/api";
import { Card, Swatch } from "@/components/ui";
import { duration } from "@/lib/times";
import { age, count, grams, jobStatusLabel, orderLine, platesTimes, statusDetail, totals, unique, where } from "@/lib/jobs";

/** Each status has its own word and shape, so that none is told by color alone. */
export const statusLook: Record<PrintStatus, { icon: typeof Check; tone: string }> = {
  ATTENTION: { icon: TriangleAlert, tone: "border-warn/40 bg-warn/10 text-warn" },
  FAILED: { icon: CircleX, tone: "border-danger/40 bg-danger/10 text-danger" },
  READY: { icon: CircleDot, tone: "border-accent/40 bg-accent/10 text-accent" },
  SLICING: { icon: CircleDashed, tone: "border-border bg-bg text-muted" },
  PRINTING: { icon: Printer, tone: "border-fg/30 bg-hover text-fg" },
  SENT: { icon: Send, tone: "border-border bg-bg text-muted" },
  DONE: { icon: Check, tone: "border-ok/40 bg-ok/10 text-ok" },
  CANCELLED: { icon: Ban, tone: "border-border bg-bg text-subtle" },
};

/** A state in a word and an icon, for a job, a print or a machine alike. */
export const pillShape = "inline-flex items-center gap-1.5 whitespace-nowrap rounded-full border px-2.5 py-0.5 text-xs font-medium";
export const pill = (status: PrintStatus) => clsx(pillShape, statusLook[status].tone);

export function StatusPill({ status, label }: { status: PrintStatus; label: string }) {
  const Icon = statusLook[status].icon;
  return <span className={pill(status)}><Icon aria-hidden className="size-3" />{label}</span>;
}

export function Swatches({ job }: { job: PrintJob }) {
  const colors = [...new Map(job.slots.map((slot) => [slot.colorId, slot])).values()];
  return (
    <span className="flex -space-x-1" role="img" aria-label={`Colors: ${colors.map((slot) => slot.colorName).join(", ")}`}>
      {colors.map((slot) => <Swatch key={slot.colorId} colour={slot.hex} />)}
    </span>
  );
}

/**
 * One job of a list. The whole row is pressed, though only its name is the link. It lays itself out
 * by the width it is given: columns when there is room, and stacked on a phone.
 */
function JobRow({ job, compact }: { job: PrintJob; compact?: boolean }) {
  const total = totals(job);
  const machines = unique(job.prints.map(where));
  return (
    <li
      aria-label={job.name}
      className={clsx(
        "relative grid grid-cols-[minmax(0,1fr)_auto] items-center gap-x-4 gap-y-2 px-4 py-3 hover:bg-hover",
        compact
          ? "@3xl:grid-cols-[minmax(0,2fr)_4rem_minmax(0,1fr)_minmax(0,1fr)_minmax(0,1.3fr)_6rem]"
          : "@3xl:grid-cols-[minmax(0,2fr)_4rem_minmax(0,1fr)_minmax(0,1fr)_minmax(0,1.4fr)_5rem_6rem]",
      )}
    >
      <div className="col-span-2 min-w-0 @3xl:col-span-1">
        <Link to={`/jobs/${job.id}`} className="font-medium break-words after:absolute after:inset-0">{job.name}</Link>
        <div className="truncate text-sm text-muted">{orderLine(job)}</div>
      </div>
      <Swatches job={job} />
      <div className="text-right text-sm @3xl:text-left">
        <div>{platesTimes(job)}</div>
        <div className="text-muted">{count(job.prints.length, "print")}</div>
      </div>
      <div className="col-span-2 text-sm text-muted @3xl:col-span-1">{machines.join(", ")}</div>
      <div className="col-span-2 flex min-w-0 flex-col items-start gap-1 @3xl:col-span-1">
        <StatusPill status={job.status} label={jobStatusLabel(job)} />
        <span className="text-xs text-muted">{statusDetail(job)}</span>
      </div>
      {!compact && (
        <div className="font-mono text-xs text-muted @3xl:text-right">
          {total ? <><div>{duration(total.seconds)}</div><div>{grams(total.grams)}</div></> : <span aria-label="Not sliced yet">–</span>}
        </div>
      )}
      <div className={clsx("text-right text-sm text-muted", compact && "col-span-2 @3xl:col-span-1")}>{age(job.createdAtEpochMillis)}</div>
    </li>
  );
}

export function JobList({ jobs, label, compact }: { jobs: PrintJob[]; label: string; compact?: boolean }) {
  return (
    <Card className="@container overflow-hidden">
      <ul aria-label={label} className="divide-y divide-border">
        {jobs.map((job) => <JobRow key={job.id} job={job} compact={compact} />)}
      </ul>
    </Card>
  );
}
