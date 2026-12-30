import { useQuery } from "@tanstack/react-query";
import { Link } from "react-router";
import { FileUp } from "lucide-react";
import { api, jobPicture } from "@/lib/api";
import { Card, Notice, PageHeader, Picture } from "@/components/ui";

const count = (n: number, one: string, many: string) => `${n} ${n === 1 ? one : many}`;

export function Projects() {
  const projects = useQuery({ queryKey: ["projects"], queryFn: api.projects });
  const importLink = (
    <Link to="/imports" className="inline-flex h-9 items-center gap-2 rounded-lg bg-accent px-3.5 text-sm font-medium text-accent-fg hover:brightness-110">
      <FileUp className="size-4" />
      Import a slicer file
    </Link>
  );

  return (
    <>
      <PageHeader title="Projects" actions={projects.data?.length ? importLink : undefined} />
      {projects.error && <Notice tone="danger">{projects.error.message}</Notice>}

      {projects.data?.length === 0 && (
        <Card className="flex flex-col items-center gap-4 px-6 py-14 text-center">
          <p className="max-w-sm text-muted">
            No projects yet. A project starts from a slicer file: Printdesk reads its plates, parts and filaments, and you name what matters.
          </p>
          {importLink}
        </Card>
      )}

      <ul className="grid grid-cols-[repeat(auto-fill,minmax(15rem,1fr))] gap-4">
        {projects.data?.map((project) => {
          const version = project.versions[project.versions.length - 1];
          return (
            <li key={project.id}>
              <Link to={`/projects/${project.id}`} className="block rounded-xl border border-border bg-raised transition-colors hover:border-subtle">
                <Picture path={jobPicture(project.id, version.jobs[0].id)} alt={project.name} className="aspect-[4/3] rounded-b-none" />
                <div className="p-3.5">
                  <div className="truncate font-medium">{project.name}</div>
                  <div className="mt-0.5 text-sm text-muted">
                    {count(version.jobs.length, "job", "jobs")} · {count(version.slots.length, "slot", "slots")} · v{version.number}
                  </div>
                </div>
              </Link>
            </li>
          );
        })}
      </ul>
    </>
  );
}
