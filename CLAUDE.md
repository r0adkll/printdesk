# Printdesk

Self-hosted print project manager: a Kotlin server that stores print projects,
settings and files; a React web app to manage them; a Compose Multiplatform
desktop app that slices and dispatches to Bambu Lab printers.

**Status: design phase, no application code.** Read in this order:
`docs/GLOSSARY.md`, `docs/DESIGN.md`, `docs/ARCHITECTURE.md`, `docs/ROADMAP.md`.

## Rules

- Use the glossary's terms in code, docs and UI. "Project", not "product".
- `docs/DESIGN.md` is append-only and numbered. To change a decision, add a new
  one citing the old number; update `ARCHITECTURE.md` in the same change.
- The model knows nothing about cases, lids or inserts, and nothing about
  Shopkeep. Version 1 must run with no live printer status.
- `shared` is Kotlin Multiplatform: no JVM-only APIs in `commonMain`.
- Slicer, dispatch, printer status and macOS services sit behind the
  interfaces named in `ARCHITECTURE.md`. Do not call Bambu Studio or Bambu
  Connect from anywhere else.
- Do not load or drive Bambu's proprietary network plugin (D12).
- Never write to the user's existing print library or Bambu Studio folders;
  read only.
- The desktop UI is not Material (D42).

## Reference projects (the owner's own; copy conventions from these)

- Server, web, Dockerfile, CI, image shape: `~/SoftwareProjects/main/armarium`.
- Client structure, convention plugins, Metro and Circuit usage:
  `~/SoftwareProjects/primary/Campfire` (structure only, not its UI or its
  offline-first data layer).
- Deployment: `~/.config/nix`, `systems/x86_64-linux/fire-nation/services/books.nix`
  and the `firenation-service` skill there.

## Spikes

`spikes/` holds the Python that proved the approach on real files. It is
reference for the Kotlin port, not code to extend.
