// The physical printers on the network (D96). Kept apart from the Printers page: a printer is what a
// job is sliced for, a machine is one box on a shelf that is one of those.
import { useEffect, useState } from "react";
import type { FormEvent, ReactNode } from "react";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import type { UseQueryResult } from "@tanstack/react-query";
import { Link, useSearchParams } from "react-router";
import clsx from "clsx";
import { Check, Minus, Pencil, Plus, RefreshCw, TriangleAlert, X } from "lucide-react";
import { ApiFailure, api } from "@/lib/api";
import type { Machine, MachineStatus, MachineTest, Printer, PrinterState, Tray } from "@/lib/api";
import { Button, Card, DeleteButton, Input, Notice, PageHeader, SectionTitle, Select, Swatch } from "@/components/ui";
import { CameraSwitch } from "@/components/camera";
import { MachineCards } from "@/components/machineCards";
import { SendSwitch } from "@/components/serverSend";
import { useMachineStatuses } from "@/lib/machines";
import { duration, timeOf } from "@/lib/times";

/** The middle of a long serial says least; the ends are what tell machines apart. */
const shortSerial = (serial: string) => (serial.length > 11 ? `${serial.slice(0, 5)}…${serial.slice(-4)}` : serial);

function activity(state: PrinterState) {
  const words = { IDLE: "Idle", PREPARING: "Preparing", PRINTING: "Printing", PAUSED: "Paused", FINISHED: "Finished", FAILED: "Failed", OTHER: state.activityName ?? "Busy" };
  const parts = [state.activity ? words[state.activity] : "State not reported"];
  // Progress left over from the last print says nothing about an idle printer.
  if (state.activity === "PREPARING" || state.activity === "PRINTING" || state.activity === "PAUSED") {
    if (state.progressPercent != null) parts.push(`${state.progressPercent}%`);
    if (state.remainingMinutes != null) parts.push(`${duration(state.remainingMinutes * 60)} left`);
    if (state.layer != null && state.totalLayers) parts.push(`layer ${state.layer} of ${state.totalLayers}`);
  }
  return parts.join(" · ");
}

/** AMS HT units number from 128. */
const unitName = (id: number) => (id >= 128 ? `AMS HT ${id - 127}` : `AMS ${id + 1}`);

function Spool({ tray }: { tray: Tray }) {
  const material = tray.subBrand || tray.materialType || "Unknown";
  return (
    <li className="flex w-20 flex-col items-center gap-1 text-center" title={!tray.isEmpty && tray.colorHex ? `${material}, ${tray.colorHex}` : undefined}>
      {tray.isEmpty
        ? <span aria-hidden className="size-6 rounded-full border border-dashed border-subtle" />
        : <Swatch colour={tray.colorHex} className="size-6" />}
      <span className={clsx("w-full text-xs leading-tight", tray.isEmpty ? "text-subtle" : "text-fg")}>{tray.isEmpty ? "Empty" : material}</span>
      {!tray.isEmpty && tray.remainingPercent != null && <span className="text-xs leading-tight text-muted">{tray.remainingPercent}% left</span>}
      {!tray.isEmpty && tray.colorHex && <span className="sr-only">color {tray.colorHex}</span>}
    </li>
  );
}

function SpoolGroup({ name, trays }: { name: string; trays: Tray[] }) {
  return (
    <div className="rounded-lg border border-border bg-bg px-2 py-2">
      <div aria-hidden className="mb-1.5 px-1 text-xs font-medium text-subtle">{name}</div>
      <ul aria-label={name} className="flex gap-1">
        {trays.map((tray) => <Spool key={tray.position} tray={tray} />)}
      </ul>
    </div>
  );
}

