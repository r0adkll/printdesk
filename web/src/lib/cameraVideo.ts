// Plays a camera's video (D121) from the pieces the server sends, close to the moment they come.

/** Safari on the iPhone has its own kind of MediaSource only. */
type SourceKind = typeof MediaSource;
const sourceKind = (): SourceKind | undefined =>
  (window as { ManagedMediaSource?: SourceKind }).ManagedMediaSource ?? (window as { MediaSource?: SourceKind }).MediaSource;

const typeOf = (codec: string) => `video/mp4; codecs="${codec}"`;

/** How far the picture may fall behind before it is played a little faster, and before it jumps, in seconds. */
const HURRY_AT = 0.8;
const JUMP_AT = 3;
/** How close to the newest it lands then. */
const LAND_AT = 0.2;
const KEEP = 15;
/** More pieces than can wait for a player that works. */
const MOST_WAITING = 600;

export class CameraPlayer {
  private source: MediaSource | null = null;
  private buffer: SourceBuffer | null = null;
  private url: string | null = null;
  private codec = "";
  private waiting: ArrayBuffer[] = [];
  private broken = false;

  constructor(private readonly video: HTMLVideoElement, private readonly onFailed: (why: string) => void) {
    video.addEventListener("error", this.failed);
  }

  /** To be called when video with [codec] is about to come, also when it comes again. */
  begin(codec: string) {
    this.waiting = [];
    if (this.source && this.codec === codec && !this.broken) return;
    this.drop();
    this.broken = false;
    this.codec = codec;
    const Source = sourceKind();
    if (!Source?.isTypeSupported(typeOf(codec))) {
      this.broken = true;
      return this.onFailed("This browser cannot play the camera's video.");
    }
    const source = new Source();
    this.source = source;
    source.addEventListener("sourceopen", () => {
      if (this.source !== source || this.buffer) return;
      this.buffer = source.addSourceBuffer(typeOf(codec));
      this.buffer.addEventListener("updateend", this.step);
      this.step();
    });
    // Without this the iPhone's kind never opens.
    this.video.disableRemotePlayback = true;
    this.url = URL.createObjectURL(source);
    this.video.src = this.url;
  }

  add(part: ArrayBuffer) {
    if (this.broken) return;
    this.waiting.push(part);
    if (this.waiting.length > MOST_WAITING) return this.failed();
    this.step();
  }

  close() {
    this.video.removeEventListener("error", this.failed);
    this.drop();
  }

  private readonly failed = () => {
    if (this.broken || !this.source) return;
    this.broken = true;
    this.waiting = [];
    this.onFailed("The camera's video could not be played.");
  };

  private readonly step = () => {
    const buffer = this.buffer;
    if (!buffer || buffer.updating || this.broken) return;
    try {
      this.keepUp(buffer);
      const start = buffer.buffered.length ? buffer.buffered.start(0) : 0;
      // What was played is let go of, as it would only pile up.
      if (this.video.currentTime - start > 2 * KEEP) return buffer.remove(0, this.video.currentTime - KEEP);
      const next = this.waiting.shift();
      if (next) buffer.appendBuffer(next);
    } catch {
      this.failed();
    }
  };

  private keepUp({ buffered }: SourceBuffer) {
    if (!buffered.length) return;
    const last = buffered.length - 1;
    const end = buffered.end(last);
    const behind = end - this.video.currentTime;
    // After a break there is a hole that would never be filled.
    if (this.video.currentTime < buffered.start(last) || behind > JUMP_AT) this.video.currentTime = Math.max(buffered.start(last), end - LAND_AT);
    this.video.playbackRate = behind > HURRY_AT ? 1.1 : 1;
    // It is without sound, so it may begin by itself. Where it may not after all, the newest picture still shows.
    if (this.video.paused) void this.video.play().catch(() => undefined);
  }

  private drop() {
    this.buffer?.removeEventListener("updateend", this.step);
    this.buffer = null;
    this.source = null;
    if (!this.url) return;
    URL.revokeObjectURL(this.url);
    this.url = null;
    this.video.removeAttribute("src");
    this.video.load();
  }
}
