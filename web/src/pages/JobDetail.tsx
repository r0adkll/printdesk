// One job: its plates and their copies, and the little the web may change about it (D109).
import { useEffect, useRef, useState } from "react";
import type { FormEvent, ReactNode } from "react";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { Link, useNavigate, useParams } from "react-router";
import clsx from "clsx";
import { Check, ChevronDown, Download, Pencil, Play, RefreshCw } from "lucide-react";
import { ApiFailure, api, slicerName } from "@/lib/api";
import type { Adjustment, JobPrint, PrintJob, PrintStatus, SendOverLan } from "@/lib/api";
import { Button, Card, DeleteButton, Input, Notice, PageHeader, Swatch } from "@/components/ui";
import { StatusPill, pill, statusLook } from "@/components/jobs";
import { CameraDialog } from "@/components/camera";
import { SendingNote, ServerSendDialog } from "@/components/serverSend";
import { useLive } from "@/lib/live";
import { useMachineStatuses } from "@/lib/machines";
import { duration, jobTiming, momentAlone, printTiming, sentFromServer, useNow } from "@/lib/times";
import { count, grams, isUnfinished, jobKeys, jobStatusLabel, statusWords, statuses, summary, totals, unique, useRefreshInterval, where } from "@/lib/jobs";

export function JobDetail() {
  const { id = "" } = useParams();
  const queryClient = useQueryClient();
  const navigate = useNavigate();
  const [refusal, setRefusal] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const interval = useRefreshInterval();
  const query = useQuery({
    queryKey: jobKeys.detail(id), queryFn: () => api.printJob(id),
    // A send is soon over, so without the live connection it is asked about more often.
    refetchInterval: (now) => (interval && now.state.data?.prints.some((print) => print.lanSend) ? 2_000 : interval),
  });
  // Without it the page is as it was before the server could send.
  const known = useQuery({ queryKey: ["machines"], queryFn: api.machines }).data?.machines ?? [];
  const lan = known.filter((machine) => machine.lanSend).map((machine) => machine.id);
  const [watching, setWatching] = useState<string | null>(null);
  const watched = known.find((machine) => machine.id === watching);
  const [checking, setChecking] = useState<string | null>(null);
  // The print the server is being asked to send, until it has answered, and why it would not.
  const [asking, setAsking] = useState<string | null>(null);
  const [notBegun, setNotBegun] = useState<Record<string, string>>({});
  // Without it nothing is offered that only the server could do; the page works all the same.
  const slicing = useQuery({ queryKey: ["slicing"], queryFn: api.slicing }).data;
  const job = query.data;
  // Only a print that is under way has an end, and only its machine knows it.
  const machines = unique((job?.prints ?? []).flatMap((print) => (print.status === "PRINTING" && print.machineId ? [print.machineId] : [])));
  const statuses = useMachineStatuses(machines);
  const now = useNow();
  const live = useLive() === "live";
  const statusOf = (print: JobPrint) => statuses[machines.indexOf(print.machineId ?? "")]?.data;
  const statusAt = (print: JobPrint) => { const status = statusOf(print); return status?.printCode === print.code ? status : null; };

  const back = <Link to="/jobs" className="mb-2 inline-block text-sm text-muted hover:text-fg">← Jobs</Link>;
  const gone = query.error instanceof ApiFailure && query.error.status === 404;
  if (gone || (!job && query.error)) {
    return <>{back}<Notice tone={gone ? "warn" : "danger"}>{gone ? "This job is not there any more." : query.error!.message}</Notice></>;
  }
  if (!job) return null;

  /** Keeps what the server answered with, and has the lists ask again. */
  const keep = async (saved: PrintJob) => {
    // A reading begun before the change must not be laid over it.
    await queryClient.cancelQueries({ queryKey: jobKeys.detail(id) });
    queryClient.setQueryData(jobKeys.detail(id), saved);
    await queryClient.invalidateQueries({ queryKey: jobKeys.lists });
  };
  const change = async (action: () => Promise<unknown>) => {
    setRefusal(null);
    setBusy(true);
    try {
      await action();
    } catch (e) {
      setRefusal((e as Error).message);
      await queryClient.invalidateQueries({ queryKey: jobKeys.all });
    } finally {
      setBusy(false);
    }
  };
  const markDone = () => change(async () => {
    // One at a time: each answers the whole job, and the last answer has them all.
    for (const print of job.prints.filter(isUnfinished)) await keep(await api.savePrintStatus(id, print.id, "DONE"));
  });
  const serverSlices = (print: JobPrint) => !!slicing?.enabled && slicing.engines.some((has) => has.engine === print.engine);
  const resliceable = job.prints.filter((print) => (print.status === "READY" || print.status === "FAILED") && serverSlices(print));
  const reslice = (prints: JobPrint[], anyWeight = false) => change(async () => {
    for (const print of prints) await keep(await api.reslicePrint(id, print.id, anyWeight));
  });
  // On another machine it is another matter.
  const attempt = (print: JobPrint) => `${print.id} ${print.machineId}`;
  const isSending = (print: JobPrint) => asking === print.id || !!print.lanSend;
  const fromServer = (print: JobPrint) => print.status === "READY" && !!print.slice?.file && !!print.machineId && lan.includes(print.machineId);
  const forget = (print: JobPrint) => setNotBegun(({ [attempt(print)]: _, ...rest }) => rest);
  const send = async (print: JobPrint, how: Partial<SendOverLan>) => {
    if (asking || isSending(print) || print.status !== "READY") return;
    setAsking(print.id);
    forget(print);
    try {
      await keep(await api.sendPrint(id, print.id, how));
      setChecking(null);
    } catch (e) {
      // It can have begun all the same, when only the answer was lost. Then the print says so.
      await queryClient.invalidateQueries({ queryKey: jobKeys.all });
      setNotBegun((others) => ({ ...others, [attempt(print)]: (e as Error).message }));
    } finally {
      setAsking(null);
    }
  };
  const checked = job.prints.find((print) => print.id === checking && fromServer(print) && !print.lanSend);
  const download = (print: JobPrint) => change(async () => {
    const { name, file } = await api.slicedFile(id, print.id);
    const link = Object.assign(document.createElement("a"), { href: URL.createObjectURL(file), download: name });
    link.click();
    URL.revokeObjectURL(link.href);
  });
  const remove = () => change(async () => {
    await api.deletePrintJob(id);
    queryClient.removeQueries({ queryKey: jobKeys.detail(id) });
    await queryClient.invalidateQueries({ queryKey: jobKeys.lists });
    navigate("/jobs");
  });

  const timing = jobTiming(job, now, statusAt);
  const plates = unique(job.prints.map((print) => print.plateId)).map((plateId) => job.prints.filter((print) => print.plateId === plateId));

  return (
    <>
      {back}
      <PageHeader title={job.name} />
      <div className="-mt-3 mb-5 flex flex-wrap items-center gap-x-3 gap-y-2">
        <StatusPill status={job.status} label={jobStatusLabel(job)} />
        <div className="text-sm">
          <div className="text-muted">{summary(job)}</div>
          {timing && <div>{timing}</div>}
        </div>
        <div className="ml-auto flex flex-wrap items-center justify-end gap-2">
          {resliceable.length > 0 && <Button disabled={busy} onClick={() => void reslice(resliceable)}><RefreshCw className="size-4" /> Re-slice</Button>}
          {job.prints.some(isUnfinished) && <MarkDone left={job.prints.filter(isUnfinished).length} busy={busy} onConfirm={() => void markDone()} />}
          <DeleteButton what="job" consequence="This cannot be undone." onDelete={() => void remove()} />
        </div>
      </div>
      {refusal && <div className="mb-4"><Notice tone="danger">{refusal}</Notice></div>}
      {query.error && <div className="mb-4"><Notice tone="warn">Not up to date: {query.error.message}</Notice></div>}

      <div className="grid items-start gap-5 xl:grid-cols-[minmax(0,1fr)_20rem]">
        <div className="flex min-w-0 flex-col gap-4">
          {plates.map((prints) => (
            <PlateCard
              key={prints[0].plateId} job={job} prints={prints} busy={busy} serverSlices={serverSlices} timingOf={(print) => printTiming(print, statusAt(print), now, live)}
              onReslice={(print, anyWeight) => void reslice([print], anyWeight)} onDownload={(print) => void download(print)}
              isSending={isSending} whyNotSent={(print) => notBegun[attempt(print)] ?? print.message} onSend={(print) => (fromServer(print) && !asking ? () => { forget(print); setChecking(print.id); } : null)}
              onWatch={(print) => (print.status === "PRINTING" && known.some((machine) => machine.id === print.machineId && machine.camera) ? () => setWatching(print.machineId ?? null) : null)}
              onStatus={(print, status) => void change(async () => keep(await api.savePrintStatus(id, print.id, status)))}
            />
          ))}
          <p className="text-sm text-muted">{job.prints.some((print) => print.machineId && lan.includes(print.machineId)) ? "Jobs are created in the desktop app. Send from server has the server put the file on the machine and start it, after a check. Prints for other machines are sent from the desktop app." : "Jobs are created and sent from the desktop app."} Sliced files are kept for 30 days after the whole job is over.</p>
        </div>
        <Card className="flex flex-col gap-4 p-4">
          <Details job={job} onSaved={keep} />
          <Options job={job} />
          <Totals job={job} />
          <Link to={`/projects/${job.projectId}`} className="inline-flex h-9 items-center justify-center rounded-lg border border-border bg-raised text-sm font-medium hover:bg-hover">Open project</Link>
        </Card>
      </div>
      {watched && <CameraDialog machine={watched} onClose={() => setWatching(null)} />}
      {checked && (
        <ServerSendDialog
          key={checked.id} job={job} print={checked} name={job.quantity === 1 ? checked.plateName : `${checked.plateName} ${checked.copy} of ${job.quantity}`}
          asking={asking === checked.id} refusal={notBegun[attempt(checked)] ?? null} onSend={(how) => void send(checked, how)} onClose={() => setChecking(null)}
        />
      )}
    </>
  );
}

