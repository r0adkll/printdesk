# Architecture

How the decisions in `DESIGN.md` fit together. Decision numbers in brackets.

## Components

| Component | Runs on | Tech | Owns |
|---|---|---|---|
| **Server** | fire-nation, one rootless Podman container | Kotlin, Ktor, Metro, SQLite via SQLDelight [D17, D39] | Projects, versions, plate templates, options, colorways, materials, recipes, presets, runs, job history, previews, the sliced-file cache, API tokens |
| **Web app** | Browser, served by the server | React, TypeScript, Vite, Tailwind, TanStack Query (as Armarium) | Managing the library: import review, projects, materials, recipes, history [D11] |
| **Desktop app** | macOS [D36] | Compose Multiplatform, Circuit, Metro, non-Material UI [D10, D39, D42] | The workbench: run, preflight, slice, dispatch; local import; pulling presets from Bambu Studio [D11, D29] |
| **Shared module** | Inside server and desktop (mobile later) | Kotlin Multiplatform [D24] | Domain model and API contract, API client, 3mf reading and rewriting, preset flattening, purge calculation, the slicer engines. The engines are for the JVM only [D113] |

Later, not version 1: a mobile app as a server-only client [D24], the Shopkeep
link [D27], server-side printer status and direct LAN dispatch [D20, D23, D25].

## Boundaries that must stay clean

- **Slicer engine** [D5, D113]: `slice(job package, where its files come from,
  a folder) -> sliced file + time and grams`. `SlicerEngines` finds the one a
  package is for. Implemented by the command lines of Bambu Studio and
  OrcaSlicer [D114], run on the
  server, or on the desktop when that cannot [D115]. It knows no operating system: a `SlicerLocator` says where
  slicers are. What the server puts in the job file for a slicer is behind
  `JobFileBuilder`.
- **Dispatch driver** [D12]: `dispatch(sliced file, printer, slot mapping,
  print options) -> outcome`. Implemented by the Bambu Connect hand-off
  (desktop only), and on the server by `LanSends`, which sends straight to a
  machine where that is switched on [D116]. It uploads through `PrinterFiles`
  and starts the print over `MachineWatch`'s own connection
  (`MachineWatch.link`), which takes a `StartCommand` and nothing else. Tested
  against `SimulatedPrinter`; of real printers, one P2S has been sent to [D122].
- **Printer status** [D23, D95]: `observe(printer) -> state, loaded filaments`.
  Optional; nothing in version 1 may require it. It informs the pre-print
  check and never ticks or blocks it. On the server, `MachineWatch` stays
  connected to every machine through `PrinterStatusSource.follow`, and is what
  the status routes answer from [D108]. `PrinterStatusSource.read` is a single
  timed reading, for `printer-probe` and for trying a machine before it is
  saved [D96]; the watch steps aside for it. On first contact
  the printer's certificate must come from a bundled Bambu Lab authority
  (`PrinterAuthorities`), or be accepted by its fingerprint [D101].
- **Cameras** [D121]: `CameraSource.watch(target, kind) -> pieces, and why it
  ended` is one connection to one camera; `PrinterCameras` is the real one, and
  the tests lead it to fake cameras. `VideoCamera` is the RTSP client, `H264` puts
  pictures together from packets, and `Mp4` wraps them for players. `Cameras`
  decides when there is a connection, and has one for each machine that is
  watched, for all its viewers. It takes only the access code's standing from `MachineWatch`, and
  nothing waits for it.
  The desktop app decodes video through `VideoDecoder`, which on a Mac is the
  system's own.
- **Live connection** [D108]: `LiveHub` tells every listener what changed and
  never waits for one. `PrintJobs` tells of jobs; `Notices` lists what every
  other changing route tells. `PrintFollower` moves prints along by what the
  machines say, through `PrintJobs`.
  In the desktop app `Live` listens: it hands statuses to the app's
  `MachineWatch`, has `Jobs` and the project list read again, and gives news to
  `Notifications`, which shows it through a `Notifier` [D110].
- **Presets** [D29, D114]: `InstalledPresets` is what a slicer has on a
  computer. Bambu Studio's are files (`DirectoryPresetSource`); OrcaSlicer's
  built-in ones are binary caches (`OrcaPresets`). Each preset carries the
  slicer's word as its flavor, and the server never mixes them for a plate.
- **Platform services** on the desktop [D36]: slicer location, the slicers'
  preset folders, Connect launch.
- **Shopkeep** [D16, D27]: nothing in the model may assume it exists.

## Data model

