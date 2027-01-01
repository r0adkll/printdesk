import { useEffect, useLayoutEffect, useRef, useState } from "react";
import type { KeyboardEvent, PointerEvent as ReactPointerEvent } from "react";
import { useMutation, useQuery, useQueryClient } from "@tanstack/react-query";
import clsx from "clsx";
import { Link } from "react-router";
import { FileUp, GripVertical } from "lucide-react";
import { api } from "@/lib/api";
import type { Project } from "@/lib/api";
import { Card, Notice, PageHeader, Preview } from "@/components/ui";

const count = (n: number, one: string, many: string) => `${n} ${n === 1 ? one : many}`;

export function Projects() {
  const projects = useQuery({ queryKey: ["projects"], queryFn: api.projects });
  const importLink = (
    <Link to="/imports" className="inline-flex h-9 items-center gap-2 rounded-lg bg-accent px-3.5 text-sm font-medium text-accent-fg hover:brightness-110">
      <FileUp className="size-4" />
      Import a slicer file
    </Link>
  );

  return (
    <>
      <PageHeader title="Projects" actions={projects.data?.length ? importLink : undefined} />
      {projects.error && <Notice tone="danger">{projects.error.message}</Notice>}

      {projects.data?.length === 0 && (
        <Card className="flex flex-col items-center gap-4 px-6 py-14 text-center">
          <p className="max-w-sm text-muted">
            No projects yet. A project starts from a slicer file: Printdesk reads its plates, parts and filaments, and you name what matters.
          </p>
          {importLink}
        </Card>
      )}

      {projects.data && projects.data.length > 0 && <ProjectGrid projects={projects.data} />}
    </>
  );
}

/** A project being moved: by the pointer, which has it by a point of its card, or by the keyboard. */
type Held = { id: string; grab: { x: number; y: number } | null };

const inOrder = (projects: Project[], ids: string[]) => {
  const place = (project: Project) => (ids.includes(project.id) ? ids.indexOf(project.id) : ids.length);
  return [...projects].sort((a, b) => place(a) - place(b));
};

/** Saves a new order for everyone (D104). It shows at once, and goes back with the server's reason when it is refused. */
function useSaveOrder() {
  const client = useQueryClient();
  const key = ["projects"];
  // While another order waits to be sent after this one, that one has the last word.
  const last = () => client.isMutating({ mutationKey: ["project-order"] }) === 1;
  const save = useMutation({
    mutationKey: ["project-order"],
    scope: { id: "project-order" },
    mutationFn: ({ ids }: { ids: string[]; before: string[] }) => api.orderProjects(ids),
    onSuccess: (saved) => {
      if (last()) client.setQueryData(key, saved);
    },
    onError: (_, { before }) => {
      if (!last()) return;
      client.setQueryData<Project[]>(key, (now) => now && inOrder(now, before));
      // Most likely a project was added or deleted elsewhere.
      void client.invalidateQueries({ queryKey: key });
    },
  });
  const order = (ids: string[], before: string[]) => {
    // A list on its way has the old order. It is dropped, and what is shown now is not put back for it.
    void client.cancelQueries({ queryKey: key }, { revert: false });
    client.setQueryData<Project[]>(key, (now) => now && inOrder(now, ids));
    save.mutate({ ids, before });
  };
  return { order, error: save.error };
}

/**
 * The projects as cards, in the order everyone has them in. Each has a handle to drag it by, or to
 * move it with the keyboard: Space picks it up, the arrows move it, Space drops it, Escape puts it back.
 */