/** Takes two presses, like deleting. */
function MarkDone({ left, busy, onConfirm }: { left: number; busy: boolean; onConfirm: () => void }) {
  const [armed, setArmed] = useState(false);
  if (!armed) return <Button disabled={busy} onClick={() => setArmed(true)}><Check className="size-4" /> Mark done</Button>;
  return (
    <span className="inline-flex flex-wrap items-center gap-2">
      <Button variant="primary" autoFocus onClick={() => { setArmed(false); onConfirm(); }} onBlur={() => setArmed(false)}>Really mark done?</Button>
      <span className="text-xs text-muted">Sets {count(left, "unfinished print")} to Done.</span>
    </span>
  );
}

function PlateCard({ job, prints, busy, serverSlices, timingOf, isSending, whyNotSent, onSend, onWatch, onStatus, onReslice, onDownload }: {
  job: PrintJob; prints: JobPrint[]; busy: boolean; serverSlices: (print: JobPrint) => boolean; timingOf: (print: JobPrint) => string | null;
  isSending: (print: JobPrint) => boolean; whyNotSent: (print: JobPrint) => string | null;
  /** Opens the check before the server sends it, or null where the server cannot. */
  onSend: (print: JobPrint) => (() => void) | null;
  /** Opens its machine's camera, or null where there is none to look through. */
  onWatch: (print: JobPrint) => (() => void) | null;
  onStatus: (print: JobPrint, status: PrintStatus) => void; onReslice: (print: JobPrint, anyWeight: boolean) => void; onDownload: (print: JobPrint) => void;
}) {
  const name = prints[0].plateName;
  return (
    <Card className="@container">
      <div className="flex flex-wrap items-baseline gap-x-3 border-b border-border px-4 py-3">
        <h2 className="font-display text-base font-semibold">{name}</h2>
        <span className="text-sm text-muted">{count(prints.length, "copy", "copies")} · sliced for {unique(prints.map((print) => print.printerName)).join(", ")} with {unique(prints.map((print) => slicerName(print.engine))).join(" and ")}</span>
      </div>
      <ul aria-label={`Copies of ${name}`} className="divide-y divide-border">
        {prints.map((print) => {
          const copy = `${name} ${print.copy} of ${job.quantity}`;
          // A print that is over is sliced again only when its file is gone: that makes it one to print once more.
          const again = serverSlices(print) && (print.status === "FAILED" || (!isUnfinished(print) && !!print.slice && !print.slice.file));
          const sending = isSending(print);
          const why = print.status === "READY" ? whyNotSent(print) : null;
          const send = onSend(print);
          const watch = onWatch(print);
          return (
          <li key={print.id} aria-label={`${name} ${print.copy} of ${job.quantity}`} className="grid grid-cols-2 items-center gap-x-4 gap-y-2 px-4 py-3 text-sm @2xl:grid-cols-[3.5rem_minmax(0,1fr)_10rem_minmax(0,1.4fr)_minmax(0,1.2fr)]">
            <span className="font-medium">{print.copy} of {job.quantity}</span>
            <span className="text-right @2xl:text-left">{where(print)}</span>
            <StatusMenu print={print} label={`Status of ${name} ${print.copy} of ${job.quantity}`} busy={busy} sending={sending} onPick={(status) => onStatus(print, status)} />
            <div className="col-span-2 min-w-0 text-muted @2xl:col-span-1">
              {sending ? <SendingNote print={print} /> : <Progress print={print} timing={timingOf(print)} message={why ?? print.message} />}
              {send && !sending && <Button variant="primary" className="mt-2" disabled={busy} aria-label={`${why ? "Try again: send" : "Send"} ${copy} from the server`} onClick={send}>{why ? "Try again" : "Send from server"}</Button>}
              {watch && <Button className="mt-2 h-7 px-2.5" aria-label={`Watch ${copy} being printed`} onClick={watch}><Play aria-hidden className="size-3.5" /> Watch</Button>}
              {again && (
                <Button className="mt-2 h-7 px-2.5" disabled={busy} aria-label={print.tooLight ? `Accept the lower weight of ${copy}` : `Slice ${copy} again`} onClick={() => onReslice(print, print.tooLight)}>
                  {print.tooLight ? "Accept weight" : "Slice again"}
                </Button>
              )}
            </div>
            <div className="col-span-2 font-mono text-xs text-muted @2xl:col-span-1 @2xl:text-right">
              <div>{print.code}</div>
              {print.slice && (
                <>
                  <div>{duration(print.slice.seconds)} · {grams(print.slice.grams)}</div>
                  <div className="font-sans">sliced on {print.slice.slicedOn}</div>
                  {print.slice.file
                    ? <button type="button" disabled={busy} aria-label={`Download the sliced file of ${copy}`} onClick={() => onDownload(print)} className="inline-flex items-center gap-1 font-sans text-accent hover:underline disabled:opacity-50"><Download aria-hidden className="size-3" /> Download, {size(print.slice.file.sizeBytes)}</button>
                    : <div className="font-sans">{print.sliceOn === "SERVER" ? "its file was deleted" : "no file on the server"}</div>}
                </>
              )}
            </div>
          </li>
          );
        })}
      </ul>
    </Card>
  );
}

