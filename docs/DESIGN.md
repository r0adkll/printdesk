# Design decisions

Numbered, append-only. To change a decision, add a new one that cites the old
number. Evidence from the 2026-12-29 spike is summarised at the end.

## Round 1: the project model (2026-12-29)

- **D1. The project is the source of truth.** It lives in the server's
  database. Slicer files are import sources and generated job files, never the
  thing that gets edited.
- **D2. Jobs are stored as plate templates.** A settings-free 3mf per job;
  settings and colors are injected at slice time. Layout changes are made in a
  slicer and re-imported. Fully native layout is a possible later step.
- **D3. Import is propose-then-confirm.** Accepts Bambu Studio and Orca 3mf and
  bare meshes. The importer reads plates, objects, named parts, filament slots,
  colors and embedded settings, proposes jobs, slots, options and colorways,
  matches embedded presets to existing materials and recipes, and lists what it
  could not match. Nothing is created without confirmation. The owner's
  existing library goes through the same import as anything else.
- **D4. Settings are slicer-native preset documents.** Versioned on the server,
  each tagged with slicer flavor and the system base it was built on. The app
  reads a few fields for display and treats the rest as opaque. No abstract
  cross-slicer schema.
- **D5. A slicer-engine boundary exists from the start.** Bambu Studio is the
  first and only engine built initially; Orca is the planned second.
  Orca-only projects are converted on import where possible.
- **D6. Projects are general.** Options and slots are optional; a one-off
  single-plate print is a project with one job.
- **D7. Vocabulary** is as in `GLOSSARY.md`.
- **D8. Own repository, docs first.** No code until the grilling is finished.

## Evidence from the spike (2026-12-29, Bambu Studio 2.9.2, macOS)

- The Studio command line slices a 3mf headlessly and writes time and grams
  per filament to `result.json`.
- Printer, process and filament can all be swapped from outside the file with
  `--load-settings` and `--load-filaments`, but presets must be passed fully
  flattened (inheritance and `include` chains resolved, `nil` entries filled).
- A plate arranged for one printer can fail validation on another
  (by-object clearance); `--arrange 1` fixed the case tried.
- Colors and part-to-slot mapping can be rewritten in a copy of the 3mf
  (`project_settings.config`, `model_settings.config`). Purge volumes are not
  recomputed by doing so.
- Previews can be drawn from the part meshes in the file, colored by slot.
- Bambu Connect accepts a sliced file by URL scheme; printer and AMS mapping
  are confirmed there by hand. What Connect shows was not verified.

## Round 2: placement, desktop, Bambu integration (2026-12-29)

- **D9. Separate service, integrated with Shopkeep.** Printdesk owns print
  projects, presets, slicing, previews and dispatch. Shopkeep keeps orders,
  catalog and inventory; its planned Phase 8 (Print Workflow) becomes an
  integration with Printdesk: an order line becomes a run, a finished job
  reports actual grams back.
- **D10. Desktop app is Compose Multiplatform**, with one shared Kotlin module
  (domain models, API client, 3mf reading and rewriting, preset flattening)
  used by server and desktop.
- **D11. Web manages, desktop dispatches.** The web app edits the library
  (projects, options, colorways, materials, recipes, import review, history).
  The desktop app is the workbench (run, preflight, slice, dispatch, printer
  status, queue) and does local import, including the local Bambu Studio
  preset folder. No screen is built in both for version 1.
- **D12. Dispatch goes through a driver boundary with two drivers.**
  (1) Bambu Connect hand-off plus read-only LAN status, for stock printers.
  (2) Direct LAN dispatch (upload and start, with AMS mapping) for printers in
  LAN-only Developer Mode. Chosen per printer. Driving Bambu's proprietary
  network plugin the way Orca does is out of scope: legal exposure (a
  cease-and-desist to an Orca fork, April 2026) and breakage on every plugin
  update.
- **D13. The desktop slices at dispatch time; the server caches by hash** of
  plate template, presets and colors. Server-side slicing is a later
  experiment.

## Round 3: Shopkeep boundary, server, printers (2026-12-29)

- **D14. Shopkeep is the master list of stocked materials** when connected.
  Printdesk mirrors them by id and adds per-printer presets and print-only
  facts. Standing alone, Printdesk manages its own materials.
- **D15. Linked projects take allowed colors and combination rules from
  Shopkeep.** A project can be linked to a Shopkeep product with a slot
  mapping. Printdesk shows sell-side lists but does not edit them; a run made
  from an order arrives with slot choices made. Shape options are Printdesk's
  until mapped in the link. Unlinked projects keep their own option lists.
- **D16. The dependency runs one way.** Shopkeep calls Printdesk's API with a
  service token; Printdesk emits events (sliced with grams and minutes,
  started, finished, failed) to a registered webhook. How Shopkeep books
  consumption is Shopkeep's decision.
- **D17. SQLite via SQLDelight, files content-addressed on disk, one
  container.** Everything under the service state folder
  (`/mnt/home/stacks/printdesk`), which the nightly restic backup already
  covers. The server writes its own consistent database snapshot into state
  before 03:00.
- **D18. Private route only.** Pocket ID sign-in for the web app; API tokens,
  created in the web app, for the desktop app and Shopkeep. The desktop
  machine needs Tailscale to reach the private hostname.
- **D19. The server publishes OpenAPI; web types are generated from it.** The
  desktop uses the shared Kotlin module directly.
- **D20. Long-term goal: LAN/Developer Mode dispatch from this service, plus a
  mobile app, replacing Bambu Handy.** Today the printers are in cloud mode on
  an isolated VLAN, so the server cannot be assumed to reach them. Server-side
  status and direct dispatch are the target design, not a version 1 dependency.
- **D21. No printer moves to Developer Mode yet.** The direct LAN driver is
  built as far as possible without hardware and left behind a TODO for full
  integration when the owner is ready. Supersedes the trial in D12's notes.
- **D22. One repository** with `server`, `web`, `desktop`, `shared`. Server
  ships as a GHCR image declared through `firenation.services`, following
  Armarium; desktop ships as release builds.

## Round 4: version 1 scope and open gaps (2026-12-29)

- **D23. Version 1 works with no live printer status.** The status reader is
  built in `shared`, runs on the server, off by default, enabled per printer
  once the network allows it. Preflight's spool check is a manual confirmation
  until then.
- **D24. `shared` is Kotlin Multiplatform from the start.** The future mobile
  app is a server-only client and follows the owner's Campfire project as the
  model for how a mobile app is set up.
- **D25. The direct LAN driver is implemented against a simulated printer and
  shipped disabled**, labelled not verified on hardware. Last milestone.
- **D26. Build order:** (1) core: shared module, server, file store, model,
  API; (2) import and library in the web app; (3) dispatch in the desktop app
  through Bambu Connect; (4) printers: optional status reader, then the
  simulated LAN driver. Mobile comes after.
- **D27. Shopkeep integration is deferred** to an unscheduled future; Shopkeep
  itself is due an overhaul. D14 to D16 stand as the intended shape, but
  version 1 owns its own materials, colors, allowed lists and rules, and must
  not depend on Shopkeep in any way.
- **D28. No bulk library scan.** The owner imports and migrates by hand, one
  project at a time, through the normal import wizard.
- **D29. Presets flow one way in version 1:** tuned in Bambu Studio, pulled
  into Printdesk by the desktop app as a new version, with a diff. The web app
  shows key values and history only. On a Studio system-preset update the app
  re-flattens and shows differences before accepting.
- **D30. A project version freezes on first use.** Geometry or slot edits make
  a new draft version. Colorways, allowed lists and material or recipe
  assignments are outside the version; every run records the exact presets and
  colors it resolved to.
- **D31. Purge volumes are computed by Printdesk from the start**, using the
  same calculation Bambu Studio applies to a color pair. Bambu Studio is AGPL;
  with the repository private (D32) this is not a distribution question today,
  but it must be revisited before the code is ever published.
- **D32. Private repository and image for now.** Registry credentials are
  added to the nix config once.

## Round 5: closing questions (2026-12-29)

- **D33. Quantity repeats the job.** N identical queue entries reuse one
  sliced file. Plate packing is a later, per-job opt-in.
- **D34. Printer choice is a suggested default the user can override.** No
  scheduler in version 1.
- **D35. Previews are server-generated flat images with one layer per slot**,
  made at import; the shown face is chosen in the import wizard. Clients
  recolor by tinting layers. 3D is a later replacement.
- **D36. Desktop targets macOS only in version 1.** Slicer location, preset
  folder and Connect launch each sit behind an interface.
- **D37. The name is Printdesk.**

## Round 6: client conventions (2026-12-29)

- **D38. The client follows Campfire in project structure only**: modules,
  layering, convention plugins, DI, code conventions. Desktop is built first;
  mobile is added later as further targets and may reuse Campfire's UI
  plumbing. Desktop and mobile UI are not required to overlap.
- **D39. Metro for dependency injection on client and server; Circuit for all
  client screens.**
- **D40. Campfire's rules, far fewer modules.** About fifteen to start;
  `api` / `impl` / `ui` splits only where a second implementation or a fake is
  needed.
- **D41. The client is online-only.** No Store5, no local database mirror.
  Handwritten Ktor client and injected dispatcher provider as in Campfire.
  Local state is limited to sliced files awaiting dispatch, the API token and
  window state.
- **D42. The desktop UI is not Material.** It uses a desktop-oriented toolkit
  or its own design system, aims for a first-rate desktop experience, and has
  a real menu bar, keyboard shortcuts and standard window behavior in
  version 1. Which toolkit is open: see OQ1.
- **D43. Desktop packaging uses Compose's own native distributions** for a
  hand-installed macOS build. Conveyor is revisited when auto-update matters.

## Open questions

- **OQ1. Which desktop UI toolkit?** *Settled by D59.* Candidates: JetBrains Jewel in standalone
  mode (desktop controls in the IntelliJ style), a Fluent or Cupertino style
  Compose library, or an own design system on Compose Foundation following the
  canvas design. Leaning: own design system on Compose Foundation for the
  workbench screens, borrowing stock desktop controls (menus, tables, trees,
  tooltips, text fields) from Jewel if a spike shows its standalone mode is
  stable on current Compose Multiplatform. Decide with a one-day spike at the
  start of milestone 3. Not verified: Jewel's current standalone status.
- **OQ2. Purge calculation source and licence** (D31): *Settled by D58 and D60.* locate the calculation
  in Bambu Studio's source, reimplement, and compare against values Studio
  writes for known color pairs (the Analogue Pocket file has black to gray 486,
  gray to black 170 at multiplier 1.7).
- **OQ3. What Bambu Connect shows** when handed a file by URL scheme was never
  confirmed by eye.
- **OQ4. Whether a command-line-sliced file prints correctly** *Answered 2026-12-31:* the owner printed a job on the P2S, sliced by the desktop app with their own tuned filament and process presets and handed to Bambu Connect. The print came out right. Bambu Connect showed the right filaments and printer, with nothing to remap.

## After the grilling

