import { useState } from "react";
import { Link } from "react-router";
import { Plus, Trash2 } from "lucide-react";
import clsx from "clsx";
import { api, colorLabel } from "@/lib/api";
import type { Color, Material, Project, ProjectOption, ProjectVersion } from "@/lib/api";
import { Button, Card, Input, Notice, SectionTitle, Select, Swatch } from "@/components/ui";

const emptyShape = (): ProjectOption => ({ name: "", kind: "SHAPE", slot: null, materials: [], excludedColors: [], allowedColors: [], defaultColor: null, choices: [{ name: "", jobs: [] }], defaultChoice: null });

/**
 * Edits all of a project's options and saves them together, as the server stores them. Color
 * options are shown one per slot; a slot with no colors ticked simply has no option.
 */
export function OptionsEditor({ project, version, colors, materials, onSaved }: { project: Project; version: ProjectVersion; colors: Color[]; materials: Material[]; onSaved: () => Promise<unknown> }) {
  const [options, setOptions] = useState<ProjectOption[]>(project.options);
  const [refusal, setRefusal] = useState<string | null>(null);
  const [saved, setSaved] = useState(false);
  const [busy, setBusy] = useState(false);
  const dirty = JSON.stringify(options) !== JSON.stringify(project.options);

  const change = (next: ProjectOption[]) => { setOptions(next); setSaved(false); };
  const materialName = (color: Color) => materials.find((material) => material.id === color.materialId)?.name;
  const colorOption = (slot: string) => options.find((option) => option.kind === "COLOR" && option.slot === slot);
  const shapes = options.map((option, index) => ({ option, index })).filter(({ option }) => option.kind === "SHAPE");
  const replace = (index: number, option: ProjectOption) => change(options.map((current, i) => (i === index ? option : current)));

  const toggleColor = (slot: string, colorId: string) => {
    const current = colorOption(slot);
    if (!current) {
      return change([...options, { name: `${slot} color`, kind: "COLOR", slot, materials: [], excludedColors: [], allowedColors: [colorId], defaultColor: colorId, choices: [], defaultChoice: null }]);
    }
    const allowed = current.allowedColors.includes(colorId) ? current.allowedColors.filter((id) => id !== colorId) : [...current.allowedColors, colorId];
    if (allowed.length === 0) return change(options.filter((option) => option !== current));
    const defaultColor = current.defaultColor && allowed.includes(current.defaultColor) ? current.defaultColor : allowed[0];
    change(options.map((option) => (option === current ? { ...current, allowedColors: allowed, defaultColor } : option)));
  };

  const save = async () => {
    setBusy(true);
    setRefusal(null);
    // A shape option's default is its first choice unless one was picked.
    const ready = options.map((option) => (option.kind === "SHAPE" && !option.choices.some((choice) => choice.name === option.defaultChoice) ? { ...option, defaultChoice: option.choices[0]?.name ?? null } : option));
    try {
      const updated = await api.saveOptions(project.id, ready);
      setOptions(updated.options);
      setSaved(true);
      await onSaved();
    } catch (e) {
      setRefusal((e as Error).message);
    } finally {
      setBusy(false);
    }
  };

  return (
    <section aria-labelledby="options" className="mb-7">
      <SectionTitle id="options" detail="What can be chosen each time this project is printed.">Options</SectionTitle>

      <Card className="mb-4">
        <div className="border-b border-border px-4 py-2.5 text-sm font-medium">Colors offered for each slot</div>
        {colors.length === 0 && (
          <p className="px-4 py-3 text-muted">There are no colors yet. <Link to="/materials" className="text-fg underline">Add some</Link>, then choose which each slot offers.</p>
        )}
        {colors.length > 0 && (
          <ul className="divide-y divide-border">
            {version.slots.map((slot) => {
              const option = colorOption(slot.name);
              return (
                <li key={slot.id} className="px-4 py-3">
                  <div className="mb-2 flex flex-wrap items-center justify-between gap-3">
                    <span className="font-medium">{slot.name}</span>
                    {option && (
                      <label className="flex items-center gap-2 text-sm text-muted">
                        Default
                        <Select value={option.defaultColor ?? ""} onChange={(e) => replace(options.indexOf(option), { ...option, defaultColor: e.target.value })} aria-label={`Default color for ${slot.name}`}>
                          {option.allowedColors.map((id) => <option key={id} value={id}>{colorLabel(colors.find((color) => color.id === id), materials)}</option>)}
                        </Select>
                      </label>
                    )}
                  </div>
                  <div role="group" aria-label={`Colors offered for ${slot.name}`} className="flex flex-wrap gap-2">
                    {colors.map((color) => {
                      const on = option?.allowedColors.includes(color.id) ?? false;
                      return (
                        <button
                          key={color.id}
                          type="button"
                          aria-pressed={on}
                          onClick={() => toggleColor(slot.name, color.id)}
                          className={clsx("flex items-center gap-2 rounded-full border px-2.5 py-1 text-sm", on ? "border-accent bg-accent/10 text-fg" : "border-border text-muted hover:border-subtle")}
                        >
                          <Swatch colour={color.hex} className="size-3.5" />
                          {color.name}
                          {materialName(color) && <span className="text-xs text-subtle">{materialName(color)}</span>}
                        </button>
                      );
                    })}
                  </div>
                </li>
              );
            })}
          </ul>
        )}
      </Card>

      <Card className="mb-4">
        <div className="flex items-center justify-between border-b border-border px-4 py-2.5">
          <span className="text-sm font-medium">Choices between jobs</span>
          <Button variant="ghost" className="h-7 px-2" onClick={() => change([...options, emptyShape()])}><Plus className="size-4" /> Add a choice</Button>
        </div>
        {shapes.length === 0 && (
          <p className="px-4 py-3 text-muted">Every job prints every time. Add a choice when jobs are alternatives, such as two body styles, or when one is optional.</p>
        )}
        <ul className="divide-y divide-border">
          {shapes.map(({ option, index }) => (
            <li key={index} className="px-4 py-3">
              <div className="mb-3 flex items-center gap-3">
                <Input value={option.name} onChange={(e) => replace(index, { ...option, name: e.target.value })} placeholder="What is being chosen, such as Body style" aria-label="Name of the choice" className="max-w-sm" />
                <button type="button" onClick={() => change(options.filter((_, i) => i !== index))} aria-label={`Remove ${option.name || "this choice"}`} className="rounded-md p-1.5 text-muted hover:bg-hover hover:text-danger"><Trash2 className="size-4" /></button>
              </div>
              <ul className="space-y-2">
                {option.choices.map((choice, c) => {
                  const setChoice = (next: typeof choice) => replace(index, { ...option, choices: option.choices.map((current, i) => (i === c ? next : current)), defaultChoice: option.defaultChoice === choice.name ? next.name : option.defaultChoice });
                  return (
                    <li key={c} className="flex flex-wrap items-center gap-x-4 gap-y-2 rounded-lg bg-bg px-3 py-2">
                      <label className="flex items-center gap-2 text-sm text-muted" title="Used when a print does not choose">
                        <input type="radio" name={`default-${index}`} checked={option.defaultChoice === choice.name && choice.name !== ""} onChange={() => replace(index, { ...option, defaultChoice: choice.name })} className="accent-[var(--accent)]" />
                        Default
                      </label>
                      <Input value={choice.name} onChange={(e) => setChoice({ ...choice, name: e.target.value })} placeholder="Alternative, such as Slim" aria-label="Name of the alternative" className="w-52" />
                      <div role="group" aria-label={`Jobs printed for ${choice.name || "this alternative"}`} className="flex flex-wrap gap-x-4 gap-y-1">
                        {version.jobs.map((job) => (
                          <label key={job.id} className="flex items-center gap-1.5 text-sm">
                            <input type="checkbox" checked={choice.jobs.includes(job.name)} onChange={() => setChoice({ ...choice, jobs: choice.jobs.includes(job.name) ? choice.jobs.filter((name) => name !== job.name) : [...choice.jobs, job.name] })} className="accent-[var(--accent)]" />
                            {job.name}
                          </label>
                        ))}
                      </div>
                      {option.choices.length > 1 && (
                        <button type="button" onClick={() => replace(index, { ...option, choices: option.choices.filter((_, i) => i !== c) })} aria-label={`Remove ${choice.name || "this alternative"}`} className="ml-auto rounded-md p-1.5 text-muted hover:bg-hover hover:text-danger"><Trash2 className="size-4" /></button>
                      )}
                    </li>
                  );
                })}
              </ul>
              <Button variant="ghost" className="mt-2 h-7 px-2" onClick={() => replace(index, { ...option, choices: [...option.choices, { name: "", jobs: [] }] })}><Plus className="size-4" /> Add an alternative</Button>
              <p className="mt-1 text-xs text-subtle">An alternative with no jobs ticked prints nothing for this choice, which is how a job is made optional.</p>
            </li>
          ))}
        </ul>
      </Card>

      {refusal && <div className="mb-3"><Notice tone="danger">{refusal}</Notice></div>}
      <div className="flex items-center gap-3">
        <Button variant="primary" onClick={save} disabled={busy || !dirty}>Save options</Button>
        {dirty && <Button variant="ghost" onClick={() => { setOptions(project.options); setRefusal(null); }}>Discard changes</Button>}
        {saved && !dirty && <span role="status" className="text-sm text-ok">Saved</span>}
      </div>
    </section>
  );
}
