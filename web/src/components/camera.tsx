// A machine's camera (D121): a still on its card, the live view that opens from it, and its switch under Setup.
import { useEffect, useRef, useState } from "react";
import type { ReactNode } from "react";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import clsx from "clsx";
import { Camera as CameraIcon, CameraOff, Check, CircleDashed, LoaderCircle, Play, RefreshCw, TriangleAlert } from "lucide-react";
import { api } from "@/lib/api";
import type { Camera, Machine } from "@/lib/api";
import { Button, Notice } from "@/components/ui";
import { Running, StandPill } from "@/components/machineCards";
import { Panel } from "@/components/serverSend";
import { cameraKeys, cameraWords, canTryAgain, isTrouble, useCamera, useCameraFeed, useObjectUrl, useOnScreen, useStill } from "@/lib/camera";
import { CameraPlayer } from "@/lib/cameraVideo";
import { jobKeys, useActiveJobs } from "@/lib/jobs";
import { useLive } from "@/lib/live";
import { isBusy, problemWords, standOf, useMachineStatuses, workOf } from "@/lib/machines";
import { moment, useNow } from "@/lib/times";

const SLOW = "Slow feed, about 1 frame a second";

/** A still, which is a video of one picture where the printer sends video: the server never decodes it. */
const Still = ({ url, isVideo, label }: { url: string; isVideo: boolean; label: string }) => (isVideo
  ? <video src={url} aria-label={label} muted playsInline autoPlay disablePictureInPicture className="size-full object-contain" />
  : <img src={url} alt={label} className="size-full object-contain" />);

/** The newest still on a machine's card. Pressing it opens the live view. */
export function CameraStill({ machine }: { machine: Machine }) {
  const [open, setOpen] = useState(false);
  const root = useRef<HTMLDivElement>(null);
  const shown = useOnScreen(root);
  const still = useStill(machine.id, shown && !open);
  const now = useNow();
  return (
    <div ref={root} className="border-t border-border">
      <button type="button" onClick={() => setOpen(true)} aria-label={`Watch ${machine.name}`} className="group relative block aspect-video w-full overflow-hidden bg-black text-left text-white">
        {still.url ? <Still url={still.url} isVideo={still.isVideo} label={`What the camera of ${machine.name} saw`} />
          : (
            <span className="flex size-full flex-col items-center justify-center gap-1.5 px-6 pb-6 text-center text-xs text-white/75">
              {still.why ? <CameraOff aria-hidden className="size-5" /> : <CameraIcon aria-hidden className="size-5" />}
              {still.why ?? (still.asking ? "Getting a picture…" : "No picture yet")}
            </span>
          )}
        {still.url && <span aria-hidden className="absolute inset-0 m-auto flex size-12 items-center justify-center rounded-full bg-black/60 group-hover:bg-black/80"><Play className="size-5 fill-current" /></span>}
        <span className="absolute inset-x-0 bottom-0 flex items-center justify-between gap-2 bg-black/60 px-3 py-1 text-xs">
          <span>{still.takenAt != null && `Picture taken ${moment(still.takenAt, now)}`}</span>
          <span className="font-medium">Watch</span>
        </span>
      </button>
      {open && <CameraDialog machine={machine} onClose={() => setOpen(false)} />}
    </div>
  );
}

/** The live view, with what the machine is at below it. */
export function CameraDialog({ machine, onClose }: { machine: Machine; onClose: () => void }) {
  const live = useLive();
  const now = useNow();
  const [query] = useMachineStatuses([machine.id]);
  const active = useActiveJobs();
  const ended = useQuery({ queryKey: jobKeys.ended, queryFn: () => api.endedPrints() });
  const status = query.data;
  const state = status?.problem ? null : status?.state;
  const work = workOf(machine.id, status, active.data ?? [], ended.data ?? []);
  return (
    <Panel wide title={machine.name} onClose={onClose} buttons={<Button onClick={onClose}>Close</Button>}>
      {/* A browser cannot send an API token with a WebSocket. */}
      {live === "off" ? <StillsOnly machine={machine} /> : <LiveView machine={machine} />}
      <div className="flex items-start justify-between gap-4">
        <div className="min-w-0">
          {status && state && isBusy(state) ? <Running status={status} state={state} work={work.running} known={active.data !== undefined} now={now} live={live === "live"} />
            : <p className="text-muted">{status?.problem ? problemWords[status.problem.kind] : state ? "Nothing printing." : "Asking how it is…"}</p>}
        </div>
        <StandPill stand={standOf(status, query.isError)} percent={state?.progressPercent} />
      </div>
    </Panel>
  );
}

