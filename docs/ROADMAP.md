# Roadmap

Order fixed by D26. Each milestone is usable on its own. Spikes listed under a
milestone must pass before the work that depends on them starts.

## Milestone 1: Core

Repository skeleton, convention plugins, `shared` modules, server with file
store, data model and API. No UI beyond a health page.

- Port the spike scripts to Kotlin: 3mf reader, settings stripper, colorway
  rewriter, preset flattener.
- Server: SQLDelight schema and migrations, content-addressed file store,
  nightly snapshot, OpenAPI output, API tokens, Pocket ID sign-in.
- **Exit:** uploading a real colorway 3mf through the API yields a stored
  plate template with settings stripped, and the flattener reproduces the
  seven presets the spike flattened, byte-for-byte in the values that matter.

Spikes: none new. OQ2 (purge calculation) can start here.

Progress (2026-12-29):
- Done: Gradle skeleton and convention plugins; `shared:threemf` (XML tree,
  archive, reader, template stripping, carrier, colour and part-slot
  rewriting, JVM zip IO); `shared:presets` (flattener). 28 tests; both modules
  compile for iOS. The reader agrees with the Python spike on the real
  Chromatic and Analogue Pocket files.
- Also done: parts are addressed by object and part id; the flattener reads
  Bambu Studio's folders and matches the Python spike exactly on eight real
  presets; the carrier experiment is finished (D46) and the job builder
  writes purge and layout settings. 33 tests.
- Server, first slice: content-addressed file store, SQLDelight database,
  `POST /api/v1/imports` turning an uploaded slicer file into a stored
  original, a settings-free template, kept layout settings and a draft;
  `shared:model` holds the API shapes. 43 tests. The first exit criterion is
  met: the real Chromatic Volt file uploaded through the running server came
  back as a template with no settings and an unchanged original.
- Projects: `POST /api/v1/imports/{id}/confirm` turns a draft into a project
  with a first version, named slots, jobs (one per kept plate) and parts,
  all or nothing, with each refusal explained. Tables: project,
  project_version, slot, job, job_part. Foreign keys are enforced. 51 tests.
  Run end to end on the real Chromatic Volt file.
- Sign-in (D47): every API route needs a browser session or an API token.
  OpenID Connect code flow with PKCE and an allow-list; encrypted session
  cookie; hashed API tokens; `printdesk create-token` for the first one.
  67 tests, the provider faked in tests. Not yet tried against the real
  Pocket ID.
- Options and colorways (D48): colors, color and shape options, colorways,
  and `POST /api/v1/projects/{id}/resolve`, which says which jobs print and
  what color each used slot gets. 83 tests.
- Print settings (D49): versioned presets, printers, materials, recipes,
  a recipe per job, and resolution down to exact preset versions per job.
  96 tests. Eight real flattened presets stored and read back unchanged.
- Job files (D50): the settings document is generated from the job's
  presets, and `POST /projects/{id}/jobs/{job}/package` returns the job
  file and the presets to slice it with. 108 tests. Run end to end on the
  real Chromatic Volt file: imported, set up, packaged by the server and
  sliced by Bambu Studio 2.9.2 with no errors (3h 53m, against 3h 53m for
  the original file with the same presets; filament use differs only by
  the placeholder purge volumes).
- Dockerfile and CI: the image builds and was run locally as an arbitrary
  user with a mounted data folder: token made with `create-token`, the
  Chromatic flow run against it, data kept across a restart, health check
  healthy. CI (tests, an iOS compile of the shared modules, image to GHCR)
  is written but has not run yet: it triggers on `main` and pull requests.
  See `docs/DEPLOY.md`. Job files now get a fixed zip timestamp, so the
  same job gives the same hash on one server; the bytes still differ
  between operating systems because their compression libraries differ.
- Merged to `main` (pull request 1); CI passed and published
  `ghcr.io/r0adkll/printdesk:main`.
- Nightly snapshot (D17): a consistent copy of the database is written to
  `backup/printdesk.db` at 02:30 (`PRINTDESK_SNAPSHOT_AT`), and
  `printdesk snapshot` takes one on demand. 115 tests. Run on the real
  binary: taken by command while the server ran, passed SQLite's integrity
  check, and taken again by the schedule.
- Nightly snapshot merged (pull request 2).
- Project versions (D51): `POST /projects/{id}/versions` adds the next
  version from an import draft and lists what no longer lines up. 121
  tests.
- Project versions merged (pull request 3).
- OpenAPI (D52): `docs/openapi.json`, generated from the model and checked
  against the real routes by tests. 126 tests. TypeScript types generate
  from it with openapi-typescript 7, and Redocly's linter passes it with
  one warning (no licence named yet).
- OpenAPI merged (pull request 4). Milestone 2 started.
- Web app, first slice (D53): sign-in, the projects list, a project page
  with what is still to set up, and the import flow (upload, review,
  name slots and jobs, create a project or add a version). Driven in
  headless Chrome with the real Chromatic files: a refused upload, a new
  project from the Volt file, and the Midnight file added as version 2.
  130 server tests. The web app has no tests of its own yet. The container
  image with the web stage was not built locally (Docker Desktop would not
  start); CI builds it on `main`.