/** What is loaded: each AMS unit's trays in order, then the external spool on its own. */
function Loaded({ state }: { state: PrinterState }) {
  if (state.amsUnits.length === 0 && state.externalSpools.length === 0) return <p className="text-sm text-muted">No spools reported.</p>;
  return (
    <div className="flex flex-wrap items-stretch gap-2">
      {state.amsUnits.map((unit) => <SpoolGroup key={unit.id} name={unitName(unit.id)} trays={unit.trays} />)}
      {state.externalSpools.length > 0 && <SpoolGroup name="External spool" trays={state.externalSpools} />}
    </div>
  );
}

function Summary({ state }: { state: PrinterState }) {
  const nozzles = state.nozzles.flatMap((nozzle) => (nozzle.diameterMm == null ? [] : [`${nozzle.diameterMm} mm`]));
  return (
    <div className="flex flex-col gap-2">
      <p className="text-sm">
        <span className="font-medium">{activity(state)}</span>
        {state.jobName && state.activity !== "IDLE" && <span className="text-muted"> · {state.jobName}</span>}
        {nozzles.length > 0 && <span className="text-muted"> · {nozzles.join(" and ")} nozzle{nozzles.length > 1 ? "s" : ""}</span>}
      </p>
      <Loaded state={state} />
    </div>
  );
}

function MachineRow({ machine, status, readable, onEdit, onDelete }: { machine: Machine; status: UseQueryResult<MachineStatus>; readable: boolean; onEdit: () => void; onDelete: () => Promise<unknown> }) {
  const [refusal, setRefusal] = useState<string | null>(null);
  const { state, problem, readAtEpochMillis } = status.data ?? {};
  const failure = problem?.message ?? status.error?.message;
  return (
    <li aria-label={machine.name} className="flex flex-col gap-3 px-4 py-3.5">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div className="min-w-0">
          <h3 className="truncate font-medium">{machine.name}</h3>
          {machine.issuerVerified === false && (
            <span title="Its certificate is not from a Bambu Lab authority Printdesk knows. It was added anyway." className="mb-0.5 inline-block rounded border border-warn/40 px-1.5 text-xs text-warn">Issuer not verified</span>
          )}
          <p className="truncate font-mono text-xs text-muted">
            {machine.host} · <span title={machine.serial}>{shortSerial(machine.serial)}</span>
          </p>
        </div>
        <div className="flex flex-wrap items-center gap-1">
          {readable && readAtEpochMillis != null && <span className="mr-2 text-xs text-subtle">{status.isFetching ? "Reading…" : `Read at ${timeOf(readAtEpochMillis)}`}</span>}
          {readable && <Button variant="ghost" disabled={status.isFetching} onClick={() => void status.refetch()} aria-label={`Refresh ${machine.name}`}><RefreshCw aria-hidden className={clsx("size-4", status.isFetching && "animate-spin")} /> Refresh</Button>}
          <Button variant="ghost" disabled={!readable} onClick={onEdit} aria-label={`Edit ${machine.name}`}><Pencil aria-hidden className="size-4" /> Edit</Button>
          <DeleteButton what={machine.name} consequence="Its access code is forgotten." onDelete={() => { setRefusal(null); onDelete().catch((e: Error) => setRefusal(e.message)); }} />
        </div>
      </div>
      {refusal && <Notice tone="danger">{refusal}</Notice>}
      {readable && <SendSwitch machine={machine} />}
      {readable && <CameraSwitch machine={machine} />}
      {readable && status.isPending && <p className="text-sm text-muted">Reading its status…</p>}
      {failure && <Notice tone="warn">{failure}</Notice>}
      {state && !failure && <Summary state={state} />}
    </li>
  );
}

/**
 * How far a test got. The first stage that did not pass is where it stopped, and says why.
 * [onAccept] goes on with a certificate from an unknown issuer, and [verb] says what that does.
 */
