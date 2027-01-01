import { useEffect, useMemo, useState } from "react";
import type { FormEvent } from "react";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { Link, useNavigate, useParams } from "react-router";
import { api, draftPlatePicture } from "@/lib/api";
import type { DraftPlate, ImportDraft, Project } from "@/lib/api";
import { Button, Card, Input, Notice, PageHeader, Picture, Swatch } from "@/components/ui";

const NEW_PROJECT = "";

/** The filament numbers a plate prints with. A part with no number of its own prints with filament 1. */
const filamentsOn = (plate: DraftPlate) => new Set(plate.objects.flatMap((object) => object.parts.map((part) => part.slot ?? 1)));

/** A first guess at a project name from the file's name. */
const nameFromFile = (file: string) => file.replace(/\.3mf$/i, "").replace(/[_-]+/g, " ").replace(/\s+/g, " ").trim();

/** If every part printing with a filament shares one name, that is the slot's likely name. */
function guessSlotName(draft: ImportDraft, filament: number): string {
  const names = new Set(
    draft.plates.flatMap((plate) => plate.objects.flatMap((object) => object.parts.filter((part) => (part.slot ?? 1) === filament).map((part) => part.name.replace(/\.(stl|step|stp|3mf|obj)$/i, "")))),
  );
  return names.size === 1 ? [...names][0] : "";
}

export function ImportReview() {
  const { id = "" } = useParams();
  const draft = useQuery({ queryKey: ["import", id], queryFn: () => api.importDraft(id) });
  const projects = useQuery({ queryKey: ["projects"], queryFn: api.projects });

  if (draft.error) return <Notice tone="danger">{draft.error.message}</Notice>;
  if (!draft.data || !projects.data) return null;
  if (draft.data.confirmed) {
    return (
      <Notice tone="ok">
        {draft.data.sourceName} has already been imported. <Link to="/projects" className="underline">Go to projects</Link>
      </Notice>
    );
  }
  return <Review draft={draft.data} projects={projects.data} />;
}

