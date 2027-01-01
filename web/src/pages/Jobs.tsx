// Every job: what is waiting, what is on the machines, and what is done (D109). Read here; made,
// sliced and sent from the desktop app.
import { useState } from "react";
import { useQuery } from "@tanstack/react-query";
import { useSearchParams } from "react-router";
import clsx from "clsx";
import { api } from "@/lib/api";
import type { PrintJob } from "@/lib/api";
import { Button, Card, Input, Notice, PageHeader, Select } from "@/components/ui";
import { JobList } from "@/components/jobs";
import { isWaiting, unique, useActiveJobs, useJobPages } from "@/lib/jobs";

const groups: { title: string; has: (job: PrintJob) => boolean }[] = [
  { title: "Waiting for you", has: isWaiting },
  { title: "On the machines", has: (job) => job.status === "PRINTING" || job.status === "SENT" },
  { title: "Slicing", has: (job) => job.status === "SLICING" },
];

export function Jobs() {
  // In the address, so that going back from a job finds the list as it was left.
  const [params, setParams] = useSearchParams();
  const done = params.get("view") === "done";
  const projectId = params.get("project") ?? "";
  const machine = params.get("machine") ?? "";
  const [find, setFind] = useState("");
  const set = (key: string, value: string) => setParams((now) => {
    if (value) now.set(key, value);
    else now.delete(key);
    return now;
  }, { replace: true });

  const projects = useQuery({ queryKey: ["projects"], queryFn: api.projects });
  const active = useActiveJobs(projectId || undefined);
  const finished = useJobPages({ active: false, projectId: projectId || undefined }, 50);

  const all = [...(active.data ?? []), ...(finished.jobs ?? [])];
  const machines = unique(all.flatMap((job) => job.prints.flatMap((print) => (print.machineId ? [print.machineId] : []))))
    .map((id) => ({ id, name: all.flatMap((job) => job.prints).find((print) => print.machineId === id)!.machineName ?? "A machine" }))
    .sort((a, b) => a.name.localeCompare(b.name));

  const words = find.trim().toLowerCase();
  const matches = (job: PrintJob) =>
    (!machine || job.prints.some((print) => print.machineId === machine)) &&
    (!words || [job.name, job.orderRef, job.code, ...job.prints.map((print) => print.code)].some((text) => text?.toLowerCase().includes(words)));
  const activeShown = active.data?.filter(matches);
  const doneShown = finished.jobs?.filter(matches);
  const shown = done ? doneShown : activeShown;
  const filtered = !!(projectId || machine || words);
  const error = (done ? finished.error : active.error)?.message;

  const tab = (label: string, selected: boolean, value: string, total: string | undefined) => (
    <button type="button" aria-pressed={selected} onClick={() => set("view", value)} className={clsx("rounded-md px-3 py-1", selected ? "bg-hover text-fg" : "text-muted")}>
      {label} <span className="text-subtle">{total}</span>
    </button>
  );

  return (
    <>
      <PageHeader title="Jobs" detail="Jobs are created and sent from the desktop app." />
      <div className="mb-5 flex flex-wrap items-center gap-2">
        <div role="group" aria-label="Which jobs" className="inline-flex rounded-lg border border-border bg-bg p-0.5 text-sm">
          {tab("Active", !done, "", activeShown && String(activeShown.length))}
          {/* With more still to load, the count is of what is here. */}
          {tab("Done", done, "done", doneShown && `${doneShown.length}${finished.hasNextPage ? "+" : ""}`)}
        </div>
        <Select aria-label="Project" value={projectId} onChange={(e) => set("project", e.target.value)} className="max-w-full">
          <option value="">All projects</option>
          {projects.data?.map((project) => <option key={project.id} value={project.id}>{project.name}</option>)}
        </Select>
        <Select aria-label="Machine" value={machine} onChange={(e) => set("machine", e.target.value)} className="max-w-full">
          <option value="">All machines</option>
          {machines.map((each) => <option key={each.id} value={each.id}>{each.name}</option>)}
        </Select>
        <div className="w-full sm:ml-auto sm:w-72">
          <Input type="search" aria-label="Find a job" placeholder="Find by name, order or code" value={find} onChange={(e) => setFind(e.target.value)} />
        </div>
      </div>

      {error && <Notice tone="danger">{error}</Notice>}

      {shown?.length === 0 && (
        <Card className="px-6 py-12 text-center text-muted">
          {filtered ? `No ${done ? "finished" : "active"} job matches.` : done ? "Nothing is finished yet." : "There is nothing to print. New jobs are made in the desktop app."}
          {done && finished.hasNextPage && filtered && " Older jobs have not been searched yet."}
        </Card>
      )}

      {!done && activeShown && groups.map((group) => {
        const jobs = activeShown.filter(group.has);
        if (jobs.length === 0) return null;
        return (
          <section key={group.title} aria-label={group.title} className="mb-6">
            <h2 className="mb-2 text-xs font-medium tracking-wider text-subtle uppercase">{group.title} · {jobs.length}</h2>
            <JobList jobs={jobs} label={group.title} />
          </section>
        );
      })}

      {done && doneShown && doneShown.length > 0 && <JobList jobs={doneShown} label="Done" />}
      {done && finished.hasNextPage && (
        <Button className="mt-4" onClick={() => void finished.fetchNextPage()} disabled={finished.isFetchingNextPage}>Load more</Button>
      )}
    </>
  );
}
