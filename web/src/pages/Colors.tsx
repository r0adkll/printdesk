import { useState } from "react";
import type { FormEvent } from "react";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { api } from "@/lib/api";
import type { Color, Material } from "@/lib/api";
import { Button, Card, DeleteButton, Input, Notice, PageHeader, Select } from "@/components/ui";

const NO_MATERIAL = "";

/** One row that both adds a color (no `color`) and edits one. */
function ColorRow({ color, materials, onSaved }: { color?: Color; materials: Material[]; onSaved: () => Promise<unknown> }) {
  const [name, setName] = useState(color?.name ?? "");
  const [hex, setHex] = useState(color?.hex ?? "#C8F250");
  const [materialId, setMaterialId] = useState(color?.materialId ?? NO_MATERIAL);
  const [refusal, setRefusal] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const changed = !color || name !== color.name || hex.toUpperCase() !== color.hex || materialId !== (color.materialId ?? NO_MATERIAL);
  const label = color ? color.name : "new color";

  const save = async (event: FormEvent) => {
    event.preventDefault();
    setBusy(true);
    setRefusal(null);
    const body = { name, hex, materialId: materialId === NO_MATERIAL ? null : materialId };
    try {
      if (color) await api.updateColor(color.id, body);
      else await api.createColor(body);
      await onSaved();
      if (!color) setName("");
    } catch (e) {
      setRefusal((e as Error).message);
    } finally {
      setBusy(false);
    }
  };

  return (
    <li className="px-4 py-3">
      <form onSubmit={save} className="flex flex-wrap items-center gap-3">
        <input
          type="color"
          value={/^#[0-9a-f]{6}$/i.test(hex) ? hex : "#000000"}
          onChange={(e) => setHex(e.target.value.toUpperCase())}
          aria-label={`Shade of ${label}`}
          className="size-9 shrink-0 cursor-pointer rounded-lg border border-border bg-bg p-0.5"
        />
        <Input value={name} onChange={(e) => setName(e.target.value)} placeholder="Color name, such as Matte Black" aria-label={`Name of ${label}`} className="min-w-48 flex-1" />
        <Input value={hex} onChange={(e) => setHex(e.target.value)} aria-label={`Hex value of ${label}`} className="w-28 font-mono" />
        <Select value={materialId} onChange={(e) => setMaterialId(e.target.value)} aria-label={`Material of ${label}`} className="w-52">
          <option value={NO_MATERIAL}>No material yet</option>
          {materials.map((material) => <option key={material.id} value={material.id}>{material.name}</option>)}
        </Select>
        <Button type="submit" variant={color ? "secondary" : "primary"} disabled={busy || !changed || name.trim() === ""}>
          {color ? "Save" : "Add color"}
        </Button>
        {color && (
          <DeleteButton
            what={color.name}
            onDelete={async () => {
              setRefusal(null);
              try {
                await api.remove("colors", color.id);
                await onSaved();
              } catch (e) {
                setRefusal((e as Error).message);
              }
            }}
          />
        )}
      </form>
      {refusal && <div className="mt-2"><Notice tone="danger">{refusal}</Notice></div>}
    </li>
  );
}

export function Colors() {
  const colors = useQuery({ queryKey: ["colors"], queryFn: api.colors });
  const materials = useQuery({ queryKey: ["materials"], queryFn: api.materials });
  const queryClient = useQueryClient();
  const refresh = () => queryClient.invalidateQueries({ queryKey: ["colors"] });

  return (
    <>
      <PageHeader title="Colors" detail="The shades you print in. Projects offer some of them for each slot." />
      {colors.error && <Notice tone="danger">{colors.error.message}</Notice>}
      {materials.data?.length === 0 && (
        <div className="mb-4">
          <Notice tone="warn">There are no materials yet, so colors cannot be tied to one. A color needs a material before it can be printed.</Notice>
        </div>
      )}
      <Card>
        <ul className="divide-y divide-border">
          <ColorRow materials={materials.data ?? []} onSaved={refresh} />
          {colors.data?.map((color) => <ColorRow key={color.id} color={color} materials={materials.data ?? []} onSaved={refresh} />)}
        </ul>
      </Card>
      {colors.data?.length === 0 && <p className="mt-3 text-sm text-muted">No colors yet. Add the first one above.</p>}
    </>
  );
}
