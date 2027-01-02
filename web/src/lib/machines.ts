// Machines as the web app reads them, and what is made of what one says (D117).
import { useQueries, useQueryClient } from "@tanstack/react-query";
import type { QueryClient } from "@tanstack/react-query";
import { api } from "@/lib/api";
import type { JobPrint, MachinePrint, MachineStatus, PrinterState, PrintJob } from "@/lib/api";
import { useRefreshInterval } from "@/lib/jobs";

type Kind = NonNullable<MachineStatus["problem"]>["kind"];

/** What trying again cannot mend, and could make worse: a printer can shut out one that keeps sending a wrong code. */
const NEEDS_PERSON: Kind[] = ["WRONG_PRINTER", "CERTIFICATE_CHANGED", "UNKNOWN_ISSUER", "NOT_AUTHORIZED", "SIGN_IN_FAILED", "NOT_ALLOWED_TO_LISTEN", "CODE_NEEDED"];

/** Changes are pushed over the live connection (D111). Without it a machine is asked about every [interval]. */
function statusQuery(client: QueryClient, id: string, interval: number | false, enabled = true) {
  const queryKey = ["machine-status", id];
  return {
    queryKey, enabled, refetchOnMount: "always" as const, refetchOnReconnect: false,
    queryFn: async () => {
      const read = await api.machineStatus(id);
      // A status pushed while this was on its way may be newer.
      const known = client.getQueryData<MachineStatus>(queryKey);
      return known && known.readAtEpochMillis > read.readAtEpochMillis ? known : read;
    },
    // The server answers from what it has heard, but hurries to a machine it cannot read, so those are asked about less.
    refetchInterval: (query: { state: { data?: MachineStatus } }) => {
      const problem = query.state.data?.problem;
      return !interval || (problem && NEEDS_PERSON.includes(problem.kind)) ? false : problem ? interval * 4 : interval;
    },
  };
}

/** What each of these machines last said, in the same order. */
export function useMachineStatuses(ids: string[], enabled = true) {
  const client = useQueryClient();
  const interval = useRefreshInterval();
  return useQueries({ queries: ids.map((id) => statusQuery(client, id, interval, enabled)) });
}

export const isBusy = (state?: PrinterState | null) => state?.activity === "PREPARING" || state?.activity === "PRINTING" || state?.activity === "PAUSED";

/** How things stand with a machine, in the one word its card has for it. */
export type Stand = "idle" | "preparing" | "printing" | "paused" | "finished" | "attention" | "offline" | "setup" | "reading" | "unknown";

export function standOf(status: MachineStatus | undefined, failed: boolean): Stand {
  if (!status) return failed ? "unknown" : "reading";
  if (status.problem) return NEEDS_PERSON.includes(status.problem.kind) ? "setup" : "offline";
  const state = status.state;
  switch (state?.activity) {
    case "PREPARING": return "preparing";
    case "PRINTING": return "printing";
    case "PAUSED": return "paused";
    case "FAILED": return "attention";
  }
  if (state?.error) return "attention";
  return state?.activity === "FINISHED" ? "finished" : state?.activity === "IDLE" ? "idle" : "unknown";
}

/** Why a machine cannot be read, without its address or serial, which the server's own message can name. That one is under Setup. */
export const problemWords: Record<Kind, string> = {
  UNKNOWN_HOST: "It can't be reached on the network. It may be switched off.",
  UNREACHABLE: "It can't be reached on the network. It may be switched off.",
  PORT_CLOSED: "It can't be reached on the network. It may be switched off.",
  TLS_FAILED: "It answers, but its status can't be read.",
  REQUEST_REFUSED: "It answers, but its status can't be read.",
  NO_REPORT: "It answers, but doesn't say how it is.",
  CONNECTION_CLOSED: "It broke off the connection.",
  WRONG_PRINTER: "Another printer answers at its address.",
  CERTIFICATE_CHANGED: "Its certificate is not the one it was added with.",
  UNKNOWN_ISSUER: "Its certificate is from an issuer nobody has accepted.",
  NOT_AUTHORIZED: "It refused the access code.",
  SIGN_IN_FAILED: "It refused the access code.",
  NOT_ALLOWED_TO_LISTEN: "It doesn't let Printdesk listen to it.",
  CODE_NEEDED: "Its access code has to be entered again.",
};

/** What the printer says is wrong, or null. */
export const errorWords = ({ error }: PrinterState) =>
  error && (error.message ? `${error.message} (${error.code})` : `The printer reports error ${error.code}. Its screen says more.`);

/** The heat and the nozzles, in one quiet line. */
export function heatWords(state: PrinterState) {
  const heat = (name: string, at: PrinterState["nozzleTemperature"]) => {
    if (!at) return null;
    const target = at.targetCelsius ?? 0;
    // Within a few degrees it is there, and the two numbers would only flicker.
    return `${name} ${target > 0 && Math.abs(target - at.celsius) > 3 ? `${at.celsius} → ${target}` : at.celsius} °C`;
  };
  const sizes = state.nozzles.flatMap((nozzle) => (nozzle.diameterMm == null ? [] : [nozzle.diameterMm]));
  return [heat("Nozzle", state.nozzleTemperature), heat("Bed", state.bedTemperature), sizes.length > 0 && `${sizes.join(" and ")} mm nozzle${sizes.length > 1 ? "s" : ""}`]
    .filter(Boolean).join(" · ");
}

/** A print, with what it takes to name its job. */
export type Work = { jobId: string; jobName: string; projectName: string; printName: string; print: JobPrint };

const named = (job: { id: string; name: string; projectName: string; quantity: number }, print: JobPrint): Work =>
  ({ jobId: job.id, jobName: job.name, projectName: job.projectName, printName: job.quantity === 1 ? print.plateName : `${print.plateName} ${print.copy} of ${job.quantity}`, print });

/** The print a machine is at, those that are to go to it, and the last that ended on it. */
export function workOf(machineId: string, status: MachineStatus | undefined, active: PrintJob[], ended: MachinePrint[]) {
  const code = isBusy(status?.state) ? status?.printCode : null;
  const over = ended.map((each) => named({ id: each.jobId, name: each.jobName, projectName: each.projectName, quantity: each.quantity }, each.print));
  const all = active.flatMap((job) => job.prints.map((print) => named(job, print)));
  return {
    // Someone can have marked it done while it still prints, and then it is among those that ended.
    running: code ? [...all, ...over].find((each) => each.print.code === code) : undefined,
    // Oldest job first, as they are to be printed, and those the printer already has before those.
    next: [...active].reverse().flatMap((job) => job.prints.map((print) => named(job, print)))
      .filter(({ print }) => print.machineId === machineId && print.code !== code && (print.status === "SENT" || print.status === "READY"))
      .sort((a, b) => Number(a.print.status !== "SENT") - Number(b.print.status !== "SENT")),
    ended: over.filter(({ print }) => print.machineId === machineId && print.code !== code),
  };
}
