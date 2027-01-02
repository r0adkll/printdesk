// A machine's camera as the web app reads it (D121): the switch, the last still, and the live pictures.
import { useEffect, useRef, useState } from "react";
import type { RefObject } from "react";
import { useQuery } from "@tanstack/react-query";
import { ApiFailure, api } from "@/lib/api";
import type { Camera } from "@/lib/api";
import type { components } from "@/lib/api.gen";

type CameraMessage = components["schemas"]["CameraMessage"];
export type CameraState = Camera["state"];

/** Each state in a few words. The server's own sentence goes with them. */
export const cameraWords: Record<CameraState, string> = {
  OFF: "Switched off in Printdesk",
  READY: "Not being watched",
  CONNECTING: "Connecting…",
  LIVE: "Live",
  OFF_ON_PRINTER: "Camera off on the printer",
  REFUSED: "Access code refused",
  NOT_TRUSTED: "Not the printer that was added",
  BUSY: "The printer turned the camera's connection away",
  UNREACHABLE: "Camera can't be reached",
  INTERRUPTED: "Interrupted",
  NOT_SUPPORTED: "Not supported for this model",
  TOO_MANY: "Too many are watching",
  PAUSED: "Paused",
};

/** What someone has to do something about, or may try again. */
export const isTrouble = (state: CameraState) => !["OFF", "READY", "CONNECTING", "LIVE", "PAUSED"].includes(state);

/** Where trying again at once can help. */
export const canTryAgain = (state: CameraState) => ["REFUSED", "NOT_TRUSTED", "BUSY", "UNREACHABLE", "TOO_MANY", "OFF_ON_PRINTER", "INTERRUPTED"].includes(state);

export const cameraKeys = { camera: (id: string) => ["camera", id], still: (id: string) => ["camera-still", id] };

/** What the server knows of the camera. Asking contacts no printer. */
export const useCamera = (id: string, every: number | false = 15_000) =>
  useQuery({ queryKey: cameraKeys.camera(id), queryFn: () => api.camera(id), refetchInterval: every });

const STILL_EVERY_MS = 2 * 60_000;

/** The newest still, asked for only while [shown]: a new one has the server connect to the printer. */
export function useStill(id: string, shown: boolean) {
  const query = useQuery({
    queryKey: cameraKeys.still(id), enabled: shown, staleTime: STILL_EVERY_MS, gcTime: STILL_EVERY_MS, refetchInterval: STILL_EVERY_MS, refetchOnWindowFocus: true, retry: false,
    queryFn: async () => {
      try {
        return { ...(await api.cameraStill(id)), why: null };
      } catch (e) {
        // No picture is an answer too.
        if (e instanceof ApiFailure && e.status === 409) return { picture: null, takenAt: null, why: e.message };
        throw e;
      }
    },
  });
  return { url: useObjectUrl(query.data?.picture ?? null), takenAt: query.data?.takenAt ?? null, why: query.data?.why ?? (query.isError ? "The server could not be asked for a picture." : null), isVideo: query.data?.picture?.type.startsWith("video/") ?? false, asking: query.isFetching };
}

/** An address for [blob] that is given back once it is not shown any more. */
export function useObjectUrl(blob: Blob | null) {
  const [url, setUrl] = useState<string | null>(null);
  useEffect(() => {
    if (!blob) return setUrl(null);
    const made = URL.createObjectURL(blob);
    setUrl(made);
    return () => URL.revokeObjectURL(made);
  }, [blob]);
  return url;
}

/** Whether any of an element can be seen, in a tab that is looked at. */
export function useOnScreen(element: RefObject<Element | null>) {
  const [seen, setSeen] = useState(false);
  const pageShown = usePageShown();
  useEffect(() => {
    if (!element.current) return;
    const observer = new IntersectionObserver((entries) => setSeen(entries.at(-1)?.isIntersecting ?? false));
    observer.observe(element.current);
    return () => observer.disconnect();
  }, [element]);
  return seen && pageShown;
}

function usePageShown() {
  const [shown, setShown] = useState(!document.hidden);
  useEffect(() => {
    const look = () => setShown(!document.hidden);
    document.addEventListener("visibilitychange", look);
    return () => document.removeEventListener("visibilitychange", look);
  }, []);
  return shown;
}

/** After these the server ends the connection for good, until someone asks for it again. */
const FINAL: CameraState[] = ["OFF", "TOO_MANY", "PAUSED"];
const FIRST_WAIT_MS = 1_000;
const LONGEST_WAIT_MS = 30_000;

/**
 * Watches a camera for as long as it is on a page that is looked at. [onPart] gets each binary frame, and
 * [onVideo] is told beforehand when those are video.
 * `again` connects anew, also where the server had given up.
 */
export function useCameraFeed(id: string, usable: boolean, onPart: (part: ArrayBuffer) => void, onVideo: (codec: string) => void) {
  const shown = usePageShown();
  const [camera, setCamera] = useState<Camera | null>(null);
  const [cut, setCut] = useState(false);
  const [round, setRound] = useState(0);
  const take = useRef({ onPart, onVideo });
  useEffect(() => { take.current = { onPart, onVideo }; });

  useEffect(() => {
    if (!usable || !shown) return;
    let socket: WebSocket | null = null;
    let timer: ReturnType<typeof setTimeout> | undefined;
    let failures = 0;
    let last: CameraState | null = null;
    let stopped = false;
    const connect = () => {
      last = null;
      const opening = new WebSocket(`${location.protocol === "https:" ? "wss" : "ws"}://${location.host}/api/v1/machines/${encodeURIComponent(id)}/camera/live`);
      opening.binaryType = "arraybuffer";
      socket = opening;
      opening.onmessage = (event: MessageEvent<string | ArrayBuffer>) => {
        if (stopped) return;
        failures = 0;
        setCut(false);
        if (typeof event.data !== "string") return take.current.onPart(event.data);
        let message: CameraMessage;
        try {
          message = JSON.parse(event.data) as CameraMessage;
        } catch {
          return;
        }
        if (message.type === "video") return take.current.onVideo(message.codec);
        if (message.type !== "state") return;
        last = message.camera.state;
        setCamera(message.camera);
      };
      opening.onclose = () => {
        if (stopped || (last && FINAL.includes(last))) return;
        setCut(true);
        timer = setTimeout(connect, Math.min(LONGEST_WAIT_MS, FIRST_WAIT_MS * 2 ** failures++) * (0.5 + Math.random() / 2));
      };
    };
    connect();
    return () => {
      stopped = true;
      clearTimeout(timer);
      socket?.close();
    };
  }, [id, usable, shown, round]);

  return { camera, cut, again: () => { setCamera(null); setRound((n) => n + 1); } };
}