function TestResult({ test, verb, canAccept, onAccept }: { test: MachineTest; verb: string; canAccept: boolean; onAccept: (fingerprint: string) => void }) {
  const kind = test.problem?.kind;
  const from = test.issuer && `Issued by ${test.issuer}. ${test.certificateCount === 1 ? "1 certificate" : `${test.certificateCount} certificates`} presented.`;
  const stages: { name: string; passed: boolean; waived?: boolean; detail?: string | null }[] = [
    { name: "Reachable", passed: test.reachable },
    { name: "Secure connection", passed: test.secure },
    // These two break the handshake itself, but what they mean is about the certificate.
    { name: "Certificate matches the serial", passed: test.certificateMatches === true && kind !== "CERTIFICATE_CHANGED" },
    // Not looked at for a certificate that is already remembered, so then there is nothing to say.
    ...(test.secure && test.issuerVerified == null ? [] : [{
      name: "Issued by a known Bambu authority", passed: test.issuerVerified === true,
      waived: test.issuerVerified === false && kind !== "UNKNOWN_ISSUER", detail: test.issuerVerified != null ? from : null,
    }]),
    { name: "Signed in", passed: test.signedIn },
    { name: "Status received", passed: test.state != null && !test.problem },
  ];
  const certificate = kind === "WRONG_PRINTER" || kind === "CERTIFICATE_CHANGED";
  const stopped = certificate ? 2 : kind === "UNKNOWN_ISSUER" ? 3 : stages.findIndex((stage) => !stage.passed && !stage.waived);
  return (
    <div role="status" aria-label="Test result" className="rounded-lg border border-border bg-raised px-3.5 py-3">
      <ol className="flex flex-col gap-1.5">
        {stages.map((stage, index) => {
          const failed = index === stopped;
          const passed = !failed && stage.passed;
          const waived = !failed && stage.waived;
          return (
            <li key={stage.name} className="text-sm">
              <span className={clsx("flex items-center gap-2", passed ? "text-fg" : failed || waived ? "text-warn" : "text-subtle")}>
                {passed ? <Check aria-hidden className="size-4 text-ok" /> : failed ? <X aria-hidden className="size-4" /> : waived ? <TriangleAlert aria-hidden className="size-4" /> : <Minus aria-hidden className="size-4" />}
                {stage.name}
                <span className="sr-only">: {passed ? "passed" : failed ? "failed" : waived ? "not verified, accepted anyway" : "not reached"}</span>
              </span>
              {stage.detail && <p className="ml-6 break-words text-xs text-muted">{stage.detail}</p>}
              {failed && test.problem && <p className="ml-6 text-warn">{test.problem.message}</p>}
            </li>
          );
        })}
      </ol>
      {kind === "UNKNOWN_ISSUER" && test.fingerprint && <UnknownIssuer key={test.fingerprint} fingerprint={test.fingerprint} verb={verb} enabled={canAccept} onAccept={onAccept} />}
      {stopped === -1 && test.problem && <p className="mt-2 text-sm text-warn">{test.problem.message}</p>}
      {test.state && !test.problem && (
        <div className="mt-3 flex flex-col gap-2 border-t border-border pt-3">
          {!test.fullReport && <Notice tone="warn">The printer only gave partial reports, so some spools may be missing.</Notice>}
          <Summary state={test.state} />
        </div>
      )}
    </div>
  );
}

/** What an unknown issuer can mean, and the way past it: two presses, for this certificate only. */
function UnknownIssuer({ fingerprint, verb, enabled, onAccept }: { fingerprint: string; verb: string; enabled: boolean; onAccept: (fingerprint: string) => void }) {
  const [armed, setArmed] = useState(false);
  return (
    <div role="group" aria-label="Unknown issuer" className="mt-3 flex flex-col gap-2 border-t border-border pt-3 text-sm">
      <p>
        The device at this address says it is the printer with this serial number, but nothing Printdesk knows of confirms it. It can be
        a newer printer model, or something else on your network pretending to be the printer.
      </p>
      <p className="text-muted">Its certificate's SHA-256: <span className="break-all font-mono text-xs">{fingerprint}</span></p>
      {armed && <p className="text-warn">Your access code will be sent to this unverified device. Only go on if you are sure it is your printer.</p>}
      <div className="flex flex-wrap items-center gap-2">
        {armed
          ? <Button type="button" autoFocus disabled={!enabled} className="border-danger/50 text-danger" onBlur={() => setArmed(false)} onClick={() => onAccept(fingerprint)}>Really send the access code?</Button>
          : <Button type="button" disabled={!enabled} onClick={() => setArmed(true)}>{verb} anyway</Button>}
      </div>
    </div>
  );
}