- Web app merged (pull request 5); CI built and published the image with
  the web app in it.
- Colors, options and colorways in the web app: a colors page, and on the
  project page the colors each slot offers, choices between jobs, saved
  colorways, and a check of what any colorway would print. Driven in
  headless Chrome on the real Chromatic project, including the refusals
  (a duplicate color, a bad hex value, an option change that would break
  a colorway).
- Editors merged (pull request 6).
- Printers, materials, recipes and presets in the web app, and a recipe
  per job on the project page. Presets are listed, not edited: they come
  from the slicer. Driven in headless Chrome: with real presets sent to
  the API, the Chromatic project was taken to "ready" entirely in the web
  app, the case on a P2S and the TPU inserts on a P1S. The inserts job was
  then packaged and sliced by Bambu Studio 2.9.2 for the P1S (88.6 g, the
  same as the hand-driven spike).
- Found while slicing: a job laid out for one printer may need
  `--arrange` when sent to another (the inserts plate on the P1S does).
  The package does not say so yet; the desktop app will need to know.
- Setup pages merged (pull request 7).
- Preset sync (D54): `printdesk-cli presets list` and `presets push`. 11
  tests. Run against the real Bambu Studio folders and a local server: 32
  of 34 presets sent (the two refused inherit from a built-in preset that
  Bambu Studio no longer ships), a second run sent nothing new, and the
  eight presets flattened by hand in the spike match what the tool sent.
- Preset sync merged (pull request 8).
- Web tests: `web/e2e`, a Playwright suite that starts a real server on an
  empty data folder and walks one journey in a real browser, from sign-in
  to a project that is ready to print and a second version of it. It uses
  made-up slicer files and presets, never real ones. Seven tests; CI runs
  them. They found a bug, now fixed: two recipes chosen in quick
  succession could leave only the second.
- The iOS compile now runs only when the shared modules or the build setup
  change, and is skipped otherwise. It keeps the job name `ios`, which the
  rules on `main` require.
- Web tests merged (pull request 9).
- Deleting and tokens: colors, materials and recipes can be deleted once
  nothing depends on them, and the refusal names what does. Deleting a
  printer takes its preset assignments with it. An API tokens page lists,
  makes and revokes tokens. 146 server tests, 9 browser tests. Making a
  token in the browser needs a provider sign-in, so that path is covered
  by server tests only.
- Deletes and tokens merged (pull request 10).
- Previews (D56): the server draws projects and jobs from their geometry
  in the colours of any colorway; the web app shows them on the projects
  list, the project page and each colorway. 152 server tests. Drawn for
  the real Chromatic project: the underside view shows the lid's stripes,
  and each picture takes well under a second.
- Previews merged (pull request 11).
- Milestone 2 is feature-complete for a first deploy. Left: bare-mesh
  import (D3).

Milestone 3 progress:

- Dispatch core (D57): `desktop/core` and `printdesk-cli print`. 14 new
  tests. Run for real: with the Chromatic project set up on a local
  server, one command sliced both jobs with Bambu Studio 2.9.2 in about
  three seconds: the case for the P2S (3h 53m, four filaments) and the
  TPU inserts for the P1S (7h 11m, 88.6 g, parts placed again to fit).
  Nothing was sent to Bambu Connect.
- Dispatch core merged (pull request 12). The hand-off was run once: Bambu
  Connect opened; what it showed awaits the owner's report (OQ3).
- Licence chosen: AGPL-3.0 (D58). Desktop toolkit chosen: own design
  system on Compose Foundation with Compose Unstyled (D59).
- Purge volumes calculated (D60): job packages no longer carry a
  placeholder or a warning.
- Bare-mesh import (D61): STL and plain 3mf files import like slicer
  files. Milestone 2 is complete.
- Desktop window (D62): connect, projects, and a project screen that
  slices and hands off. 9 tests drive it off-screen.
- Menu bar, shortcuts and a packaged build (D63).
- Restore from a snapshot rehearsed on a development machine: works
  (see DEPLOY.md). Projects can be deleted (D64).
- First deploy done by the owner (2026-12-30): the server answers on the
  home network, and presets were pushed with the command-line tool.
- Presets screen in the desktop app (D66): printers first, built-in
  presets included.
- Desktop layout reworked into one window of panes (D67).
- Presets screen reworked: a printer at a time, a review before sending (D69).
- An earlier slice is reused when nothing has changed (D70).
- An object's seam can be hidden at a chosen corner (D103), chosen in the
  desktop app or the web app (D120). Confirmed on a print.
- Jobs are kept on the server, with their prints and codes, behind an API
  (D105).
- Jobs are made, sliced in the background and sent in the desktop app, in
  place of its queue (D107).