- **D44. The repository is public** (2026-12-29, owner's instruction).
  Supersedes D32. Consequences: the GHCR image can be public, so no registry
  credentials are needed in the nix config; Conveyor's free tier for open
  source becomes available, so D43 can be revisited; and the licence question
  in D31 and OQ2 is now live: the purge calculation must not be ported from
  Bambu Studio's AGPL source until the project's own licence is chosen. No
  licence file exists yet.
- **D45. A job file carries a full settings document; the stored template
  does not** (2026-12-29, refines D2). Tested on Bambu Studio 2.9.2: a 3mf
  with `project_settings.config` removed, or reduced to identity keys, crashes
  the command line (exit 139) even when machine, process and every filament
  are supplied with `--load-settings` and `--load-filaments`. So the plate
  template is stored without settings, and when building a job file the app
  inserts a carrier settings document for the target printer, then supplies
  every effective setting through loaded presets, which take priority.
  Milestone 1 must show that two different carriers produce identical gcode.
- **D46. The job builder owns every project-level setting; the carrier is
  generated by the app** (2026-12-29, completes D45). Slicing one template
  with two different carriers and the same loaded presets showed that
  everything a machine, process or filament preset defines is overridden
  cleanly, but these come from the carrier alone: the number of filament
  slots, their colours, `flush_volumes_matrix` and `flush_multiplier`, the
  prime tower position (`wipe_tower_x`, `wipe_tower_y`), and project-level
  process overrides such as `enable_prime_tower`. So: carriers are canonical
  documents the app keeps per printer model, never taken from an imported
  file; tower position is kept with the plate template as layout; slot count,
  colours and purge are always written by the job builder. The check in D45
  ("two carriers, identical gcode") is replaced by this rule.
- **D47. How sign-in works** (2026-12-29, implements D18).
  - Every `/api/v1` route needs either a browser session or an API token;
    only `/healthz` and `/auth/*` are open.
  - Browser sign-in is the OpenID Connect code flow with PKCE, configured by
    environment (`PRINTDESK_OIDC_ISSUER`, `_CLIENT_ID`, `_CLIENT_SECRET`,
    `PRINTDESK_PUBLIC_URL`), unlike Armarium, which configures it in its UI:
    there is no UI yet and one owner. The server will not start with a
    provider set unless `PRINTDESK_OIDC_ALLOWED` lists who may sign in
    (emails, usernames or subject ids); everyone else is refused.
  - Identity is read from the provider's userinfo endpoint; no token
    signature is verified.
  - Sessions are an encrypted, signed cookie, valid 30 days, keyed by
    `session.key` in the data folder (owner-only, made on first start).
  - API tokens are 256 random bits shown once; only a SHA-256 hash is stored.
    Tokens are made and revoked by a signed-in person, never by a token. To
    get a first token before sign-in is possible, run
    `printdesk create-token <name>` on the server.
  - Without a provider configured, browser sign-in is off and tokens still
    work.
- **D48. How options and colorways are modelled** (2026-12-29).
  - Options and colorways belong to the project, not to a version (D30), so
    they name slots and jobs instead of holding ids. A new version that keeps
    its slot and job names keeps its options.
  - A color option fills one slot from an allowed list and has a default. At
    most one color option per slot.
  - A shape option is a set of named choices, each listing the jobs it
    includes; picking one leaves the other choices' jobs out. A job listed by
    no shape option always prints. A job may be governed by one option only.
    Version 1 selects whole jobs, not objects within a plate.
  - A colorway answers every option. Changing options is refused if it would
    leave a saved colorway meaningless.
  - Resolving choices (a colorway, overrides, then defaults) gives the jobs
    that print and the color of each slot those jobs use, with a list of
    problems such as a used slot that has no color option.
  - A project's options are stored as one validated JSON document; they are
    always read and replaced together.
  - Slots are roles. Two plates that differ only in which filament each part
    uses (the Chromatic "1st Edition" and "2nd Edition" plates) are one job
    and two colorways, not two jobs.
  - Colors are a global list of name and hex for now; a color gains its
    material when materials exist.
- **D49. How print settings are modelled** (2026-12-29, implements D4, D29).
  - A preset is a slicer-native document of one kind (machine, process,
    filament), identified by kind, name and slicer flavor. It is stored both
    as the slicer keeps it and flattened, with the slicer release it was
    flattened against. Presets are never edited in place: uploading changed
    settings adds a version, and uploading identical settings adds nothing.
    The server stores what it is sent; flattening happens on the desktop,
    which has the slicer's system presets.
  - A printer has a model and one machine preset.
  - A material is a stocked filament with one filament preset per printer.
  - A recipe is the process settings for a kind of job, with one process
    preset per printer.
  - A color is a material plus a shade. A color with no material cannot be
    printed.
  - Each of a project's jobs is given a recipe, by job name (as D48).
  - Resolving a run now also gives, per job, a printer, the machine and
    process presets and each used slot's filament preset, each as an exact
    version (always the newest). The printer is the one asked for, else the
    first that has every setting the job needs (D34). Gaps are listed as
    settings problems, separate from setup problems.
  - Not decided yet: pinning a job to a preset version instead of always
    taking the newest, and deleting printers, materials, recipes or colors.
- **D50. How a job file is built** (2026-12-29, implements D13, D45, D46).
  - The server builds it: `POST /projects/{id}/jobs/{job}/package` resolves
    the choices and returns the job file's hash, the plate to slice, the
    printer, and the exact machine, process and filament preset versions to
    load, filaments in file order. The desktop fetches those and runs the
    slicer. A job that is not ready gets no package, with the reasons.
  - The settings document (the carrier of D45) is generated from the job's
    own flattened presets: machine and process keys merged, each filament's
    lists laid end to end with `filament_self_index`, then colours, purge
    volumes and the plate layout. No canonical per-printer document is kept
    after all, and nothing comes from the imported file. Tested on Bambu
    Studio 2.9.2 with the Chromatic Volt case plate: a generated document
    gave toolpaths identical to slicing the file as Bambu Studio saved it,
    with the same presets loaded.
  - A job file holds only the filaments the job prints with, renumbered from
    1 in the order of the template's filament numbers. Every other object
    and part in the template is pointed at filament 1, and each plate's
    per-filament lists are resized, so nothing refers to a filament that is
    gone.
  - The build plate type (`curr_bed_type`) is recorded at import with the
    prime tower position and put back; it is the plate layout's, not a
    preset's.
  - The same job and choices give the same file hash.
  - Purge volumes are a fixed 500 mm3 per colour change for now and the
    package says so in a warning. Computing them (D31) still waits on OQ2.
  - Not handled: colour painted onto a model's faces, which refers to
    filaments by number inside the mesh data.
- **D51. How a project gets a new version** (2026-12-29, implements D30).
  - `POST /projects/{id}/versions` confirms an import draft as the project's
    next version: new geometry, the same project. Earlier versions are kept
    unchanged. Everything acts on the latest version.
  - Options, colorways and recipes carry over by name (D48). Reusing the
    previous slot and job names means nothing needs redoing.
  - A version that renames or drops things is accepted, not refused, because
    options can only be edited against the latest version; refusing would
    leave no way to rename. The response lists everything that no longer
    lines up, across every choice and not just the defaults.
  - Not built: choosing an older version to print, freezing a version when a
    run first uses it (there are no runs yet), and suggesting the previous
    names when reviewing the draft.
- **D52. How the API is described** (2026-12-29, implements D19).
  - `docs/openapi.json` is an OpenAPI 3.1 document, also served at
    `GET /api/v1/openapi.json`. The web app generates its types from the
    stored copy, so it builds without a running server.
  - Types are generated from the same serializers the routes use. The list
    of operations is kept by hand in `OpenApi.kt`. Two tests keep it honest:
    one compares the list with the routes the server really has, in both
    directions; the other fails when the stored copy is stale and says how
    to regenerate it (`printdesk openapi > docs/openapi.json`).
  - Every field is marked required, because the server always sends every
    field and that is what generated readers need. When sending, a field
    that has a default may still be left out.
  - Ktor's own OpenAPI support was not used: describing the routes a second
    time in its DSL would drift the same way, without the test.
  - `Resolution.ready` is now a sent field instead of something each client
    works out.
- **D53. How the web app is built and served** (2026-12-29, implements D11, D19).
  - `web/` is React, TypeScript, Vite, Tailwind and TanStack Query, as
    Armarium. Its API types are generated from `docs/openapi.json` on every
    build and are not checked in, so a server change that the pages do not
    follow fails the web build.
  - The server serves the built app from its own classpath and answers any
    unknown `/api/...` path with an API error, never the app's page.
  - Sign-in page: the provider button when one is configured. When none is,
    it accepts an API token instead, kept for the browser tab's lifetime;
    this is for local development and first setup. `GET /auth/options`
    tells the page which to show.
  - Plate pictures in the import review and on project pages are the ones
    the slicer saved in the file. Server-drawn previews (D35) come later.
  - Importing a new version starts from the project's current slot and job
    names, matched by filament number and plate number.
- **D54. Presets are copied by a command-line tool until the desktop app
  exists** (2026-12-29, implements D29).
  - `printdesk-cli presets push` runs on the computer that has the slicer.
    It reads Bambu Studio's preset folders, never writes to them, and never
    reads Bambu Studio's configuration file. It flattens each preset against
    the installed system presets and sends both forms to the server.
  - It sends every preset of the user's own (`--all`), presets named one by
    one, or both. Named presets may be built-in ones: a stock machine
    preset is not in the user's folder but is still needed.
  - The recorded system base is the version of the installed preset bundle
    (the `BBL.json` beside the presets), not the application's version.
  - A preset whose parent no longer exists is reported and skipped; the
    rest are still sent, and the tool exits with 1.
  - The token comes from the `PRINTDESK_TOKEN` environment variable, so it
    does not land in shell history.
  - The copying logic (`PresetSync`) is separate from the command line so
    the desktop app can use it unchanged.
- **D55. What can be deleted** (2026-12-29).
  - A color, material or recipe is deleted only when nothing depends on it:
    no option offers the color and no colorway uses it, no color is made of
    the material, no job prints with the recipe. Otherwise the server
    refuses (409) and names the first thing that depends on it. Nothing is
    cascaded, so a delete never quietly changes a project.
  - A printer is the exception: deleting it also removes the preset each
    material and recipe had for it, since those mean nothing without it.
    Projects may stop being ready; the web app says so before deleting.
  - Presets and projects cannot be deleted yet.
- **D56. How previews are drawn** (2026-12-29, refines D35).
  - The server draws each job from the part geometry in its template:
    straight on, from above or from underneath, lit from one side. It keeps,
    per pixel, which slot is in front and how bright, so colouring it for
    any colorway is a quick pass. Drawings are kept in memory, not stored.
  - The server does the colouring and returns a PNG
    (`POST /projects/{id}/preview` and `.../jobs/{job}/preview`), instead of
    sending layers for clients to tint as D35 said: one implementation
    serves web, desktop and mobile.
  - With no face asked for, the side that shows more slots is used; a
    project's picture is its job that shows the most. Face-down prints
    therefore show their fronts without anyone choosing. Choosing the face
    by hand (D35's import-wizard step) is not built.
  - Where a small part sits flush in a larger one, such as a logo inlaid in
    a lid, the small part shows.
  - The import review still shows the slicer's own pictures: there is no
    project to colour yet.
- **D57. The dispatch core and its command** (2026-12-29, implements D5,
  D12, D13).
  - `desktop/core` holds what the desktop app does apart from its windows:
    the server client, the slicer engine and the dispatch driver, each
    behind an interface. The command-line tool uses the same code, so
    dispatch works before any desktop window exists.
  - `printdesk-cli print --project NAME [--colorway NAME] [--job NAME]`
    resolves the choices on the server, slices each job with Bambu Studio's
    command line, and reports time and grams per filament in loading order.
    It sends nothing unless `--send` is given, which opens each sliced file
    in Bambu Connect.
  - A plate is first sliced as laid out. Only if that fails is the slicer
    asked to place the parts again, and the result says so. The server does
    not need to know which printers a layout fits.
  - Sliced files are kept per job file hash and printer under
    `~/Library/Caches/Printdesk`. A finished slice is reused when
    nothing has changed (D70).
  - Not verified: `--send` was not run, so what Bambu Connect shows for
    these files is still unconfirmed (OQ3), and nothing sliced this way has
    been printed (OQ4).
  - Since printed: see OQ4 (2026-12-31).
- **D58. The licence is AGPL-3.0** (2026-12-29, owner's decision). Settles
  the licence half of OQ2: code may now be ported from Bambu Studio and
  Orca Slicer, which are AGPL-3.0, with its origin noted in the file.
  Anyone who runs a changed Printdesk as a service for others must offer
  them its source.
- **D59. The desktop app gets its own design system** (2026-12-29, owner's
  decision). Settles OQ1: built on Compose Foundation, with Compose
  Unstyled for the behaviour of stock controls, carrying over the web
  app's look. Not Material, not Jewel (IDE look, tied to IntelliJ builds,
  needs the JetBrains Runtime). Not verified: that Compose Unstyled covers
  the controls the app needs on the current Compose Multiplatform; the
  first desktop work checks this.
- **D60. Purge volumes are calculated the way the slicer does** (2026-12-29,
  implements D31, settles OQ2).
  - `PurgeVolumes` is a port of Bambu Studio's `FlushVolCalculator`
    (AGPL-3.0, credited in the file): a volume from the two colours, plus
    the printer's `nozzle_volume`, capped at 900 mm3.
  - Checked against 49 values Bambu Studio 2.9 wrote for real colour pairs:
    all match exactly. For the Chromatic case the job's matrix equals the
    original file's, and the slice uses the same filament.
  - The multiplier is kept from the imported file with the layout, since
    someone chose it for that model; 1.0 when the file has none.
  - Not ported: the slicer's tables of measured volumes for particular
    filament pairs, which can raise a value. Volumes edited by hand in the
    slicer are not carried over either: 6 of the 55 values in the owner's
    files were hand-set or measured and differ from the calculation.
- **D61. Bare meshes are wrapped as a slicer project at import** (2026-12-29,
  implements the rest of D3).
  - An STL (binary or text) or a 3mf without slicer data is turned into a
    slicer-style project before anything else sees it: one plate, one
    object per item the file places (an STL is one object), one part per
    mesh, all on filament 1. Everything after import treats it like any
    slicer file. The upload itself is kept unchanged as the original.
  - Geometry keeps its arrangement and orientation, is centred on a 256 mm
    bed and rests on it. It is not turned to a better printing
    orientation: do that in the CAD program or the slicer.
  - The plate is recorded as Textured PEI, the plate the owner's printers
    carry, because the file says nothing about plates.
  - Units in a 3mf are honoured. An STL has no units and is read as
    millimetres.
  - Checked: a made-up 60 x 40 x 12 mm STL placed far from the origin was
    imported, set up and sliced by Bambu Studio 2.9.2 as laid out: 60
    layers, 12 mm tall, centred on the bed.
  - Not done: several STL files into one project (each upload is its own
    draft), and colours or materials a CAD 3mf may carry.
- **D62. The desktop app's first window** (2026-12-29, implements D38 to D42
  in part).
  - `desktop/app`: Compose Multiplatform 1.13, its own design system on
    Compose Foundation with Compose Unstyled for buttons and menus (D59,
    now checked: both compile and run on Kotlin 2.4.21 with Circuit 0.40
    and Metro 1.6), Circuit for screens, Metro for the wiring.
  - Three screens: connect (server address and API token, checked before
    being kept), projects, and one project: choose a colorway, see what
    would print, slice, and open each sliced job in Bambu Connect.
  - The connection is kept in
    `~/Library/Application Support/Printdesk/connection.json`, readable
    only by its owner. The macOS Keychain would be better and is not done.
    (2026-12-31: done; the token has moved to the Keychain, see D91.)
  - Presenters and screens are written by hand, without Circuit's code
    generation, to keep KSP out of the build for now.
  - Tests drive the whole app off-screen with stand-ins for the server,
    slicer and Bambu Connect, and save a picture of each screen to
    `desktop/app/build/screens`.
  - Not done from D42: the menu bar and keyboard shortcuts. Not done from
    D43: a packaged build. Fonts are the system's, not the web app's.
  - Not verified: the real app was started and ran without errors, but
    nobody has used it against a real server yet.
- **D63. Menu bar and packaged build** (2026-12-29, completes D42 and D43
  for what exists).
  - Menu bar: File > Disconnect from Server; View > Reload (Cmd-R) and
    Back to Projects (Cmd-[). Commands go to the screen in front.
  - `./gradlew :desktop:app:createDistributable` builds `Printdesk.app`
    (about 120 MB, with its own Java runtime); `packageDmg` wraps it in a
    disk image. The runtime must name `java.net.http`, or the app starts
    but cannot connect.
  - Checked: the packaged app was started against a stand-in server and
    asked it for projects with its token.
  - Not done: signing and notarising, so macOS will warn on first open of
    a copy moved to another Mac; an app icon.
- **D64. A project can be deleted** (2026-12-29). `DELETE /projects/{id}`
  removes the project with its versions, options, colorways and recipe
  choices in one step, with no undo; the web page asks twice. Shared
  things (colors, materials, recipes, printers) stay. Stored files stay
  as well, because other projects and drafts may share the same bytes;
  nothing clears unused files yet, so disk use only grows.
- **D65. Presets say which printers they are for** (2026-12-29). A filament
  or process preset lists the machine presets it names in
  `compatible_printers`; a machine preset answers to its own name and to
  the built-in preset it was made from. When choosing a material's or
  recipe's preset for a printer, the web app lists the ones made for that
  printer first and sets the rest apart under "Made for other printers".
  Nothing is hidden or refused: the slicer has the final say, and a preset
  that names no printers fits any. The grouping itself has no browser
  test.
- **D66. Presets are brought over from the desktop app, printer by printer**
  (2026-12-30, owner's decision; implements D29 and replaces D54 as the
  usual way).
  - The desktop app's Presets screen reads Bambu Studio's folders (never
    its configuration file, and never writing) and the server's presets.
  - It starts from printers. Adding one sends its machine preset and
    creates the printer on the server. For each printer the screen lists
    what was made for it: a user's copy of a machine gets what was made for
    the machine it copies.
  - Always sent: each printer's machine preset, the print settings made
    for it (built in and the user's), and every preset the user made.
    Sent when ticked: the slicer's built-in filaments. One that is on the
    server stays ticked. Unticking does not remove it from the server.
  - Each line says new, up to date, or changed with the settings that
    differ. Nothing is sent until Send is pressed. A preset that cannot be
    read whole says why and is left out.
  - Only presets a person can pick in the slicer are listed, not its
    internal parents.
  - The preset reader now searches the slicer's sub-folders, where it keeps
    some built-in presets by brand or printer. Presets that inherit from
    one of those used to be refused as "parent not found".
  - `printdesk-cli presets push` stays for scripting; it does not send
    built-in presets.
  - Checked against a real install, reading only: 66 machine presets, and
    for a P2S 0.4 seven built-in print settings and 73 built-in filaments,
    listed in half a second; all 33 of the owner's own presets read whole.
    Not checked: the screen against the real server.
- **D67. The desktop app is one window of panes, not a stack of pages**
  (2026-12-30, owner's choice of direction A from three drawn on a design
  canvas).
  - A toolbar across the top that is also the window's drag handle, with
    the window's own buttons at its start: where you are, what is going on,
    Reload, and the one main action of the screen in front (Cmd-Return).
  - A sidebar that never leaves: Projects, Queue, Presets, then the
    projects themselves, and the server with Disconnect at the bottom.
  - A project is a stage (the preview) over a table of its jobs, with an
    inspector on the right for the colorway and what follows from it:
    colors before slicing, what to load and in which position after.
  - Sliced jobs go into a queue that lasts while the app runs, so leaving
    a project no longer loses them. They can be sent from the project or
    from the Queue. The queue is not kept across restarts.
  - Projects are a list with columns, not cards.
  - A status bar names the slicer's preset release and how jobs are sent.
  - Screens fill the toolbar through `Toolbar(...)`; none draws its own
    header or back button.
  - Not done from the drawing: search and a command palette, per-project
    color marks in the sidebar, and sortable columns. Type and color are
    unchanged; only the layout moved.
- **D68. The hand-off starts Bambu Connect before sending** (2026-12-30,
  answers part of OQ3).
  - Seen by the owner with Bambu Connect 2.4.0-beta.10: a file link that
    also starts Bambu Connect opens it empty; the same link sent while it
    is running loads the file.
  - So when Bambu Connect is not running, the hand-off starts it and
    opens the link no sooner than 8 seconds after starting it. Measured
    with the owner watching: about 5 seconds after launch the file is
    dropped silently, 7 and 10 seconds load it. Its processes go idle
    within 4 seconds, so nothing visible from outside says "ready".
  - The app starts Bambu Connect when slicing starts, so the wait usually
    passes while the slicer runs. While a send waits, its button says so.
  - Still unknown: whether the loaded file shows its filaments and lets
    the right printer be chosen, and whether it prints (OQ4).
  - Since printed: see OQ4 (2026-12-31).
- **D69. The Presets screen is a printer at a time, and nothing is sent
  before a review** (2026-12-30, owner's request after finding the first
  screen hard to use; drawn on the design canvas first). Replaces the
  layout of D66; what is sent, and when a preset counts as changed, are
  as D66 says.
  - Printers are a list on the left, each with what it owes: "3 to send",
    "1 can't be read" or "In sync". The user's presets for printers that
    are not in the list are one more entry there.
  - A printer has three tabs: Filaments, Print settings, Machine. Only
    filaments have anything to choose.
  - Filaments open on "In use": the user's own, plus the built-in ones
    that are ticked or already on the server. The slicer's full built-in
    list, 70-odd a printer, shows only under "All built in".
  - The user's own presets show a lock, not a box, because they always
    sync. Only built-in filaments have a tick box.
  - Statuses are in plain words: "Will be added", "On server", "Changed"
    with the settings that changed, "Can't be read" with the reason on its
    own line.
  - The toolbar button opens a review that lists exactly what will go,
    with every changed setting. Sending happens from the review.
  - The chosen tab and filter survive a reload and a send.
  - A filament's material tag is read off its name. That is a guess for
    the eye only; nothing depends on it.
- **D70. A job is not sliced again while nothing it depends on has
  changed** (2026-12-30; the desktop half of D13).
  - Beside each sliced file the desktop keeps a small record: a hash of
    everything the result depends on, and what the slicer said (time,
    grams, whether parts were placed again).
  - The hash covers the job file, the plate, the printer, every preset
    with its version, the colors and their order, and the slicer program
    itself (its size and date). The server gives a changed preset a new
    version, so tuning a preset slices again; so does updating Bambu
    Studio.
  - When the record matches and the file is still there, the slicer is
    not run. The app says the job was sliced earlier.
  - The record is removed before slicing, so a slice that fails leaves
    nothing that looks finished.
  - `printdesk-cli print --fresh` slices again regardless. The desktop app
    has no such switch yet.
  - Not done: the server keeping sliced results by hash (the other half
    of D13), and clearing old slices from the cache folder.
- **D71. Materials and colors are edited in the desktop app, and Bambu's
  colors are added a line at a time** (2026-12-30, owner's request: the
  shop offers many colors, and typing them in one by one is slow).
  - A Materials place in the sidebar. Materials are a list on the left;
    a material shows its name and type, the profile each printer prints
    it with, and its colors, each of which can be renamed, reshaded or
    deleted. Deleting takes a second press.
  - "Add Bambu colors" reads the list of filament colors that Bambu Studio
    ships with (`filaments_color_codes.json` in the app). Nothing is typed
    in or kept in this repository, so the list is as current as the
    slicer, and covers every Bambu line, not only PLA Basic and PLA Matte,
    which are listed first.
  - Adding a line makes a material named "Bambu PLA Basic" of type "PLA"
    if there is none, and adds the ticked colors to it. Colors it already
    has are shown as added and skipped.
  - Each printer gets the line's own profile when the server has one: a
    filament preset named "Bambu PLA Basic @..." that fits the printer.
    Where it has none, the screen says so and points at Presets. A profile
    chosen by hand is never replaced.
  - Color names are unique on the server. When another material already
    has the name, the line is added: "Black (PETG Basic)".
  - Two-tone spools are left out and counted, because a color here is one
    shade.
  - Other makers' materials and colors are added by hand on the same
    screen.
  - Not done: moving a color to another material, and editing recipes,
    both of which the web app does.
- **D72. The server keeps a copy of the Open Filament Database, and does
  the adding** (2026-12-30, owner's request: browse makers and kinds of
  plastic as Shopkeep does).
  - The source is the Open Filament Database (openfilamentdatabase.org,
    MIT, kept by SimplyPrint): about 170 makers, 2,200 lines and 16,700
    colors with the maker's shade. It is the same source Shopkeep reads.
  - The server downloads it as one file into `catalog/` under its data
    folder and reads it into memory. Browsing needs no network after
    that; the copy only goes stale. It is fetched when asked, and by a
    daily check when it is missing or a week old. `PRINTDESK_CATALOG_URL`
    points the download elsewhere, or turns it off with `off`.
  - Only lines with a maker and at least one color with a single shade
    are kept. Colors without one are counted as left out.
  - Clients browse by maker and kind of plastic, each narrowing the other,
    and find lines by words.
  - Asking for one line returns its colors set against the server: the
    material they go into, which colors are already there, what each would
    be called, and which printers have no profile for it.
  - Adding is done by the server, so the web and desktop apps add colors
    the same way: the material is made if there is none, named after the
    maker and line ("Overture PLA Pro"; Bambu Lab's as the slicer's presets
    say it, "Bambu PLA Basic"); a color name another material has gets the
    line added, "Black (PETG HF)"; each printer gets the line's own profile
    when the server has one and keeps one chosen by hand.
  - The catalog is not in the database and not in the nightly snapshot: it
    can always be fetched again.
  - Wherever the catalog is shown, the attribution the server gives with
    its status is shown too.
- **D73. A color's name is unique within its material, not across the
  server** (2026-12-30, owner hit the old rule while adding colors by
  material: two makers both sell a "Black"). Replaces the rule in D71 and
  D72 that added the line to a taken name.
  - The server refuses a second color of the same name only in the same
    material (or, for colors with no material, among those). The refusal
    names the material.
  - The database had the old rule built into the color table, so this is
    the first database upgrade: the table is made again without it and
    the colors copied across. A test upgrades a first-release database.
  - Colors from the catalog keep the maker's name. Ones added under the
    old rule, such as "Black (PETG HF)", still count as their line's.
  - Wherever a color is chosen, its material has to be shown beside it,
    since the name alone no longer says which it is.
- **D74. The desktop app browses the server's catalog** (2026-12-30).
  Replaces the part of D71 that read Bambu's colors from Bambu Studio.
  - "Add from the catalog" takes the whole width: makers on the left with
    a search, the chosen maker's lines in the middle, the chosen line's
    colors with ticks on the right. Kinds of plastic across the top narrow
    the makers and their lines.
  - It opens on Bambu Lab's PLA Basic when the catalog has it.
  - The plan and the adding are the server's (D72); the app only shows
    them. Bambu Studio's own color list is no longer read, so there is one
    catalog and one way of adding.
  - A server that has not fetched the catalog offers a button to; one
    from before the catalog says the server needs updating.
- **D75. The web app has one Materials page for materials and their
  colors** (2026-12-30, owner's request: the separate Colors and Materials
  pages were poor to use). It follows the desktop's arrangement and uses
  the width a browser has.
  - Materials are a list on the left, each with a strip of its colors and
    a warning when a printer has no preset for it. "Colors with no
    material" is always the last entry.
  - On the right: the material's name, type and the preset for each
    printer, then its colors as a grid of swatches. Clicking one opens it
    for its name, shade and material; adding one is always at hand. A grid
    of more than eight can be searched.
  - "Add from the catalog" is the same browser as the desktop's (D74):
    kinds of plastic across the top, makers with a search, a maker's
    lines, and the line's colors as swatches to tick. The server's
    attribution for the catalog is shown under it.
  - The page is wider than the others. The Colors page is gone; its old
    address lands on the colors with no material.
  - Wherever a project chooses a color, the material's name is shown with
    it (D73).
  - The browser tests' server reads its catalog from a small made-up
    file, so they never use the network.
  - Not done: on a project, every color is still offered for every slot
    in one row of chips, which will not scale to a shop's worth of
    colors.
- **D76. A slot is printed in materials, and offers their colors**
  (2026-12-30, owner's choice: "all, with exceptions"). Before, each slot
  listed the colors it offered one by one, which does not scale to a
  shop's worth of colors.
  - A color option names the materials its slot is printed in. It offers
    every color of them, including colors added to them later, less the
    ones the project leaves out.
  - Colors named one by one are still offered beside those, so options
    made before this keep working untouched.
  - The default, and every colorway's choice, must be among what is
    offered. Leaving out a color a colorway uses is refused, naming it.
  - A color that is merely offered can be deleted freely. One that is a
    slot's default or a colorway's choice cannot be deleted, or moved to a
    material the slot is not printed in, until that is changed.
  - A material a slot is printed in cannot be deleted.
  - What an option offers is worked out by one function in the shared
    model, used by the server and the desktop app.
- **D77. A project is edited part by part** (2026-12-30, drawn on the
  design canvas first and agreed there). Replaces the web's project page
  of stacked sections, and is the layout the desktop app's editor follows.
  - Three columns. Left: everything the project is made of, each entry
    saying what it still needs: slots, jobs, choices between jobs,
    colorways. Middle: the one in hand. Right: the preview, what would
    print with the choices being checked, and what is still missing.
  - A slot: toggle the materials it is printed in; the colors follow as a
    grid of swatches (D76). Clicking a swatch leaves that color out of
    this project. The default is picked from what is offered.
  - A job: its recipe; whether it is always printed or optional; and the
    printer it would print on. "Optional" makes a choice between jobs with
    two alternatives, with and without the job.
  - A choice between jobs, for alternatives beyond optional, keeps the
    editor it had: alternatives, each with the jobs it prints.
  - A colorway: a name, one swatch per slot from what the slot offers,
    and an answer for each choice. Its picture follows as colors are
    picked, before it is saved.
  - Changes to slots, recipes and optional jobs are saved as they are
    made; a refusal is shown in the server's words and nothing changes.
    Choices and colorways, which need a name first, have a save button.
  - The server's word for a slot with no color changed with this: it now
    says to choose the material the slot is printed in.
- **D78. The desktop app edits a project too, in a second mode**
  (2026-12-30, owner's choice: everything but importing). A project there
  has two modes, Print (D67) and Set up, which is the editor of D77 in
  the same three columns.
  - Set up covers what a slot is printed in, its default and the colors
    left out; a job's recipe and whether it is optional; and colorways.
  - Importing, and choices between several jobs, stay in the web app. A
    job such a choice decides says so, and names the choice.
  - The rules for what a click does to the options (a default that stays
    among what is offered, no option for a slot offering nothing, what
    "optional" makes) are plain functions in the desktop's core module.
    The web app has the same rules in its own code; the server is what
    holds both to them.
  - Changes are sent one at a time, each worked out from the project as
    the last one left it.
- **D79. A run can have its own variant and colors** (2026-12-30, the
  owner asked how a variant is picked when printing). Before, the desktop
  app printed the defaults or a saved colorway and nothing else, so a
  variant needed a colorway made for it.
  - In Print mode, each choice between jobs lists its alternatives, and
    each slot with more than one color offered has a picker. They start
    from the chosen colorway, or the defaults.
  - What is picked is this run's alone: it is sent with the colorway as
    overriding choices (D34's request), and nothing is saved.
  - Choosing another colorway starts again from its answers.
  - The queue names a run by its colorway and then what was picked.
- **D80. A choice between jobs is edited as a grid, and "Optional" is
  gone** (2026-12-30, owner: the Optional switch "was very confusing").
  The switch on a job made a choice named after the job behind the
  owner's back; putting the job in a choice of their own then failed with
  "governed by two options". Replaces that part of D77 and D78.
  - A choice between jobs, such as a variant, is a grid in both apps: a
    row a job, a column an alternative, a tick where the job prints. One
    column is the default.
  - A job ticked nowhere is no part of the choice and prints every time.
    An alternative with nothing ticked prints none of the choice's jobs,
    which is how a job is made optional.
  - A job another choice already decides is shown but cannot be ticked,
    and says which choice. The server's rule of one choice per job stays.
  - A job no longer has an Always/Optional switch. It says when it
    prints and opens the choice that decides it.
  - The desktop app now edits choices too; D78 left them to the web.
- **D81. A color is picked in a dialog with search** (2026-12-30, owner:
  a drop-down "for this many colors is not a great UX"; modelled on the
  material picker of the owner's Shopkeep). Replaces the drop-downs and
  rows of bare swatches of D77 to D79.
  - Wherever one color is picked, a button shows the color in hand and
    opens the picker: a search box, a chip per material, a sort by name
    or by shade, and a grid of named swatches.
  - Search matches every word typed against the color's name, its
    material's name and type, and its shade. Enter takes the first shown.
  - It lists only what can be picked there: what the slot offers.
  - Used for a slot's default, a colorway's color per slot, and, on the
    desktop, a run's own color. The same component in each app.
  - A slot's materials have the same dialog for several at once: a row
    a material with its type, color count and a tick, staying open while
    they are ticked. With more than eight materials the slot lists only
    the chosen ones as chips; the rest are found in the dialog.
  - The grid where a slot's colors are left out gets a search box once
    it shows more than eight colors.
- **D82. The queue is managed a run at a time, and slices can be made
  anew or cleared** (2026-12-30, owner asked for a way to manage the jobs
  and a review of the queue page).
  - The queue groups jobs into runs: one project sliced with the same
    choices. A run shows its jobs, time and filament, opens its project,
    and can be removed whole.
  - A job shows what to load, in the printer's order, so the queue can be
    read at the printer. It can be sent, shown in the file manager, or
    removed on its own.
  - Removing takes a job out of the queue only; its file stays for
    reuse (D70).
  - The foot of the page totals the queue and counts the earlier slices
    on disk that no queued job uses. "Clear old slices" deletes those
    folders and nothing else under the work folder.
  - A sliced project has "Slice again", which slices every job anew
    whatever is on disk: the app's form of `print --fresh`.
- **D83. A job's printer can be chosen in the desktop app**
  (2026-12-30, owner asked how the printer is selected). The server
  picks the first printer with every setting a job needs (D34); the app
  only showed the pick.
  - With more than one printer, each job in Print mode has a picker:
    "Auto", which says the server's pick, or a printer by name.
  - The choice is this run's alone and is sent as the request's printer
    for that job. A printer without what the job needs makes the run not
    ready, with the server's reasons.
  - This chooses the kind of printer the job is sliced for. Which machine
    of that kind prints it is still chosen in Bambu Connect.
- **D84. The desktop app shows a job as a model to turn** (2026-12-30,
  owner asked for a 3D preview to verify a print and turn it). The "later
  replacement" D35 left open, for the desktop only; the flat pictures stay
  everywhere else.
  - The server sends a job's geometry, a part at a time with the slot it
    fills, as a small binary pack (`GET /projects/{id}/jobs/{job}/mesh`).
    It is the template's geometry as laid out on the plate, not a slice.
  - The desktop app draws it itself, a pixel at a time, with no graphics
    card or native library asked for: flat-shaded faces in each slot's
    chosen color, nearest surface winning. 60,000 triangles take about
    5 ms a frame on the owner's Mac.
  - On the print page's stage a switch chooses Picture or 3D. In 3D:
    drag turns, the wheel zooms, a job at a time, with a reset. Colors
    follow the run's choices at once, with nothing fetched again.
  - The model is fetched only when 3D is opened. A server from before
    this answers that it has none, and the app says to update it.
  - The web app has it too, on the project page beside the readiness
    check: the same pack, drawn the same way on a canvas, with no
    graphics library added.
  - Not done: panning (the owner does not need it), and showing what the
    slicer made (supports, the purge tower, layers).
  - 2026-12-31: the desktop project page now opens in 3D, and shows Picture by
    itself when there is no model. Choosing Picture is remembered per project.
- **D85. The sidebar runs to the top of the window and holds its
  buttons** (2026-12-30, owner: the header "looks awkward with the mac
  window controls"). Changes the shell of D67.
  - Before, the toolbar spanned the window. It is taller than the
    system's title bar, so the close, minimise and zoom buttons sat high
    in it with the path squeezed in beside them.
  - Now the sidebar starts at the top edge. Its first strip is as tall as
    the system's title bar, so the buttons are centred in it, with the
    app's name on their line. The toolbar spans only the content.
  - Both the strip and the toolbar drag the window.
  - Not connected, there is no sidebar; the toolbar then leaves the
    buttons room at its start, as before.
  - Nothing here depends on which Java runtime the app is bundled with.
- **D86. The sliced file says which settings the owner's presets set**
  (2026-12-31, owner: opened in the slicer, a sliced file showed the
  right preset names with the wrong values). Adds to D45 and D50.
  - Found on a real slice: the G-code was made with the owner's values,
    but the file's list of "settings that differ from the slicer's own
    preset" was empty. Bambu Studio shows a file's settings by that list,
    so it showed the parent presets' values.
  - Bambu Studio's command line does not work the list out. It takes it
    from a note, `different_settings_to_system`, in each preset file it
    is given (read in its source, then tried on a copy of the slice).
  - Each filament file of the owner's now carries its own note. The
    process file carries the note for the whole run (process, each
    filament in order, printer), because for a file made by Bambu Studio
    the command line takes the process file's note whole.
  - What a preset "sets itself" is the settings in its own file, as
    synced, leaving out what names the file. A preset of the slicer's
    sets nothing.
  - The printer's place in the list stays empty: the command line never
    keeps a printer's differences.
  - Slices made before this are not reused.
  - Checked by the owner on 2026-12-31: a newly sliced P2S file opened in Bambu Studio showed the tuned plate temperatures and flow ratio correctly.
- **D87. A sliced file that changed after slicing is never reused or
  sent** (2026-12-31). Found on the owner's Mac: a sliced file was written
  over 42 seconds after slicing by Bambu Studio itself, as a project with
  no G-code and the settings of whatever printer Studio had chosen. That
  is what saving does after opening a sliced file there. Printdesk would
  still have reused it and handed it to the printer app. Adds to D70.
  - A hash of the sliced file is taken when it is sliced and kept in the
    slice's record.
  - Reuse needs the file to match its hash; otherwise the job is sliced
    again, as for a lost file.
  - Sending checks the hash first and refuses, saying to slice again,
    before the printer app is touched.
  - A sliced file is made read-only, so that a program which opens it
    cannot simply save over it. The hash is what is relied on; this only
    makes the accident less likely.
- **D88. A run's choices stay put** (2026-12-31, owner: a printer
  changed before slicing again "didn't seem to take"). Adds to D79, D83.
  - The printer picker stays on a job after it is sliced. Choosing
    another printer puts the slice aside, as changing a color does, and
    the job is sliced for the new one.
  - A project's colorway, its run's own answers and its printers are
    remembered while the app runs, so going to the queue and back loses
    nothing. They are not kept between launches.
  - A slice still running when a choice changes is not shown as the new
    choice's result. What it made is in the queue under what it was
    asked for.
- **D89. The queue and the run choices are kept between launches**
  (2026-12-31). Changes D82 and D88, which kept them only while the app
  ran.
  - They are written, whenever they change, to one file beside the sliced
    files they are about, in the app's cache folder.
  - What is kept belongs to one server's address; connected to another,
    none of it is shown.
  - At launch a queued job comes back only if its sliced file is still
    there. Whether the file is still the slice is checked when it is
    sent, as always (D87).
  - Clearing the cache folder clears the queue with it, which is right:
    the files it pointed at are gone.
- **D90. A job is checked before it is handed to the printer app**
  (2026-12-31). Builds the manual spool check D23 asked for.
  - Sending a job for the first time, from its project or from the queue,
    opens a dialog: the printer it was sliced for, its time and grams, each
    filament in the printer's order, and any warnings.
  - Each filament is ticked by hand once it is loaded, or all at once. The
    job can be sent only when every one is ticked.
  - Nothing is read from the printer; the ticks are the person's word. They
    are forgotten when the dialog closes, because what is loaded may have
    changed by the next time.
  - A job already sent opens again without the check.
  - What sending does is unchanged, the check of the file (D87) included.
- **D91. The API token is kept in the macOS Keychain** (2026-12-31, owner's
  choice of the system's `security` tool). Changes D62, which kept it in the
  connection file.
  - The connection file keeps only the server's address, and is still
    readable only by its owner. The token is a Keychain item of the service
    `app.printdesk.desktop`, under the server's address.
  - The token is given to the tool on its standard input, never as an
    argument, since every program can see those. A token or address the tool
    would misread (a double quote, a backslash, a line break) is refused.
  - A token found in the file at launch is moved: written to the Keychain,
    read back, and only then taken out of the file. If that fails the file
    is left alone, the token is used, and the next launch tries again.
  - Disconnecting deletes the token, then the file.
  - If the Keychain will not take a new token, connecting fails and says
    why. The token is not put in the file instead.
  - Without a Keychain (another system, or no `security` tool) the token
    stays in the file, as before.
  - Its limit: this keeps the token out of a plain file, and so out of
    backups, synced folders and files that get shared. Any program running
    as the same user can still ask the Keychain for it, without a prompt.
    Tying it to the app's own signature is a later option.
  - 2026-12-31: a delete the Keychain refuses is now reported. The app still
    disconnects and removes the file, and the Connect screen warns that the
    token is left and how to remove it.
  - 2027-01-01: the same when connecting to another server cannot delete the
    last server's token. The new connection is saved and used, and a warning
    naming the old server is shown over the screens until it is dismissed or
    the app disconnects.
- **D92. The desktop app has its own icon** (2026-12-31, owner's choice from
  drawn options).
  - A fan of four colorway swatches on the app's dark ground.
  - `desktop/app/icons/printdesk.icns` is what the Mac app is built with. Its
    source art, `printdesk.svg`, is beside it, with a note on remaking one
    from the other.
  - The web app's favicon is unchanged.
- **D93. The 3D view is large, and can be expanded** (2026-12-31, owner's
  request; adds to D84).
  - On a project's page in 3D, the model fills its column and is 60% of the
    window high, at least 420px where the window allows. On a wide window the
    preview column takes the larger share while 3D is showing. Picture is as
    it was.
  - Expand opens the model over about 90% of the window, keeping the job and
    the view. The close button, Escape or a click outside puts it back.
  - The canvas is drawn at its size on screen, at up to 2 pixels to the point
    and at most 1600 along its long side, as drawing is done in script.
  - 2026-12-31: the 1600 limit now holds only while the model is dragged or
    zoomed. 150 ms after it comes to rest it is drawn once more at up to 3200
    along the long side, still at most 2 pixels to the point, so it is sharp
    on a high-density screen.
- **D94. The web app uses the desktop app's icon** (2026-12-31, owner's
  request; replaces the last point of D92).
  - `web/public/favicon.svg` is the swatch fan cropped to its body, with no
    margin or shadow. It is also the mark in the sidebar and on sign-in.
  - `favicon-32.png` and `apple-touch-icon.png` (180px, square corners, opaque,
    as iOS rounds it) sit beside it. Remake them with `rsvg-convert` when the
    art changes.
- **D95. The server reads printer status over the local network, and never
  writes** (2026-12-31, owner's choices). Builds the first step of D23.
  Superseded by D116 for machines where sending is switched on.
  - Status is read by the server from the printer's own MQTT service (TCP
    8883), signed in with the printer's LAN access code. The only message ever
    published asks for the full state, at most once per reading. If the
    printer hangs up over it, a second connection only listens.
  - The pre-print check (D90) will be informed by status. Status never ticks a
    filament and never blocks sending. Changes D23, which had the manual check
    only until status existed.
  - No printer changes mode for this (D21 stands). A printer that will not
    give status as it is set up today stays manual. Whether the owner's
    printers do is not known yet.
    2026-12-31: the owner's P2S does; see D96.
  - This step is the reader of reports (`shared/status`), the connection, and
    `printdesk printer-probe`, which the owner runs to find out. Nothing is
    stored, no printer is configured, and the running server connects to none.
  - The access code is typed at a prompt or taken from the environment, never
    an argument. Where the server will keep access codes is still to be
    decided.
  - Only TLS 1.2 is offered, as some firmware never answers a client that
    offers 1.3. The certificate must name the printer's serial, but who issued
    it is not checked, so something on the network that knew the serial could
    pose as the printer and be given the access code. The probe shows the
    certificate's fingerprint so that it can be pinned before codes are kept.
  - The MQTT client is HiveMQ's (Apache-2.0). It cannot be told to send the
    serial as the TLS server name, so none is sent.
  - Tested only against a stand-in printer in the tests, not a real one.
    2026-12-31: the probe has since read a real one (D96).
- **D96. Machines are the physical printers, kept apart from the printers
  jobs are sliced for** (2026-12-31, owner's request). Builds on D95 and
  settles where access codes are kept.
  - A printer (D49, D66) is what a job is sliced for: a model and a machine
    preset. The owner found it confusing when printers of their own making
    were mixed with those, so a printer gains no network settings. A machine
    is one physical printer: a name, an address, a serial, and which printer
    it is one of. Two machines of one kind share a printer.
  - A printer that still has machines cannot be deleted. Taking them along
    would lose access codes that only the owner can enter again.
  - A machine is added only once its status has been read. The SHA-256 of the
    certificate it showed is kept, and from then on no other is accepted,
    besides the check of the serial (D95). The check is part of the TLS
    handshake, and the access code is sent only after it, so a stand-in is
    not given the code. The first contact is still taken on trust.
  - A changed address is tried with the stored code and the kept certificate.
    A certificate that has changed is accepted only by entering the code
    again. Another serial is another machine and always needs its code.
  - Access codes are in the database, encrypted with AES-256-GCM under a key
    given to the server as `PRINTDESK_SECRET_KEY` and never written by it.
    Each has its own nonce and is bound to its machine's id, so it cannot be
    moved to another row. The API never returns one. Without a usable key the
    server runs, but does not save machines or read them. With another key,
    each machine asks for its code again.
  - Status is read when asked for, never on a clock: connect, ask once, wait
    up to 8 seconds for the full report, disconnect. An answer, a failure
    included, is kept for 5 seconds. There is at most one connection to a
    machine at a time, as some printers allow few; others wait and share the
    answer. Adding a machine is what turns status on for it (D23).
  - A machine that cannot be read is a normal answer of the status routes,
    with the reason, so that one that is off does not hide the others of its
    printer.
  - Comparing a job's filaments with what is loaded is a shared function
    (`compareFilaments`): same plastic, and a color within 10 units of CIE76,
    in any tray. It only informs (D95); nothing calls it yet.
  - The owner ran the probe against a P2S in its normal cloud-connected mode:
    it gave its full status, two AMS units included, without Developer Mode.
    The P1-series has not been tried, nor has this change on a real printer.
    2026-12-31: the web app has a Machines page. It lists machines under their
    printers, each with its state and loaded spools (read on opening the page
    and on Refresh, never on a timer), and adds, tests, edits and deletes them.
- **D97. The pre-print check shows what the printer has loaded**
  (2026-12-31, owner's decision that status only informs). Adds to D90 and
  D96, in the desktop app.
  - When the check opens, the server is asked for the machines of the printer
    the job was sliced for. Each filament then says whether the machine shown
    has it: loaded, and where; the same material in another color, with the
    closest one and where it is; not loaded; or that it cannot be told, when
    the machine does not say what a spool is or reports none.
  - It informs only. Nothing is ticked, unticked, held back or sent because
    of it, and the check works in full while the answer is awaited or when
    there is none. A machine that is printing is said to be, and no more.
  - With several machines there is a choice. The one shown first is one that
    could be read, then the one with the most of the job's filaments loaded,
    then one that is not printing, then the server's order: most likely the
    one the job is meant for. Reading again does not change which is shown.
    The choice is not kept, and does not reach Bambu Connect, where the
    printer is still chosen.
  - A machine that cannot be read shows the server's reason, and the filaments
    say nothing. A printer with no machines has one line saying they are added
    in the web app. A server from before machines adds nothing.
  - It is read when the check opens and when Refresh is pressed, never on a
    clock, and the time of the reading is shown.
  - The type of plastic is the material's own, found by the color's material,
    since a package has only the material's name. Failing that it is the
    filament preset's. The preset's `filament_id` is compared too, so that of
    two alike spools the same product is the one named.
  - "Loaded" means the same plastic in a close color (D96): a matte black
    counts for a plain one, and nothing is said of how much is left.
  - Not tried against a real machine.
- **D98. The desktop app names the machines wherever a printer is chosen, and
  has its own Machines screen** (2026-12-31, owner asked for it to be more
  obvious which machines are set up when slicing or choosing a printer). Adds
  to D83, D96 and D97.
  - A job's printer picker lists each printer with its machines, by name or
    how many when the names are too long, and says so when it has none. The
    job's row says the same under its printer, before and after slicing.
    Choosing is still of a printer (D83); the machine is chosen in Bambu
    Connect.
  - Under the jobs, each printer the run uses has a line with its machines and
    a few words on each: idle, printing and how far, or could not be read.
    When none of them has a machine, one line leads to the Machines screen.
  - It informs only. Slicing neither waits for it nor depends on it, and a
    server from before machines leaves the page as it was.
  - Machines is a place in the sidebar, with what the web page does: the list
    under each printer with state and spools, and adding, testing, changing
    and deleting. A machine's serial is not changed there: another serial is
    another machine (D96), so it is added as one.
  - Listing machines contacts none. The project page has the printers of the
    run read once when it opens, and again on Reload or Refresh. A printer
    chosen after that says it was not read yet, until asked. The Machines
    screen reads every machine when it opens and on Reload, one on its
    Refresh, and one just saved. Nothing is read by a clock, since some
    printers allow few connections. The time of the reading is shown.
  - The access code is held only by the open form, and goes when that closes.
    Secret fields are also left out of what the app saves of a screen, and
    describe themselves to other software as dots.
  - The check before sending (D97) now says that machines are added under
    Machines, not in the web app.
  - The owner has read three real machines through the server, a P2S and two
    P1S, in their normal cloud-connected mode. These screens were only tried
    against stand-ins in the tests.
  - 2026-12-31: a printer first chosen after the page was read has its machines read then, once; Reload and Refresh are the only rereads.
  - 2026-12-31: a machine's serial can be changed in the desktop app, as in the web app, but only together with its access code.
- **D99. The jobs tray shows every printer as a chip** (2026-12-31, owner's
  choice of three drawn options). Adds to D83, D88 and D98, and replaces the
  picker and the strip of machines under the jobs that D98 described.
  - Each job's row has all the printers side by side, the chosen one filled.
    One press changes it, before slicing and after; after, that puts the slice
    aside (D88).
  - "AUTO" in the chosen chip says that the server picked it. Pressing any
    chip, that one included, makes it the person's pick. "AUTO" then stands
    beside the chips, and pressing it gives the job back to the server.
  - A chip's mark is the best that is known of its machines: one is idle;
    every one that could be read is printing; none could be read; there is no
    machine. With nothing known yet there is no mark, so a printer no job has
    used in this visit has none: the chips start no reading of their own, and
    when machines are read is as in D98.
  - Under the chips are the chosen printer's machines, each with a few words.
    The time they were read and the button to read them again are in the
    tray's header.
  - In a narrow window the sliced row puts the chips under the job's name and
    shortens the hand-off to "Open". When the printers do not fit in one line
    of the tray, each job has the drop-down instead. This goes by width and
    not by how many there are.
- **D100. The sidebar has the app's mark and an icon for each place**
  (2026-12-31, owner asked for icons and a more prominent logo). Adds to D85
  and changes where it put the app's name.
  - The mark and the name are under the strip with the window's own buttons,
    in line with the places below. The strip has nothing else in it, and all
    of this drags the window. The mark is drawn from the app icon's own
    shapes, without its dark body, which is the sidebar's color.
  - Places use the web app's icons (Lucide), so the two read as one product.
    The queue, which the web app does not have, has one drawn to match. The
    projects listed below have none, to keep that list quiet.
  - The icons are paths in the app's own code, with Lucide's license beside
    them, and not a library.
  - In a short window the places and projects scroll, and the connection
    stays in view.
- **D101. A machine's first certificate must come from a known Bambu Lab
  authority** (2026-12-31, owner's choice). Adds to D96, and settles what D95
  left open about who issued a certificate.
  - On first contact the certificate had to name the serial, and then the
    access code was sent. Nobody checked who issued it, so a device on the
    network that knew the serial could pose as the printer and be given the
    code. Later connections were already held to the remembered certificate.
  - Bambu Lab's authorities are bundled in `server/src/main/resources/bambu-ca`:
    the three roots and two cross-signed certificates from Bambu Studio, and
    four device authorities, one for a series of printer, from the Home
    Assistant integration ha-bambulab. The README there has the sources,
    fingerprints and licences. Only the roots are trusted. The device
    authorities are there because a P2S was seen to send its own certificate
    and nothing else, which leaves the chain with a gap.
  - The check is Java's own (PKIX), is part of the TLS handshake, and comes
    after the one of the serial. The chain must be valid at the time.
    Revocation is not checked, and nothing but the printer is contacted. When
    no chain reaches a root the handshake ends, before the access code is sent.
  - It fails closed. The way past it is to accept one certificate by its
    SHA-256, which the server has to be sent with the access code. It waives
    the issuer for that certificate only: it must still name the serial, and
    any other one is checked as usual. The apps show the issuer and the
    fingerprint, say what it can mean, and ask twice. The probe takes
    `--accept-fingerprint` and never goes on by itself.
  - A machine added that way is marked "Issuer not verified". Entering its
    code again is a first contact again, and asks again.
  - Machines from before this are not affected. They are read by their
    remembered certificate, and whether the issuer was verified is recorded as
    not known, which the apps do not mention. It is not worked out later: for
    a remembered certificate the issuer decides nothing, and entering the code
    again settles it for anyone who wants to know.
  - The price is upkeep. A new series of printer may need its device authority
    added and a new release. Until then it can be added by its fingerprint.
  - Tested with made-up authorities and a stand-in printer, and the bundled
    certificates against each other. No real printer's certificate has been
    checked against them yet.

- **D102. A project can be renamed** (2026-12-31, owner's request). A
  project's name was set at import and could not be changed.
  - `PUT /projects/{id}/name` takes the name and answers the project. The name
    is trimmed, must not be empty, and is at most 100 characters. No other
    project may have it, ignoring case, since the command line finds a project
    by name; a clash is refused with the other's name. The project's own name
    again changes nothing.
  - Import is as it was: it does not check for a name already in use, so two
    projects can still come to share one that way.
  - Everything stored points at a project by its id: versions, options,
    colorways, recipe choices, the desktop's queue and run choices. Sliced
    files are kept by the hash of the job file and the printer, so a rename
    keeps them.
  - The web app and the desktop app change it from a pencil beside the title.
  - The desktop's queued jobs keep the name as a label. It is brought up to
    date when the app renames the project, opens it or lists the projects;
    until then a rename made elsewhere shows the old name there.
  - `printdesk-cli print --project` takes the new name from then on, so a
    script with the old one is refused, with the names there are.
  - 2027-01-01: import now has the same rule, replacing the second point. A
    new project under a taken name is refused and the draft is left to be
    confirmed under another. A new version of a project is not affected.
    Projects that already share a name are left as they are: they list and
    open as before, the command line says how many have the name, and
    renaming one to a free name settles it.

- **D103. An object's seam is hidden at a corner the owner chooses**
  (2026-12-31, owner's request: the seam often runs up the middle of a flat
  side, where it shows most). Adds to D13 and D77.
  - A setting alone does not do it. With `seam_position` at `aligned`, Bambu
    Studio weighs how sharply the wall turns, and a rounded corner made of many
    small faces scores almost the same as a flat side, so either can win.
    `back`, `nearest` and `random` were no more reliable on two of the owner's
    parts. Painting the corner with the slicer's seam tool is, and
    that can be written into the file.
  - So Printdesk paints it. When it builds a job file it marks the faces of the
    chosen corner as a seam enforcer (`paint_seam="4"` on a triangle). On each
    layer the slicer puts the seam in the middle of the longest painted
    stretch. `seam_position` should stay `aligned`.
  - A corner is one of four, by the object's own axes and not the plate's, so
    it stays the same corner when the object is moved, turned or flipped on the
    plate. It is chosen per object, per job, and kept by the names of both, as
    recipes are, so it carries over to a new version. Objects of one name in a
    job are told apart by their order in the file, so a new version that
    changes their order should be looked at again. A version without the
    object says so when it is added.
  - Which faces: those of the object's main part (its largest that prints)
    within 12 mm, in x and in y, of the vertex farthest out along the corner's
    diagonal, that face within 17 degrees of that diagonal. On a small object
    the 12 mm is at most a quarter of its shorter side. The farthest vertex is
    used and not the corner of the box around it, since a hinge sticks out past
    the rounded corners.
  - Choosing a corner replaces all seam paint on that object, as a longer
    painted stretch elsewhere would win. With nothing chosen the file is not
    touched, and what the owner painted in Bambu Studio stands. Only that
    attribute is ever changed in a model file, and the stored template never.
  - When it cannot be done the job is still built, unpainted there, with a
    warning that says why: nothing faces out of the corner, as on a perfectly
    sharp one; the object lies on its side on the plate; or it shares its mesh
    with another object of the job that does not have the same corner chosen,
    so that painting one would paint both.
  - The slice cache needs nothing new: its key has the job file's hash in it.
  - The server lists each job's objects with an outline from above, found once
    per template and kept, so that a corner can be chosen without the mesh.
    The desktop app draws it as the object sits on the plate, the plate's front
    at the bottom, with a dot at each corner, and names corners that way
    ("back left"). Its 3D view has a green post at the chosen one. The web app
    shows what is chosen and does not change it.
  - Checked by slicing copies of two sample plates, two objects each, with
    every corner in turn: on all but 14 of 1,720 layers with a full outline
    the seam began within 8 mm of the chosen corner's tip, and usually within
    1 mm. **It has not been printed yet.**

- **D104. The projects have an order, which is chosen** (2026-12-31, owner's
  request to drag projects in the sidebar). They were listed by name, in every
  app.
  - The order is the server's: one for everyone and every app, and not one per
    person. Each project has a place among the others, kept with it. Those from
    before this keep the order by name they had. A new one goes last, and a
    rename no longer moves a project.
  - `PUT /projects/order` takes every project's id, each once, and answers the
    projects in that order. An id twice is refused (422). Ids that are not
    exactly the projects there are mean that one was added or deleted since the
    list was read, so that is a 409 that says the list has changed, and the
    apps read it again. Two people who move projects at the same moment do not
    clash: the last order stands.
  - The apps show a new order at once. If the server refuses it they go back
    to the one before and give its reason.
  - In the desktop's sidebar a project is dragged up or down. A press is a
    drag once it has gone 5 points, and a click until then. "Move Project Up"
    and "Move Project Down" in the menu do the same for the project that has
    the keyboard's focus, or else the open one. Their shortcuts are Option and
    Command with an arrow, since Option with an arrow alone moves the cursor in
    a text field. The projects screen follows, and has no dragging of its own.
  - The sidebar lists every project, and not the first twelve. A new one is
    last now, so it would be the one left out.
  - On the web a project's card has a handle. It is dragged by that, or moved
    with the keyboard: Space picks it up, the arrows move it, Space drops it
    and Escape puts it back, and each step is announced. The page has no
    search and no other sorting, so this is always the order on it.
  - It is only how projects are listed. The command line finds a project by
    its name, as before.

- **D105. A job is a request to print, kept on the server** (2027-01-01,
  owner's choice: slicing straight into a queue made the way from project to
  printing disjointed). Supersedes the desktop's own queue (D82, D89) once the
  desktop app moves over, and takes the place of the run in D9 and D30. This is
  the server's part; the apps follow.
  - The word changes. A job was one plate of a project; now it is one request
    to print a project with chosen options, as a person would say it. What was
    a job is a plate. Code, tables and the API keep the old name for plates
    until they are renamed, so the new one is `PrintJob` in code, `print_job`
    in the database and `/jobs` in the API.
  - It is on the server, and not in the desktop app, so that both apps show the
    same jobs (D11) and the server can follow the machines while no desktop is
    open.
  - A job has a name, and can have a note and an order reference. It holds some
    or all of the plates its choices include, and a quantity from 1 to 50. Each
    copy of each plate is a print of its own (D33), with its own machine and
    status, so the copies of a plate can be spread over machines. A print with
    no machine has only the printer it is sliced for.
  - Every job has a code, such as `PD-7KX2MQ`, and a print has that and a
    number: `PD-7KX2MQ-3`. It is to be put at the end of the sliced file's
    name, since the file's name is what a machine says it is printing. Left out
    are the characters that are easily mixed up (0, O, 1, I, L). A code is
    never given out again, even after its job is deleted, as its file may
    still be at a printer. Codes must be compared whole: `-1` also begins `-12`.
  - What was asked for is fixed: the version, the choices, the plates and the
    quantity. To print something else, make another job. Only the name, note
    and order reference can be changed, and a print's machine until it is sent.
    For another printer it has to be sliced again.
  - The choices are kept for every option, those left at their default and
    those of the colorway included, and the colors by name, material and shade.
    So a job reads the same after any of them is changed or deleted. Printers
    and machines can still be deleted; the prints keep their names.
  - A print is slicing (or waiting for it), ready, sent, printing, done, failed
    (it could not be sliced), attention (it stopped at the machine) or
    cancelled, and says whether the desktop, the machine or a person said so.
    The desktop reports slices and sends; a person can set any status at any
    time, since a machine may be out of reach. Any other step from a status
    that does not allow it is a 409, as someone else may have got there first.
    A slice is reported with the printer it was made for, so that one begun
    before the print was moved is not taken for the new printer's.
  - A job's own status is worked out and not stored. What needs a person comes
    first: attention, failed, ready, then slicing, printing, sent, and done
    when nothing else is left. It is cancelled only when every print is. The
    rule is in the shared module, and the server sends the answer too.
  - Sliced files stay on the computer that sliced them (D13). The server has
    their time, grams, fingerprint and the name of that computer.
  - Jobs are kept until someone deletes them, which is always allowed. Deleting
    a project deletes its jobs, like everything else that hangs off it (D64).
  - Not done yet: following the machines. The database already has what that
    needs, which is the code, progress, when a print started and finished, and
    who said so.

- **D106. In the apps, one plate is a "plate", and no longer a "job"**
  (2027-01-01, owner's decision). "Job" is to mean a request to print a
  project with chosen options (D105), so what the apps called a job, one plate
  that prints as a unit, is called a plate.
  - This covers what is shown: labels, buttons, notices, error messages and
    the command line's help and output.
  - Code, API routes, JSON fields and stored names still say `job` for a
    plate, as does the command line's `--job`. They are renamed later, in a
    separate mechanical pass. Until then the entries above use "job" in the
    old sense.

- **D107. In the desktop app a job is made, then sliced, then sent** (2027-01-01,
  owner's decision). Builds on D105. New job on a project's page, or on the
  Jobs screen, opens a dialog with everything a job is: its details, options,
  plates, and a machine for each. It takes the place of slicing from the
  project's page, which put the slices in a queue on that computer and changed
  the page's buttons as it went. This replaces the queue of D82, the tray and
  its chips (D89, D99), and the part of D88 that kept the queue between launches.
  - Creating a job sends it to the server and closes the dialog. Nothing is
    sent to a printer by it. The project's page is for looking at a colorway,
    and lists the project's jobs; a new job starts from what it shows.
  - The server makes the package for a print from the job and not from the
    project: the version, the choices and the shades are the job's, and the
    printer is the print's. Presets, recipes and seam corners are as they are
    now, so that slicing again picks up a better one. What no longer exists is
    said, and is then the print's failure.
  - One worker slices, one file at a time, whatever screen is in front. Copies
    of a plate for the same printer share a slice, and a plate that fails does
    not stop the others. When the server is out of reach it waits and tries
    again, and prints left unsliced when the app quit are taken up at launch.
  - Each computer keeps a list of the prints it is to slice: those of jobs made
    on it, and those it was asked to take. So two desktops do not slice the
    same print. Another computer's are shown as such, with a button to slice
    them here. That list, and which file is whose, is in the work folder, apart
    for each server.
  - Every print has a file of its own, a copy of the slice named
    `<project> - <plate> <code>.gcode.3mf`, since a machine reports the name of
    what it prints. Names are cut to fit, never the code. The copies are
    read-only and checked by fingerprint before sending, like the slice (D87).
  - Sending is as before: the check (D90, D97), then Bambu Connect. Only then
    is the server told. The check shows the print's own machine first. Bambu
    Connect is started when the check opens, no longer when slicing starts.
  - A print can be given another machine until it is sent. Slicing a job again
    always runs the slicer; moving a print to another printer reuses an
    earlier slice if it still fits (D70).
  - Machines are read when a screen that shows them opens, at most once a
    minute unless asked, and never by a clock. This widens D98: the dialog
    offers every machine, so all are read, not only those of printers in use.
  - Jobs are asked for again every 15 seconds while a screen that shows them is
    in front, as the web app does (D109). Listening to the live connection
    instead (D108) comes next.
  - Clearing old slices also clears the files of jobs that are over. Deleting a
    job deletes its files on this computer.
  - A slice says which computer made it. Macs are often named after their
    owner, so only the kind of Mac is kept from such a name.
  - The old `queue.json` is dropped with what was queued; how each project was
    last looked at is taken over from it.

- **D108. The server watches every machine, follows prints, and tells clients
  over a live connection** (2027-01-01, owner's choices). Finishes what D105
  left open, and changes D96, where status was read only when asked for.
  - The server holds one connection to each machine for as long as it runs,
    and is the only thing that talks to them. It connects again when that
    breaks, waiting 5 seconds and then longer up to a minute, or 5 minutes
    after the machine refused the code or showed another certificate. Asking
    for the status of one that cannot be read has it tried again sooner. All of
    D95, D96 and D101 about certificates and codes holds for it. The full
    state is asked for once for each connection.
  - The status routes answer from what was last heard and open nothing. A
    short break is not shown as a problem; one that outlasts a new attempt is.
    Trying or saving a machine still connects once by itself, and the watch
    lets go of that printer meanwhile, as some allow few connections.
  - A print is found by its code in the name the machine gives its print
    (`subtask_name`), or else in its file (`gcode_file`). The code counts only
    when whole. It is trusted over the machine that was chosen, and the machine
    it was seen on is written down.
  - **Not known yet: whether that name arrives unchanged** when a file goes
    through Bambu Connect. Each new print's name is logged, so that the first
    real one shows it. The rule is one function, `printCodeIn`.
  - A print that was ready, sent or printing is printing once its machine says
    so, done when it finishes, and needs attention when it fails or is stopped.
    Paused is still printing, with a message. What a person marked done or
    cancelled stays so.
  - Three things beyond that, as a machine goes on naming its last print: an
    end is counted only once, so that a print sent again is not done at once;
    an end that came while the server was not listening is counted on
    connecting; and a print its machine has not mentioned for a minute needs
    attention, since how it ended was not seen. A print that stopped is
    printing again when its machine starts it again.
  - Clients listen on one WebSocket, `/api/v1/live`, signed in like the rest of
    the API. It carries notices that something changed, to be read again, and
    machine statuses whole, as they are small and change often. Clients only
    listen. A browser session is accepted only from the server's own pages,
    since browsers send its cookie whichever page opens the connection.
  - Nothing is kept for a client that is away; it reads everything again. One
    that is too slow is dropped, so that it holds up nobody. Connections end
    after 12 hours, or when their token is revoked, so that no one listens for
    longer than they may.
  - Three events are also sent as notifications, once: a print finished, a
    print needs attention, a job finished. Each client decides how to show
    them. What a person does by hand is no news about that print, but can
    finish its job.
  - Tested with stand-in printers and a real server on one computer. Not tried
    with a real printer, nor behind a reverse proxy.

- **D109. The web app shows jobs, and changes little about them** (2027-01-01).
  Builds on D105. Jobs are made, sliced and sent in the desktop app, which has
  the slicer and the files; the web app says so.
  - Jobs is a place in the sidebar, with the number of jobs waiting for a
    person (ready, failed or needing attention). Active jobs are grouped into
    those, those on the machines and those slicing; finished ones are on a tab
    of their own. A project's page lists its jobs.
  - On the web a job's name, order reference and note can be changed, a print
    can be given any status by hand, the whole job can be marked done (every
    print not done or cancelled is set done by hand, one request each), and a
    job can be deleted.
  - The pages ask again every 15 seconds while visible, until the server can
    say what changed. One job and the lists are cached apart, so that news of
    one job can refresh just those.
  - Every active job is read at once, and finished ones a page at a time. The
    machine filter and the search look through what has been read, and the
    Done count says "+" while there is more.
  - On a narrow screen the sidebar lies across the top, so that jobs can be
    looked at from a phone.

- **D110. The desktop app listens to the server, and notifies through macOS**
  (2027-01-01, owner's choices). Builds on D108, and replaces the asking by a
  clock of D107 and D98 for as long as the connection is up.
  - The app holds one live connection for as long as it is connected to a
    server. A machine's status is shown as it is told. For anything else the
    app reads again what changed, once however often it was told. Whenever the
    connection is made, the first time as well, everything on show is read.
  - While it is down the app asks as before: jobs every 15 seconds, machines
    when a screen that shows them opens. Reload and Refresh always ask.
  - The card at the foot of the sidebar says "Connected · live" or
    "Reconnecting…". A refused token ends the connection, and the screens then
    say so as they do for any request. Where a time was given for what a
    machine says, "live" stands in its place.
  - A project that changed elsewhere is read in turn with the changes made on
    its page, so that none of them starts from an old one.
  - A print set back to slicing from elsewhere is sliced at once by the
    computer whose it is, and by no other.
  - Print finished, print needs attention and job finished are shown as
    notifications, each with a switch behind the bell in that card. All are on
    at first. The choice is kept on the computer, in `settings.json` beside the
    saved connection. Pressing a notification opens its job.
  - They go through the system's own `UserNotifications`, called from Java with
    JNA, so that they have the app's name and icon. What Java and Compose offer
    needs an icon in the menu bar, and `osascript` shows them as Script
    Editor's. macOS asks once whether Printdesk may notify.
  - Limits: nothing is shown while the app is closed, nor told later. Only the
    packaged app can notify, and macOS refuses one that is run from a
    temporary folder. Tried with an app without a Developer ID signature, on
    macOS 26, as quiet notifications that need no permission; not yet with one
    signed by a Developer ID, which has stricter rules for loading libraries.

- **D111. The web app listens on the live connection** (2027-01-01). Builds on
  D108, and replaces the asking every 15 seconds of D109 while connected.
  - One connection while signed in. A notice has what it names read again; a
    machine's status is taken as it comes. Every connection begins by reading
    everything on show again.
  - While it is down, job pages ask on a clock as before, and the sidebar says
    "Reconnecting…" under the person's name, or "Live" when it is not. There
    are no banners. A tab hidden for more than five minutes stops trying until
    it is looked at.
  - The web app passes over notifications: the desktop app shows them.
  - A browser cannot send an API token with a WebSocket, so on a server with no
    sign-in provider, signed in by token, there is no connection and no mark of
    one. Job pages ask on a clock.

- **D112. Printdesk sets a few things on top of the presets when it slices, and
  the first routes layer starts around walls** (2027-01-01, owner's decision:
  automatic, and able to be set per job). Adds to D50 and D105.
  - The fault: Bambu Studio 02.09.02.65 puts its timelapse command at every
    layer change and then treats the nozzle's position as unknown, so "Avoid
    crossing walls" is skipped for the first travel of each layer. On a tall
    open TPU tray, 115 of 174 layers began with a move straight across the open
    middle. With the printer setting `farthest_point_timelapse` at 1, which
    Bambu's P1S profile has at 0, it was 3 of 174. Retractions, filament and
    extrusion stayed the same, and an 8 hour print took about 37 seconds longer.
    This was measured in the G-code; it has not been printed yet.
  - Tried without effect: emptying the timelapse command, and the detour limit.
    The other timelapse type is refused for plates printed by object, so it is
    left alone.
  - The cost: the timelapse command then comes partway along a wall on every
    layer, which may leave small marks when a timelapse is recorded. The app
    says so where it is switched.
  - Such a thing is called an adjustment. The list of them is in the shared
    module: an id, what people read, a default, the process setting that
    a plate has to have for it, and the printer settings it sets. This one is
    on by default, and is only for recipes with Avoid crossing walls on. The
    apps get the list from `GET /adjustments`, so they can show one they were
    not built with.
  - The server decides, where it makes the package, so the desktop app and the
    command line slice alike. The package says for each whether it was applied,
    is off, or does not apply, with the settings to lay over the printer's
    preset. The slicer goes by the preset files it is given over the job file,
    so whoever runs it has to lay them over; a desktop app from before this
    slices as it did. The stored presets are never changed.
  - What was applied is part of what an earlier slice is matched by (D70). One
    that is off or does not apply changes nothing there, so those slices stay
    good.
  - A job keeps only what the person set, by id, and that is fixed like its
    options; Duplicate takes it along. The rest goes by the default at the time
    of slicing, as do all jobs from before this. A plate sliced outside a job
    has the defaults. Values are kept as text, on or off for now, so that a
    later one can have a number.
  - Bambu Studio's window has no control for the setting. And the note of D86
    cannot tell of it, as the command line never keeps a printer's differences.
    So a sliced file opened there gives no sign of it, and one sliced again
    there may lose it. An adjustment of a process or filament setting would need
    to be in that note.
  - Next, when wanted: defaults for each recipe, and for the whole server.

- **D113. A slicer is one engine among several, in a module of its own**
  (2027-01-01). Carries out D5, ahead of the second slicer. Nothing is sliced
  otherwise than before.
  - `shared/engine` has what turns a package into a sliced file. It is a plain
    JVM module that knows nothing of macOS, the desktop app or HTTP, so that
    the server can use the same code when it slices. It asks for files and
    presets through `SliceSource`, and is told where slicers are by a
    `SlicerLocator`. The one for a Mac is in the desktop's module.
  - `CommandLineSlicer` has what the slicers descended from Bambu Studio share:
    the command, the first try as laid out, reading the result, and checking
    it. Each engine says what differs: the presets as it wants them, its own
    options, whether it can place parts again, how it words an error, and the
    mark by which a slice made another way is not reused (D70).
  - A package names its slicer. One without the name is for Bambu Studio, so an
    older server and a newer app, or the other way round, go on working. The
    name is text, the same as its presets' flavor, and an app that does not
    know it says so. `SlicerEngines` finds the engine for it.
  - On the server, what is particular to a slicer's job file is behind
    `JobFileBuilder`.
  - Time and grams are read from the sliced file (`slice_info.config`), since
    the printer and its apps read them there and every slicer writes it. Orca
    leaves a `result.json` only on Linux. Where there is one it still gives the
    error, and a warning is added when its numbers are more than 2% off.
  - **One number changes by this.** The time shown was the printing alone. It
    is now the whole print, with heating and leveling, as Bambu Studio and the
    printer show it: 7 minutes more on one plate tried, and 16 on another with
    two colors. Grams are the same. Slices made before keep the time they had.
  - A slicer can say it was done when it was not: in trials one left an object
    out and called that a success. So a slice fails when the file has no G-code for the
    plate, when it has fewer objects than the plate (those switched off are not
    counted), when it uses no filament, or when it weighs less than a third of
    an earlier slice of the same plate with the same presets. Colors change how
    much is purged, so the last is only for gross faults.

- **D114. OrcaSlicer is the second slicer, chosen on a recipe** (2027-01-01).
  Carries out D5 on the engines of D113. Nothing changes for a recipe that
  stays with Bambu Studio, which is what every recipe starts with.
  - A recipe says which slicer its plates are sliced with. A job can say
    another for a plate; that is kept with the job like its options, and
    Duplicate takes it along. Each print records its slicer when the job is
    made, so changing the recipe later does not change a job.
  - OrcaSlicer has its own presets, and they are not exchanged for Bambu
    Studio's: the two disagree on names, keys and defaults. Every preset has a
    flavor, `bambu` or `orca`, and a name is unique within its kind and flavor.
    A printer has a machine preset of each slicer, a material a filament preset
    for each printer and slicer, a recipe a process preset likewise. Everything
    for one plate comes from one slicer, and what is missing is said with the
    slicer's name.
  - In the API, Bambu Studio's stay where they were (`machinePreset`,
    `presets`), and the others are in `enginePresets`, by slicer. A save that
    leaves that out changes nothing in it, so an app from before this does not
    undo the choice. Schema 9 (`8.sqm`); every row there was is Bambu Studio's.
  - OrcaSlicer ships its built-in presets, since 2.5, as one binary file for
    each vendor (`.opc`), and keeps those of the vendors a person installed in
    its data folder. Printdesk reads that file itself. The other way is to have
    OrcaSlicer export them (`--export-settings`): a process start for each
    preset, thousands of them, no list of names, and values with no record of
    which were set and which inherited. The reader takes the one form
    it knows and checks size, checksum and that it ends where it should; on
    anything else it says that this OrcaSlicer is newer than Printdesk, and
    nothing is guessed. Against OrcaSlicer 2.5.5's own export every machine and
    process preset was the same, and filaments differed only in how often
    OrcaSlicer repeats a value for each kind of extruder. Folders of JSON files,
    from older versions or an update over the network, are read too.
  - Its data folder has a folder of own presets for each account ever used, of
    several kinds. The one whose presets were changed last is taken.
  - The Presets screen shows one slicer at a time. A printer on the server
    without a preset of that slicer is listed as such, and is given one there,
    with those for its model first, rather than a second printer being made.
    `printdesk-cli presets` takes `--from orca`.
  - `OrcaSlicerCli` gives OrcaSlicer a data folder of its own beside the job,
    so it never reads or writes the person's. Presets go in with the name of
    the built-in one they came from where this OrcaSlicer has that; it then
    notes itself what differs (as D86 has it for Bambu Studio). Otherwise they
    go in whole, without it. Settings that it names otherwise or takes in
    another form are translated, and the size of the print head is the same in
    the job file as in the printer's preset, as it refuses the file otherwise.
  - It cannot place parts again. Asked to, it fails on plates that Bambu Studio
    arranges. So a plate that does not fit as laid out fails, and the message
    says to use Bambu Studio for it or to lay it out for that printer.
  - An adjustment (D112) says which slicers it is for. Routing layer starts is
    for Bambu Studio; OrcaSlicer's printer presets already have it. Where the
    chosen one has it off, the adjustment applies there too.
  - Colors and filament ids are in the sliced file, because the slicer is given
    them. What its file still lacks beside Bambu Studio's: the count of pauses,
    which filaments are loaded from the start, and the list of cuts. Its
    project settings have filament ids of its own making, while the plate's
    have Bambu's. The printer's model id is empty in both. None of it is added
    afterwards: a sliced file is not rewritten (D87). No file of OrcaSlicer's
    has been printed yet through Bambu Connect.
  - On the insert that led to this, in TPU on a P1S: OrcaSlicer 29059 s and
    103.72 g; Bambu Studio with the adjustment 29642 s and 104.88 g.
- **D115. The server slices, and keeps what it sliced for a while**
  (2027-01-01). Supersedes D105's "sliced files stay on the computer that
  sliced them", and does what D13 left for later.
  - Each print says whose it is to slice, the server's or a desktop's
    (`sliceOn`), and only that one begins. The server is asked first; a
    desktop is for when the server cannot: it lacks the slicer, slicing there
    is switched off, or it failed. A print goes to a desktop because a person
    says so ("Slice here"), never by itself: a plate that quietly slices on
    another computer hides that the server is set up wrong.
  - A job made without saying is a desktop's. Only desktop apps from before
    this leave it out, and they slice what they make. If such an app slices a
    print that is the server's, its result is taken and the print becomes a
    desktop's. The other way round, a server's result counts only while the
    print is still the server's, waiting, and for the same printer.
  - The queue is the database: prints that are slicing and the server's, the
    longest waiting first. So nothing is lost in a restart, and a print that is
    moved, taken over or deleted is simply no longer in it, upon which its
    slicer is stopped. Copies of a plate for one printer share a slice, and
    fail together. One plate is sliced at a time unless the setting says more,
    up to four: a slicer can need 1 GB, and uses every core by itself.
  - A slicer runs in a process group of its own, which is killed whole, since
    it is started through the display it draws on. It gets none of the server's
    environment, where the secrets are, no network where the system lets the
    server take that away, a time limit, and a folder that is deleted after.
  - An earlier slice of exactly the same is used again, as on the desktop
    (D70), except by a print that was asked to be sliced again since. A slice
    far lighter than an earlier one of the same plate is refused, also when it
    is asked for again. The print says so (`tooLight`), and a person can accept
    the lower weight, which holds for that one request.
  - Sliced files are stored by content hash in `sliced/`, apart from the files
    of D17, because they are large and are deleted: with the last job that has
    them, or 30 days after all prints of their jobs are done or cancelled. The
    print keeps its numbers, shows that the file is gone, and can be sliced
    again. Size and MD5 are kept with each, for sending from the server later:
    a printer is told a file's MD5 before it takes it.
  - A desktop that slices a print sends its file to the server afterwards, which
    takes it only if it has the hash that was reported.
  - A server slice has the status source `DESKTOP`, like everything Printdesk
    does itself. Another word would stop apps that do not know it.
  - Whether the server slices, and how many at once, is set while it runs
    (`/api/v1/slicing`), which also lists the slicers it found, by release.
    Schema 10 (`9.sqm`).
  - The image has both slicers' official Linux builds, unpacked, by release and
    checksum. There is none of Bambu Studio for arm64, so that image has only
    OrcaSlicer. Each slicer is started by a script of ours that gives it a
    display of its own, without which the file has no pictures of the plate:
    `cage` with a small preloaded library for Bambu Studio, `xvfb` for
    OrcaSlicer. Both are AGPL-3.0, like Printdesk; `THIRD_PARTY.md`, also in
    the image, names the exact source. CI has the built image slice a made-up
    model with each and looks for G-code and a picture.
  - The desktop app asks the server to slice every job it makes, unless the
    server is too old to. A file is fetched when it is to be sent, checked
    against its hash, and kept like one sliced there; the other copies of a plate
    take it from the first. Re-slice goes to the server where it can slice the
    print, and stays on the computer otherwise. The web app can re-slice,
    download a sliced file, and set how the server slices. Slicing there is on
    unless switched off.
- **D116. The server can send a print straight to a machine, where that is
  switched on** (2027-01-01). Builds the direct driver of D12. For machines with
  the switch on it supersedes D95's "never writes"; for all others D95 stands.
  D21 stands too: no printer is moved by this, and it has met no real one yet.
  - Off for every machine until a person switches it on (`lanSend`), and off
    again when the machine gets another serial or certificate. It works only with
    a printer in LAN-only mode with Developer Mode on, which costs the printer
    Bambu's cloud, the Handy app and Bambu Connect. `docs/LAN-SENDING.md` is the
    explanation for the owner.
  - What the server may write, to such a machine only: one file per print in the
    top folder of its storage; the size of that file is asked; the file is
    deleted again if the print was not started; and the one command that starts
    it (`project_file`). In code, the connection a print is started over takes a
    `StartCommand` and nothing else.
  - What it still never does, anywhere: use Bambu's cloud or network plugin,
    change a setting, calibrate or update firmware by a command of its own, list
    or read the printer's files, or delete one it did not just put there. **Pause
    and stop are out**: the person who stops a print should be looking at it, and
    the printer's own screen does that. They would be a decision of their own.
    Files of prints that began stay on the printer.
  - Before anything is sent: the print is ready and its file is on the server;
    the machine is connected and idle; it does not say that it refuses commands;
    the file holds one plate, is for the machine's model, which the serial must
    bear out, and for its nozzle; a P1S has its card. Only the P1S and P2S are
    taken, as only for those enough is publicly known. All of it is looked at
    again after the upload, just before the start.
  - Trays are chosen by stricter rules than the pre-print check's (D97), as
    nobody may look again: the same plastic and a color within 10 (CIE76); the
    same filament id goes first; spools that are alike are interchangeable;
    between spools that are not, one that is the very color wins, and otherwise
    the send is refused and a person says which. Two different filaments never
    share a tray. The external spool is used by itself only for a print with one
    filament that no AMS tray fits. A spool the printer does not know is never
    chosen. By hand, another color or an unknown spool can be chosen, but never a
    plastic that is known to be another.
  - A print is never started twice. That it is being started is stored before the
    printer is told, in the same step that checks the print is still ready, and
    the command goes out once, without MQTT's redelivery. If no answer comes
    within 90 s, the file stays, the print stays ready and says to look at the
    machine, and nothing is sent to that machine until 3 minutes after the
    start. The same after a restart in the middle. A print that begins after all
    is recognized by its code.
  - It counts as sent once the machine shows the print as under way, by its code
    or the id it was given. Then it is `SENT` with `sentOverLan`, and D108's
    follower has it from there, often before. An accepting answer alone is not
    enough: printers are reported to accept and then sit idle.
    The status source stays `DESKTOP`, for D115's reason. Every failure leaves it
    `READY` with the reason in its message.
  - Whether a printer would take a print is read from what it reports anyway:
    bit 29 of `fun`, or bits 4 and 16 of `flag3`, or the HMS notice 0500-0500-0001-0007 after
    it has refused one. Older firmware of the P1S may say none of these, and then
    the API says it is not known. Others find out by sending a harmless setting;
    that is a write, so it is not done.
  - **Files** go by FTP inside TLS on port 990. The printers' server wants the TLS
    session of the control connection used again for the file. Java finds a
    session by host and port, and the ports differ, so the socket for the file
    gives the control connection's port as its own. Session tickets are switched
    off with the JDK's documented property, since with them Java did not use the
    session again in our test, and endpoint identification is set, without which
    it will not with a server that lacks the extended master secret. No
    reflection and no JVM flags. No library: Commons Net needs reflection or a
    similar trick for the same (NET-744), and seven commands are little code.
    Tested against vsftpd 3.0.5 with `require_ssl_reuse`, which the printers are
    reported to run, here and in CI. The certificate is held to the machine's
    remembered one, as for status (D96, D101).
  - `bed_leveling` and the like are sent as true or false, with the numbers
    `auto_bed_leveling` and `extrude_cali_flag` beside them: newer firmware goes
    by the numbers. The file's address is `ftp://<name>` on both models.
    `ams_mapping` lists the trays in the order of the file's filaments, as Bambu
    Studio does. OpenBambuAPI describes it as reversed and of five; no program
    looked at does that.
  - The API: `GET` and `PUT /machines/{id}/lan-send`, `POST
    …/prints/{print}/send-lan` (answers at once and goes on; the print's
    `lanSend` says how far), and `POST …/send-lan/check`, which only says what
    would happen. No buttons yet. Schema 11 (`10.sqm`).
  - Facts are from public sources, and no code was taken: OpenBambuAPI
    (github.com/Doridian/OpenBambuAPI, `mqtt.md`, `ftp.md`), Bambuddy
    (github.com/maziggy/bambuddy, AGPL-3.0), ha-bambulab
    (github.com/greghesp/ha-bambulab, MIT; issue 2207 on the P2S), Bambu Studio
    (`SelectMachine.cpp`, `PrintJob.cpp`, AGPL-3.0), Commons Net's NET-744, and
    Bambu Lab's wiki on Developer Mode and third-party integration. The wiki does
    not let programs read it, so it is known from search results only.
  - Where these disagree or are silent, only a printer can tell.
    `docs/LAN-SENDING.md` lists what to find out.
- **D117. Machines show how they are now; setting them up is a press away**
  (2027-01-01). Builds on D96, D98, D107 and D109.
  - The Machines page opens on **Now**: a card for each machine, side by side,
    with one word, icon and color for how it stands, the print it is at with a
    link to its job, what is loaded, the prints that are to go to it and the
    last three that ended on it. **Setup** has what the page was before:
    addresses, serials, the certificate note, and adding, changing and deleting.
    The web app and the desktop app have the same words and order.
  - A card names no address, serial or access code. The server's message about
    a machine it cannot read can hold them, so the card has its own words for
    each kind of problem and the message itself is under Setup.
  - Three kinds of trouble are told apart: **Offline** (not reached, or it says
    nothing), **Needs setup** (it refused the code, or is not the device that was
    added: only a person can mend that) and **Needs attention** (the printer
    itself reports an error, or its last print failed).
  - A print that is not one of Printdesk's is said to be so, with its file's name.
  - The server adds to what it says of a machine: the code of the print it is at
    (`printCode`), so that no app has to find it in a name; when it was last heard,
    beside a problem (`lastHeardAtEpochMillis`, not kept over a restart); nozzle
    and bed temperature; and the printer's error (`print_error`) as it is shown on
    the printer, in words for those that stop prints most. The words are our own,
    after Bambu's public list. `GET /machines/ended-prints` has the last prints
    that ended on each machine.
  - Without the live connection the page asks every 15 seconds, for a machine
    with a problem every minute, and never by itself for one that needs setup:
    asking hurries the server to try again, and a printer can shut out whoever
    keeps sending a wrong code.
  - **A clock time is only given for a print that is under way**, from what its
    machine says is left: "Finishes at 3:40 PM · 1h 12m left". One that has not
    begun has a length from its slice: "Takes about 2h 05m". Nobody knows when it
    will begin, so no time is made up. A whole job says both, apart: "Printing
    now finishes at 3:40 PM · 4h 10m of printing still to start". A time on
    another day has its day, and all are written as the reader's system writes
    them. This replaces "Ends about 15:40".
- **D118. Sending from the server, in the apps** (2027-01-01). Builds on D116
  and D117, and is the same in the web app and the desktop app.
  - **The switch is under Machines, Setup**, on each machine: "Send from the
    server". Switching it on first says what the printer needs (LAN Only and
    Developer Mode), what that costs, and what the server does and never does.
    Switching it off asks nothing. While it is on, the machine's readiness is
    beside it in the server's words, and its card under Now says "Sends from
    server".
  - The server now remembers that it switched sending off itself, because the
    serial number or certificate became another (`offSinceMachineChanged`), and
    the switch says so until someone sets it again. Schema 12 (`11.sqm`).
  - **The button is "Send from server"**, on a print that is ready, for a machine
    where this is on, and whose file the server has. It opens a check and sends
    nothing. Everywhere else things are as they were. On the web this is the
    first way to send a print at all.
  - **The check is the server's own** (`…/send-lan/check`): the machine and its
    state, the plate, how long it takes, and each filament beside the tray it
    would come from. It is asked again when a tray is picked and when the machine
    says something else. Only trays a person picked are sent along: the rest the
    server chooses again at the last moment, by its strict rules.
  - The plan lists every tray for each filament (`options`), with what speaks
    against it, so that the rules stay in one place. Another color or a spool that
    is not known can be picked, with a warning. Another plastic is shown and
    cannot be.
  - **One tick is asked for: that the plate is clear.** The machine starts by
    itself, and nothing in what it reports says what lies on the plate.
  - In the desktop app Bambu Connect stays a choice inside the check, and the
    check of D90 then follows. It is not a second button on each row. A printer
    in Developer Mode may not take prints from Bambu Connect.
  - While it is being sent the row says "Uploading to Heron · 42%" and then
    "Starting · waiting for Heron to begin", and the button cannot be pressed.
    A page without the live connection asks every 2 seconds for that time.
  - What went wrong is on the row in the server's words, with "Try again", which
    opens the check again. It goes away when the print moves to another machine.
  - After that a print says "Sent from the server at 1:00 PM". It has no "Send
    again": the server counts a print as sent only once its machine has begun it.
- **D119. What a restart, a busy database and an unattended slice do** (2027-01-01).
  Small corrections to D105, D108, D110, D112, D115 and D117, found in use.
  - **Every database transaction takes its turn to write as it begins.** SQLite
    turns a transaction away at once, without waiting, if it has read something
    and finds another writing when it comes to write. Only jobs were guarded
    against that (D115). Saving a preset, a recipe, a printer or a project's
    name was not, and failed now and then while the server sliced or followed a
    machine. SQLDelight's driver cannot be told to begin differently, so the
    server has its own, `Database.kt`. Waiting is for 10 seconds at most. A slice
    that meets a busy database even so is tried again, and not called failed.
    The journal stays as it was: SQLite's other kind (WAL) is at its worst with
    connections as short as these.
  - **A restart is quiet.** A print that is under way is picked up again: its
    row, its start and its status stay, nobody is notified, and clients hear of
    it only if it got further meanwhile. The log says "is still at the print it
    was at before the restart". For a file that is not Printdesk's it says "was
    already printing when first heard from", as nothing is stored of those.
  - Which end was last counted at each machine is now stored (`machine_end`,
    schema 13, `12.sqm`), with the machine's own id for that run. It was only
    remembered, so after a restart a print that had been sent again was at once
    done or stopped, by the end of its run before, and notified of. Another
    id for the run still tells of an end that nobody heard.
  - **A file's ending is read once.** Printdesk shows the names a machine reports
    and adds nothing to them, yet a machine was seen to name a file
    `….gcode.3mf.3mf`. That comes from whatever sent the file or from the
    printer. Repeated endings are now dropped where reports are read, so the log
    and the Machines page both have the name the file really had. Finding a
    print's code never depended on it.
  - **A job says what was adjusted, not what it was set to.** With every plate in
    OrcaSlicer a job's page said "Not needed", which is the rule with Orca's
    presets and was wrong for a printer whose preset has it off. What became of
    each adjustment (D112) is now kept with a print's slice, by the server for
    its own and as a desktop reports it. The page goes by that, for each way it
    went where plates differ. For a plate that has yet to be sliced it says what
    the job is set to, with what that depends on. `13.sqm` (schema 14) fills in
    older prints from the slices the server still has; of others it is not known.
    The desktop leaves the field out for a server that refuses it.
  - **A plate the server cannot slice is news** (`SLICE_FAILED`), as nobody is
    looking at it then. It comes once for a plate and printer, however many
    copies waited for that slice, and again only if it fails again. It is on
    until switched off behind the bell. A desktop's own failure raises none, and
    neither does a restart, after which the plate is still waiting. The web app
    shows no notifications of any kind, so not this one. Desktop apps from
    before it pass over a kind they do not know; a test now holds that.
  - **A new job is estimated from the server's slices too.** The dialog knew time
    and weight only of what its own Mac had sliced. `POST /projects/{id}/estimates`
    answers what each plate came to when the server last sliced exactly the
    same, by the key it reuses slices with (D115), so the numbers are those that
    the job will get. The dialog asks about plates it has not sliced itself, and
    says that it was the server and when. With nothing for even one plate it
    says nothing, as before. The job file, which is the slow part, is only made
    for the key when a kept slice agrees in all else, and is not stored.
- **D120. The seam corner is chosen in the web app too** (2027-01-02).
  Replaces the last line of D103's point about the apps: the web app no longer
  only shows what is chosen.
  - It is the desktop app's control, on a plate of the project page, in the
    same words: a card for each object with its outline as it sits on the
    plate, the plate's front at the bottom, a dot at each corner, and "No
    corner" to leave the seam as the file has it. A press is saved at once, as
    the recipe is, through the same request, and shows on other open pages.
  - The 3D view stands a green post at the chosen corner, as the desktop's
    does. The page adds it to the model itself, so the server sends nothing new.
  - The owner has since printed with a chosen corner, and it came out as
    intended. This settles D103's "not printed yet".
- **D121. A machine's camera can be watched through the server** (2027-01-02).
  The owner asked for real video where a printer has it, and for the pictures
  the others send.
  - **Apps never talk to a printer.** The server connects to the camera and
    passes on what it gets. There is one connection for each machine however
    many watch, it exists only while someone does and five seconds longer, and
    it is closed before another is made, as a P1S is known to show its camera to
    one at a time and to go on feeding a connection that was left open.
  - **What the server reads.** The P1 and A1 series send JPEG pictures over TLS
    on port 6000, about one a second, after a sign-in of 80 bytes. The format is
    from OpenBambuAPI's `video.md`; how printers behave is from it, ha-bambulab
    and Bambuddy. No code was taken from them, and nothing of Bambu Lab's own
    network plugin was used. The other models send H.264 over RTSP on port 322,
    within TLS. The server also reads from the status whether that is switched on
    (`ipcam.rtsp_url`), and does not connect while it says no, unless a person
    asks.
  - **The same certificate as for the status.** The camera's port must show what
    the machine was added with (D101), before the access code is sent. Whether
    real printers use one certificate for both is to be seen; if not, the camera
    does not work until that is decided on, rather than being trusted silently.
  - **A wrong code is not repeated.** A printer does not say that a code is
    wrong; it hangs up, which is also what it does when another program has the
    camera. The server tells them apart by the status, which is read with the
    same code: while that works the camera is taken to be busy and is tried
    again every half minute, and otherwise the code is taken to be refused and
    waits for a person. A status that is just connecting again says nothing of
    the code, so it is waited for; and where it could not be told, the camera is
    tried again once the status shows that the code is fine. Where the status itself was refused, the camera is not
    tried at all.
  - **Video is passed on as it is, never decoded or encoded.** The server takes
    the H.264 out of RTP and puts each picture in a piece of fragmented MP4, which
    browsers play through Media Source Extensions, and the iPhone through its own
    kind of that. This costs the server next to nothing. Times go by when pictures
    arrive, as a P2S's clock is reported to stand still and to jump. Who joins
    begins with the last picture that stands on its own.
  - **No other program for it.** The RTSP client and the MP4 writer are about 600
    lines of the server's own. FFmpeg or MediaMTX would do it too, but would be one
    more program in the image to start, watch and update, and would not check the
    printer's certificate as the server does.
  - **WebRTC and HLS were the other ways to browsers.** WebRTC is a little faster,
    but needs UDP ports, a stack of its own and more from a proxy. HLS is seconds
    behind, and its pieces are at addresses that can be cached and passed on.
  - **The desktop app plays the same video** with the Mac's own decoder,
    `VideoToolbox`, called as notifications are (D110). It uses the graphics chip
    and adds nothing to the app, where FFmpeg's libraries would add some 20 MB and
    their licence. A desktop app for another system needs a decoder of its own.
  - **H.264 only.** Another kind of video is said to be not supported, and which.
  - **Delivery is a WebSocket**, `/machines/{id}/camera/live`, with the pictures
    or the video as binary frames and the state between them as JSON. It has the sign-in and
    the origin check of the live connection (D108), an address that is of no use
    without them, and nothing a cache or a browser's history could keep. It is
    apart from the live connection, so that pictures never hold up news. A
    multipart JPEG response was the other way: no better in a browser, and with
    no place for the state.
  - **Stills.** A machine's card shows the newest picture and when it was taken.
    The server takes another only when someone has the card on screen and the
    last is over two minutes old, and after a failure not for five minutes. A
    still is answered with `no-store`.
  - **Nothing is kept.** One picture for each camera is in memory, and goes when
    the camera is switched off. No recording, no timelapse, nothing on disk, and
    no picture, address, serial or code in the log.
  - **A switch for each machine, off at first**, under Setup, with what it asks
    of the printer and the network, how the last try went, and a button to try.
    It goes off by itself when the machine becomes another printer, as sending
    does (D116). `14.sqm` (schema 15).
  - **Limits.** 8 people for a machine, 6 cameras at once, 4 MB for a picture,
    20 seconds without one before a connection is given up, an hour before a
    live view asks whether someone is still there. A slow viewer is given the
    newest picture, or of video at most 8 MB and then the next picture that stands
    on its own. Nothing waits for it. Cameras
    have threads of their own, so a stuck one cannot hold up a status, a slice
    or a file being sent.
  - Only simulated cameras have been watched. `docs/CAMERAS.md` has what to
    switch on and what to find out with the real printers.
- **D122. Sending from the server needs a USB drive in a P2S, and says what went
  wrong** (2027-01-02). Adds to D116 and D118, after the first sends to a real
  printer, a P2S.
  - **What happened.** Without a USB drive the printer took the access code, opened
    the connection for the file, and then refused the file, all within about a
    second. The log of that version did not keep the answer, but what was shown is
    only said for FTP's 550 and 553. With a drive plugged in, the same print was
    uploaded and begun two seconds after it was sent, under the name it was given.
  - **Why.** The file service on port 990 serves what is plugged in and nothing
    else. Others measured the same: an empty top folder on a P2S without a drive,
    553 from an H2D without one, 550 from a P1S without its card. Bambu's own
    software puts a print in the built-in storage over another protocol, on port
    6000. D116 took built-in storage to be enough, which was wrong.
  - **Said beforehand.** The setup text and the documentation name the drive. A P1S
    that reports no card is still sent nothing. A P2S that reports no drive is
    warned of in the check and can be sent to all the same: no source settles
    whether it reports this rightly, others had trouble with it on an H2D, and a
    false "none" would otherwise switch sending off for good. A try costs a second.
  - **Each cause has its own words**, with the printer's code and answer: nowhere to
    write, full, too many connections, no connection for the file (a firewall),
    another TLS session, a broken upload. One sentence stood for several before,
    and a closed port for the file was called a broken upload.
  - **One line in the log for a failed upload**: print, machine, step, the
    printer's answer, and what the machine says of its storage. Addresses, the
    serial number and the access code are taken out of the answer.
  - Not done: the built-in storage, over port 6000. It is publicly described and
    reported to work on a P2S, and would make the drive unnecessary. It is another
    protocol and another place the server would write to, so a decision of its own.
  - Sources, beside D116's: Bambuddy's issues 2762 and 3993, and
    github.com/ClusterM/open-bambu-networking (AGPL-3.0), `research/06.03-ftps.md`,
    `06.04-port-6000.md` and `09.06-commands.md`. No code was taken.
- **D123. A part's filament is set on its object too, and a slice has to use every
  filament it was given** (2027-01-02). Corrects how job files are made (D45, D50).
  - **What happened.** The first real print sent from the server had four cubes in
    four colors and came out in one. The sliced file said so itself: four colors
    listed, one used, no change of filament in the G-code. The printer did as told.
  - **Why.** A job file had every object set to filament 1 and the filament of its
    own on each part. Of an object with a single part, Bambu Studio and OrcaSlicer
    drop the part's filament as they open the file, and go by the object's. So
    every such object was printed in the first filament, whoever sliced it and
    however it was sent. Objects of several parts were right all along. Now an
    object has the filament of its first part.
  - **A slice is refused** when a part that prints is in a filament the sliced file
    does not use. Holes and modifiers do not count. The message names the slots.
  - **A send is refused**, by the server and before the hand-off to Bambu Connect,
    when the file prints with fewer filaments than its plate has. That holds back
    prints that were sliced before this and are still ready. A plate where only a
    hole or a modifier has a filament of its own is held back as well, until that is
    given the filament of its part.
  - **No slice from before this is used again**, by the server or a desktop, nor told
    as an estimate: what slices are known by has changed for both slicers.
  - That each filament has a tray, and that two different ones never share one, was
    checked before (D116). The form of `ams_mapping` and `ams_mapping2` was looked at
    again in Bambu Studio's `SelectMachine.cpp` and is the same: one entry for each
    of the file's filaments in their order, -1 and 255/255 for one that is not used.
    What the printer is told of trays is now in the server's log.
  - The smoke test of the image slices two one-part objects in two colors, with each
    slicer.
- **D124. Filaments are matched to trays on a drawing of the AMS** (2027-01-02).
  Changes how D118's check shows the trays; D116's rules for choosing one stand.
  The owner asked for what Bambu Studio and Bambu Connect have when sending.
  Nothing of their artwork or code was used. The same in the web and desktop app.
  - **A card for each filament**: its color, number, name, plastic and grams, and
    below it the tray it comes from, with what that holds and how much is left.
    The server proposes first, and the card says "Matched automatically" until a
    person picks. "Reset to automatic" drops all that were picked.
  - **The AMS is drawn once**, every unit with its slots in a row and the external
    spool, with the number of each filament on the tray it comes from. Pressing a
    card turns the drawing into the picker for that filament. If a filament has no
    tray but could have one, that is open from the start. On a phone the picker is
    a list with the same swatches.
  - **What cannot be used is dimmed and says why in text**, not only on hover:
    another plastic, empty, taken, or the external spool for several filaments.
    Another color can be picked, and both colors are then shown side by side.
  - **A tray another filament has is offered as a swap** when each can use the
    other's. Otherwise it is dimmed. Without this, two filaments in two trays
    could never be exchanged, as no tray is free to begin with.
  - **Too few trays**: the server works out for which filaments no tray is left
    however the others are moved (`needsLoading`), and the check says what to
    load.
  - **The rules stay on the server.** The plan now also has what is loaded
    (`loaded`), and for each filament its color's name, grams and own problem, and
    for each option the `reason` it cannot be used and `swapWith`. A tray's color
    has a name when the job, or exactly one entry of the color list, has that very
    color.
  - Where a tray picked by hand is also what another filament would get by
    itself, only the other is refused now. Before, both were, and the pick seemed
    lost. The print is held back either way.
  - **Something put in or taken out while the check is open** asks the server
    again. A pick stays as long as it can be used; otherwise it is dropped, said
    so, and matched automatically.
  - The tick for the clear plate moved beside the buttons, so that it is always
    in sight.
  - The check before Bambu Connect (D90, D97) has the same drawing, to look at
    only: Bambu Connect asks for the trays itself, and is told nothing.
- **D125. A job can print only some parts of a plate** (2027-01-02). The owner
  wanted to print the one insert of a plate that holds two, without a plate of
  its own for each.
  - **What can be left out is an object**: what the slicer moves as one, with all
    its parts, modifiers and paint. The apps call it a part, as people do. An
    option between plates still decides which plates there are; this decides what
    of a plate is printed, and is not an option: it has no name, default or color.
  - **Chosen per job, not saved on the project.** It is about what is needed this
    time. In the New job dialog a plate opens to its objects, each with its
    outline and a tick, all ticked. Unticking the last leaves the plate out. It
    holds for every copy and cannot be changed later; Duplicate makes another job.
  - **By name and number**, as seam corners are (D103), since an object's id is
    only good for one version. A job keeps its version, so it is not affected by
    a newer one. Duplicating it onto a newer one carries over what is found by
    name. What is gone, and what is new and so left out, is said in the dialog,
    and with nothing found the whole plate is ticked.
  - **How a slicer is told.** The object's place on that plate is switched off
    (`printable="0"`, as a person does in the slicer), and it is taken off the
    plate's list. Everything else stays where it was. Tried with Bambu Studio
    02.09.02.65 and OrcaSlicer 2.5.5: switched off alone, OrcaSlicer still lists
    the object as printed, so nobody could tell whether it was; and taking the
    object out of the file moves layer height ranges, which are kept by an
    object's number, to another object or none.
  - **Filaments that only what is left out prints with are gone**: from the job's
    colors, the file, the purge volumes and what must be loaded to send it.
  - **The set is part of what is sliced**: of what a slice is known by, of an
    estimate, and of which slices' weights are compared (D113), or a part alone
    would be refused as far too light. A slice must have exactly the objects
    chosen. That every filament is used (D123) is asked of those objects alone.
    A whole plate is known by what it always was.
  - **Said wherever a print is named**: "Inserts · Lid insert only", or "2 of 5
    parts". The check before sending and the job's page name what is printed and
    what is left out. The sliced file says it before the print code, shortened
    to how many when a name is long. Of the web app's pages only the job's has
    both lists; jobs are still made in the desktop app.
  - **Older apps.** A request that names no parts is for the whole plate. A server
    from before this refuses one that does, which the desktop app puts in words,
    rather than print everything. An older desktop app shows such a job by its
    plate's name alone, and duplicates it as a whole plate.
  - **Limits.** Two instances of one object on a plate are one tick. An object
    switched off in the imported file is listed, and choosing only it fails when
    sliced. Parts are not chosen for a job that is already made. `15.sqm`
    (schema 16).