const size = (bytes: number) => (bytes < 100_000 ? `${Math.max(1, Math.round(bytes / 1000))} kB` : `${(bytes / 1_000_000).toFixed(1)} MB`);

/** What is known about how far a print is: its progress, what went wrong, and when it ends or ended or how long it takes. */
function Progress({ print, timing, message }: { print: JobPrint; timing: string | null; message: string | null }) {
  const sent = print.status === "SENT" ? null : sentFromServer(print, Date.now());
  return (
    <>
      {print.status === "PRINTING" && print.progress != null && (
        <progress aria-label="Printed" max={100} value={print.progress} className="mb-1 block h-1.5 w-full appearance-none overflow-hidden rounded-full bg-hover [&::-moz-progress-bar]:bg-fg [&::-webkit-progress-bar]:bg-hover [&::-webkit-progress-value]:bg-fg" />
      )}
      {print.status === "SLICING" && <div>{print.sliceOn === "SERVER" ? "Slicing on the server" : "Waiting for a computer with the desktop app to slice it"}</div>}
      {message && <div className={clsx(print.status === "FAILED" && "text-danger", (print.status === "ATTENTION" || print.status === "READY") && "text-warn")}>{message}</div>}
      {timing && <div>{timing}</div>}
      {sent && <div className="text-xs">{sent}</div>}
      {print.statusSource === "MANUAL" && <div className="text-xs text-subtle">set by hand</div>}
    </>
  );
}

