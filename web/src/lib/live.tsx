// The server's live connection (D108, docs/LIVE.md) and what it does to what has been read (D111).
// Nothing is kept from the socket but machine statuses: the rest are notices to read again.
import { createContext, useContext, useEffect, useState } from "react";
import type { ReactNode } from "react";
import { useQueryClient } from "@tanstack/react-query";
import type { Query, QueryClient } from "@tanstack/react-query";
import { ApiFailure, api } from "@/lib/api";
import type { Me } from "@/lib/api";
import type { components } from "@/lib/api.gen";

type LiveMessage = components["schemas"]["LiveMessage"];

/** `off` is for a sign-in the socket cannot use, and `connecting` is before the first try has ended. */
export type LiveState = "off" | "connecting" | "live" | "down";

const LiveContext = createContext<LiveState>("off");
export const useLive = () => useContext(LiveContext);

/** The first words of the keys of every query the connection tells of. */
const LIVE_KEYS = ["jobs", "projects", "project", "machines", "machine-status", "printers", "presets", "materials", "colors", "recipes", "catalog", "catalog-line"];
const SETTINGS_KEYS = ["printers", "presets", "materials", "colors", "recipes", "catalog-line", "project", "jobs", "slicing"];

const FIRST_WAIT_MS = 1_000;
const LONGEST_WAIT_MS = 60_000;
/** A tab hidden for longer than this stops trying to connect until it is looked at. */
const LONG_HIDDEN_MS = 5 * 60_000;

/** Has the queries that pass [which] read again. */
async function reread(client: QueryClient, which: (query: Query) => boolean) {
  // A first reading still on its way may be from before the change, and would otherwise be taken as the answer.
  await client.cancelQueries({ predicate: (query) => query.state.data === undefined && which(query) });
  await client.invalidateQueries({ predicate: which });
}

const under = (...prefix: string[]) => (query: Query) => prefix.every((part, at) => query.queryKey[at] === part);
const startingWith = (words: string[]) => (query: Query) => words.includes(query.queryKey[0] as string);

function apply(client: QueryClient, message: LiveMessage) {
  switch (message.type) {
    case "hello":
      void reread(client, startingWith(LIVE_KEYS));
      break;
    case "machineStatus":
      // A reading still on its way does not lay an older status over this one: see the query in Machines.
      client.setQueryData(["machine-status", message.status.machineId], message.status);
      break;
    case "jobChanged":
      void reread(client, (query) => under("jobs", "list")(query) || under("jobs", "detail", message.jobId)(query));
      break;
    case "projectsChanged":
      // A deleted project takes its jobs along without a word about each.
      void reread(client, (query) => under("jobs")(query) ||
        // While an order is being saved the list on show is ahead of the server's.
        (under("projects")(query) && !client.isMutating({ mutationKey: ["project-order"] })));
      break;
    case "projectChanged":
      void reread(client, under("project", message.projectId));
      break;
    case "machinesChanged":
      // A status nothing shows is forgotten, as its machine may be gone.
      client.removeQueries({ predicate: (query) => under("machine-status")(query) && query.getObserversCount() === 0 });
      void reread(client, startingWith(["machines", "machine-status", "lan-sending", "camera", "camera-still", "jobs"]));
      break;
    case "settingsChanged":
      void reread(client, startingWith(SETTINGS_KEYS));
      break;
    // Notifications are the desktop app's to show, and a type not known here is passed over.
  }
}

/**
 * Holds the one live connection while someone is signed in. A browser cannot send an API token with a
 * WebSocket, so a sign-in by token has none, and its pages keep asking on a clock.
 */
export function LiveProvider({ via, children }: { via: Me["via"]; children: ReactNode }) {
  const client = useQueryClient();
  const usable = via !== "token";
  const [state, setState] = useState<LiveState>("connecting");

  useEffect(() => {
    if (!usable) return;
    let socket: WebSocket | null = null;
    let timer: ReturnType<typeof setTimeout> | undefined;
    let failures = 0;
    let hiddenSince = document.hidden ? Date.now() : null;
    let stopped = false;

    const connect = () => {
      clearTimeout(timer);
      timer = undefined;
      const opening = new WebSocket(`${location.protocol === "https:" ? "wss" : "ws"}://${location.host}/api/v1/live`);
      socket = opening;
      opening.onmessage = (event) => {
        let message: LiveMessage;
        try {
          message = JSON.parse(event.data as string) as LiveMessage;
        } catch {
          return;
        }
        if (message.type === "hello") {
          failures = 0;
          setState("live");
        }
        apply(client, message);
      };
      opening.onclose = () => {
        if (stopped || socket !== opening) return;
        socket = null;
        setState("down");
        // A refused upgrade shows no status, so ask whether this is still signed in.
        api.me().catch((e) => {
          if (!stopped && e instanceof ApiFailure && e.status === 401) void client.invalidateQueries({ queryKey: ["me"] });
        });
        retry();
      };
    };

    const retry = () => {
      if (hiddenSince !== null && Date.now() - hiddenSince > LONG_HIDDEN_MS) return;
      const wait = Math.min(LONGEST_WAIT_MS, FIRST_WAIT_MS * 2 ** failures++);
      timer = setTimeout(connect, wait * (0.5 + Math.random() / 2));
    };

    /** Someone is looking again, or the network is back: no reason to sit out the wait. */
    const now = () => {
      if (socket) return;
      failures = 0;
      connect();
    };
    const seen = () => {
      if (document.hidden) {
        hiddenSince ??= Date.now();
      } else {
        hiddenSince = null;
        now();
      }
    };

    document.addEventListener("visibilitychange", seen);
    window.addEventListener("online", now);
    connect();
    return () => {
      stopped = true;
      clearTimeout(timer);
      document.removeEventListener("visibilitychange", seen);
      window.removeEventListener("online", now);
      socket?.close();
    };
  }, [client, usable]);

  return <LiveContext.Provider value={usable ? state : "off"}>{children}</LiveContext.Provider>;
}
