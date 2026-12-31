import { useState } from "react";
import type { FormEvent } from "react";
import { useQuery, useQueryClient } from "@tanstack/react-query";
import { api, forgetToken, saveToken } from "@/lib/api";
import { Button, Card, Input, Notice } from "@/components/ui";

export function SignIn() {
  const options = useQuery({ queryKey: ["sign-in-options"], queryFn: api.signInOptions });
  const queryClient = useQueryClient();
  const [token, setToken] = useState("");
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const useToken = async (event: FormEvent) => {
    event.preventDefault();
    setBusy(true);
    setError(null);
    saveToken(token);
    try {
      await api.me();
      await queryClient.invalidateQueries({ queryKey: ["me"] });
    } catch {
      forgetToken();
      setError("That token was not accepted. Check it was copied whole and has not been revoked.");
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="flex min-h-full items-center justify-center p-6">
      <Card className="w-full max-w-sm p-7">
        <div className="mb-6 flex items-center gap-2.5">
          <img src="/favicon.svg" alt="" className="size-10" />
          <h1 className="font-display text-2xl font-semibold tracking-tight">Printdesk</h1>
        </div>

        {options.isError && <Notice tone="danger">Printdesk could not reach its server.</Notice>}

        {options.data?.provider && (
          <Button variant="primary" className="w-full" onClick={() => window.location.assign("/auth/login")}>
            Sign in
          </Button>
        )}

        {options.data && !options.data.provider && (
          <form onSubmit={useToken} className="flex flex-col gap-3">
            <p className="text-sm text-muted">
              This server has no sign-in provider set up, so it accepts an API token instead. Make one on the server with{" "}
              <code className="font-mono text-fg">printdesk create-token</code>.
            </p>
            <label className="flex flex-col gap-1.5 text-sm font-medium">
              API token
              <Input type="password" value={token} onChange={(e) => setToken(e.target.value)} placeholder="pd_…" autoComplete="off" autoFocus />
            </label>
            {error && <Notice tone="danger">{error}</Notice>}
            <Button variant="primary" type="submit" disabled={busy || token.trim() === ""}>
              Continue
            </Button>
          </form>
        )}
      </Card>
    </div>
  );
}
