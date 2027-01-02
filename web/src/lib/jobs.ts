// Jobs as the web app reads them (D109): their queries, and the words and sums made from one.
import { useInfiniteQuery, useQuery } from "@tanstack/react-query";
import { api } from "@/lib/api";
import { useLive } from "@/lib/live";
import { moment } from "@/lib/times";
import type { JobPrint, PrintJob, PrintStatus } from "@/lib/api";

const REFRESH_MS = 15_000;

/** The server says what changed (D111). While it cannot, job pages ask again this often while visible. */
export function useRefreshInterval() {
  return useLive() === "live" ? false : REFRESH_MS;
}

/** One job is under `detail`, so that "job N changed" can invalidate it and the lists, and no more. */
export const jobKeys = {
  all: ["jobs"] as const,
  lists: ["jobs", "list"] as const,
  list: (filter: { active?: boolean; projectId?: string }) => ["jobs", "list", filter] as const,
  /** Among the lists, as a print that ends is a job that changed. */
  ended: ["jobs", "list", "ended"] as const,
  detail: (id: string) => ["jobs", "detail", id] as const,
};

/**
 * Every job with something left to do. All of them at once: they are grouped, counted and searched
 * here, and there are only as many as there is work waiting.
 */
export function useActiveJobs(projectId?: string) {
  const refetchInterval = useRefreshInterval();
  return useQuery({
    queryKey: jobKeys.list({ active: true, projectId }),
    refetchInterval,
    queryFn: async () => {
      const limit = 200;
      const all: PrintJob[] = [];
      for (;;) {
        const page = await api.printJobs({ active: true, projectId, limit, before: all.at(-1)?.id });
        all.push(...page);
        if (page.length < limit) return all;
      }
    },
  });
}

/** Jobs a page at a time, newest first. */
export function useJobPages(filter: { active?: boolean; projectId?: string }, limit: number) {
  const refetchInterval = useRefreshInterval();
  const query = useInfiniteQuery({
    queryKey: jobKeys.list(filter),
    refetchInterval,
    initialPageParam: undefined as string | undefined,
    queryFn: ({ pageParam }) => api.printJobs({ ...filter, limit, before: pageParam }),
    getNextPageParam: (page) => (page.length < limit ? undefined : page.at(-1)?.id),
  });
  return { ...query, jobs: query.data?.pages.flat() };
}

export const statusWords: Record<PrintStatus, string> = {
  SLICING: "Slicing", READY: "Ready", SENT: "Sent", PRINTING: "Printing", DONE: "Done", FAILED: "Failed", ATTENTION: "Needs attention", CANCELLED: "Cancelled",
};
export const statuses = Object.keys(statusWords) as PrintStatus[];

export const isWaiting = (job: PrintJob) => job.status === "ATTENTION" || job.status === "FAILED" || job.status === "READY";
export const isUnfinished = (print: JobPrint) => print.status !== "DONE" && print.status !== "CANCELLED";

export const count = (n: number, one: string, many = `${one}s`) => `${n} ${n === 1 ? one : many}`;
export const unique = <T,>(items: T[]) => [...new Set(items)];

type PlateParts = NonNullable<JobPrint["parts"]>;
/** A part's name, with its number when another on the plate has the same. */
const partTitle = (parts: PlateParts, part: PlateParts["printed"][number]) =>
  [...parts.printed, ...parts.leftOut].filter((each) => each.name === part.name).length > 1 ? `${part.name} (${part.occurrence})` : part.name;
const partsWords = (parts: PlateParts) =>
  parts.printed.length === 1 ? `${partTitle(parts, parts.printed[0])} only` : `${parts.printed.length} of ${parts.printed.length + parts.leftOut.length} parts`;
const withParts = (name: string, print: JobPrint) => (print.parts ? `${name} · ${partsWords(print.parts)}` : name);
/** The plate, and what is printed of it when that is not all (D125), such as "Inserts · Lid insert only". In the words of the desktop app. */
export const plateWords = (print: JobPrint) => withParts(print.plateName, print);
/** What a print is called among the copies of its plate. */
export const printName = (print: JobPrint, quantity: number) => withParts(quantity === 1 ? print.plateName : `${print.plateName} ${print.copy} of ${quantity}`, print);
/** What is printed of a plate and what is not, in full. Null when it is all of it. */
export const partsLine = ({ parts }: JobPrint) => {
  const names = (list: PlateParts["printed"]) => list.map((part) => partTitle(parts!, part)).join(", ");
  return parts ? `Prints ${names(parts.printed)}. Leaves out ${names(parts.leftOut)}.` : null;
};