function ProjectGrid({ projects }: { projects: Project[] }) {
  const save = useSaveOrder();
  const [held, setHeld] = useState<Held | null>(null);
  /** The order while one is held, and then until the list itself has it. */
  const [draft, setDraft] = useState<string[] | null>(null);
  const [said, setSaid] = useState("");
  const list = useRef<HTMLUListElement>(null);
  const pointer = useRef({ x: 0, y: 0 });
  const movable = projects.length > 1;

  const shown = draft ? inOrder(projects, draft) : projects;
  const ids = shown.map((each) => each.id);
  const nameOf = (id: string) => projects.find((each) => each.id === id)?.name ?? "The project";
  const slots = () => [...(list.current?.children ?? [])] as HTMLElement[];
  const handleOf = (id: string) => slots().find((slot) => slot.dataset.project === id)?.querySelector<HTMLElement>("[data-handle]");

  /** Keeps a dragged card under the pointer. Its slot stays in the grid and is what is measured. */
  const follow = () => {
    for (const slot of slots()) {
      const card = slot.firstElementChild as HTMLElement;
      if (!held?.grab || slot.dataset.project !== held.id) {
        card.style.transform = "";
        continue;
      }
      const at = slot.getBoundingClientRect();
      card.style.transform = `translate(${pointer.current.x - held.grab.x - at.left}px, ${pointer.current.y - held.grab.y - at.top}px)`;
    }
  };
  // After every render, since each can have given the held card another slot.
  useLayoutEffect(follow);

  const pickUp = (id: string, grab: Held["grab"]) => {
    setHeld({ id, grab });
    setDraft(projects.map((each) => each.id));
    setSaid(grab ? "" : `${nameOf(id)} picked up, ${ids.indexOf(id) + 1} of ${ids.length}. Use the arrow keys to move it, Space to drop it, Escape to cancel.`);
  };
  const moveTo = (id: string, to: number) => {
    const at = Math.max(0, Math.min(ids.length - 1, to));
    if (at === ids.indexOf(id)) return;
    const next = ids.filter((each) => each !== id);
    next.splice(at, 0, id);
    setDraft(next);
    setSaid(`${nameOf(id)}, ${at + 1} of ${ids.length}.`);
  };
  const letGo = (keep: boolean) => {
    if (!held) return;
    const changed = ids.some((id, i) => id !== projects[i]?.id);
    setSaid(keep ? `${nameOf(held.id)} dropped, ${ids.indexOf(held.id) + 1} of ${ids.length}.` : `${nameOf(held.id)} is back where it was.`);
    setHeld(null);
    if (keep && changed) save.order(ids, projects.map((each) => each.id));
    else setDraft(null);
  };
  // The list has taken the new order over, or went back to the old one.
  useLayoutEffect(() => {
    if (!held) setDraft(null);
    // eslint-disable-next-line react-hooks/exhaustive-deps -- only when the list changes
  }, [projects]);

  // On the window and not the handle: the card changes its place in the page while it is dragged, which
  // would end a pointer capture. The newest render's functions are what the listeners call.
  const latest = useRef({ moveTo, letGo, follow });
  useLayoutEffect(() => {
    latest.current = { moveTo, letGo, follow };
  });
  const dragging = held?.grab ? held.id : null;
  useEffect(() => {
    if (!dragging) return;
    const look = () => {
      const { x, y } = pointer.current;
      const over = slots().findIndex((slot) => {
        const box = slot.getBoundingClientRect();
        return x >= box.left && x <= box.right && y >= box.top && y <= box.bottom;
      });
      if (over >= 0) latest.current.moveTo(dragging, over);
      latest.current.follow();
    };
    const move = (event: PointerEvent) => {
      pointer.current = { x: event.clientX, y: event.clientY };
      look();
    };
    const drop = () => latest.current.letGo(true);
    const cancel = () => latest.current.letGo(false);
    const key = (event: globalThis.KeyboardEvent) => event.key === "Escape" && cancel();
    window.addEventListener("pointermove", move);
    window.addEventListener("pointerup", drop);
    window.addEventListener("pointercancel", cancel);
    window.addEventListener("keydown", key);
    window.addEventListener("scroll", look, true);
    return () => {
      window.removeEventListener("pointermove", move);
      window.removeEventListener("pointerup", drop);
      window.removeEventListener("pointercancel", cancel);
      window.removeEventListener("keydown", key);
      window.removeEventListener("scroll", look, true);
    };
  }, [dragging]);

  // Moving a card in the page can take the focus from its handle; the keyboard is still on it.
  const order = ids.join();
  useLayoutEffect(() => {
    if (held && !held.grab) handleOf(held.id)?.focus();
    // eslint-disable-next-line react-hooks/exhaustive-deps -- only when the order changes
  }, [order]);

  const press = (event: ReactPointerEvent<HTMLElement>, id: string) => {
    const slot = event.currentTarget.closest("li");
    if (event.button !== 0 || !slot || held) return;
    event.currentTarget.focus();
    const box = slot.getBoundingClientRect();
    pointer.current = { x: event.clientX, y: event.clientY };
    pickUp(id, { x: event.clientX - box.left, y: event.clientY - box.top });
  };
  const type = (event: KeyboardEvent, id: string) => {
    if (held?.grab) return;
    const space = event.key === " " || event.key === "Enter";
    const by = { ArrowLeft: -1, ArrowUp: -1, ArrowRight: 1, ArrowDown: 1 }[event.key];
    if (held) {
      if (space) letGo(true);
      else if (event.key === "Escape") letGo(false);
      else if (by) moveTo(id, ids.indexOf(id) + by);
      else return;
    } else if (space) pickUp(id, null);
    else return;
    event.preventDefault();
  };
  /** Going elsewhere puts the project back. Looked at a moment later, since a move in the page also takes the focus for an instant. */
  const leave = (id: string) => setTimeout(() => document.activeElement !== handleOf(id) && latest.current.letGo(false));

  return (
    <>
      {save.error && <div className="mb-4"><Notice tone="danger">{save.error.message}</Notice></div>}
      {movable && <p id="order-help" className="mb-3 text-sm text-muted">Drag a project by its handle to move it, or press Space on the handle and use the arrow keys. Everyone sees the same order.</p>}
      <p aria-live="assertive" className="sr-only">{said}</p>
      <ul ref={list} className="grid grid-cols-[repeat(auto-fill,minmax(15rem,1fr))] gap-4">
        {shown.map((project) => {
          const version = project.versions[project.versions.length - 1];
          const lifted = held?.id === project.id;
          return (
            <li key={project.id} data-project={project.id} className={clsx("rounded-xl", lifted && "relative z-10", lifted && held.grab && "bg-hover/50")}>
              <div className={clsx("relative rounded-xl border bg-raised", lifted ? "border-accent opacity-95 shadow-2xl" : "border-border transition-colors hover:border-subtle")}>
                <Link to={`/projects/${project.id}`} className="block rounded-xl">
                  <Preview projectId={project.id} stamp={version.id} alt={project.name} className="aspect-[4/3] rounded-b-none p-3" />
                  <div className={clsx("p-3.5", movable && "pr-11")}>
                    <div className="truncate font-medium">{project.name}</div>
                    <div className="mt-0.5 text-sm text-muted">
                      {count(version.jobs.length, "plate", "plates")} · {count(version.slots.length, "slot", "slots")} · v{version.number}
                    </div>
                  </div>
                </Link>
                {movable && (
                  <button
                    type="button"
                    data-handle
                    aria-label={`Move ${project.name}`}
                    aria-describedby="order-help"
                    aria-pressed={lifted}
                    onPointerDown={(event) => press(event, project.id)}
                    // No text is selected along the way. This also keeps the focus away, which the press gives by hand.
                    onMouseDown={(event) => event.preventDefault()}
                    onKeyDown={(event) => type(event, project.id)}
                    onBlur={() => lifted && !held.grab && leave(project.id)}
                    className={clsx("absolute right-2 bottom-4 touch-none rounded-md p-1.5 hover:bg-hover hover:text-fg", lifted ? "cursor-grabbing text-accent" : "cursor-grab text-subtle")}
                  >
                    <GripVertical className="size-4" />
                  </button>
                )}
              </div>
            </li>
          );
        })}
      </ul>
    </>
  );
}