/** The status pill of a print, which opens the statuses it can be given by hand. */
function StatusMenu({ print, label, busy, sending, onPick }: { print: JobPrint; label: string; busy: boolean; sending: boolean; onPick: (status: PrintStatus) => void }) {
  const [open, setOpen] = useState(false);
  const root = useRef<HTMLDivElement>(null);
  const button = useRef<HTMLButtonElement>(null);
  const look = sending ? "SENT" : print.status;
  const Icon = statusLook[look].icon;
  const words = sending ? "Sending" : print.status === "PRINTING" && print.progress != null ? `Printing ${print.progress}%` : statusWords[print.status];
  useEffect(() => {
    if (!open) return;
    const outside = (e: PointerEvent) => !root.current?.contains(e.target as Node) && setOpen(false);
    document.addEventListener("pointerdown", outside);
    return () => document.removeEventListener("pointerdown", outside);
  }, [open]);
  const close = () => { setOpen(false); button.current?.focus(); };
  return (
    <div
      ref={root} className="relative justify-self-start"
      onKeyDown={(e) => e.key === "Escape" && open && close()}
      onBlur={(e) => e.relatedTarget && !e.currentTarget.contains(e.relatedTarget) && setOpen(false)}
    >
      <button ref={button} type="button" disabled={busy} aria-expanded={open} aria-label={`${label}: ${words}. Change`} onClick={() => setOpen(!open)} className={clsx(pill(look), "py-1 disabled:opacity-50")}>
        <Icon aria-hidden className="size-3" />{words}<ChevronDown aria-hidden className="size-3" />
      </button>
      {open && (
        <div role="group" aria-label={`${label}, set by hand`} className="absolute left-0 z-10 mt-1 flex w-44 flex-col rounded-lg border border-border bg-raised p-1 shadow-lg shadow-black/50">
          {statuses.map((status) => (
            <button key={status} type="button" aria-pressed={status === print.status} onClick={() => { close(); if (status !== print.status) onPick(status); }} className="flex items-center justify-between rounded-md px-2.5 py-1.5 text-left text-sm hover:bg-hover">
              {statusWords[status]}
              {status === print.status && <Check aria-hidden className="size-3.5" />}
            </button>
          ))}
        </div>
      )}
    </div>
  );
}