```
Project 1─* ProjectVersion 1─* Job ─ PlateTemplate (file, by hash)
                               Job 1─* Part ─* Slot (of the version)
Project 1─* Option (shape | color)      color option ─ Slot, allowed Colors
Project 1─* Colorway (named option choices)
Material 1─* Color (shade)              Material 1─* Preset (per printer and slicer)
Recipe ─ slicer, 1─* Preset (process, per printer and slicer)   Job ─ Recipe
Job 1─* object ─ seam corner (by job and object name) [D103]
Printer 1─* machine Preset (per slicer), dispatch driver, plate type
Printer 1─* Machine (address, serial, pinned certificate, whether its issuer was verified, encrypted access code) [D96, D101]
PrintJob (project version, every option choice, colors as they were, quantity, code) 1─* JobPrint
JobPrint ─ plate (a Job of the version), copy, code, printer, machine, status, slice numbers [D105]
PrintJob ─ slicer of each plate, as it was [D114]
PrintJob ─ which objects of each plate it prints, where not all [D125]
PrintJob ─ adjustments it sets, by id; the list of them is in code (`Adjustments`) [D112]
Preset: slicer flavor, system base version, document, version history [D4, D29]
```

- A project version freezes when a run first uses it [D30].
- `PrintJob` is the glossary's job, and `Job` a plate, until the older name is
  changed in code [D105]. Names of a deleted printer, machine or colorway stay
  on the jobs that used them.
- Files (plate templates, preview layers, imported originals) are
  stored once by content hash [D17]. Sliced files are too, in a store of their
  own that deletes them again [D115].
- A sliced file's cache key is the hash of plate template + flattened presets
  + what adjustments set [D112] + colors + purge matrix + engine version [D13].

## Flow: import

1. A slicer file or mesh is uploaded (web) or picked locally (desktop).
2. The shared 3mf reader extracts plates, objects, parts, filament slots,
   colors, per-object overrides and embedded presets.
3. The server proposes plates, slots, options and colorways, and matches embedded
   presets to existing materials and recipes [D3].
4. The user confirms in the web app. On confirm: plate templates are written
   with all settings stripped [D2], preview layers are rendered [D35], and the
   original file is kept by hash for reference.

## Flow: a job

1. In the desktop app the user starts a new job of a project: option choices
   (or a colorway), a quantity, which plates, and a machine for each [D107].
   The dialog asks the server what these resolve to for each printer in use:
   the plates, and for each the recipe's process preset and the materials'
   presets [D34]. What is missing is said there.
2. The server stores the job and its prints, one for each copy of each plate,
   with their codes [D105]. Every print starts as slicing.
3. The server's worker makes each print's package, or the desktop's asks for it
   when the print is a desktop's to slice [D115]: the job file built for
   the job's version and colors (template + colors + slot mapping + seam
   corners [D103], without the objects the job leaves out [D125]), the presets
   to load, and what adjustments set over them [D112]. It reuses an earlier slice of
   exactly the same [D70] or runs the slicer engine, gives the print its own
   named file, and reports the numbers. The server keeps the file until 30 days
   after the job is over; a desktop sends it the ones it sliced.
4. Send opens the check of what has to be loaded, beside what the machine says
   it has [D90, D97].
5. The desktop fetches the file from the server if it is not there yet, and the
   dispatch driver for that printer sends it: today, Bambu Connect
   opens with it, and the printer and slots are chosen there [D12]. The desktop
   then tells the server that the print was sent. Or, where that is
   switched on, "Send from server" in either app has the server send its file to
   the machine itself and start it, after a check of its own [D116, D118].
6. The server finds the print by its code in what the machine says it prints,
   and follows it from there [D108]. A person can set any status by hand.
   Each change reaches the desktop app over the live connection, and the end
   of a print or a job as a notification [D110].

## Deployment

- Image `ghcr.io/r0adkll/printdesk:<version>`, public [D22, D44]; declared as
  `firenation.services.printdesk` beside Armarium's definition in the nix
  repo, `access = "private"`, `subdomain = "printdesk"` [D18].
- State mounted from `/mnt/home/stacks/printdesk`: `db/`, `files/` (by hash),
  `snapshots/` (nightly SQLite snapshot written before 03:00) [D17].
- Secrets through sops: session secret, Pocket ID client, token-sealing key.
- The image must run as an arbitrary UID with GID 0.
- Needed in the nix repo before first deploy: the sops keys and a Pocket ID
  client.

## Module map (starting point, about fifteen) [D40]

```
shared/model        domain types, API contract (kotlinx.serialization)
shared/api-client   handwritten Ktor client
shared/threemf      read, strip, rewrite 3mf
shared/presets      flatten, diff, flavor handling
shared/status       printer report parsing and merging [D95], machines and
                    loaded-filament comparison [D96]
shared/live         live connection: its messages and the client [D108]
shared/purge        purge matrix calculation
shared/preview      flat layered preview rendering
shared/engine       slicer engines: running one, reading and checking what it made [D113] (JVM)
server/             Ktor app: api, db, files, import, runs, auth
web/                React app
desktop/app         entry point, DI graph, windows, menu bar
desktop/ui          design system (non-Material)
desktop/features    new job, jobs, preflight, import, presets
desktop/platform    macOS services: where slicers are, Connect driver, preset folder
gradle/build-logic  convention plugins, copied from Campfire and renamed
```
