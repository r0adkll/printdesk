// A job as a model to turn (D84): drag turns it, the wheel zooms. Drawn on a canvas by lib/solid,
// in the page or, expanded, in a dialog over most of the window.
import clsx from "clsx";
import { useEffect, useMemo, useRef, useState } from "react";
import { Maximize2, X } from "lucide-react";
import { api } from "@/lib/api";
import type { Job, JobSeam } from "@/lib/api";
import { SEAM_MARK, seamMarks } from "@/lib/seams";
import { decodeMesh, Solid } from "@/lib/solid";
import type { MeshPart } from "@/lib/solid";

const START = { yaw: 0.6, pitch: 0.55, zoom: 1 };
// The most pixels drawn along the canvas's long side. Drawing is done here in script, so while the
// model is moving it is kept low; once it has rested it is drawn once more, sharp (D93).
const MOVING_PIXELS = 1600;
const RESTING_PIXELS = 3200;
const REST_MS = 150;
/** The accent, as the post at a seam corner is drawn. */
const MARK_COLOR = "#c8f250";

type View = typeof START;

/**
 * [jobs] are the ones that print; [colors] gives each slot id its shade, as "#RRGGBB". [stamp] changes
 * when the geometry might. [plates] and [seams] say where to stand a post for a chosen seam corner.
 */
export function ModelView({ projectId, jobs, plates, seams, colors, stamp, className }: { projectId: string; jobs: { jobId: string; name: string }[]; plates: Job[]; seams: JobSeam[]; colors: Record<string, string | undefined>; stamp: string; className?: string }) {
  const [picked, setPicked] = useState<string | null>(null);
  const job = jobs.find((each) => each.jobId === picked) ?? jobs[0];
  const [parts, setParts] = useState<MeshPart[] | null>(null);
  const [note, setNote] = useState<string | null>(null);
  const [view, setView] = useState(START);
  const [expanded, setExpanded] = useState(false);
  const expand = useRef<HTMLButtonElement>(null);
  const wasExpanded = useRef(false);

  // Focus goes back to the button the dialog was opened with.
  useEffect(() => {
    if (wasExpanded.current && !expanded) expand.current?.focus();
    wasExpanded.current = expanded;
  }, [expanded]);

  useEffect(() => {
    let stale = false;
    setParts(null);
    setNote(null);
    setView(START);
    if (!job) return;
    api.mesh(projectId, job.jobId)
      .then((pack) => { if (!stale) pack ? setParts(decodeMesh(pack)) : setNote("There is no model for this plate."); })
      .catch((e: Error) => { if (!stale) setNote(e.message); });
    return () => { stale = true; };
  }, [projectId, job?.jobId, stamp]);

  // The posts are added here and not fetched: choosing a corner keeps the model and how it is turned.
  const plate = plates.find((each) => each.id === job?.jobId);
  const marks = plate ? seamMarks(plate, seams) : [];
  const marked = JSON.stringify(marks.map((mark) => Array.from(mark.vertices)));
  const solid = useMemo(() => (parts ? new Solid([...parts, ...marks]) : null), [parts, marked]);

  const chip = "rounded-full border bg-bg/80 px-2.5 py-0.5 text-xs";
  const stage = (
    <>
      {solid ? (
        <Canvas solid={solid} colors={{ ...colors, [SEAM_MARK]: MARK_COLOR }} view={view} onView={setView} label={`Model of ${job?.name ?? "the plate"}, drag to turn`} />
      ) : (
        <p className="absolute inset-0 flex items-center justify-center px-6 text-center text-sm text-muted">{note ?? (job ? "Loading the model…" : "Nothing prints with these choices.")}</p>
      )}
      <div className="absolute inset-x-2 top-2 flex flex-wrap items-center justify-end gap-1.5">
        {jobs.length > 1 && jobs.map((each) => (
          <button key={each.jobId} type="button" aria-pressed={each.jobId === job?.jobId} onClick={() => setPicked(each.jobId)} className={clsx(chip, each.jobId === job?.jobId ? "border-accent text-accent" : "border-border text-muted hover:text-fg")}>{each.name}</button>
        ))}
        {solid && <button type="button" onClick={() => setView(START)} className={clsx(chip, "border-border text-muted hover:text-fg")}>Reset view</button>}
        {solid && !expanded && <button ref={expand} type="button" aria-haspopup="dialog" onClick={() => setExpanded(true)} className={clsx(chip, "flex items-center gap-1 border-border text-muted hover:text-fg")}><Maximize2 aria-hidden className="size-3" />Expand</button>}
      </div>
      {solid && <p className="pointer-events-none absolute bottom-2 left-3 text-xs text-subtle">Drag to turn · scroll to zoom{solid.slots.includes(SEAM_MARK) && " · the green post is where the seam is hidden"}</p>}
    </>
  );
  const box = "relative overflow-hidden rounded-xl border border-border bg-[#24272D]";

  if (!expanded) return <div className={clsx(box, className)}>{stage}</div>;

  // The page keeps the model's place while the dialog has it, so nothing moves underneath.
  return (
    <>
      <div aria-hidden className={clsx(box, className)} />
      <div className="fixed inset-0 z-40 bg-black/50" onClick={() => setExpanded(false)} />
      {/* It can hold focus itself, so that Escape still works after the model has been dragged. */}
      <div role="dialog" aria-modal aria-label="3D model" tabIndex={-1} onKeyDown={(e) => { if (e.key === "Escape") { e.preventDefault(); setExpanded(false); } }} className="fixed inset-x-[5vw] inset-y-[5vh] z-50 flex flex-col rounded-2xl border border-border bg-bg shadow-2xl outline-none">
        <div className="flex items-center gap-3 border-b border-border px-5 py-3.5">
          <span className="min-w-0 flex-1 truncate font-display font-semibold">{job?.name ?? "3D model"}</span>
          <button type="button" autoFocus onClick={() => setExpanded(false)} aria-label="Close" className="rounded-md border border-border p-1 text-muted hover:text-fg"><X className="size-4" /></button>
        </div>
        <div className={clsx(box, "m-3 min-h-0 flex-1")}>{stage}</div>
      </div>
    </>
  );
}