- The web app lists jobs and shows each one (D109).
- The server stays connected to every machine, follows prints by the code in
  the file's name, and tells clients of changes over a live connection
  (D108, `LIVE.md`). Tested with stand-in printers only. To find out with the
  first real print: whether the name survives Bambu Connect. The server logs
  what the machine calls each print.
- The desktop app listens to that connection in place of asking by a clock, and
  raises Mac notifications (D110).
- The web app listens too, so its job pages change by themselves (D111).
- Slicing adjustments, set per job: the first routes layer starts around walls
  (D112). Not printed yet. Next, when wanted: defaults per recipe and for the
  whole server.
- A job can print only some parts of a plate (D125). Sliced with both slicers;
  not printed yet.
- The server keeps a copy of the Open Filament Database to browse and
  add colors from (D72).
- A slot is printed in materials and offers their colors (D76); the web's
  project page is an editor of slots, jobs and colorways (D77).
- The desktop app edits a project in a Set up mode beside Print: slot
  materials, recipes, optional jobs and colorways (D78).
- The web app's colors and materials are one page with the same catalog
  browser (D75).
- The desktop app browses that catalog by maker and kind of plastic
  (D74), and two materials can share a color name (D73).
- Materials and colors are edited in the desktop app, with Bambu's own
  colors added a line at a time from the slicer's list (D71).
- The Bambu Connect hand-off loads the file, once Bambu Connect has been
  given 8 seconds to start (D68; OQ3 answered as far as "the file shows").
- Done (2026-12-31): the owner sliced a project from the desktop app and
  printed it on a P2S through Bambu Connect. The print came out right (OQ4),
  and Bambu Connect showed the right filaments and printer.
- Still open from milestone 1: Metro wiring in place of the hand-built
  graph on the server (D39); a home in the model for project-level process
  overrides found at import (for example `enable_prime_tower`).

## Milestone 2: Import and library (web)

Import wizard, projects, versions, jobs, slots, options, colorways, materials,
recipes, previews.

- **Exit:** ModRetro Chromatic and Analogue Pocket are imported by hand through
  the wizard, each with its options, and the web app shows a preview that
  recolors when a different color is picked.

Spikes: preview face selection on the remaining projects' lids.

## Milestone 3: Dispatch (desktop)

Desktop app: sign in with a token, pull presets from Bambu Studio, build a run,
preflight, slice, hand off to Bambu Connect, cache results.

- **Exit:** a Chromatic case in a chosen colorway and its TPU inserts are
  dispatched from the app and print correctly, with the second run of the
  inserts served from the cache.

Spikes, first: OQ1 (desktop UI toolkit, one day), OQ3 (what Connect shows),
OQ4 finished (a desktop-sliced file printed correctly on a P2S, 2026-12-31),
OQ2 finished (computed purge
matrix matches Studio's for known pairs).

## Milestone 4: Printers

Optional status reader; then the direct LAN driver against a simulated
printer, shipped disabled.

- **Exit:** with a firewall rule in place, one printer's state and AMS contents
  appear in preflight beside the manual spool confirmation, which stays
  [D95]; the LAN driver passes its tests against the simulator.
- Done: the status reader. The report parser and `printdesk printer-probe`
  [D95]; the server keeps machines and reads their status on request, and the
  web app has a Machines page [D96]; the desktop pre-print check shows what is
  loaded [D97]; the desktop app has a Machines screen and names the machines
  where a printer is chosen [D98, D99]; the Machines page shows what each is at,
  what is next for it and what it did last [D117]. The owner tried it on three real machines,
  a P2S and two P1S (2026-12-31): all were read in their normal
  cloud-connected mode.
- Done: the direct LAN driver, on the server, against a simulated printer, and
  off for every machine [D116].
- **TODO when the owner is ready:** move one printer to LAN-only Developer
  Mode and verify the LAN driver on hardware [D21], by the steps in
  `docs/LAN-SENDING.md`.
- Done: the switch and "Send from server" in the web and desktop apps [D118].
- Done: cameras are shown in both apps through the server, where switched on:
  pictures from the P1 and A1 series, real video from the others [D121]. Tried with simulated cameras
  only; the trial is in `docs/CAMERAS.md`.

## Slicers

- Done: the slicer engines have a module of their own [D113], and OrcaSlicer is
  the second one, chosen on a recipe [D114]. Tried on real plates with one and
  two filaments through a local server and the command line; not yet printed.
- Done: the server can slice with the same engines and keeps the sliced files
  for a while [D115]. Its image has both slicers, and CI has them slice in it.
  The apps leave slicing to it.
- Done: direct LAN sending from the server, from the files it keeps, and
  from both apps. Has worked on a P2S with a USB drive in it; a P1S is still to
  be tried [D116, D118, D122].

## Later, unscheduled

- Mobile app as a server-only client, set up the Campfire way [D24, D38].
- Shopkeep link [D14 to D16, D27], after Shopkeep's overhaul.
- Defaults for slicing adjustments on a recipe [D112].
- Plate packing for quantity [D33]; 3D previews [D35].
- Windows and Linux desktop builds [D36]; auto-update packaging [D43].
