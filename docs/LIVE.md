# The live connection

How a client hears of changes as they happen (D108). Kotlin clients use
`LiveClient` in `shared/live`, which does all of this. This page is for the
others, such as the web app.

## Connecting

Open a WebSocket to `/api/v1/live`: `wss://printdesk.example.com/api/v1/live`.

- **With a token**: send it with the upgrade request, as on every other
  route: `Authorization: Bearer <token>`.
- **In a browser** that is signed in: nothing to add. The browser sends the
  session's cookie with the upgrade. The page must come from this server; from
  any other address the answer is 403.
- Without either, the upgrade is refused with 401. A browser does not tell a
  page the status of a refused upgrade, only that the socket closed. Ask
  `GET /api/v1/me` to find out: a 401 there means signing in again.

A browser cannot add a header to a WebSocket, so a page that signed in with an
API token (a server with no sign-in provider) cannot connect, and has to ask on
a clock.

Signing out does not end a connection that is already open: close it yourself.

A development server that passes `/api` on, such as Vite's, has to pass on
WebSockets too, and keep the `Host` the browser sent (in Vite, `ws: true` and
no `changeOrigin`), or the page is not taken for the server's own.

A client only listens. Changes are made through the other routes, and what a
client sends here is passed over.

## Messages

Each text frame is one JSON object with a `type`. Their exact fields are in
`docs/openapi.json`, as `LiveMessage`. Pass over a `type` you do not know, and
fields you do not know: a newer server may add some without changing the
protocol's number.

| `type` | Fields | It means |
|---|---|---|
| `hello` | `protocol` (now 1), `serverTimeEpochMillis` | Always first. Read again everything on show. |
| `machineStatus` | `status`, as `GET /machines/{id}/status` answers | After the hello, one for each machine that has been heard of; later, whenever one changes. |
| `jobChanged` | `jobId`, `projectId`, `deleted` | Read the job again, and lists with it. Its prints count as part of it. |
| `projectsChanged` | | Read the list of projects again. |
| `projectChanged` | `projectId`, `deleted` | Read the project again. When it was deleted, its jobs are gone too; there is no `jobChanged` for each. |
| `machinesChanged` | | Read the list of machines again. Forget the status of those no longer in it. Names in jobs may have changed. |
| `settingsChanged` | | Read printers, presets, materials, colors, recipes and how the server slices again. |
| `notification` | see below | Something a person may want to be told of. |

A change you made yourself comes back to you as well.

A machine's status is sent at once when what it is doing changes, at most once
a second for other changes, and at most every five seconds while only progress,
time left, temperature or humidity move. Nothing is sent while nothing changes,
so an old time in the last status of a machine is not a sign of trouble: when a
machine cannot be read, a status with a `problem` says so, and its
`lastHeardAtEpochMillis` is when the machine was last heard, if it was since the
server started. `printCode` is the code of the Printdesk print the state is about,
or null when the file is not from Printdesk.

### Notifications

`kind` is one of:

- `PRINT_FINISHED`: a machine finished a print.
- `PRINT_NEEDS_ATTENTION`: a print stopped at its machine, or the machine went
  on to something else and nobody saw how the print ended.
- `JOB_FINISHED`: every print of a job is done or cancelled, and at least one
  is done. Comes after the `PRINT_FINISHED` of its last print.
- `SLICE_FAILED`: the server could not slice a plate, and `message` says why.
  One comes for all the copies that waited for the same slice. What a desktop
  cannot slice raises none.

With it come `id`, `jobId`, `jobName`, `projectId`, `message` (plain words) and
`atEpochMillis`, and for the first two also `printId`, `plateName`, `copy` and
`machineName`, which are null for a job. `SLICE_FAILED` has a `plateName`, and a
`printId` and `copy` when it is about one copy only. More kinds may come: pass
over one you do not know. What a person set by hand raises no
notification about the print, but can finish the job.

A notification is sent once, to whoever is connected at that moment. It is not
sent again on connecting. The `id` is unique, so a client that is connected
twice can show it once.

## When it breaks

Nothing is kept for a client that is away. Connect again, waiting a little
longer after each failure (1 second, doubling to a minute, with some chance in
it), and read everything again at the `hello`.

The server ends a connection when:

- the client does not answer pings, which are sent every 20 seconds (browsers
  answer by themselves);
- the client takes messages so slowly that more than 256 are waiting for it;
- its token is revoked;
- it has lasted 12 hours, so that whether it may still listen is checked again.