/** The model itself, drawn at the size the canvas has on screen, and turned and zoomed by the pointer. */
function Canvas({ solid, colors, view, onView, label }: { solid: Solid; colors: Record<string, string | undefined>; view: View; onView: React.Dispatch<React.SetStateAction<View>>; label: string }) {
  const canvas = useRef<HTMLCanvasElement>(null);
  const drag = useRef<{ x: number; y: number } | null>(null);
  // While the pointer holds the model it is not at rest, even when nothing moves.
  const [held, setHeld] = useState(false);
  const release = () => { drag.current = null; setHeld(false); };

  // Drawn again whenever the model, the view, a color or the canvas's size on screen changes: at
  // once and cheaply, then sharply if nothing else has changed for a moment. The observer reports
  // once as soon as it starts watching, which is the first drawing.
  const shades = solid.slots.map((slot) => colors[slot]).join(",");
  useEffect(() => {
    const element = canvas.current;
    if (!element) return;
    let timer: number | undefined;
    let frame: number | undefined;
    const sizeFor = (most: number) => {
      const scale = Math.min(2, window.devicePixelRatio || 1, most / Math.max(element.clientWidth, element.clientHeight));
      return { width: Math.round(element.clientWidth * scale), height: Math.round(element.clientHeight * scale) };
    };
    const draw = ({ width, height }: { width: number; height: number }) => {
      if (!(width > 0 && height > 0)) return;
      element.width = width;
      element.height = height;
      const rgb = solid.slots.map((slot) => parseInt((colors[slot] ?? "#8A8F98").replace("#", ""), 16));
      element.getContext("2d")?.putImageData(new ImageData(solid.render(width, height, view.yaw, view.pitch, view.zoom, rgb), width, height), 0, 0);
    };
    const cancel = () => {
      window.clearTimeout(timer);
      if (frame !== undefined) cancelAnimationFrame(frame);
    };
    const redraw = () => {
      cancel();
      const moving = sizeFor(MOVING_PIXELS);
      draw(moving);
      if (held) return;
      timer = window.setTimeout(() => {
        frame = requestAnimationFrame(() => {
          const sharp = sizeFor(RESTING_PIXELS);
          if (sharp.width !== moving.width || sharp.height !== moving.height) draw(sharp);
        });
      }, REST_MS);
    };
    const watch = new ResizeObserver(redraw);
    watch.observe(element);
    return () => { watch.disconnect(); cancel(); };
  }, [solid, view, shades, held]);

  // The wheel zooms the model, not the page; that needs a listener that is allowed to say so.
  useEffect(() => {
    const element = canvas.current;
    if (!element) return;
    const wheel = (e: WheelEvent) => { e.preventDefault(); onView((now) => ({ ...now, zoom: Math.min(12, Math.max(0.4, now.zoom * (1 - e.deltaY * 0.0015))) })); };
    element.addEventListener("wheel", wheel, { passive: false });
    return () => element.removeEventListener("wheel", wheel);
  }, [onView]);

  return (
    <canvas
      ref={canvas} role="img" aria-label={label} className="absolute inset-0 size-full cursor-grab touch-none active:cursor-grabbing"
      onPointerDown={(e) => { drag.current = { x: e.clientX, y: e.clientY }; setHeld(true); e.currentTarget.setPointerCapture(e.pointerId); }}
      onPointerUp={release}
      onLostPointerCapture={release}
      onPointerMove={(e) => {
        const from = drag.current;
        if (!from) return;
        const dx = e.clientX - from.x;
        const dy = e.clientY - from.y;
        drag.current = { x: e.clientX, y: e.clientY };
        onView((now) => ({ ...now, yaw: now.yaw - dx * 0.008, pitch: Math.min(1.5, Math.max(-1.5, now.pitch + dy * 0.008)) }));
      }}
    />
  );
}
