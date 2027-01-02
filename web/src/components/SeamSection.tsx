// Where each object of a plate has its seam hidden (D103, D120): an outline from above, with a dot
// to press at each corner. The desktop app's control, in its words.
import clsx from "clsx";
import type { Job, JobObject, JobSeam, ObjectShape, SeamCorner } from "@/lib/api";
import { cornerOf, cornerWords, onPlate, toward } from "@/lib/seams";
import { Button } from "@/components/ui";

const WIDE = 168;
const TALL = 132;
/** Room around the outline for the dots, which stand just outside the corners. */
const MARGIN = 22;
const OUT = 9;
const PRESS = 28;

/** [onSave] is given the object and its corner, or none to leave the seam as the file has it. */
export function SeamSection({ job, seams, onSave }: { job: Job; seams: JobSeam[]; onSave: (objectName: string, occurrence: number, corner: SeamCorner | null) => void }) {
  const lost = seams.filter((seam) => seam.job === job.name && !job.objects.some((object) => object.name === seam.objectName && object.occurrence === seam.occurrence));
  if (job.objects.length === 0 && lost.length === 0) return null;
  return (
    <section aria-labelledby="seam" className="flex flex-col gap-2 text-sm">
      <h3 id="seam" className="font-medium">Seam</h3>
      <p className="max-w-2xl text-muted">The seam is hidden at the chosen corner. Choosing one replaces any seam painting on that object from Bambu Studio.</p>
      <div className="flex flex-wrap gap-3">
        {job.objects.map((object) => (
          <ObjectSeam
            key={object.objectId} object={object}
            title={job.objects.filter((each) => each.name === object.name).length > 1 ? `${object.name} (${object.occurrence})` : object.name}
            chosen={cornerOf(seams, job.name, object)} onPick={(corner) => onSave(object.name, object.occurrence, corner)}
          />
        ))}
      </div>
      {job.objects.some((object) => object.shape) && <p className="text-xs text-subtle">Each is drawn as it sits on the plate, seen from above with the plate’s front at the bottom.</p>}
      {lost.map((seam) => (
        <div key={`${seam.objectName} ${seam.occurrence}`} className="flex flex-wrap items-center gap-2">
          <span className="text-warn">A corner is chosen for {seam.objectName}, which this version does not have.</span>
          <Button onClick={() => onSave(seam.objectName, seam.occurrence, null)}>Clear it</Button>
        </div>
      ))}
    </section>
  );
}

function ObjectSeam({ object, title, chosen, onPick }: { object: JobObject; title: string; chosen?: SeamCorner; onPick: (corner: SeamCorner | null) => void }) {
  const shape = object.shape;
  const words = chosen && shape ? cornerWords(shape, chosen) : null;
  return (
    <div role="group" aria-label={`Seam of ${title}`} className="flex w-48 flex-col gap-2 rounded-lg border border-border bg-raised p-3">
      <span className="truncate font-display font-semibold" title={title}>{title}</span>
      {!shape ? <p className="text-muted">The file has no geometry for it, so there is no corner to choose.</p>
        : !shape.upright ? <p className="text-muted">It lies on its side on the plate, so none of its corners prints upright.</p>
          : <Corners shape={shape} title={title} chosen={chosen} onPick={onPick} />}
      <span className={clsx("truncate", !chosen && "text-muted")}>{!chosen ? "As the file has it" : words ? words.charAt(0).toUpperCase() + words.slice(1) : "A corner is chosen"}</span>
      {/* Where there is no corner to press, this is only for taking back one chosen before. */}
      {(chosen || shape?.upright) && (
        <button
          type="button" aria-pressed={!chosen} aria-label={`No corner for ${title}`} onClick={() => chosen && onPick(null)}
          className={clsx("rounded-md border px-2.5 py-1 text-left", !chosen ? "border-accent text-accent" : "border-border hover:border-subtle")}
        >
          No corner
        </button>
      )}
    </div>
  );
}

/** The outline with its four dots. Everything is placed by where it is on the plate; only the scale is the picture's. */
function Corners({ shape, title, chosen, onPick }: { shape: ObjectShape; title: string; chosen?: SeamCorner; onPick: (corner: SeamCorner) => void }) {
  const edge = shape.outline.map((point) => onPlate(shape, point.x, point.y, shape.low[2]));
  if (edge.length === 0) return null;
  const xs = edge.map(([x]) => x);
  const ys = edge.map(([, y]) => y);
  const left = Math.min(...xs); const right = Math.max(...xs);
  const front = Math.min(...ys); const back = Math.max(...ys);
  const scale = Math.min((WIDE - 2 * MARGIN) / Math.max(right - left, 0.1), (TALL - 2 * MARGIN) / Math.max(back - front, 0.1));
  // From the picture's top left. The plate's y goes up the picture.
  const across = (x: number) => WIDE / 2 + (x - (left + right) / 2) * scale;
  const down = (y: number) => TALL / 2 - (y - (front + back) / 2) * scale;

  return (
    <div className="relative self-center" style={{ width: WIDE, height: TALL }}>
      <svg aria-hidden width={WIDE} height={TALL} className="absolute inset-0">
        <polygon points={edge.map(([x, y]) => `${across(x)},${down(y)}`).join(" ")} className="fill-hover stroke-muted" strokeWidth={1.5} strokeLinejoin="round" />
      </svg>
      {shape.corners.map(({ corner, at }) => {
        const on = corner === chosen;
        const [dirX, dirY] = toward(corner);
        const tip = onPlate(shape, at.x, at.y, shape.low[2]);
        const beyond = onPlate(shape, at.x + dirX, at.y + dirY, shape.low[2]);
        const dx = beyond[0] - tip[0]; const dy = beyond[1] - tip[1];
        const length = Math.max(Math.hypot(dx, dy), 1e-6);
        const label = `Seam at ${cornerWords(shape, corner)} of ${title}`;
        return (
          <button
            key={corner} type="button" aria-pressed={on} aria-label={label} title={cornerWords(shape, corner)} onClick={() => !on && onPick(corner)}
            className="group absolute flex items-center justify-center rounded-full"
            style={{ width: PRESS, height: PRESS, left: across(tip[0]) + (dx / length) * OUT - PRESS / 2, top: down(tip[1]) - (dy / length) * OUT - PRESS / 2 }}
          >
            <span className={clsx("rounded-full border-[1.5px]", on ? "size-3.5 border-accent bg-accent" : "size-[11px] border-muted bg-bg group-hover:border-fg")} />
          </button>
        );
      })}
    </div>
  );
}