const Screen = ({ children }: { children: ReactNode }) => <div className="relative flex aspect-video w-full shrink-0 items-center justify-center overflow-hidden rounded-lg bg-black text-white">{children}</div>;

/** Words over the picture, or in place of one. */
function Over({ title, children, busy }: { title: string; children?: ReactNode; busy?: boolean }) {
  return (
    <div role="status" className="absolute inset-0 flex flex-col items-center justify-center gap-2 overflow-y-auto bg-black/70 px-6 py-4 text-center text-sm">
      {busy && <LoaderCircle aria-hidden className="size-5 animate-spin" />}
      <p className="font-medium">{title}</p>
      {children}
    </div>
  );
}

function LiveView({ machine }: { machine: Machine }) {
  const client = useQueryClient();
  const [picture, setPicture] = useState<Blob | null>(null);
  const [asking, setAsking] = useState(false);
  const screen = useRef<HTMLVideoElement>(null);
  const player = useRef<CameraPlayer | null>(null);
  const [plays, setPlays] = useState(false);
  const [unplayable, setUnplayable] = useState<string | null>(null);
  const feed = useCameraFeed(
    machine.id, true,
    (part) => player.current ? player.current.add(part) : setPicture(new Blob([part], { type: "image/jpeg" })),
    (codec) => {
      setUnplayable(null);
      player.current ??= new CameraPlayer(screen.current!, setUnplayable);
      player.current.begin(codec);
    },
  );
  useEffect(() => () => { player.current?.close(); player.current = null; }, []);
  const still = useStill(machine.id, false);
  const url = useObjectUrl(picture);
  const { camera, cut } = feed;
  // The card shows the newest when this closes.
  useEffect(() => () => void client.invalidateQueries({ queryKey: cameraKeys.still(machine.id) }), [client, machine.id]);

  const again = async () => {
    setAsking(true);
    try {
      // This alone has the server try what the printer had refused.
      if (camera && isTrouble(camera.state)) await api.testCamera(machine.id);
    } catch {
      // The connection says what is wrong.
    } finally {
      setAsking(false);
      feed.again();
    }
  };
  const state = camera?.state;
  return (
    <div className="flex flex-col gap-1.5">
      <Screen>
        {url ? <img src={url} alt={`What the camera of ${machine.name} sees`} className="size-full object-contain" />
          : still.url && !plays && <Still url={still.url} isVideo={still.isVideo} label={`What the camera of ${machine.name} saw`} />}
        <video ref={screen} aria-hidden={!plays} onLoadedData={() => setPlays(true)} aria-label={`What the camera of ${machine.name} sees`} muted playsInline disablePictureInPicture className={clsx("absolute inset-0 size-full object-contain", !plays && "opacity-0")} />
        {asking || (!cut && (!camera || state === "CONNECTING")) ? <Over busy title="Connecting to the camera…" />
          : cut ? <Over busy title="Lost the connection to the server">Trying again…</Over>
          : unplayable && state === "LIVE" ? <Over title={unplayable}><Button onClick={() => void again()}><RefreshCw aria-hidden className="size-4" /> Try again</Button></Over>
          : camera && state !== "LIVE" && (
            <Over title={cameraWords[camera.state]}>
              <p className="max-w-prose text-white/80">{camera.message}</p>
              {state === "OFF_ON_PRINTER" && <p className="max-w-prose text-white/80">{camera.needs}</p>}
              {state === "PAUSED" && <Button onClick={() => void again()}><Play aria-hidden className="size-4" /> Keep watching</Button>}
              {canTryAgain(camera.state) && <Button onClick={() => void again()}><RefreshCw aria-hidden className="size-4" /> Try again</Button>}
            </Over>
          )}
      </Screen>
      {state === "LIVE" && !cut && !unplayable && <p className="text-xs text-muted">{camera?.kind === "FRAMES" ? SLOW : "Live"}</p>}
    </div>
  );
}

