// How times are said: what ends, when, and how that is known (D117). The desktop's Times.kt says the same.
//
// A clock time is only ever given for a print that is under way, from what its machine says is left.
// One that has not begun has a length, from its slice.
import { useEffect, useState } from "react";
import type { JobPrint, MachineStatus, PrintJob } from "@/lib/api";

const MINUTE = 60_000;
/** Percent from which none left means that it is about to end. Before that the printer has not worked it out yet. */
const NEARLY_DONE = 95;

export const timeOf = (millis: number) => new Date(millis).toLocaleTimeString([], { hour: "numeric", minute: "2-digit" });

/** A time of day, with its day when that is not today. */
export function moment(millis: number, now = Date.now()) {
  const date = new Date(millis);
  const today = new Date(now);
  const daysOff = (days: number) => new Date(today.getFullYear(), today.getMonth(), today.getDate() + days).toDateString() === date.toDateString();
  const day = daysOff(0) ? "" : daysOff(1) ? "tomorrow " : daysOff(-1) ? "yesterday "
    : `${date.toLocaleDateString([], date.getFullYear() === today.getFullYear() ? { weekday: "short", month: "short", day: "numeric" } : { year: "numeric", month: "short", day: "numeric" })} `;
  return `${day}at ${timeOf(millis)}`;
}

/** The same where it stands by itself: "Today at 3:40 PM". */
export function momentAlone(millis: number) {
  const words = moment(millis);
  return words.startsWith("at ") ? `Today ${words}` : words[0].toUpperCase() + words.slice(1);
}

export function duration(seconds: number) {
  const minutes = Math.round(seconds / 60);
  return minutes >= 60 ? `${Math.floor(minutes / 60)}h ${String(minutes % 60).padStart(2, "0")}m` : `${minutes}m`;
}

/** The time, again every 20 seconds: what is left gets less also while nobody says anything. */
export function useNow() {
  const [now, setNow] = useState(Date.now);
  useEffect(() => {
    const timer = setInterval(() => setNow(Date.now()), 20_000);
    return () => clearInterval(timer);
  }, []);
  // Whatever had the page drawn again may be newer than the last tick.
  return Math.max(now, Date.now());
}

/** When what a machine is printing ends, or null when it does not say or is not printing. */
export function endsAt(status?: MachineStatus | null) {
  const state = status?.state;
  if (!state || state.activity !== "PRINTING" || state.remainingMinutes == null) return null;
  if (state.remainingMinutes === 0 && (state.progressPercent ?? 0) < NEARLY_DONE) return null;
  return status.readAtEpochMillis + state.remainingMinutes * MINUTE;
}

/** When a machine's print ends, in words; null when nothing is known of it. What was heard a while ago, when not [live], can have come true since. */
export function endWords(status: MachineStatus | null | undefined, now: number, live: boolean, sliceSeconds?: number | null) {
  const left = status?.state?.remainingMinutes;
  switch (status?.state?.activity) {
    case "PREPARING":
      return `Getting ready${sliceSeconds != null ? ` · takes about ${duration(sliceSeconds)} once it starts` : ""}`;
    case "PAUSED":
      return `Paused${left ? ` · ${duration(left * 60)} left once it resumes` : ""}`;
    case "PRINTING": {
      const ends = endsAt(status);
      if (ends == null) return null;
      if (ends - now >= MINUTE) return `Finishes ${moment(ends, now)} · ${duration((ends - now) / 1000)} left`;
      return live || ends > now ? "Finishes any minute now" : `Was due to finish ${moment(ends, now)}`;
    }
    default:
      return null;
  }
}

/** When a print ends or how long it takes. [status] is what its machine says, once it is at this print. */
export function printTiming(print: JobPrint, status: MachineStatus | null | undefined, now: number, live: boolean): string | null {
  const takes = print.slice ? `about ${duration(print.slice.seconds)}` : null;
  const also = takes ? ` · takes ${takes}` : "";
  switch (print.status) {
    case "READY":
      return takes && `Takes ${takes}`;
    case "SENT":
      // The server only counts it as sent once the machine has begun (D116).
      if (print.sentOverLan) return `${sentFromServer(print, now)}${also}`;
      return `${print.sentAtEpochMillis ? `Sent ${moment(print.sentAtEpochMillis, now)}, not started` : "Not started"}${also}`;
    case "PRINTING":
      return endWords(status, now, live, print.slice?.seconds) ?? (print.startedAtEpochMillis ? `Started ${moment(print.startedAtEpochMillis, now)}${also}` : null);
    case "DONE":
      return print.finishedAtEpochMillis ? `Finished ${moment(print.finishedAtEpochMillis, now)}` : null;
    case "CANCELLED":
      return print.finishedAtEpochMillis ? `Cancelled ${moment(print.finishedAtEpochMillis, now)}` : null;
    default:
      return null;
  }
}

/** Who sent it and when, for a print the server sent; null for any other. */
export const sentFromServer = (print: JobPrint, now: number) =>
  print.sentOverLan ? `Sent from the server${print.sentAtEpochMillis ? ` ${moment(print.sentAtEpochMillis, now)}` : ""}` : null;

/** What is left of a job: when what is printing ends, and how much has not begun. Null when there is nothing left, or nothing known. */
export function jobTiming(job: PrintJob, now: number, statusOf: (print: JobPrint) => MachineStatus | null | undefined) {
  const printing = job.prints.filter((print) => print.status === "PRINTING");
  const ends = printing.map((print) => endsAt(statusOf(print))).filter((at) => at != null && at > now) as number[];
  // With one of them unknown, the last of the others is not when they are all done.
  const first = ends.length === 0 || ends.length < printing.length ? null
    : ends.length === 1 ? `Printing now finishes ${moment(ends[0], now)}`
    : `The ${ends.length} printing now finish by ${moment(Math.max(...ends), now).replace(/^at /, "")}`;
  const waiting = job.prints.filter((print) => (print.status === "READY" || print.status === "SENT") && print.slice).map((print) => print.slice!.seconds);
  const unsliced = job.prints.filter((print) => print.status === "SLICING").length;
  return [
    first,
    waiting.length > 0 && `${duration(waiting.reduce((sum, each) => sum + each, 0))} of printing still to start`,
    unsliced > 0 && `${unsliced} ${unsliced === 1 ? "print" : "prints"} not sliced yet`,
  ].filter(Boolean).join(" · ") || null;
}
