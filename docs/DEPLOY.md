# Deploying the server

One container, one data folder. CI publishes the image to
`ghcr.io/r0adkll/printdesk` on every push to `main` (tag `main`) and on
version tags (`v0.1.0` gives `0.1.0` and `0.1`).

## What it needs

| | |
|---|---|
| Port | 8080 inside the container (`PRINTDESK_PORT`) |
| State | `/data` (`PRINTDESK_DATA_DIR`): `db/`, `files/`, `sliced/`, `backup/`, `session.key`. Back up all of it but `sliced/`, whose files can be made again. |
| Health | `GET /healthz` answers `ok` |
| User | Runs as uid 1001 by default; any uid works if it can write `/data` |
| Memory | 2 GB for one plate at a time, and 1 GB more for each other one. The server itself needs about 500 MB; a slicer needs up to about 800 MB for a detailed plate, and is stopped when there is too little. |
| Writable | `/data` and `/tmp`; the rest of the image can be read-only. With a read-only image, `/tmp` has to be a tmpfs that allows programs (`--tmpfs /tmp:exec`), as SQLite loads its library from there. |
| Disk | About 2 GB for the image, and sliced files of 1 to 100 MB each until 30 days after their job is over |

Losing `session.key` only signs everyone out. Losing `db` or `files` loses
the library.

## Environment

| Variable | Needed | Meaning |
|---|---|---|
| `PRINTDESK_PUBLIC_URL` | for browser sign-in | The address people reach the server at, such as `https://printdesk.example.com`. Sign-in redirects return to `<this>/auth/callback`, and cookies are marked secure when it is `https`. |
| `PRINTDESK_OIDC_ISSUER` | for browser sign-in | The OpenID Connect provider's address. Leaving it unset turns browser sign-in off; API tokens still work. |
| `PRINTDESK_OIDC_CLIENT_ID` | with the issuer | |
| `PRINTDESK_OIDC_CLIENT_SECRET` | with the issuer | Keep it in a secret store, not in the unit file. |
| `PRINTDESK_OIDC_ALLOWED` | with the issuer | Comma-separated emails, usernames or subject ids allowed to sign in. The server refuses to start without it when an issuer is set. |
| `PRINTDESK_CATALOG_URL` | no | Where the list of filament makers and colors is downloaded from: about 4 MB, once a week, and the only thing the server fetches from the internet by itself. Unset, it is the Open Filament Database. `off` stops the fetching; the catalog is then empty. |
| `PRINTDESK_SECRET_KEY` | for printer status | Encrypts the printers' access codes. See "Reading printer status". Keep it in a secret store. |
| `PRINTDESK_SCRATCH_DIR` | no | Where slicers work, in a folder `slicing` that is emptied on starting. Unset, it is the data folder. |
| `PRINTDESK_SLICE_TIMEOUT_MINUTES` | no | How long one slice can take: 30 unless set. |
| `PRINTDESK_SLICERS_DIR` | no | Where the slicers are: `/opt/slicers` unless set. |

At the provider, register a client with the redirect address
`<PRINTDESK_PUBLIC_URL>/auth/callback` and the scopes `openid profile email`.

## Slicing

The image has Bambu Studio and OrcaSlicer on x86_64, and OrcaSlicer alone on
arm64, for which there is no Bambu Studio (D115). `THIRD_PARTY.md` says which
releases, and where their source is. Whether the server slices, and how many
plates at once, is set on the web app's Printers page; it does, one
at a time, unless told otherwise.

Slicers run as the server's user, without its environment. They also run without
a network where the container may make a user namespace of its own; most do not
allow that, and the log says at the first slice which it is. Nothing depends on it.

Each slice works in a folder under `/data/slicing`, a few hundred MB at most, that
is deleted after it. `PRINTDESK_SCRATCH_DIR` puts it elsewhere, such as on a tmpfs.

## First token

Nothing can call the API without a session or a token (D47). Make the first
token inside the container:

```
podman exec printdesk printdesk create-token desktop
```

The secret is printed once.

## A quadlet-style service, as a starting point

This follows the shape of the owner's other services. **It has not been
deployed**; treat it as a draft.

```nix
printdesk = {
  image = "ghcr.io/r0adkll/printdesk:main";
  identity = "user";
  uid = 1001;
  port = 8080;
  access = "private";
  subdomain = "printdesk";
  state."" = "/data";
  environment = {
    HOME = "/data";
    TZ = "Etc/UTC"; # set your own zone: the snapshot time is read in it
    PRINTDESK_PUBLIC_URL = "https://printdesk.example.com";
    PRINTDESK_OIDC_ISSUER = "https://id.example.com";
    PRINTDESK_OIDC_CLIENT_ID = "printdesk";
    PRINTDESK_OIDC_ALLOWED = "you@example.com";
  };
  secrets.env.PRINTDESK_OIDC_CLIENT_SECRET = "printdesk/oidc-client-secret";
  secrets.env.PRINTDESK_SECRET_KEY = "printdesk/secret-key";
};
```

## Copying presets in

Presets come from the slicer. On the computer that has Bambu Studio:

