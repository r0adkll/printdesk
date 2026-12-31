import clsx from "clsx";
import type { ReactNode } from "react";
import { NavLink, useLocation } from "react-router";
import { useQueryClient } from "@tanstack/react-query";
import { Boxes, FileUp, KeyRound, Layers, LogOut, Network, Printer, SlidersHorizontal, Spool } from "lucide-react";
import { api, forgetToken } from "@/lib/api";
import type { Me } from "@/lib/api";

const links = [
  { to: "/projects", label: "Projects", icon: Boxes },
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

function Item({ to, label, icon: Icon }: (typeof links)[number]) {
  return (
    <NavLink
      to={to}
      className={({ isActive }) =>
        clsx("flex items-center gap-2.5 rounded-lg px-2.5 py-2 text-sm font-medium", isActive ? "bg-hover text-fg" : "text-muted hover:bg-hover hover:text-fg")
      }
    >
      <Icon className="size-4" />
      {label}
    </NavLink>
  );
}

export function Shell({ me, children }: { me: Me; children: ReactNode }) {
  const queryClient = useQueryClient();
  // Materials and a project have lists side by side and grids of swatches, so they take the room a wide window has.
  const path = useLocation().pathname;
  const wide = path.startsWith("/materials") || path.startsWith("/projects/");
  const signOut = async () => {
    forgetToken();
    await api.signOut().catch(() => undefined);
    queryClient.clear();
    window.location.assign("/");
  };

  return (
    <div className="flex min-h-full">
      <aside className="sticky top-0 flex h-dvh w-56 shrink-0 flex-col self-start border-r border-border bg-raised/60 p-3">
        <div className="mb-5 flex items-center gap-2 px-2 pt-2">
          <img src="/favicon.svg" alt="" className="size-8" />
          <span className="font-display text-lg font-semibold tracking-tight">Printdesk</span>
        </div>
        {/* Only the links scroll in a short window. The margin and padding leave room for their focus outline. */}
        <nav aria-label="Main" className="-m-1 flex min-h-0 flex-1 flex-col gap-1 overflow-y-auto p-1">
          {links.map((link) => <Item key={link.to} {...link} />)}
          <div className="mt-4 px-2.5 pb-1 text-xs font-medium text-subtle">Setup</div>
          {setup.map((link) => <Item key={link.to} {...link} />)}
        </nav>
        <div className="mt-1 flex items-center justify-between gap-2 border-t border-border px-2 pt-3">
          <span className="truncate text-sm text-muted" title={me.via === "token" ? "Signed in with an API token" : undefined}>
            {me.name}
          </span>
          <button onClick={signOut} aria-label="Sign out" title="Sign out" className="rounded-md p-1.5 text-muted hover:bg-hover hover:text-fg">
            <LogOut className="size-4" />
          </button>
        </div>
      </aside>
      <main className="min-w-0 flex-1 px-8 py-7">
        <div className={clsx("mx-auto", wide ? "max-w-[92rem]" : "max-w-5xl")}>{children}</div>
      </main>
    </div>
  );
}
