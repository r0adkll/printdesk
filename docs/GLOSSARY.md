# Glossary

Use these terms in code, docs and UI. Adopted in grilling round 1 (2026-12-29).

- **Project**: one thing that gets printed, sold or not. Has **versions**. Not
  "product": a one-off print is a project too.
- **Job**: one plate that prints as a unit on one printer.
- **Part**: a named piece of geometry within a job that can take its own color.
- **Slot**: a color role in a project (Body, Logo, Insert). Parts are assigned to slots.
- **Option**: a choice made per run. A *shape option* selects jobs or objects; a
  *color option* fills a slot from an allowed list of colors.
- **Colorway**: a saved, named set of option choices.
- **Material**: a filament that is stocked. Carries one preset per printer.
- **Color**: a material plus a shade.
- **Recipe**: process settings for a kind of job, per printer.
- **Seam corner**: the upright corner of an object where its seam is hidden,
  chosen per object of a job. By the object's own axes, so turning it on the
  plate does not change it.
- **Printer**: what a job is sliced for: a model and its machine preset.
- **Machine**: one physical printer on the network, whose status can be read.
  It is one of a printer; several machines can share one. Not to be confused
  with a *machine preset*, the slicer's name for a printer's settings.
- **Run**: one request to make a project with chosen options and a quantity.
  Resolves into jobs.
- **Plate template**: the stored form of a job: a 3mf holding geometry,
  arrangement and per-object overrides, with all printer, process and filament
  settings removed.
- **Slicer engine**: the thing that turns a plate template plus presets into a
  sliced file. Bambu Studio's command line is the first one.

The model knows nothing about cases: "lid" and "insert" are only names a user
gives to jobs and parts.