const Fact = ({ term, children }: { term: string; children: ReactNode }) => (
  <div>
    <dt className="text-xs text-muted">{term}</dt>
    <dd className="break-words whitespace-pre-wrap">{children}</dd>
  </div>
);

function Details({ job, onSaved }: { job: PrintJob; onSaved: (job: PrintJob) => Promise<unknown> }) {
  const [form, setForm] = useState<{ name: string; orderRef: string; note: string } | null>(null);
  const [refusal, setRefusal] = useState<string | null>(null);
  const [saving, setSaving] = useState(false);
  const close = () => { setForm(null); setRefusal(null); };
  const save = async (e: FormEvent) => {
    e.preventDefault();
    setSaving(true);
    setRefusal(null);
    try {
      await onSaved(await api.savePrintJob(job.id, form!));
      close();
    } catch (failure) {
      setRefusal((failure as Error).message);
    } finally {
      setSaving(false);
    }
  };
  return (
    <section aria-label="Details" className="flex flex-col gap-3">
      <div className="flex items-center justify-between">
        <h2 className="text-xs font-medium tracking-wider text-subtle uppercase">Details</h2>
        {!form && <Button variant="ghost" className="h-7 px-2" aria-label="Edit details" onClick={() => setForm({ name: job.name, orderRef: job.orderRef ?? "", note: job.note ?? "" })}><Pencil className="size-3.5" /> Edit</Button>}
      </div>
      {form ? (
        <form className="flex flex-col gap-3" onSubmit={(e) => void save(e)} onKeyDown={(e) => e.key === "Escape" && close()}>
          <label className="flex flex-col gap-1 text-xs text-muted">Name
            <Input value={form.name} onChange={(e) => setForm({ ...form, name: e.target.value })} autoFocus />
          </label>
          <label className="flex flex-col gap-1 text-xs text-muted">Order reference
            <Input value={form.orderRef} onChange={(e) => setForm({ ...form, orderRef: e.target.value })} />
          </label>
          <label className="flex flex-col gap-1 text-xs text-muted">Note
            <textarea value={form.note} onChange={(e) => setForm({ ...form, note: e.target.value })} rows={4} className="w-full rounded-lg border border-border bg-bg px-3 py-2 text-sm text-fg" />
          </label>
          {refusal && <span role="alert" className="text-sm text-danger">{refusal}</span>}
          <div className="flex gap-2">
            <Button variant="primary" type="submit" disabled={saving}>Save</Button>
            <Button variant="ghost" type="button" onClick={close}>Cancel</Button>
          </div>
        </form>
      ) : (
        <dl className="flex flex-col gap-3">
          <Fact term="Order reference">{job.orderRef ?? "None"}</Fact>
          <Fact term="Note">{job.note ?? "None"}</Fact>
          <Fact term="Job code"><span className="font-mono">{job.code}</span></Fact>
          <Fact term="Quantity">{job.quantity} of each plate</Fact>
          <Fact term="Created">{momentAlone(job.createdAtEpochMillis)}</Fact>
        </dl>
      )}
    </section>
  );
}

