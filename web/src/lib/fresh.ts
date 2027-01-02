// Keeping what has been read true when something changes. A reading that began before a change can end after
// it, and would then show what was there before.
import type { Query, QueryClient, QueryKey } from "@tanstack/react-query";

/** Has the queries that pass [which] read again, and resolves once those on show have. */
export async function rereadWhere(client: QueryClient, which: (query: Query) => boolean) {
  // Invalidating starts later readings anew by itself, but takes the answer of a first one that is still on its way.
  await client.cancelQueries({ predicate: (query) => query.state.data === undefined && which(query) });
  await client.invalidateQueries({ predicate: which });
}

/** Has every query under each of [keys] read again after a change. */
export const reread = (client: QueryClient, ...keys: QueryKey[]) =>
  rereadWhere(client, (query) => keys.some((key) => key.every((part, at) => query.queryKey[at] === part)));

/** Keeps what the server answered a change with, in place of anything still being read. */
export async function keep<T>(client: QueryClient, key: QueryKey, saved: T) {
  await client.cancelQueries({ queryKey: key, exact: true });
  client.setQueryData<T>(key, saved);
}
