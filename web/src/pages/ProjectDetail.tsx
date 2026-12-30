import { useRef, useState } from "react";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { Link, useLocation, useNavigate, useParams } from "react-router";
import { CircleCheck } from "lucide-react";
import { api } from "@/lib/api";
import { Card, DeleteButton, Notice, PageHeader, Preview, SectionTitle, Select, Swatch } from "@/components/ui";
import { OptionsEditor } from "@/components/OptionsEditor";
import { Colorways } from "@/components/Colorways";

const DEFAULTS = "";

export function ProjectDetail() {
  const { id = "" } = useParams();
  // Set by the import page when a new version left something that no longer lines up.
  const toFix = (useLocation().state as { toFix?: string[] } | null)?.toFix ?? [];
  const queryClient = useQueryClient();
  const [colorway, setColorway] = useState(DEFAULTS);
  const project = useQuery({ queryKey: ["project", id], queryFn: () => api.project(id) });
  const colors = useQuery({ queryKey: ["colors"], queryFn: api.colors });
  const recipes = useQuery({ queryKey: ["recipes"], queryFn: api.recipes });
  const materials = useQuery({ queryKey: ["materials"], queryFn: api.materials });
  const [recipeRefusal, setRecipeRefusal] = useState<string | null>(null);
  const [deleteRefusal, setDeleteRefusal] = useState<string | null>(null);
  const navigate = useNavigate();
  async function remove() {
    try {
      await api.deleteProject(id);
      await queryClient.invalidateQueries({ queryKey: ["projects"] });
      navigate("/");
    } catch (e) {
      setDeleteRefusal(e instanceof Error ? e.message : "The project was not deleted.");
    }
  }
  const recipeChanges = useRef(Promise.resolve());
  const check = useQuery({
    queryKey: ["project", id, "resolve", colorway],
    queryFn: () => api.resolve(id, colorway === DEFAULTS ? {} : { colorway }),
  });
  const refresh = () => queryClient.invalidateQueries({ queryKey: ["project", id] });

  if (project.error) return <Notice tone="danger">{project.error.message}</Notice>;
  if (!project.data || !colors.data || !recipes.data || !materials.data) return null;

  // The server replaces every job's recipe at once, so each change starts from what the server
  // holds now, and changes made in quick succession are applied one after another.
  const setRecipe = (jobName: string, recipeId: string) => {
    recipeChanges.current = recipeChanges.current.then(async () => {
      setRecipeRefusal(null);
      try {
        const next = { ...(await api.project(id)).jobRecipes };
        if (recipeId === "") delete next[jobName];
        else next[jobName] = recipeId;
        await api.saveJobRecipes(id, next);
        await refresh();
      } catch (e) {
        setRecipeRefusal((e as Error).message);
      }
    });
  };

  const version = project.data.versions[project.data.versions.length - 1];
  const slotName = new Map(version.slots.map((slot) => [slot.id, slot.name]));
  const missing = check.data ? [...check.data.problems, ...check.data.settingsProblems] : [];
  // A colorway that was just deleted is no longer a valid thing to check.
  const chosen = project.data.colorways.some((saved) => saved.id === colorway) ? colorway : DEFAULTS;
  if (chosen !== colorway) setColorway(chosen);
  // Changes whenever a picture of this project might: its geometry, options, colorways or any color's shade.
  const stamp = JSON.stringify([version.id, project.data.options, project.data.colorways, colors.data.map((color) => color.hex)]);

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
        <div className="mb-2 flex flex-wrap items-end justify-between gap-3">
          <SectionTitle id="ready" detail="What would print, and anything still missing.">Ready to print?</SectionTitle>
          <label className="mb-2 flex items-center gap-2 text-sm text-muted">
            Check
            <Select value={chosen} onChange={(e) => setColorway(e.target.value)}>
              <option value={DEFAULTS}>the defaults</option>
              {project.data.colorways.map((saved) => <option key={saved.id} value={saved.id}>{saved.name}</option>)}
            </Select>
          </label>
        </div>
        <Card className="p-4">
          {check.error && <Notice tone="danger">{check.error.message}</Notice>}
          {check.data && (
            <>
              <div className="flex flex-wrap gap-x-8 gap-y-3">
                <Preview projectId={project.data.id} colorway={chosen === DEFAULTS ? null : chosen} stamp={stamp} alt={`${project.data.name} in these colors`} className="size-40 shrink-0" />
                <div>
                  <div className="mb-1 text-xs font-medium text-subtle">Jobs that print</div>
                  <ul className="space-y-1 text-sm">
                    {check.data.jobs.map((job) => (
                      <li key={job.jobId}>
                        {job.name}
                        {job.printer && <span className="text-muted"> on {job.printer.name}</span>}
                        {job.process && <div className="text-xs text-subtle">{job.process.name}, version {job.process.version}</div>}
                      </li>
                    ))}
                  </ul>
                  {check.data.jobs.length === 0 && <span className="text-sm text-muted">None</span>}
                </div>
                <div>
                  <div className="mb-1 text-xs font-medium text-subtle">Slots</div>
                  <ul className="space-y-0.5 text-sm">
                    {check.data.slots.map((slot) => (
                      <li key={slot.slotId} className="flex items-center gap-2">
                        <Swatch colour={slot.color?.hex} className="size-3.5" />
                        {slot.name}
                        <span className="text-muted">{slot.color?.name ?? "no color"}</span>
                      </li>
                    ))}
                  </ul>
                </div>
              </div>
              <div className="mt-4">
                {check.data.ready ? (
                  <Notice tone="ok"><span className="inline-flex items-center gap-2"><CircleCheck className="size-4" /> Everything this needs is set up.</span></Notice>
                ) : (
                  <>
                    <p className="text-muted">Not ready yet. Still to set up:</p>
                    <ul className="mt-1 list-disc space-y-0.5 pl-5">{missing.map((line) => <li key={line}>{line}</li>)}</ul>
                    <p className="mt-3 text-sm text-subtle">
                      Recipes are chosen per job below. <Link to="/materials" className="underline">Colors and materials</Link>,{" "}
                      <Link to="/recipes" className="underline">recipes</Link> and <Link to="/printers" className="underline">printers</Link> are under Setup.
                    </p>
                  </>
                )}
              </div>
            </>
          )}
        </Card>
      </section>

      {/* Remounted for a new version, whose slots and jobs may differ. */}
      <OptionsEditor key={version.id} project={project.data} version={version} colors={colors.data} materials={materials.data} onSaved={refresh} />
      <Colorways project={project.data} colors={colors.data} materials={materials.data} stamp={stamp} onChanged={refresh} />

      <section aria-labelledby="jobs" className="mb-7">
        <SectionTitle id="jobs" detail="Each job prints with a recipe: its process settings on each printer.">Jobs</SectionTitle>
        {recipeRefusal && <div className="mb-3"><Notice tone="danger">{recipeRefusal}</Notice></div>}
        {recipes.data.length === 0 && <p className="mb-3 text-sm text-muted">There are no recipes yet. <Link to="/recipes" className="text-fg underline">Add one</Link> to give these jobs their settings.</p>}
        <ul className="grid gap-4 md:grid-cols-2">
          {version.jobs.map((job) => (
            <li key={job.id}>
              <Card className="flex gap-4 p-3.5">
                <Preview projectId={project.data.id} jobId={job.id} colorway={chosen === DEFAULTS ? null : chosen} stamp={stamp} alt={job.name} className="size-28 shrink-0" />
                <div className="min-w-0">
                  <div className="font-medium">{job.name}</div>
                  <div className="text-sm text-subtle">Plate {job.plateIndex}</div>
                  <label className="mt-2 flex items-center gap-2 text-xs font-medium text-muted">
                    Recipe
                    <Select value={project.data.jobRecipes[job.name] ?? ""} onChange={(e) => setRecipe(job.name, e.target.value)} aria-label={`Recipe for ${job.name}`} className="h-8 min-w-0 max-w-56 font-normal">
                      <option value="">None</option>
                      {recipes.data.map((recipe) => <option key={recipe.id} value={recipe.id}>{recipe.name}</option>)}
                    </Select>
                  </label>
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

      <section className="mt-10 border-t border-border pt-5">
        {deleteRefusal && <div className="mb-3"><Notice tone="danger">{deleteRefusal}</Notice></div>}
        <div className="flex items-center justify-between gap-4">
          <div className="text-sm text-muted">Delete this project with every version, its options and its colorways. Colors, materials, recipes and printers stay.</div>
          <DeleteButton what={project.data.name} consequence="This cannot be undone." onDelete={() => void remove()} />
        </div>
      </section>
    </>
  );
}