export const plateNames = (job: PrintJob) => unique(job.prints.map(plateWords));
/** "Case, Lid × 3" */
export const platesTimes = (job: PrintJob) => `${plateNames(job).join(", ")}${job.quantity > 1 ? ` × ${job.quantity}` : ""}`;
/** Where a print goes: its machine, or only the kind of printer when none was chosen. */
export const where = (print: JobPrint) => print.machineName ?? `Any ${print.printerName}`;
export const orderLine = (job: PrintJob) => [job.orderRef && `Order ${job.orderRef}`, job.note].filter(Boolean).join(" · ") || "No order";

export const grams = (value: number) => `${value.toFixed(1)} g`;

/** The time and filament of all that is to be printed; null until every such print is sliced. */
export function totals(job: PrintJob) {
  const wanted = job.prints.filter((print) => print.status !== "CANCELLED");
  if (wanted.length === 0 || wanted.some((print) => !print.slice)) return null;
  return {
    seconds: wanted.reduce((sum, print) => sum + print.slice!.seconds, 0),
    grams: wanted.reduce((sum, print) => sum + print.slice!.grams, 0),
  };
}

export function age(millis: number) {
  const minutes = Math.floor((Date.now() - millis) / 60_000);
  if (minutes < 1) return "just now";
  if (minutes < 60) return `${minutes} min ago`;
  if (minutes < 24 * 60) return `${Math.floor(minutes / 60)} h ago`;
  const days = Math.floor(minutes / (24 * 60));
  if (days === 1) return "yesterday";
  return days < 30 ? `${days} d ago` : new Date(millis).toLocaleDateString();
}

/** What the pill of a whole job says. The one percentage is said when only one print is printing. */
export function jobStatusLabel(job: PrintJob) {
  const printing = job.prints.filter((print) => print.status === "PRINTING");
  return job.status === "PRINTING" && printing.length === 1 && printing[0].progress != null ? `Printing ${printing[0].progress}%` : statusWords[job.status];
}

const tally = (job: PrintJob, status: PrintStatus) => job.prints.filter((print) => print.status === status).length;

/** The line under a job's pill: what the status is about. */
export function statusDetail(job: PrintJob): string {
  const total = job.prints.length;
  const done = tally(job, "DONE");
  const ready = tally(job, "READY");
  const of = done > 0 ? `${done} of ${total} done` : null;
  const first = job.prints.find((print) => print.status === job.status);
  switch (job.status) {
    case "ATTENTION":
      return `${first && plateWords(first)}: ${first?.message ?? "stopped at the machine"}`;
    case "FAILED":
      return `${first && plateWords(first)}: ${first?.message ?? "could not be sliced"}`;
    case "READY":
      return of ? `${of} · ${ready} ready to send` : `${count(ready, "print")} to send`;
    case "SLICING":
      return `${job.prints.filter((print) => print.slice).length} of ${count(total, "file")} sliced`;
    case "PRINTING":
      return [`${done} of ${total} done`, ready > 0 && `${ready} ready to send`].filter(Boolean).join(" · ");
    case "SENT":
      return "Not started on the printer yet";
    case "DONE": {
      const last = Math.max(0, ...job.prints.map((print) => print.finishedAtEpochMillis ?? 0));
      return last ? `Finished ${moment(last)}` : `${done} of ${total} done`;
    }
    case "CANCELLED":
      return "Nothing will be printed";
  }
}

/** "2 of 6 prints done · 1 printing · 3 ready to send", for the top of a job's page. */
export function summary(job: PrintJob) {
  const parts = [`${tally(job, "DONE")} of ${count(job.prints.length, "print")} done`];
  const say: [PrintStatus, string][] = [["ATTENTION", "needing attention"], ["FAILED", "failed"], ["PRINTING", "printing"], ["SENT", "sent"], ["READY", "ready to send"], ["SLICING", "slicing"], ["CANCELLED", "cancelled"]];
  for (const [status, words] of say) if (tally(job, status) > 0) parts.push(`${tally(job, status)} ${words}`);
  return parts.join(" · ");
}
