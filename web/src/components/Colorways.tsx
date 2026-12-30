import { useState } from "react";
import { Pencil, Plus, Trash2 } from "lucide-react";
import { api, colorLabel } from "@/lib/api";
import type { Color, Colorway, Material, Project, ProjectOption } from "@/lib/api";
import { Button, Card, Input, Notice, Preview, SectionTitle, Select, Swatch } from "@/components/ui";

const defaultsOf = (options: ProjectOption[]) => Object.fromEntries(options.map((option) => [option.name, (option.kind === "COLOR" ? option.defaultColor : option.defaultChoice) ?? ""]));

function ColorwayForm({ project, colors, materials, colorway, onDone }: { project: Project; colors: Color[]; materials: Material[]; colorway?: Colorway; onDone: (changed: boolean) => Promise<unknown> }) {
  const [name, setName] = useState(colorway?.name ?? "");
  const [choices, setChoices] = useState<Record<string, string>>({ ...defaultsOf(project.options), ...colorway?.choices });
  const [refusal, setRefusal] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const colorName = (id: string) => colorLabel(colors.find((color) => color.id === id), materials);

  const save = async () => {
    setBusy(true);
    setRefusal(null);
    try {
      if (colorway) await api.updateColorway(project.id, colorway.id, name, choices);
      else await api.createColorway(project.id, name, choices);
      await onDone(true);
    } catch (e) {
      setRefusal((e as Error).message);
      setBusy(false);
    }
  };

  return (
    <div className="px-4 py-3">
      <Input value={name} onChange={(e) => setName(e.target.value)} placeholder="Colorway name, such as Volt" aria-label="Colorway name" className="mb-3 max-w-sm" autoFocus />
      <div className="grid gap-3 sm:grid-cols-2 lg:grid-cols-3">
        {project.options.map((option) => (
          <label key={option.name} className="flex flex-col gap-1 text-xs font-medium text-muted">
            {option.name}
            <Select value={choices[option.name] ?? ""} onChange={(e) => setChoices({ ...choices, [option.name]: e.target.value })}>
              {option.kind === "COLOR"
                ? option.allowedColors.map((id) => <option key={id} value={id}>{colorName(id)}</option>)
                : option.choices.map((choice) => <option key={choice.name} value={choice.name}>{choice.name}</option>)}
            </Select>
          </label>
        ))}
      </div>
      {refusal && <div className="mt-3"><Notice tone="danger">{refusal}</Notice></div>}
      <div className="mt-3 flex gap-2">
        <Button variant="primary" onClick={save} disabled={busy || name.trim() === ""}>{colorway ? "Save colorway" : "Add colorway"}</Button>
        <Button variant="ghost" onClick={() => onDone(false)}>Cancel</Button>
      </div>
    </div>
  );
}

export function Colorways({ project, colors, materials, stamp, onChanged }: { project: Project; colors: Color[]; materials: Material[]; stamp: string; onChanged: () => Promise<unknown> }) {
  // The id being edited, "new" for the add form, or null.
  const [editing, setEditing] = useState<string | null>(null);
  const [refusal, setRefusal] = useState<string | null>(null);
  const hex = (id: string) => colors.find((color) => color.id === id)?.hex;
  const done = async (changed: boolean) => { if (changed) await onChanged(); setEditing(null); };
  const remove = async (colorway: Colorway) => {
    setRefusal(null);
    try {
      await api.deleteColorway(project.id, colorway.id);
      await onChanged();
    } catch (e) {
      setRefusal((e as Error).message);
    }
  };

  return (
    <section aria-labelledby="colorways" className="mb-7">
      <SectionTitle id="colorways" detail="Saved sets of choices you print often.">Colorways</SectionTitle>
      <Card>
        {project.options.length === 0 && <p className="px-4 py-3 text-muted">Save some options first; a colorway is a set of choices for them.</p>}
        <ul className="divide-y divide-border">
          {project.colorways.map((colorway) =>
            editing === colorway.id ? (
              <li key={colorway.id}><ColorwayForm project={project} colors={colors} materials={materials} colorway={colorway} onDone={done} /></li>
            ) : (
              <li key={colorway.id} className="flex flex-wrap items-center gap-3 px-4 py-3">
                <Preview projectId={project.id} colorway={colorway.id} stamp={stamp} alt={`${project.name} in ${colorway.name}`} className="size-12 shrink-0" />
                <span className="w-40 truncate font-medium">{colorway.name}</span>
                <span className="flex flex-1 flex-wrap items-center gap-x-4 gap-y-1 text-sm text-muted">
                  {project.options.map((option) => (
                    <span key={option.name} className="flex items-center gap-1.5">
                      {option.kind === "COLOR" && <Swatch colour={hex(colorway.choices[option.name])} className="size-3.5" />}
                      {option.kind === "COLOR" ? option.slot : `${option.name}: ${colorway.choices[option.name]}`}
                    </span>
                  ))}
                </span>
                <button type="button" onClick={() => setEditing(colorway.id)} aria-label={`Edit ${colorway.name}`} className="rounded-md p-1.5 text-muted hover:bg-hover hover:text-fg"><Pencil className="size-4" /></button>
                <button type="button" onClick={() => remove(colorway)} aria-label={`Delete ${colorway.name}`} className="rounded-md p-1.5 text-muted hover:bg-hover hover:text-danger"><Trash2 className="size-4" /></button>
              </li>
            ),
          )}
          {editing === "new" && <li><ColorwayForm project={project} colors={colors} materials={materials} onDone={done} /></li>}
        </ul>
        {project.options.length > 0 && editing === null && (
          <div className="border-t border-border px-2 py-1.5 first:border-t-0">
            <Button variant="ghost" className="h-8 px-2" onClick={() => setEditing("new")}><Plus className="size-4" /> Add a colorway</Button>
          </div>
        )}
      </Card>
      {refusal && <div className="mt-3"><Notice tone="danger">{refusal}</Notice></div>}
    </section>
  );
}
