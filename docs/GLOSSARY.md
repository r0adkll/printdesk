# Glossary

Use these terms in code, docs and UI. Adopted in grilling round 1 (2026-12-29).

- **Project**: one thing that gets printed, sold or not. Has **versions**. Not
  "product": a one-off print is a project too.
- **Job**: one request to print a project with chosen options, in a quantity.
  Has a name and a **job code**, and is made of **prints** (D105). Until D105
  this word meant a plate.
- **Plate**: one plate of a project's version, which prints as a unit on one
  printer. Code, tables and the API still call it `job` (`/projects/{id}/jobs`)
  until they are renamed; there, the new job is `PrintJob`, at `/jobs`.
- **Print**: one copy of one plate on one machine. A job for 3 of two plates
  has six. `JobPrint` in code.
- **Job code**: a job's short unique code, such as `PD-7KX2MQ`. Each print's
  code is the job's and a number (`PD-7KX2MQ-3`), and goes at the end of the
  sliced file's name, so that what a machine says it is printing can be
  matched to the print.
- **Watch**: the server's standing connections to the machines, one each. It
  hears what they report and follows prints by their code (D108).
- **Live connection**: the WebSocket over which the server tells clients what
  changed, as it happens (`docs/LIVE.md`).
- **Sending over the local network** (`send-lan`, `lanSend`): the server puts a
  print's file on its machine and starts it, without Bambu Connect (D116). Off
  for each machine until switched on. In the apps: "Send from server" (D118).
- **Sends from server**: on a machine's card, that this is switched on for it.
- **Developer Mode**: a printer's own setting, within its LAN-only mode, that has
  it take prints from software other than Bambu Lab's. It costs the printer the
  cloud and the Handy app (`docs/LAN-SENDING.md`).
- **Part**: a named piece of geometry within a plate that can take its own color.
  In the apps, *choosing the parts of a plate* is about its **objects**: what is
  moved and printed as one, whatever it is made of (D125). **Partial print**: a
  print of a plate without all of its objects.
- **Slot**: a color role in a project (Body, Logo, Insert). Parts are assigned to slots.
- **Option**: a choice made per job. A *shape option* selects plates or objects; a
  *color option* fills a slot from an allowed list of colors.
- **Colorway**: a saved, named set of option choices.
- **Material**: a filament that is stocked. Carries one preset per printer.
- **Color**: a material plus a shade.
- **Recipe**: process settings for a kind of plate, per printer.
- **Adjustment**: something Printdesk sets on top of the presets when it slices,
  such as routing layer starts around walls. Each has a default, does something
  only for the plates it is for, and can be set per job (D112).
- **Seam corner**: the upright corner of an object where its seam is hidden,
  chosen per object of a plate. By the object's own axes, so turning it on the
  plate does not change it.
- **Printer**: what a plate is sliced for: a model and its machine preset.
- **Machine**: one physical printer on the network, whose status can be read.
  It is one of a printer; several machines can share one. Not to be confused
  with a *machine preset*, the slicer's name for a printer's settings.
- **Camera**: what a machine's own camera shows, passed on by the server while
  someone watches, where that is switched on. **Slow feed**: one picture after
  another, about one a second. **Still**: the newest picture, as shown on a
  machine's card (D121).
- **Up next**: the prints of a machine that are ready to send, or sent and not
  started yet. Printdesk keeps no queue; it only shows them (D117).
- **Offline, needs setup, needs attention**: a machine that cannot be reached; one
  that refuses what it was added with; one whose printer reports an error or
  whose last print failed (D117).
- **Run**: superseded by **job** (D105). Older decisions still say it.
- **Plate template**: the stored form of a plate: a 3mf holding geometry,
  arrangement and per-object overrides, with all printer, process and filament
  settings removed.
- **Sliced on the server**, **sliced here**: who slices a print, the server or
  the computer with the desktop app. A print is always one of the two's (D115).
- **Slicer engine**: the thing that turns a plate template plus presets into a
  sliced file. Each is one slicer's command line behind the same interface, and
  a job package says which it is for (D113). There are two: Bambu Studio and
  OrcaSlicer. A recipe says which is used, and a job can say another for a plate
  (D114).
- **Flavor**: which slicer a preset is from, `bambu` or `orca`. Presets of one
  flavor are never given to the other slicer. Two presets may share a name when
  their flavors differ.

The model knows nothing about cases: "lid" and "insert" are only names a user
gives to plates and parts.
