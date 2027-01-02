import { useRef, useState } from "react";
import type { DragEvent } from "react";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { Link, useNavigate } from "react-router";
import clsx from "clsx";
import { FileUp } from "lucide-react";
import { api } from "@/lib/api";
import { reread } from "@/lib/fresh";
import { Card, Notice, PageHeader } from "@/components/ui";

export function Imports() {
  const drafts = useQuery({ queryKey: ["imports"], queryFn: api.imports });
  const queryClient = useQueryClient();
  const navigate = useNavigate();
  const picker = useRef<HTMLInputElement>(null);
  const [over, setOver] = useState(false);
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const upload = async (file: File | undefined) => {
    if (!file) return;
    setBusy(true);
    setError(null);
    try {
      const draft = await api.upload(file);
      await reread(queryClient, ["imports"]);
      navigate(`/imports/${draft.id}`);
    } catch (e) {
      setError(`${file.name} was not imported: ${(e as Error).message}`);
    } finally {
      setBusy(false);
    }
  };
  const drop = (event: DragEvent) => {
    event.preventDefault();
    setOver(false);
    void upload(event.dataTransfer.files[0]);
  };

  const waiting = drafts.data?.filter((draft) => !draft.confirmed) ?? [];

  return (
    <>
      <PageHeader title="Import" detail="Start a project, or a new version of one, from a Bambu Studio or Orca Slicer project file." />

      <button
        type="button"
        onClick={() => picker.current?.click()}
        onDragOver={(e) => { e.preventDefault(); setOver(true); }}
        onDragLeave={() => setOver(false)}
        onDrop={drop}
        disabled={busy}
        className={clsx(
          "flex w-full flex-col items-center gap-2 rounded-xl border-2 border-dashed px-6 py-12 text-center transition-colors",
          over ? "border-accent bg-accent/5" : "border-border hover:border-subtle",
        )}
      >
        <FileUp className="size-7 text-muted" />
        <span className="font-medium">{busy ? "Reading the file…" : "Drop a .3mf or .stl file here, or choose one"}</span>
        <span className="text-sm text-muted">The file is kept as uploaded. Its print settings are not imported: those come from your presets.</span>
      </button>
      <input ref={picker} type="file" accept=".3mf,.stl" className="sr-only" tabIndex={-1} aria-label="Slicer file" onChange={(e) => { void upload(e.target.files?.[0]); e.target.value = ""; }} />

      {error && <div className="mt-4"><Notice tone="danger">{error}</Notice></div>}
      {drafts.error && <div className="mt-4"><Notice tone="danger">{drafts.error.message}</Notice></div>}

      {waiting.length > 0 && (
        <section aria-labelledby="waiting" className="mt-8">
          <h2 id="waiting" className="mb-2 font-display text-base font-semibold">Waiting for review</h2>
          <Card>
            <ul className="divide-y divide-border">
              {waiting.map((draft) => (
                <li key={draft.id}>
                  <Link to={`/imports/${draft.id}`} className="flex items-center justify-between gap-4 px-4 py-3 hover:bg-hover">
                    <span className="truncate font-medium">{draft.sourceName}</span>
                    <span className="shrink-0 text-sm text-muted">
                      {draft.plates.length} {draft.plates.length === 1 ? "plate" : "plates"} · {new Date(draft.createdAtEpochMillis).toLocaleString()}
                    </span>
                  </Link>
                </li>
              ))}
            </ul>
          </Card>
        </section>
      )}
    </>
  );
}
