import clsx from "clsx";
import type { ReactNode } from "react";
import { NavLink, useLocation } from "react-router";
import { useQueryClient } from "@tanstack/react-query";
import { Boxes, FileUp, KeyRound, Layers, ListChecks, LogOut, Network, Printer, SlidersHorizontal, Spool } from "lucide-react";
import { api, forgetToken } from "@/lib/api";
import type { Me } from "@/lib/api";
import { isWaiting, useActiveJobs } from "@/lib/jobs";
import { useLive } from "@/lib/live";

const links = [
  { to: "/projects", label: "Projects", icon: Boxes },
  { to: "/jobs", label: "Jobs", icon: ListChecks },
  { to: "/imports", label: "Import", icon: FileUp },
];
// What projects are printed with. Kept apart: these are set up once and changed rarely.
const setup = [
  { to: "/materials", label: "Materials", icon: Spool },
  { to: "/recipes", label: "Recipes", icon: Layers },
  { to: "/printers", label: "Printers", icon: Printer },
  { to: "/machines", label: "Machines", icon: Network },
  { to: "/presets", label: "Presets", icon: SlidersHorizontal },
  { to: "/tokens", label: "API tokens", icon: KeyRound },
];

function Item({ to, label, icon: Icon, badge }: (typeof links)[number] & { badge?: string }) {
  return (
    <NavLink
      to={to}
      className={({ isActive }) =>
        clsx("flex shrink-0 items-center gap-2.5 whitespace-nowrap rounded-lg px-2.5 py-2 text-sm font-medium", isActive ? "bg-hover text-fg" : "text-muted hover:bg-hover hover:text-fg")
      }
    >
      <Icon className="size-4" />
      {label}
      {badge && <span className="ml-auto pl-1 text-xs font-normal text-accent">{badge}</span>}
    </NavLink>
  );
}

/** Whether what is on show changes by itself. Says nothing while there is nothing to say. */
function LiveMark() {
  const state = useLive();
  if (state !== "live" && state !== "down") return null;
  return (
    <span role="status" className="flex items-center gap-1.5 text-xs text-subtle">
      <span aria-hidden className={clsx("size-1.5 rounded-full", state === "live" ? "bg-ok" : "bg-warn")} />
      {state === "live" ? "Live" : "Reconnecting…"}
    </span>
  );
}

export function Shell({ me, children }: { me: Me; children: ReactNode }) {
  const queryClient = useQueryClient();
  // Materials and a project have lists side by side and grids of swatches, so they take the room a wide window has.
  const path = useLocation().pathname;
  const wide = path.startsWith("/materials") || path.startsWith("/projects/") || path.startsWith("/jobs");
  const waiting = useActiveJobs().data?.filter(isWaiting).length ?? 0;
  const signOut = async () => {
    forgetToken();
    await api.signOut().catch(() => undefined);
    queryClient.clear();
    window.location.assign("/");
  };

  return (
    // On a narrow screen, such as a phone, the sidebar lies across the top and its links scroll sideways.
    <div className="flex min-h-full flex-col md:flex-row">
      <aside className="flex shrink-0 flex-col border-b border-border bg-raised/60 p-3 md:sticky md:top-0 md:h-dvh md:w-56 md:self-start md:border-r md:border-b-0">
        <div className="mb-2 flex items-center gap-2 px-2 md:mb-5 md:pt-2">
          <img src="/favicon.svg" alt="" className="size-8" />
          <span className="font-display text-lg font-semibold tracking-tight">Printdesk</span>
        </div>
        {/* Only the links scroll in a short window. The margin and padding leave room for their focus outline. */}
        <nav aria-label="Main" className="-m-1 flex min-h-0 gap-1 overflow-auto p-1 md:flex-1 md:flex-col">
          {links.map((link) => <Item key={link.to} {...link} badge={link.to === "/jobs" && waiting > 0 ? `${waiting} waiting` : undefined} />)}
          <div className="mt-4 hidden px-2.5 pb-1 text-xs font-medium text-subtle md:block">Setup</div>
          {setup.map((link) => <Item key={link.to} {...link} />)}
        </nav>
        <div className="absolute top-3 right-3 flex items-center gap-2 px-2 md:static md:mt-1 md:justify-between md:border-t md:border-border md:pt-3">
          <div className="flex min-w-0 flex-col">
            <span className="max-w-40 truncate text-sm text-muted md:max-w-none" title={me.via === "token" ? "Signed in with an API token" : undefined}>
              {me.name}
            </span>
            <LiveMark />
          </div>
          <button onClick={signOut} aria-label="Sign out" title="Sign out" className="rounded-md p-1.5 text-muted hover:bg-hover hover:text-fg">
            <LogOut className="size-4" />
          </button>
        </div>
      </aside>
      <main className="min-w-0 flex-1 px-4 py-5 md:px-8 md:py-7">
        <div className={clsx("mx-auto", wide ? "max-w-[92rem]" : "max-w-5xl")}>{children}</div>
      </main>
    </div>
  );
}