```
./gradlew :cli:installDist
export PRINTDESK_TOKEN=<an API token>
cli/build/install/printdesk-cli/bin/printdesk-cli presets list
cli/build/install/printdesk-cli/bin/printdesk-cli presets push \
  --server https://printdesk.example.com --all --machine "Bambu Lab P2S 0.4 nozzle"
```

`--all` sends every preset of your own. Built-in presets you print with,
such as a stock machine preset, are named one by one. Running it again
after tuning a preset adds a new version of just that preset.

## Printing from the terminal

Until the desktop app has a window, the same tool dispatches prints:

```
printdesk-cli print --server https://printdesk.example.com --project "Pocket Case" --colorway Royal
```

It slices each plate with Bambu Studio and reports the time and the filaments
to load, in order. Add `--send` to open each sliced file in Bambu Connect,
where you choose the printer and start it. A plate sliced before is not
sliced again while its file, presets and colors are unchanged; `--fresh`
slices it again anyway.

## Reading printer status

The server can read the state and loaded filaments of each machine, which is
one physical printer (D96). It needs two things: a key and a way through the
network.

**The key.** Access codes are stored encrypted, with a key that only the
environment holds. Make one, and put it in the deployment's secret store as
`PRINTDESK_SECRET_KEY`:

```
podman exec printdesk printdesk secret-key
```

It prints a new key each time and keeps nothing.

- Without the key, or with something that is not one, the server runs as
  usual, but saving a machine or reading its status answers that
  `PRINTDESK_SECRET_KEY` is needed.
- If the key is lost or changed, the machines stay, and each needs its access
  code entered again. Nothing else is encrypted with it.
- Database snapshots and backups hold the codes only in encrypted form. They
  are of no use without the key, so do not keep it beside them.

**The network.** The server must reach each printer on TCP port 8883. If the
printers are on their own network, allow that from the server's address to
each printer's, such as `192.0.2.10`; nothing needs to be opened the other
way. Give the printers fixed addresses, since a machine is kept by its
address.

Only for a machine where sending prints over the local network is switched on
(D116), the server also needs TCP port 990 and the high ports the printer opens
for each file, and the printer needs a USB drive (P2S) or its SD card (P1S) in it.
See `docs/LAN-SENDING.md`, also for what else that asks of the printer.

Only for a machine whose camera is switched on (D121), the server also needs TCP
port 6000 (P1 and A1 series) or 322 (the others). See `docs/CAMERAS.md`.

While it runs, the server keeps one connection open to every machine, all the
time (D108). It makes it again when it breaks, so a printer that is switched
off shows up in the firewall's log as an attempt about once a minute. A rule
that ends idle connections should allow at least a minute; the server sends
something every 30 seconds. Printers allow only a few connections at once, and
this takes one of them. Without `PRINTDESK_SECRET_KEY` nothing is connected to.

The log has a line, with the machine's name, each time its connection is made,
breaks or is refused, also for its camera while someone watches, and for each
step of sending a print to it. It also has the name and file of each print a
machine begins, with the print code found in it. Serial numbers, addresses and
access codes are not logged.

A machine's certificate is remembered when it is added. If the server later
says "This is not the printer that was added", something else is at that
address, or the printer has a new certificate. The access code was not sent.
If you are sure it is your printer, save the machine again with its access
code.

Before a machine is added, its certificate must come from a Bambu Lab
authority that Printdesk knows (D101). If the server says it does not, the
access code was not sent. The device may be a newer model than this version of
Printdesk, or something else on the network pretending to be the printer. The
machine's form shows the certificate's issuer and SHA-256, and "Add anyway"
goes on with that one certificate after a second press. The machine is then
marked "Issuer not verified". A new model's authority can be added to
Printdesk: see `server/src/main/resources/bambu-ca/README.md`.

## Behind a reverse proxy

Clients hold a WebSocket open at `/api/v1/live` to hear of changes (see
`LIVE.md`), and for a camera being watched (D121). A proxy in front of the server has to let it through:

- Caddy's `reverse_proxy` does so without being told.
- nginx needs HTTP/1.1 and two headers, and the host as the browser sent it:

  ```
  location / {
    proxy_pass http://127.0.0.1:8080;
    proxy_http_version 1.1;
    proxy_set_header Upgrade $http_upgrade;
    proxy_set_header Connection "upgrade";
    proxy_set_header Host $host;
  }
  ```

- The proxy must not end connections that are quiet for less than a minute.
  The server pings every 20 seconds.
- A browser may listen only from the server's own pages. They are known by
  `PRINTDESK_PUBLIC_URL`, or by the `Host` header when the proxy passes it on.
  If the web app works but never updates by itself, check those two.

Everything else works without this; clients then only see changes when they
read again. This has not been tried behind a real proxy yet. To try it:

```
curl -i --http1.1 -H "Authorization: Bearer <token>" -H "Connection: Upgrade" \
  -H "Upgrade: websocket" -H "Sec-WebSocket-Version: 13" \
  -H "Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==" https://printdesk.example.com/api/v1/live
```