function StillsOnly({ machine }: { machine: Machine }) {
  const still = useStill(machine.id, true);
  const now = useNow();
  return (
    <>
      <Screen>
        {still.url ? <Still url={still.url} isVideo={still.isVideo} label={`What the camera of ${machine.name} saw`} /> : <Over busy={!still.why} title={still.why ?? "Getting a picture…"} />}
      </Screen>
      <p className="text-xs text-muted">{still.takenAt != null && `Picture taken ${moment(still.takenAt, now)}. `}You are signed in with an API token, which a browser cannot use to watch live. A new picture comes every two minutes.</p>
    </>
  );
}

/** Whether a machine's camera can be looked through, what that takes, and how the last try went. */
export function CameraSwitch({ machine }: { machine: Machine }) {
  const client = useQueryClient();
  const camera = useCamera(machine.id).data;
  const [busy, setBusy] = useState(false);
  const [trying, setTrying] = useState(false);
  const [refusal, setRefusal] = useState<string | null>(null);
  const now = useNow();
  if (!camera) return null;
  const change = async (action: () => Promise<Camera>) => {
    setBusy(true);
    setRefusal(null);
    try {
      const saved = await action();
      await client.cancelQueries({ queryKey: cameraKeys.camera(machine.id) });
      client.setQueryData(cameraKeys.camera(machine.id), saved);
      client.removeQueries({ queryKey: cameraKeys.still(machine.id) });
      await client.invalidateQueries({ queryKey: ["machines"] });
    } catch (e) {
      setRefusal((e as Error).message);
    } finally {
      setBusy(false);
      setTrying(false);
    }
  };
  return (
    <div className="text-sm">
      <div className="flex gap-2.5">
        <input
          id={`camera-${machine.id}`} type="checkbox" role="switch" checked={camera.enabled} disabled={busy} aria-label={`Camera of ${machine.name}`}
          onChange={(e) => { const on = e.target.checked; void change(() => api.switchCamera(machine.id, on)); }} className="mt-0.5 size-4 shrink-0 accent-accent"
        />
        <div className="flex min-w-0 flex-col gap-1">
          <label htmlFor={`camera-${machine.id}`}>Camera</label>
          {camera.enabled ? (
            <>
              {trying ? <p className="text-muted">Connecting to the camera…</p> : <LastTry camera={camera} now={now} />}
              <p className="text-muted">{camera.needs}</p>
              <div><Button className="h-7 px-2.5" disabled={busy} aria-label={`Try the camera of ${machine.name}`} onClick={() => { setTrying(true); void change(() => api.testCamera(machine.id)); }}>Try it now</Button></div>
            </>
          ) : camera.offSinceMachineChanged ? <p className="text-warn">The server switched this off, because the machine's serial number or certificate changed. Switch it on again if this is still the printer you want to watch.</p>
            : <p className="text-muted">Off. Switched on, everyone who can sign in to Printdesk can watch this printer. The server connects to the camera only while someone looks, and records nothing. {camera.needs}</p>}
        </div>
      </div>
      {refusal && <div className="mt-2"><Notice tone="danger">{refusal}</Notice></div>}
    </div>
  );
}

function LastTry({ camera, now }: { camera: Camera; now: number }) {
  const works = camera.state === "LIVE" || (camera.state === "READY" && camera.pictureAtEpochMillis != null);
  const Icon = works ? Check : isTrouble(camera.state) ? TriangleAlert : CircleDashed;
  const words = works ? "Works" : camera.state === "READY" ? (camera.lastTriedAtEpochMillis == null ? "Not tried yet" : "Nobody is watching") : cameraWords[camera.state];
  return (
    <>
      <p className={clsx("flex items-center gap-1.5", works ? "text-ok" : isTrouble(camera.state) ? "text-warn" : "text-muted")}>
        <Icon aria-hidden className="size-3.5 shrink-0" />{words}{camera.lastTriedAtEpochMillis != null && <span className="text-muted">· last tried {moment(camera.lastTriedAtEpochMillis, now)}</span>}
      </p>
      {isTrouble(camera.state) && <p className="text-muted">{camera.message}</p>}
    </>
  );
}