const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/**
 * What became of an adjustment, one line for each way it went: what was done to a plate that has been
 * sliced, and otherwise what the job has it set to. As `PrintJob.became` in the shared model, which
 * the desktop app uses.
 */
function became(job: PrintJob, adjustment: Adjustment): string[] {
  const own = job.adjustments[adjustment.id];
  const on = (own ?? adjustment.default) === "ON";
  const doneTo = (print: JobPrint) => print.slice?.adjustments?.find((each) => each.id === adjustment.id);
  const fate = (print: JobPrint) => {
    // A copy that is still to be sliced goes the way of those that have been.
    const done = doneTo(print) ?? job.prints.filter((each) => each.plateId === print.plateId && each.printerId === print.printerId).map(doneTo).find(Boolean);
    if (done) return done.outcome === "APPLIED" ? "Applied" : done.outcome === "OFF" ? "Off" : done.reason ?? "Not applicable";
    if (!on) return own ? "Off" : "Off by default";
    return `On${own ? "" : " by default"}, for ${adjustment.appliesTo}${adjustment.engines.includes(print.engine) ? "" : ", unless the printer's preset already has it"}`;
  };
  const fates = [...new Set(job.prints.map(fate))];
  if (fates.length < 2) return fates;
  const isSplit = (plate: string) => new Set(job.prints.filter((print) => print.plateName === plate).map(fate)).size > 1;
  return fates.map((each) => {
    const plates = job.prints.filter((print) => fate(print) === each).map((print) => (isSplit(print.plateName) ? `${print.plateName} on ${print.printerName}` : print.plateName));
    return `${[...new Set(plates)].join(", ")}: ${each}`;
  });
}

function Options({ job }: { job: PrintJob }) {
  const adjustments = useQuery({ queryKey: ["adjustments"], queryFn: api.adjustments }).data ?? [];
  // A color choice holds a color's id: those are shown as the colors the job kept, below.
  const chosen = Object.entries(job.choices).filter(([, value]) => !UUID.test(value));
  return (
    <section aria-label="Options and colors" className="flex flex-col gap-2 border-t border-border pt-4">
      <h2 className="text-xs font-medium tracking-wider text-subtle uppercase">Options</h2>
      <p>{[job.colorwayName, `Version ${job.versionNumber}`].filter(Boolean).join(" · ")}</p>
      {chosen.map(([option, value]) => <p key={option} className="text-sm"><span className="text-muted">{option}:</span> {value}</p>)}
      <ul className="flex flex-col gap-1.5">
        {job.slots.map((slot) => (
          <li key={slot.slot} className="flex items-center gap-2 text-sm">
            <Swatch colour={slot.hex} />
            <span className="min-w-0">{[slot.materialName, slot.colorName].filter(Boolean).join(" ")}</span>
            <span className="ml-auto text-muted">{slot.slot}</span>
          </li>
        ))}
      </ul>
      {adjustments.length > 0 && (
        <dl aria-label="Slicing adjustments" className="mt-1 flex flex-col gap-3 text-sm">
          {adjustments.map((each) => <Fact key={each.id} term={each.label}>{became(job, each).map((line) => <span key={line} className="block" title={each.explanation}>{line}</span>)}</Fact>)}
        </dl>
      )}
    </section>
  );
}

function Totals({ job }: { job: PrintJob }) {
  const total = totals(job);
  return (
    <p className="flex justify-between border-t border-border pt-4">
      <span className="text-muted">In all</span>
      <span className="font-mono text-sm">{total ? `${duration(total.seconds)} · ${grams(total.grams)}` : "not all sliced"}</span>
    </p>
  );
}
