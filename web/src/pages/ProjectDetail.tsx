import { useQuery } from "@tanstack/react-query";
import { useLocation, useParams } from "react-router";
import { CircleCheck } from "lucide-react";
import { api, jobPicture } from "@/lib/api";
import { Card, Notice, PageHeader, Picture } from "@/components/ui";

export function ProjectDetail() {
  const { id = "" } = useParams();
  // Set by the import page when a new version left something that no longer lines up.
  const toFix = (useLocation().state as { toFix?: string[] } | null)?.toFix ?? [];
  const project = useQuery({ queryKey: ["project", id], queryFn: () => api.project(id) });
  const check = useQuery({ queryKey: ["project", id, "resolve"], queryFn: () => api.resolve(id) });

  if (project.error) return <Notice tone="danger">{project.error.message}</Notice>;
  if (!project.data) return null;

  const version = project.data.versions[project.data.versions.length - 1];
  const slotName = new Map(version.slots.map((slot) => [slot.id, slot.name]));
  const missing = check.data ? [...check.data.problems, ...check.data.settingsProblems] : [];

  return (
    <>
      <PageHeader title={project.data.name} detail={`Version ${version.number} · imported ${new Date(version.createdAtEpochMillis).toLocaleDateString()}`} />

      {toFix.length > 0 && (
        <div className="mb-5">
          <Notice tone="warn">
            <p className="font-medium">The new version changed some names. These no longer line up:</p>
            <ul className="mt-1 list-disc pl-5">{toFix.map((line) => <li key={line}>{line}</li>)}</ul>
          </Notice>
        </div>
      )}

      <section aria-labelledby="ready" className="mb-7">
        <h2 id="ready" className="mb-2 font-display text-base font-semibold">Ready to print?</h2>
        {check.data?.ready && (
          <Notice tone="ok">
            <span className="inline-flex items-center gap-2"><CircleCheck className="size-4" /> Everything this project needs is set up.</span>
          </Notice>
        )}
        {missing.length > 0 && (
          <Card className="p-4">
            <p className="text-muted">Not yet. Still to set up:</p>
            <ul className="mt-2 list-disc space-y-0.5 pl-5">{missing.map((line) => <li key={line}>{line}</li>)}</ul>
            <p className="mt-3 text-sm text-subtle">Colors, materials and recipes are not editable here yet; they can be set through the API.</p>
          </Card>
        )}
      </section>

      <section aria-labelledby="jobs" className="mb-7">
        <h2 id="jobs" className="mb-2 font-display text-base font-semibold">Jobs</h2>
        <ul className="grid gap-4 md:grid-cols-2">
          {version.jobs.map((job) => (
            <li key={job.id}>
              <Card className="flex gap-4 p-3.5">
                <Picture path={jobPicture(project.data.id, job.id)} alt={job.name} className="size-28 shrink-0" />
                <div className="min-w-0">
                  <div className="font-medium">{job.name}</div>
                  <div className="text-sm text-subtle">Plate {job.plateIndex}</div>
                  <ul className="mt-2 space-y-0.5 text-sm">
                    {job.parts.map((part) => (
                      <li key={part.id} className="flex gap-2">
                        <span className="truncate text-muted">{part.name}</span>
                        <span className="shrink-0 rounded bg-hover px-1.5 font-mono text-xs leading-5">{slotName.get(part.slotId)}</span>
                      </li>
                    ))}
                  </ul>
                </div>
              </Card>
            </li>
          ))}
        </ul>
      </section>

      <section aria-labelledby="slots">
        <h2 id="slots" className="mb-2 font-display text-base font-semibold">Slots</h2>
        <ul className="flex flex-wrap gap-2">
          {version.slots.map((slot) => (
            <li key={slot.id} className="rounded-lg border border-border bg-raised px-3 py-1.5 text-sm">{slot.name}</li>
          ))}
        </ul>
      </section>
    </>
  );
}