const Field = ({ label, children }: { label: string; children: ReactNode }) => (
  <label className="flex min-w-0 flex-col gap-1 text-xs font-medium text-muted">{label}{children}</label>
);

/** Adds a machine, or changes [machine]. The access code is only ever typed: it is never filled in or shown. */
function MachineDialog({ machine, printers, onSaved, onClose }: { machine?: Machine; printers: Printer[]; onSaved: (saved: Machine) => Promise<unknown>; onClose: () => void }) {
  const [name, setName] = useState(machine?.name ?? "");
  const [printerId, setPrinterId] = useState(machine?.printerId ?? (printers.length === 1 ? printers[0].id : ""));
  const [host, setHost] = useState(machine?.host ?? "");
  const [serial, setSerial] = useState(machine?.serial ?? "");
  const [code, setCode] = useState("");
  const [test, setTest] = useState<MachineTest | null>(null);
  const [refusal, setRefusal] = useState<string | null>(null);
  const [codeNeeded, setCodeNeeded] = useState<string | null>(null);
  const [busy, setBusy] = useState<"test" | "save" | null>(null);
  const [last, setLast] = useState<"test" | "save">("test");
  // The one certificate someone has agreed to although its issuer is unknown.
  const [accepted, setAccepted] = useState<string | null>(null);
  const title = machine ? `Edit ${machine.name}` : "Add a machine";
  const codeRequired = !machine || codeNeeded !== null;
  const reachable = host.trim() !== "" && serial.trim() !== "" && code.trim() !== "";
  const valid = name.trim() !== "" && printerId !== "" && host.trim() !== "" && serial.trim() !== "" && (!codeRequired || code.trim() !== "");

  // On the document, since a button that goes disabled while it works drops focus out of the dialog.
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => { if (e.key === "Escape") { e.preventDefault(); onClose(); } };
    document.addEventListener("keydown", onKey);
    return () => document.removeEventListener("keydown", onKey);
  }, [onClose]);

  // A result belongs to what was tried, so changing any of that takes it away.
  const tried = (set: (value: string) => void) => (value: string) => {
    set(value);
    setTest(null);
    setRefusal(null);
    setAccepted(null);
  };
  const attempt = async (what: "test" | "save", action: () => Promise<unknown>) => {
    setBusy(what);
    setLast(what);
    setTest(null);
    setRefusal(null);
    try {
      await action();
    } catch (e) {
      const status = e instanceof ApiFailure ? e.status : 0;
      if (status === 409 && machine) {
        setCodeNeeded((e as Error).message);
      } else {
        setRefusal((e as Error).message);
        if (status === 502) setTest(((e as ApiFailure).body as { test?: MachineTest } | undefined)?.test ?? null);
      }
    } finally {
      setBusy(null);
    }
  };
  const runTest = (acceptFingerprint: string | null) => void attempt("test", async () => setTest(await api.testMachine({ host, serial, code, acceptFingerprint })));
  const save = (acceptFingerprint: string | null) => void attempt("save", async () => {
    await onSaved(await api.saveMachine(machine?.id ?? null, { name, printerId, host, serial, code: code.trim() === "" ? null : code, acceptFingerprint }));
    onClose();
  });
  const submit = (event: FormEvent) => {
    event.preventDefault();
    if (valid && !busy) save(accepted);
  };
  // Does again what was stopped, now that someone has agreed to this certificate.
  const accept = (fingerprint: string) => {
    setAccepted(fingerprint);
    if (last === "test") runTest(fingerprint);
    else save(fingerprint);
  };

  return (
    <>
      <div className="fixed inset-0 z-40 bg-black/50" />
      <div role="dialog" aria-modal aria-label={title} className="fixed inset-x-0 top-12 z-50 mx-auto flex max-h-[calc(100dvh-6rem)] w-[min(760px,94vw)] flex-col rounded-2xl border border-border bg-bg shadow-2xl">
        <div className="flex items-center gap-3 border-b border-border px-5 py-3.5">
          <h2 className="min-w-0 flex-1 truncate font-display font-semibold">{title}</h2>
          <button type="button" onClick={onClose} aria-label="Close" className="rounded-md border border-border p-1 text-muted hover:text-fg"><X className="size-4" /></button>
        </div>
        <form onSubmit={submit} className="flex min-h-0 flex-col">
          <div className="flex min-h-0 flex-col gap-3 overflow-y-auto px-5 py-4">
            <fieldset disabled={busy !== null} className="grid gap-3 sm:grid-cols-2">
              <Field label="Name"><Input autoFocus value={name} onChange={(e) => setName(e.target.value)} placeholder="What you call it, such as Left P1S" /></Field>
              <Field label="Printer">
                <Select value={printerId} onChange={(e) => setPrinterId(e.target.value)}>
                  <option value="" disabled>Choose which printer it is</option>
                  {printers.map((printer) => <option key={printer.id} value={printer.id}>{printer.name}</option>)}
                </Select>
              </Field>
              <Field label="Address"><Input value={host} onChange={(e) => tried(setHost)(e.target.value)} placeholder="192.0.2.10" autoComplete="off" spellCheck={false} /></Field>
              <Field label="Serial number"><Input value={serial} onChange={(e) => tried(setSerial)(e.target.value)} placeholder="01P00A000000000" autoComplete="off" spellCheck={false} /></Field>
              <Field label="Access code">
                <Input type="password" value={code} onChange={(e) => tried(setCode)(e.target.value)} autoComplete="off" required={codeRequired} aria-invalid={codeNeeded !== null && code.trim() === ""} aria-describedby="code-hint" />
              </Field>
              <p id="code-hint" className="self-end pb-2 text-xs text-muted">
                {codeNeeded ? <span className="text-danger">{codeNeeded}</span> : machine ? "Leave empty to keep the current one." : "Stored encrypted, and never shown again."}
              </p>
            </fieldset>
            <p className="text-xs text-muted">The serial number and access code are in the printer's own settings. LAN Only mode does not need to be on.</p>
            {refusal && <Notice tone="danger">{refusal}</Notice>}
            {test && <TestResult test={test} verb={last === "test" ? "Test" : machine ? "Save" : "Add"} canAccept={last === "test" || valid} onAccept={accept} />}
          </div>
          <div className="flex flex-wrap items-center gap-2 border-t border-border px-5 py-3">
            <Button type="button" disabled={!reachable || busy !== null} onClick={() => runTest(accepted)}>
              {busy === "test" ? "Testing…" : "Test"}
            </Button>
            {machine && code.trim() === "" && <span className="text-xs text-subtle">Testing needs the access code.</span>}
            <span className="flex-1" />
            <Button type="button" variant="ghost" onClick={onClose}>Cancel</Button>
            <Button type="submit" variant="primary" disabled={!valid || busy !== null}>{busy === "save" ? "Saving…" : "Save"}</Button>
          </div>
        </form>
      </div>
    </>
  );
}

