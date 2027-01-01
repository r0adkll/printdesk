import clsx from "clsx";
import { useEffect, useState } from "react";
import type { ButtonHTMLAttributes, InputHTMLAttributes, ReactNode, SelectHTMLAttributes } from "react";
import { ImageOff, Trash2 } from "lucide-react";
import { api } from "@/lib/api";

export function Button({ variant = "secondary", className, ...props }: ButtonHTMLAttributes<HTMLButtonElement> & { variant?: "primary" | "secondary" | "ghost" }) {
  return (
    <button
      {...props}
      className={clsx(
        "inline-flex h-9 items-center justify-center gap-2 rounded-lg px-3.5 text-sm font-medium transition-colors disabled:cursor-not-allowed disabled:opacity-50",
        variant === "primary" && "bg-accent text-accent-fg hover:brightness-110",
        variant === "secondary" && "border border-border bg-raised text-fg hover:bg-hover",
        variant === "ghost" && "text-muted hover:bg-hover hover:text-fg",
        className,
      )}
    />
  );
}

export function Input({ className, ...props }: InputHTMLAttributes<HTMLInputElement>) {
  return (
    <input
      {...props}
      className={clsx(
        "h-9 w-full rounded-lg border border-border bg-bg px-3 text-sm text-fg placeholder:text-subtle",
        "aria-[invalid=true]:border-danger",
        className,
      )}
    />
  );
}

export function Select({ className, ...props }: SelectHTMLAttributes<HTMLSelectElement>) {
  return <select {...props} className={clsx("h-9 rounded-lg border border-border bg-bg px-2.5 text-sm text-fg", className)} />;
}

export function SectionTitle({ id, children, detail }: { id?: string; children: ReactNode; detail?: ReactNode }) {
  return (
    <div className="mb-2">
      <h2 id={id} className="font-display text-base font-semibold">{children}</h2>
      {detail && <p className="text-sm text-muted">{detail}</p>}
    </div>
  );
}

/**
 * Deleting takes two presses: the first arms the button and says what will happen, the second
 * does it. Moving away disarms it.
 */
export function DeleteButton({ what, consequence, onDelete }: { what: string; consequence?: string; onDelete: () => void }) {
  const [armed, setArmed] = useState(false);
  if (!armed) {
    return <Button variant="ghost" onClick={() => setArmed(true)} aria-label={`Delete ${what}`}><Trash2 className="size-4" /> Delete</Button>;
  }
  return (
    <span className="inline-flex flex-wrap items-center gap-2" onMouseLeave={() => setArmed(false)}>
      <Button variant="secondary" className="border-danger/50 text-danger" onClick={() => { setArmed(false); onDelete(); }} onBlur={() => setArmed(false)} autoFocus>
        Really delete {what}?
      </Button>
      {consequence && <span className="text-xs text-muted">{consequence}</span>}
    </span>
  );
}

export function Card({ className, children }: { className?: string; children: ReactNode }) {
  return <div className={clsx("rounded-xl border border-border bg-raised", className)}>{children}</div>;
}

/** [heading] stands in place of the plain title, for a page whose title can be changed. */
export function PageHeader({ title, heading, detail, actions }: { title: string; heading?: ReactNode; detail?: ReactNode; actions?: ReactNode }) {
  return (
    <div className="mb-6 flex flex-wrap items-end justify-between gap-4">
      <div className="min-w-0">
        {heading ?? <h1 className="font-display text-2xl font-semibold tracking-tight">{title}</h1>}
        {detail && <p className="mt-1 text-muted">{detail}</p>}
      </div>
      {actions && <div className="flex gap-2">{actions}</div>}
    </div>
  );
}

export function Notice({ tone, children }: { tone: "danger" | "warn" | "ok"; children: ReactNode }) {
  return (
    <div
      role={tone === "danger" ? "alert" : "status"}
      className={clsx(
        "rounded-lg border px-3.5 py-2.5 text-sm",
        tone === "danger" && "border-danger/40 bg-danger/10 text-danger",
        tone === "warn" && "border-warn/40 bg-warn/10 text-warn",
        tone === "ok" && "border-ok/40 bg-ok/10 text-ok",
      )}
    >
      {children}
    </div>
  );
}

/** A filament colour as the file recorded it. */
export function Swatch({ colour, className }: { colour?: string | null; className?: string }) {
  return (
    <span
      aria-hidden
      className={clsx("inline-block size-4 shrink-0 rounded-full border border-white/35", className)}
      style={{ background: colour ?? "repeating-linear-gradient(45deg,#333 0 3px,#222 3px 6px)" }}
    />
  );
}

/** A picture that sits behind sign-in. Shows a quiet placeholder when there is none. */
export function Picture({ path, alt, className }: { path: string; alt: string; className?: string }) {
  return <Loaded load={() => api.image(path)} watch={path} alt={alt} className={className} />;
}

/**
 * A project, or one job of it, drawn in the colours of a colorway (the defaults when none is
 * given), or of [choices] that are not saved yet. [stamp] changes whenever the picture might: pass
 * something made from the options.
 */
export function Preview({ projectId, jobId = null, colorway = null, choices, stamp = "", alt, className }: { projectId: string; jobId?: string | null; colorway?: string | null; choices?: Record<string, string>; stamp?: string; alt: string; className?: string }) {
  const chosen = choices ? JSON.stringify(choices) : "";
  return <Loaded load={() => api.preview(projectId, jobId, choices ? { choices } : { colorway })} watch={`${projectId}/${jobId}/${colorway}/${chosen}/${stamp}`} alt={alt} className={className} />;
}

function Loaded({ load, watch, alt, className }: { load: () => Promise<string>; watch: string; alt: string; className?: string }) {
  const [state, setState] = useState<{ url?: string; missing?: boolean }>({});
  useEffect(() => {
    let url: string | undefined;
    let cancelled = false;
    // The old picture stays up while the new one loads, so recolouring does not flicker.
    load()
      .then((made) => {
        url = made;
        if (cancelled) URL.revokeObjectURL(made);
        else setState({ url: made });
      })
      .catch(() => !cancelled && setState({ missing: true }));
    return () => {
      cancelled = true;
      if (url) URL.revokeObjectURL(url);
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps -- `watch` stands for everything `load` depends on
  }, [watch]);

  return (
    <div className={clsx("flex items-center justify-center overflow-hidden rounded-lg bg-bg", className)}>
      {state.url && <img src={state.url} alt={alt} className="size-full object-contain" />}
      {state.missing && <ImageOff aria-label={`No picture of ${alt}`} className="size-6 text-subtle" />}
    </div>
  );
}
