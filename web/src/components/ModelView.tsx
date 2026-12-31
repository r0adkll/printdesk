// A job as a model to turn (D84): drag turns it, the wheel zooms. Drawn on a canvas by lib/solid.
import clsx from "clsx";
import { useEffect, useRef, useState } from "react";
import { api } from "@/lib/api";
import { decodeMesh, Solid } from "@/lib/solid";

const START = { yaw: 0.6, pitch: 0.55, zoom: 1 };

/** [jobs] are the ones that print; [colors] gives each slot id its shade, as "#RRGGBB". [stamp] changes when the geometry might. */
export function ModelView({ projectId, jobs, colors, stamp, className }: { projectId: string; jobs: { jobId: string; name: string }[]; colors: Record<string, string | undefined>; stamp: string; className?: string }) {
  const [picked, setPicked] = useState<string | null>(null);
  const job = jobs.find((each) => each.jobId === picked) ?? jobs[0];
  const [solid, setSolid] = useState<Solid | null>(null);
  const [note, setNote] = useState<string | null>(null);
  const [view, setView] = useState(START);
  const canvas = useRef<HTMLCanvasElement>(null);
  const drag = useRef<{ x: number; y: number } | null>(null);

  useEffect(() => {
    let stale = false;
    setSolid(null);
    setNote(null);
    setView(START);
    if (!job) return;
    api.mesh(projectId, job.jobId)
      .then((pack) => { if (!stale) pack ? setSolid(new Solid(decodeMesh(pack))) : setNote("There is no model for this job."); })
      .catch((e: Error) => { if (!stale) setNote(e.message); });
    return () => { stale = true; };
  }, [projectId, job?.jobId, stamp]);

  // Drawn again whenever the model, the view or a color changes, at the canvas's own size on screen.
  const shades = solid?.slots.map((slot) => colors[slot]).join(",");
  useEffect(() => {
    const element = canvas.current;
    if (!element || !solid) return;
    const draw = () => {
      const scale = Math.min(2, window.devicePixelRatio || 1);
      const width = Math.round(element.clientWidth * scale);
      const height = Math.round(element.clientHeight * scale);
      if (width === 0 || height === 0) return;
      element.width = width;
      element.height = height;
      const rgb = solid.slots.map((slot) => parseInt((colors[slot] ?? "#8A8F98").replace("#", ""), 16));
      element.getContext("2d")?.putImageData(new ImageData(solid.render(width, height, view.yaw, view.pitch, view.zoom, rgb), width, height), 0, 0);
    };
    const frame = requestAnimationFrame(draw);
    const watch = new ResizeObserver(draw);
    watch.observe(element);
    return () => { cancelAnimationFrame(frame); watch.disconnect(); };
  }, [solid, view, shades]);

  // The wheel zooms the model, not the page; that needs a listener that is allowed to say so.
  useEffect(() => {
    const element = canvas.current;
    if (!element) return;
    const wheel = (e: WheelEvent) => { e.preventDefault(); setView((now) => ({ ...now, zoom: Math.min(12, Math.max(0.4, now.zoom * (1 - e.deltaY * 0.0015))) })); };
    element.addEventListener("wheel", wheel, { passive: false });
    return () => element.removeEventListener("wheel", wheel);
  }, [solid]);

  return (
    <div className={clsx("relative overflow-hidden rounded-xl border border-border bg-[#24272D]", className)}>
      {solid ? (
        <canvas
          ref={canvas} role="img" aria-label={`Model of ${job?.name ?? "the job"}, drag to turn`} className="size-full cursor-grab touch-none active:cursor-grabbing"
          onPointerDown={(e) => { drag.current = { x: e.clientX, y: e.clientY }; e.currentTarget.setPointerCapture(e.pointerId); }}
          onPointerUp={() => { drag.current = null; }}
          onPointerMove={(e) => {
            const from = drag.current;
            if (!from) return;
            const dx = e.clientX - from.x;
            const dy = e.clientY - from.y;
            drag.current = { x: e.clientX, y: e.clientY };
            setView((now) => ({ ...now, yaw: now.yaw - dx * 0.008, pitch: Math.min(1.5, Math.max(-1.5, now.pitch + dy * 0.008)) }));
          }}
        />
      ) : (
        <p className="absolute inset-0 flex items-center justify-center px-6 text-center text-sm text-muted">{note ?? (job ? "Loading the model…" : "Nothing prints with these choices.")}</p>
      )}
      <div className="absolute inset-x-2 top-2 flex flex-wrap items-center justify-end gap-1.5">
        {jobs.length > 1 && jobs.map((each) => (
          <button key={each.jobId} type="button" aria-pressed={each.jobId === job?.jobId} onClick={() => setPicked(each.jobId)} className={clsx("rounded-full border bg-bg/80 px-2.5 py-0.5 text-xs", each.jobId === job?.jobId ? "border-accent text-accent" : "border-border text-muted hover:text-fg")}>{each.name}</button>
        ))}
        {solid && <button type="button" onClick={() => setView(START)} className="rounded-full border border-border bg-bg/80 px-2.5 py-0.5 text-xs text-muted hover:text-fg">Reset view</button>}
      </div>
      {solid && <p className="pointer-events-none absolute bottom-2 left-3 text-xs text-subtle">Drag to turn · scroll to zoom</p>}
    </div>
  );
}