export function Machines() {
  const list = useQuery({ queryKey: ["machines"], queryFn: api.machines });
  const printers = useQuery({ queryKey: ["printers"], queryFn: api.printers });
  const queryClient = useQueryClient();
  // Null when closed; without a machine when adding.
  const [editing, setEditing] = useState<{ machine?: Machine; opener: Element | null } | null>(null);
  const open = (machine?: Machine) => setEditing({ machine, opener: document.activeElement });
  const close = () => {
    const opener = editing?.opener;
    setEditing(null);
    if (opener instanceof HTMLElement) requestAnimationFrame(() => opener.focus());
  };

  const machines = list.data?.machines ?? [];
  const unavailable = list.data?.statusUnavailable;
  const readable = !unavailable;
  const error = list.error ?? printers.error;
  const ready = list.data && printers.data;
  // Without a machine, or the means to read one, there is only setting up to do.
  const settled = ready && machines.length > 0 && readable;
  const [search, setSearch] = useSearchParams();
  const setup = !settled || search.get("view") === "setup";
  const show = (view: "now" | "setup") => setSearch(view === "setup" ? { view } : {});
  const statuses = useMachineStatuses(machines.map((machine) => machine.id), readable);
  const groups = (printers.data ?? []).map((printer) => ({ printer, machines: machines.filter((machine) => machine.printerId === printer.id) })).filter((group) => group.machines.length > 0);
  const addButton = <Button variant="primary" disabled={!readable} onClick={() => open()}><Plus aria-hidden className="size-4" /> Add machine</Button>;

  return (
    <>
      <PageHeader
        title="Machines"
        detail={setup && <span className="block max-w-2xl">A machine is one physical printer on your network. It is an instance of a <Link to="/printers" className="text-fg underline">printer</Link>, which is what plates are sliced for. Adding machines lets Printdesk read what is loaded.</span>}
        actions={ready && setup && printers.data.length > 0 && machines.length > 0 ? addButton : undefined}
      />
      {error && <Notice tone="danger">{error.message}</Notice>}
      {unavailable && <div className="mb-4"><Notice tone="warn">{unavailable}</Notice></div>}
      {ready && printers.data.length === 0 && (
        <p className="text-muted">Printers come first: every machine is one of them. <Link to="/printers" className="text-fg underline">Add a printer</Link></p>
      )}
      {ready && printers.data.length > 0 && machines.length === 0 && (
        <Card className="flex flex-col items-start gap-3 p-5">
          <p className="text-muted">No machines yet. Add the first to see what it has loaded.</p>
          {addButton}
        </Card>
      )}
      {settled && (
        <div role="group" aria-label="What to show" className="mb-4 inline-flex rounded-lg border border-border bg-bg p-0.5 text-sm">
          {(["now", "setup"] as const).map((view) => (
            <button
              key={view} type="button" aria-pressed={(view === "setup") === setup} onClick={() => show(view)}
              className={clsx("rounded-md px-3 py-1", (view === "setup") === setup ? "bg-border font-medium" : "text-muted hover:text-fg")}
            >
              {view === "now" ? "Now" : "Setup"}
            </button>
          ))}
        </div>
      )}
      {ready && !setup && <MachineCards machines={machines} printers={printers.data} statuses={statuses} onSetup={() => show("setup")} />}
      {ready && setup && groups.map(({ printer, machines }) => (
        <section key={printer.id} aria-label={`${printer.name} machines`} className="mb-6">
          <SectionTitle>{printer.name}</SectionTitle>
          <Card>
            <ul className="divide-y divide-border">
              {machines.map((machine) => (
                <MachineRow
                  key={machine.id} machine={machine} status={statuses[machines.indexOf(machine)]} readable={readable} onEdit={() => open(machine)}
                  onDelete={async () => { await api.deleteMachine(machine.id); await queryClient.invalidateQueries({ queryKey: ["machines"] }); }}
                />
              ))}
            </ul>
          </Card>
        </section>
      ))}
      {editing && printers.data && (
        <MachineDialog
          machine={editing.machine} printers={printers.data} onClose={close}
          onSaved={async (saved) => {
            await queryClient.invalidateQueries({ queryKey: ["machines"] });
            // Not waited for: reading a printer takes a while, and the row says so itself.
            void queryClient.invalidateQueries({ queryKey: ["machine-status", saved.id] });
          }}
        />
      )}
    </>
  );
}
