# Printdesk

Self-hosted print project manager: a Kotlin server that stores print projects,
settings and files; a React web app to manage them; a Compose Multiplatform
desktop app that slices and dispatches to Bambu Lab printers.

**Status: milestone 1 in progress.** The shared modules and a server with
imports, projects, sign-in and API tokens exist with tests. There is a
Dockerfile and CI (`docs/DEPLOY.md`); it has not been deployed. The web app
(`web/`) has sign-in, the import flow, projects with their options,
colorways and recipes, and the setup pages (colors, materials, recipes,
printers, presets). There is no desktop app yet. Read in this order:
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

## Commands

Needs JDK 21 (`export JAVA_HOME=$(/usr/libexec/java_home -v 21)`).

- `./gradlew jvmTest :server:test`: all tests. Warnings are errors.
- `./gradlew :server:installDist`, then
  `PRINTDESK_DATA_DIR=<dir> PRINTDESK_PORT=18080 server/build/install/printdesk/bin/printdesk`:
  run the server locally. Every API call needs a token: make one with
  `PRINTDESK_DATA_DIR=<dir> server/build/install/printdesk/bin/printdesk create-token dev`,
  then upload with
  `curl -H "Authorization: Bearer <token>" -X POST --data-binary @file.3mf "localhost:18080/api/v1/imports?name=file.3mf"`.
- After adding or changing a route or an API type, add it to
  `OpenApi.operations` and regenerate the stored document:
  `./gradlew :server:installDist && server/build/install/printdesk/bin/printdesk openapi > docs/openapi.json`.
  Tests fail until both are done.
- Web app: `cd web && npm install && npm run dev` (proxies the API to
  `PRINTDESK_API`, default `http://localhost:8080`). `npm run build` type
  checks against `docs/openapi.json` and writes `web/dist`, which the server
  bundles on its next build.
- Web tests: `cd web && npm run build && (cd .. && ./gradlew :server:installDist) && npm run e2e`.
  They start their own server. Fixtures are made up in `web/e2e/support.ts`;
  never put a real print file in the repo.
- Preset sync: `./gradlew :cli:installDist`, then
  `cli/build/install/printdesk-cli/bin/printdesk-cli presets list`. It only
  reads the slicer's folders. Tests: `./gradlew :cli:test`.
- Dispatch from the terminal: `printdesk-cli print --server URL --project NAME`
  slices with Bambu Studio and reports; `--send` opens the result in Bambu
  Connect, so only pass it when the user asks. Core tests:
  `./gradlew :desktop:core:test`.
- Desktop app: `./gradlew :desktop:app:run` opens the window;
  `./gradlew :desktop:app:test` drives it off-screen and writes a picture of
  each screen to `desktop/app/build/screens`. Look at those after changing a
  screen. `./gradlew :desktop:app:createDistributable` builds `Printdesk.app`
  under `desktop/app/build/compose/binaries`.
- Printer status: `printdesk printer-probe` (`docs/DEPLOY.md`) connects to a
  real printer, so only the owner runs it. Tests use `FakePrinter`.
- `./gradlew :shared:threemf:compileKotlinIosSimulatorArm64`: proves a shared
  module has no JVM-only code in `commonMain`.
- `PRINTDESK_SAMPLE_3MF=/path/to/project.3mf ./gradlew :shared:threemf:jvmTest --tests '*RealFileTest*' --rerun -i`:
  opt-in check against a real slicer file. Real print files are never committed.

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