function Review({ draft, projects }: { draft: ImportDraft; projects: Project[] }) {
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const usable = useMemo(() => draft.plates.filter((plate) => plate.objects.length > 0), [draft]);

  const [target, setTarget] = useState(NEW_PROJECT);
  const [projectName, setProjectName] = useState(nameFromFile(draft.sourceName));
  const [kept, setKept] = useState<Set<number>>(() => new Set(usable.map((plate) => plate.index)));
  const [jobNames, setJobNames] = useState<Record<number, string>>(() => Object.fromEntries(usable.map((plate) => [plate.index, plate.name])));
  const [slotNames, setSlotNames] = useState<Record<number, string>>(() =>
    Object.fromEntries(draft.filaments.map((filament) => [filament.slot, guessSlotName(draft, filament.slot)])),
  );
  // What the server refused, and whether a submit has been tried: gaps are only pointed out after that.
  const [refusal, setRefusal] = useState<string | null>(null);
  const [tried, setTried] = useState(false);
  const [busy, setBusy] = useState(false);

  // Adding a version: start from the names the project already uses, so its options and recipes carry over.
  const existing = projects.find((project) => project.id === target);
  useEffect(() => {
    if (!existing) return;
    const latest = existing.versions[existing.versions.length - 1];
    setSlotNames((names) => ({ ...names, ...Object.fromEntries(latest.slots.map((slot) => [slot.filamentSlot, slot.name])) }));
    setJobNames((names) => ({ ...names, ...Object.fromEntries(latest.jobs.map((job) => [job.plateIndex, job.name])) }));
  }, [existing]);

  const keptPlates = usable.filter((plate) => kept.has(plate.index));
  const needed = [...new Set(keptPlates.flatMap((plate) => [...filamentsOn(plate)]))].sort((a, b) => a - b);
  const filament = (slot: number) => draft.filaments.find((f) => f.slot === slot);

  // A name another project has is the one refusal that belongs to the name field (D102).
  const nameTaken = !existing && refusal?.startsWith("there is already a project named") ? refusal : null;

  const blank = (value: string | undefined) => !value || value.trim() === "";
  const problem =
    keptPlates.length === 0 ? "Keep at least one plate."
    : !existing && blank(projectName) ? "Give the project a name."
    : keptPlates.some((plate) => blank(jobNames[plate.index])) ? "Give every kept plate a job name."
    : needed.some((slot) => blank(slotNames[slot])) ? "Name every slot the kept plates print with."
    : null;
  const atFoot = nameTaken ? null : (refusal ?? (tried ? problem : null));

  const submit = async (event: FormEvent) => {
    event.preventDefault();
    setTried(true);
    setRefusal(null);
    if (problem) return;
    setBusy(true);
    const slots = needed.map((slot) => ({ filamentSlot: slot, name: slotNames[slot].trim() }));
    const jobs = keptPlates.map((plate) => ({ plateIndex: plate.index, name: jobNames[plate.index].trim() }));
    try {
      if (existing) {
        const added = await api.addVersion(existing.id, draft.id, slots, jobs);
        await queryClient.invalidateQueries();
        navigate(`/projects/${existing.id}`, { state: { toFix: added.toFix } });
      } else {
        const project = await api.confirm(draft.id, projectName.trim(), slots, jobs);
        await queryClient.invalidateQueries();
        navigate(`/projects/${project.id}`);
      }
    } catch (e) {
      setRefusal((e as Error).message);
      setBusy(false);
      // The button is at the foot of a long page; a refused name is put right at the top.
      document.getElementById("project-name")?.focus();
      // The project that has the name may be newer than the list offered under "Import as".
      void queryClient.invalidateQueries({ queryKey: ["projects"] });
    }
  };

  const toggle = (index: number) =>
    setKept((current) => {
      const next = new Set(current);
      if (!next.delete(index)) next.add(index);
      return next;
    });

  return (
    <form onSubmit={submit} noValidate>
      <PageHeader
        title="Review import"
        detail={
          <>
            <span className="font-mono text-fg">{draft.sourceName}</span>
            {draft.slicerVersion && <> · saved by slicer {draft.slicerVersion}</>}
          </>
        }
      />

      <section aria-labelledby="where" className="mb-7">
        <h2 id="where" className="mb-2 font-display text-base font-semibold">Project</h2>
        <Card className="grid gap-4 p-4 sm:grid-cols-2">
          <label className="flex flex-col gap-1.5 text-sm font-medium">
            Import as
            <select value={target} onChange={(e) => { setTarget(e.target.value); setRefusal(null); }} className="h-9 rounded-lg border border-border bg-bg px-2.5 text-sm font-normal">
              <option value={NEW_PROJECT}>A new project</option>
              {projects.map((project) => (
                <option key={project.id} value={project.id}>
                  Version {project.versions.length + 1} of {project.name}
                </option>
              ))}
            </select>
          </label>
          {!existing && (
            <div className="flex flex-col gap-1.5">
              <label className="flex flex-col gap-1.5 text-sm font-medium">
                Project name
                <Input
                  id="project-name"
                  value={projectName}
                  onChange={(e) => { setProjectName(e.target.value); setRefusal(null); }}
                  aria-invalid={Boolean(nameTaken) || (tried && blank(projectName))}
                  aria-describedby={nameTaken ? "project-name-refusal" : undefined}
                />
              </label>
              {nameTaken && <p id="project-name-refusal" role="alert" className="text-sm text-danger">{nameTaken}</p>}
            </div>
          )}
          {existing && (
            <p className="self-end text-sm text-muted">
              Names below start from {existing.name}'s current ones. Keeping them carries its options, colorways and recipes over.
            </p>
          )}
        </Card>
      </section>

      <section aria-labelledby="plates" className="mb-7">
        <h2 id="plates" className="font-display text-base font-semibold">Plates</h2>
        <p className="mb-2 text-sm text-muted">Each plate you keep becomes a job: something that prints as one unit.</p>
        <ul className="grid gap-4 md:grid-cols-2">
          {draft.plates.map((plate) => {
            const empty = plate.objects.length === 0;
            const on = kept.has(plate.index);
            return (
              <li key={plate.index}>
                <Card className={`flex gap-4 p-3.5 ${on ? "" : "opacity-60"}`}>
                  <Picture path={draftPlatePicture(draft.id, plate.index)} alt={`plate ${plate.index}`} className="size-28 shrink-0" />
                  <div className="min-w-0 flex-1">
                    <label className="flex items-center gap-2 text-sm font-medium">
                      <input type="checkbox" checked={on} disabled={empty} onChange={() => toggle(plate.index)} className="size-4 accent-[var(--accent)]" />
                      Keep plate {plate.index}
                      {empty && <span className="font-normal text-subtle">(nothing on it)</span>}
                    </label>
                    {on && (
                      <label className="mt-2 flex flex-col gap-1 text-xs font-medium text-muted">
                        Job name
                        <Input
                          value={jobNames[plate.index] ?? ""}
                          onChange={(e) => setJobNames({ ...jobNames, [plate.index]: e.target.value })}
                          placeholder="Case and lid"
                          aria-invalid={tried && blank(jobNames[plate.index])}
                        />
                      </label>
                    )}
                    <ul className="mt-2 space-y-0.5 text-sm">
                      {plate.objects.flatMap((object) =>
                        object.parts.map((part) => (
                          <li key={`${object.id}/${part.id}`} className="flex items-center gap-2">
                            <Swatch colour={filament(part.slot ?? 1)?.colour} className="size-3" />
                            <span className="truncate text-muted">{part.name}</span>
                          </li>
                        )),
                      )}
                    </ul>
                  </div>
                </Card>
              </li>
            );
          })}
        </ul>
      </section>

      <section aria-labelledby="slots" className="mb-7">
        <h2 id="slots" className="font-display text-base font-semibold">Slots</h2>
        <p className="mb-2 text-sm text-muted">
          A slot is a role a filament plays, such as Body or Logo. The colors shown are only what this file was saved with; you choose real colors per print.
        </p>
        <Card>
          <ul className="divide-y divide-border">
            {needed.map((slot) => (
              <li key={slot} className="flex flex-wrap items-center gap-3 px-4 py-3">
                <Swatch colour={filament(slot)?.colour} className="size-6" />
                <div className="w-56 min-w-0">
                  <div className="text-sm">Filament {slot}</div>
                  <div className="truncate text-xs text-subtle" title={filament(slot)?.preset}>{filament(slot)?.preset ?? "not described in the file"}</div>
                </div>
                <label className="flex min-w-48 flex-1 items-center gap-2 text-sm">
                  <span className="sr-only">Name for filament {slot}'s slot</span>
                  <Input
                    value={slotNames[slot] ?? ""}
                    onChange={(e) => setSlotNames({ ...slotNames, [slot]: e.target.value })}
                    placeholder="Slot name, such as Body"
                    aria-invalid={tried && blank(slotNames[slot])}
                  />
                </label>
              </li>
            ))}
            {needed.length === 0 && <li className="px-4 py-3 text-muted">Keep a plate to see the slots it needs.</li>}
          </ul>
        </Card>
      </section>

      {atFoot && <div className="mb-4"><Notice tone="danger">{atFoot}</Notice></div>}
      <div className="flex items-center gap-3">
        <Button variant="primary" type="submit" disabled={busy}>
          {existing ? `Add as version ${existing.versions.length + 1}` : "Create project"}
        </Button>
        <Link to="/imports" className="text-sm text-muted hover:text-fg">Not now</Link>
      </div>
    </form>
  );
}