It should answer `101 Switching Protocols`.

## Probing a printer

Finds out whether a printer lets the server read its status (D95). It
listens, asks once for the printer's full state, and prints what came back.
It changes nothing on the printer and stores nothing.

The server must be able to reach the printer on TCP port 8883. If the
printers are on their own network, that takes a firewall rule from the
server to each printer; nothing needs to be opened the other way.

You need the printer's address, its serial number and its LAN access code,
all shown on the printer's screen. Run it where the server runs:

```
podman exec -it printdesk /opt/printdesk/bin/printdesk printer-probe \
  --host 192.0.2.10 --serial 01P00A000000000
```

It asks for the access code and does not show it as you type. `-it` is what
lets it ask. Without a terminal, put the code in the environment variable
`PRINTDESK_PRINTER_CODE`; it is never an argument, since other programs can
see those.

- `--seconds 60` listens for longer than the usual 20.
- `--save /tmp/reports.jsonl` also writes the messages to a new file, one per
  line, with serial numbers, spool tags and network addresses replaced.
  Names of print jobs are kept. Look it over before sharing it. Fetch it with
  `podman cp printdesk:/tmp/reports.jsonl .`.
- `--accept-fingerprint <sha256>` goes on although no Bambu Lab authority
  Printdesk knows issued the certificate, if it is exactly the one with that
  SHA-256. The access code is then sent to that device. Run the probe without
  it first, and use it only if you are sure the device is your printer.

Before the sign-in it prints the certificate: whether it matches the serial,
how many certificates the printer presented, the issuer, whether that is a
known Bambu Lab authority, and the SHA-256.

It ends with "status can be read" and what the printer said, or with one of
these:

| It says | It means |
|---|---|
| There is no address for the name | The name is wrong, or the container cannot look it up. Use the address. |
| Could not reach port 8883 | The printer is off, the address is wrong, or a firewall drops the connection. |
| Connection refused | Something is at that address but does not listen on 8883, or a firewall turned the connection away. |
| No secure connection could be made | The port is open but the TLS handshake failed. It may not be a printer. |
| The certificate is for another serial | The address belongs to another printer, or the serial has a typo. The code was not sent. |
| The certificate was not issued by a Bambu Lab authority this version knows | It is a newer model than this version of Printdesk, its certificate is out of date, or it is something else pretending to be the printer. The code was not sent. See `--accept-fingerprint`. |
| The printer refused the access code | The code is wrong, or was changed on the printer. |
| The printer did not answer the sign-in, or refused it for another reason | It may be busy, or have too many connections. Try again. |
| Refused to send its reports, or never agreed to | The sign-in worked but reading did not. |
| Sent no report within the time | Signed in, but nothing came. Try `--seconds 60`. |
| Closed the connection when asked for its full state | It may refuse requests unless it is in Developer Mode. The probe has already tried again by only listening. |
| Closed the connection before sending a report | It dropped out for another reason. Try again. |

A P2S in its normal cloud-connected mode has been read this way. The
P1-series has not been tried yet. A printer that will not give its
status is left as it is; no printer changes mode for this.

## Building a signed desktop app

The desktop app is built without a Developer ID signature unless the Mac
that builds it asks for one. On a Mac with a Developer ID Application
certificate in its Keychain, put two lines in `~/.gradle/gradle.properties`
(never in this repository):

```
compose.desktop.mac.sign=true
compose.desktop.mac.signing.identity=Your Name
```

The identity is the certificate's name; `security find-identity -v -p codesigning`
lists what there is, and the part before the name, `Developer ID
Application: `, can be left out. Then build, and check the result:

```
./gradlew :desktop:app:createDistributable
codesign -dv --verbose=2 desktop/app/build/compose/binaries/main/app/Printdesk.app
```

A signed app shows `Authority=Developer ID Application: Your Name` among the
lines. **This has not been tried yet.** Notarization is not set up, so macOS
still warns about a copy downloaded on another Mac.

## Backups

Every night at 02:30 the server writes a complete, consistent copy of the
database to `/data/backup/printdesk.db`. **Restore from that file**, not from
`db/printdesk.db`: a file-level backup can catch the live database
mid-write. Files under `files/` are written once and never changed, so they
are safe to copy at any time.

- `PRINTDESK_SNAPSHOT_AT` changes the time (`01:15`) or turns it off (`off`).
  It must fall before the backup job runs.
- The time is read in the container's time zone, which is UTC unless `TZ`
  is set.
- `podman exec printdesk printdesk snapshot` takes one now; it is safe while
  the server runs.

To restore: stop the container, copy `backup/printdesk.db` over
`db/printdesk.db`, remove any `db/printdesk.db-wal` and `-shm` files, start
it again.

This was rehearsed on 2026-12-29 on a development machine: a snapshot was
taken while the server ran, data was changed afterwards, and the snapshot
was restored into a new folder by the steps above. The server came back
with the data as of the snapshot, the API token still worked, and it could
still build a job file and draw a preview. Anything changed after the
snapshot is lost, as expected. It has not been rehearsed on the real host.
