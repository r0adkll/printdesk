import { useQuery } from "@tanstack/react-query";
import { Navigate, Route, Routes } from "react-router";
import { ApiFailure, api } from "@/lib/api";
import { Shell } from "@/components/Shell";
import { SignIn } from "@/pages/SignIn";
import { Projects } from "@/pages/Projects";
import { ProjectDetail } from "@/pages/ProjectDetail";
import { Jobs } from "@/pages/Jobs";
import { JobDetail } from "@/pages/JobDetail";
import { Imports } from "@/pages/Imports";
import { Tokens } from "@/pages/Tokens";
import { Presets, Printers, Recipes } from "@/pages/Setup";
import { Materials } from "@/pages/Materials";
import { Machines } from "@/pages/Machines";
import { ImportReview } from "@/pages/ImportReview";
import { Notice } from "@/components/ui";
import { LiveProvider } from "@/lib/live";

export default function App() {
  const me = useQuery({ queryKey: ["me"], queryFn: api.me });

  if (me.isPending) return null;
  if (me.error instanceof ApiFailure && me.error.status === 401) return <SignIn />;
  if (me.error) {
    return (
      <div className="mx-auto max-w-md p-10">
        <Notice tone="danger">Printdesk could not reach its server. {me.error.message}</Notice>
      </div>
    );
  }

  return (
    <LiveProvider via={me.data.via}>
      <Shell me={me.data}>
        <Routes>
          <Route path="/" element={<Navigate to="/projects" replace />} />
          <Route path="/projects" element={<Projects />} />
          <Route path="/projects/:id" element={<ProjectDetail />} />
          <Route path="/jobs" element={<Jobs />} />
          <Route path="/jobs/:id" element={<JobDetail />} />
          {/* Colors live with their materials now; old links land on the ones that have none. */}
          <Route path="/colors" element={<Navigate to="/materials?view=loose" replace />} />
          <Route path="/materials" element={<Materials />} />
          <Route path="/recipes" element={<Recipes />} />
          <Route path="/printers" element={<Printers />} />
          <Route path="/machines" element={<Machines />} />
          <Route path="/presets" element={<Presets />} />
          <Route path="/tokens" element={<Tokens />} />
          <Route path="/imports" element={<Imports />} />
          <Route path="/imports/:id" element={<ImportReview />} />
          <Route path="*" element={<Notice tone="warn">There is no page at this address.</Notice>} />
        </Routes>
      </Shell>
    </LiveProvider>
  );
}
