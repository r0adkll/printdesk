import { useState } from "react";
import type { FormEvent } from "react";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { Copy } from "lucide-react";
import { api } from "@/lib/api";
import type { CreatedToken } from "@/lib/api";
import { reread } from "@/lib/fresh";
import { Button, Card, DeleteButton, Input, Notice, PageHeader, SectionTitle } from "@/components/ui";

const when = (millis: number | null) => (millis === null ? "never" : new Date(millis).toLocaleString());

export function Tokens() {
  const tokens = useQuery({ queryKey: ["tokens"], queryFn: api.tokens });
  const queryClient = useQueryClient();
  const [name, setName] = useState("");
  const [made, setMade] = useState<CreatedToken | null>(null);
  const [copied, setCopied] = useState(false);
  const [refusal, setRefusal] = useState<string | null>(null);
  const refresh = () => reread(queryClient, ["tokens"]);

  const attempt = async (action: () => Promise<unknown>) => {
    setRefusal(null);
    try {
      await action();
      await refresh();
    } catch (e) {
      setRefusal((e as Error).message);
    }
  };
  const create = (event: FormEvent) => {
    event.preventDefault();
    void attempt(async () => {
      setMade(await api.createToken(name));
      setCopied(false);
      setName("");
    });
  };

  const live = tokens.data?.filter((token) => !token.revoked) ?? [];
  const revoked = tokens.data?.filter((token) => token.revoked) ?? [];

  return (
    <>
      <PageHeader title="API tokens" detail="What programs sign in with: the desktop app, the preset tool, scripts. Each gets its own, so one can be revoked without touching the rest." />
      {tokens.error && <Notice tone="danger">{tokens.error.message}</Notice>}

      {made && (
        <div className="mb-5">
          <Notice tone="ok">
            <p className="font-medium text-fg">Token "{made.token.name}" created. Copy it now: it is not shown again.</p>
            <div className="mt-2 flex flex-wrap items-center gap-2">
              <code className="rounded bg-bg px-2 py-1 font-mono text-sm text-fg" data-testid="secret">{made.secret}</code>
              <Button variant="secondary" onClick={() => navigator.clipboard.writeText(made.secret).then(() => setCopied(true))}><Copy className="size-4" /> {copied ? "Copied" : "Copy"}</Button>
              <Button variant="ghost" onClick={() => setMade(null)}>Done</Button>
            </div>
          </Notice>
        </div>
      )}

      <SectionTitle>Make a token</SectionTitle>
      <Card className="mb-6 p-4">
        <form onSubmit={create} className="flex flex-wrap items-center gap-3">
          <Input value={name} onChange={(e) => setName(e.target.value)} placeholder="What will use it, such as Desktop app on the studio Mac" aria-label="Name of the new token" className="min-w-64 flex-1" />
          <Button type="submit" variant="primary" disabled={name.trim() === ""}>Make token</Button>
        </form>
        {refusal && <div className="mt-3"><Notice tone="danger">{refusal}</Notice></div>}
      </Card>

      <SectionTitle>Tokens in use</SectionTitle>
      <Card>
        <ul className="divide-y divide-border">
          {live.map((token) => (
            <li key={token.id} className="flex flex-wrap items-center justify-between gap-3 px-4 py-2.5">
              <div className="min-w-0">
                <div className="truncate font-medium">{token.name}</div>
                <div className="text-sm text-muted">Made {when(token.createdAtEpochMillis)} · last used {when(token.lastUsedAtEpochMillis)}</div>
              </div>
              <DeleteButton what={token.name} consequence="Whatever uses it stops working at once." onDelete={() => void attempt(() => api.revokeToken(token.id))} />
            </li>
          ))}
          {tokens.data && live.length === 0 && <li className="px-4 py-3 text-muted">No tokens.</li>}
        </ul>
      </Card>
      {revoked.length > 0 && <p className="mt-3 text-sm text-subtle">{revoked.length} revoked {revoked.length === 1 ? "token is" : "tokens are"} kept on record: {revoked.map((token) => token.name).join(", ")}.</p>}
    </>
  );
}
