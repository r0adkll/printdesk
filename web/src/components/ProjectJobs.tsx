// The jobs made from one project, on its own page.
import { Button, Notice, SectionTitle } from "@/components/ui";
import { JobList } from "@/components/jobs";
import { useJobPages } from "@/lib/jobs";

const PAGE = 10;

export function ProjectJobs({ projectId }: { projectId: string }) {
  const { jobs, error, hasNextPage, fetchNextPage, isFetchingNextPage } = useJobPages({ projectId }, PAGE);
  return (
    <section aria-labelledby="project-jobs" className="mt-8 flex flex-col gap-2">
      <SectionTitle id="project-jobs">Jobs</SectionTitle>
      {error && <Notice tone="danger">{error.message}</Notice>}
      {jobs?.length === 0 && <p className="text-sm text-muted">No jobs yet. Make one from this project in the desktop app.</p>}
      {jobs && jobs.length > 0 && <JobList jobs={jobs} label="Jobs of this project" compact />}
      {hasNextPage && <Button className="self-start" onClick={() => void fetchNextPage()} disabled={isFetchingNextPage}>Load more</Button>}
    </section>
  );
}
