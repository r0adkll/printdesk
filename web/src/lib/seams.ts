// Where an object's seam is hidden (D103): which corner is which on the plate, and the post that
// marks it in the model. The desktop app's rules and words, kept in step with shared/model/Seams.kt.
import type { Job, JobObject, JobSeam, ObjectShape, SeamCorner } from "@/lib/api";
import type { MeshPart } from "@/lib/solid";

/** Which way a corner points along the object's own x and y. */
export const toward = (corner: SeamCorner): [number, number] => [corner.startsWith("HIGH_X") ? 1 : -1, corner.endsWith("HIGH_Y") ? 1 : -1];

/** Where a point of the object is on the plate, as x, y and z. */
export const onPlate = ({ placement }: ObjectShape, x: number, y: number, z: number) =>
  [0, 1, 2].map((axis) => x * placement[axis] + y * placement[3 + axis] + z * placement[6 + axis] + placement[9 + axis]);

/** Anticlockwise from the plate's right-hand side. */
const DIRECTIONS = ["right", "back right", "back", "back left", "left", "front left", "front", "front right"];

/** Which corner it is to someone looking down at the plate from its front. */
export function cornerWords({ placement }: ObjectShape, corner: SeamCorner): string {
  const [x, y] = toward(corner);
  const angle = Math.atan2(x * placement[1] + y * placement[4], x * placement[0] + y * placement[3]);
  return DIRECTIONS[Math.floor((angle + 2 * Math.PI) / (Math.PI / 4) + 0.5) % 8];
}

/** The corner chosen for [object] of the job named [job], if one was. */
export const cornerOf = (seams: JobSeam[], job: string, object: JobObject) =>
  seams.find((seam) => seam.job === job && seam.objectName === object.name && seam.occurrence === object.occurrence)?.corner;

/** What the marks give as their slot, which is none of the project's. */
export const SEAM_MARK = "seam corner";
/** Half the post's width. */
const POST_MM = 0.8;
const FACES = [0, 2, 1, 0, 3, 2, 4, 5, 6, 4, 6, 7, 0, 1, 5, 0, 5, 4, 1, 2, 6, 1, 6, 5, 2, 3, 7, 2, 7, 6, 3, 0, 4, 3, 4, 7];

/** A thin post standing at each corner chosen for a seam, where the job's geometry has the object on its plate. */
export function seamMarks(job: Job, seams: JobSeam[]): MeshPart[] {
  return job.objects.flatMap((object) => {
    const shape = object.shape;
    const corner = cornerOf(seams, job.name, object);
    const at = shape?.corners.find((spot) => spot.corner === corner)?.at;
    if (!shape?.upright || !corner || !at) return [];
    // Just outside the surface, and a little taller than the object, so that it is seen from most sides.
    const x = at.x + toward(corner)[0] * POST_MM;
    const y = at.y + toward(corner)[1] * POST_MM;
    const points = [shape.low[2] - POST_MM, shape.high[2] + POST_MM].flatMap((z) =>
      [[-1, -1], [1, -1], [1, 1], [-1, 1]].flatMap(([dx, dy]) => onPlate(shape, x + dx * POST_MM, y + dy * POST_MM, z)));
    return [{ slotId: SEAM_MARK, vertices: new Float32Array(points), triangles: new Int32Array(FACES) }];
  });
}
