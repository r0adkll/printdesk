// A job's geometry, and drawing it from any side (D84). The same pack and the same way of drawing
// as the desktop app: every triangle filled in its slot's color, lit from over the viewer's
// shoulder, nearest surface winning. No graphics library is needed for it.

export interface MeshPart { slotId: string; vertices: Float32Array; triangles: Int32Array }

/** Reads the server's pack: "PDM1", the parts, each with its slot id, vertices and triangles. Throws when it is not one. */
export function decodeMesh(buffer: ArrayBuffer): MeshPart[] {
  const view = new DataView(buffer);
  let at = 0;
  const int = () => { const value = view.getInt32(at, true); at += 4; return value; };
  if (buffer.byteLength < 8 || int() !== 0x314d4450) throw new Error("not a model");
  const parts: MeshPart[] = [];
  const count = int();
  for (let p = 0; p < count; p++) {
    const length = int();
    const slotId = new TextDecoder().decode(new Uint8Array(buffer, at, length));
    at += length;
    const vertices = int();
    const triangles = int();
    // Copied out, as the numbers do not sit on a four-byte boundary in the pack.
    const points = new Float32Array(buffer.slice(at, at + vertices * 12));
    at += vertices * 12;
    const corners = new Int32Array(buffer.slice(at, at + triangles * 12));
    at += triangles * 12;
    parts.push({ slotId, vertices: points, triangles: corners });
  }
  return parts;
}

export class Solid {
  /** The slots that have geometry, in the order colors are given to render. */
  readonly slots: string[];
  readonly triangles: number;
  private readonly x: Float32Array;
  private readonly y: Float32Array;
  private readonly z: Float32Array;
  private readonly corners: Int32Array;
  private readonly slotOf: Int32Array;
  private readonly radius: number;

  constructor(parts: MeshPart[]) {
    this.slots = [...new Set(parts.map((part) => part.slotId))];
    const count = parts.reduce((sum, part) => sum + part.vertices.length / 3, 0);
    this.triangles = parts.reduce((sum, part) => sum + part.triangles.length / 3, 0);
    this.x = new Float32Array(count); this.y = new Float32Array(count); this.z = new Float32Array(count);
    this.corners = new Int32Array(this.triangles * 3);
    this.slotOf = new Int32Array(this.triangles);
    let v = 0;
    let t = 0;
    for (const part of parts) {
      const base = v;
      for (let i = 0; i < part.vertices.length; i += 3) { this.x[v] = part.vertices[i]; this.y[v] = part.vertices[i + 1]; this.z[v] = part.vertices[i + 2]; v++; }
      const slot = this.slots.indexOf(part.slotId);
      for (let i = 0; i < part.triangles.length; i += 3) {
        this.corners[t * 3] = base + part.triangles[i]; this.corners[t * 3 + 1] = base + part.triangles[i + 1]; this.corners[t * 3 + 2] = base + part.triangles[i + 2];
        this.slotOf[t++] = slot;
      }
    }
    // Centred on the middle of its box, so it turns about itself.
    for (const axis of [this.x, this.y, this.z]) {
      let low = Infinity; let high = -Infinity;
      for (const value of axis) { if (value < low) low = value; if (value > high) high = value; }
      const middle = (low + high) / 2;
      for (let i = 0; i < axis.length; i++) axis[i] -= middle;
    }
    let far = 0;
    for (let i = 0; i < count; i++) far = Math.max(far, this.x[i] ** 2 + this.y[i] ** 2 + this.z[i] ** 2);
    this.radius = Math.max(1, Math.sqrt(far));
  }

  /**
   * Draws the model into RGBA pixels, width by height; what it does not cover is left clear. Yaw
   * turns it about its upright axis and pitch tips its top toward the viewer, in radians; zoom 1
   * fits it in view. Colors are RGB numbers, one per slot in the order of slots.
   */
  render(width: number, height: number, yaw: number, pitch: number, zoom: number, colors: number[]): Uint8ClampedArray<ArrayBuffer> {
    const pixels = new Uint8ClampedArray(width * height * 4);
    const depth = new Float32Array(width * height).fill(Infinity);
    const cy = Math.cos(yaw); const sy = Math.sin(yaw); const cp = Math.cos(pitch); const sp = Math.sin(pitch);
    const scale = (Math.min(width, height) / (2 * this.radius)) * 0.92 * zoom;
    const n = this.x.length;
    const px = new Float32Array(n); const py = new Float32Array(n); const pd = new Float32Array(n);
    for (let i = 0; i < n; i++) {
      const x1 = this.x[i] * cy - this.y[i] * sy;
      const y1 = this.x[i] * sy + this.y[i] * cy;
      px[i] = width / 2 + x1 * scale;
      py[i] = height / 2 - (y1 * sp + this.z[i] * cp) * scale;
      pd[i] = (y1 * cp - this.z[i] * sp) * scale;
    }
    const lx = -0.35; const ly = -0.45; const ld = -0.82;
    for (let t = 0; t < this.slotOf.length; t++) {
      const a = this.corners[t * 3]; const b = this.corners[t * 3 + 1]; const c = this.corners[t * 3 + 2];
      const ax = px[a]; const ay = py[a]; const bx = px[b]; const by = py[b]; const cx = px[c]; const cyy = py[c];
      const area = (bx - ax) * (cyy - ay) - (by - ay) * (cx - ax);
      if (area === 0) continue;
      const left = Math.max(0, Math.floor(Math.min(ax, bx, cx))); const right = Math.min(width - 1, Math.floor(Math.max(ax, bx, cx)) + 1);
      const top = Math.max(0, Math.floor(Math.min(ay, by, cyy))); const bottom = Math.min(height - 1, Math.floor(Math.max(ay, by, cyy)) + 1);
      if (left > right || top > bottom) continue;
      // How squarely the face meets the light; either side counts, as parts are not always wound alike.
      const ux = bx - ax; const uy = by - ay; const ud = pd[b] - pd[a];
      const vx = cx - ax; const vy = cyy - ay; const vd = pd[c] - pd[a];
      const nx = uy * vd - ud * vy; const ny = ud * vx - ux * vd; const nd = ux * vy - uy * vx;
      const length = Math.sqrt(nx * nx + ny * ny + nd * nd);
      const lit = 0.32 + 0.68 * (length === 0 ? 0 : Math.abs(nx * lx + ny * ly + nd * ld) / length);
      const rgb = colors[this.slotOf[t]] ?? 0x8a8f98;
      // A little light of its own on every face, so that a black part still shows its shape.
      const glow = 30 * lit;
      const r = ((rgb >> 16) & 255) * lit + glow; const g = ((rgb >> 8) & 255) * lit + glow; const bl = (rgb & 255) * lit + glow;
      const inverse = 1 / area;
      for (let row = top; row <= bottom; row++) {
        const yy = row + 0.5;
        for (let column = left; column <= right; column++) {
          const xx = column + 0.5;
          const w0 = ((bx - xx) * (cyy - yy) - (by - yy) * (cx - xx)) * inverse;
          const w1 = ((cx - xx) * (ay - yy) - (cyy - yy) * (ax - xx)) * inverse;
          const w2 = 1 - w0 - w1;
          if (w0 < 0 || w1 < 0 || w2 < 0) continue;
          const d = w0 * pd[a] + w1 * pd[b] + w2 * pd[c];
          const at = row * width + column;
          if (d < depth[at]) { depth[at] = d; pixels[at * 4] = r; pixels[at * 4 + 1] = g; pixels[at * 4 + 2] = bl; pixels[at * 4 + 3] = 255; }
        }
      }
    }
    return pixels;
  }
}
