# Spikes (2026-12-29)

Throwaway Python that proved the approach against real files. Reference for
the Kotlin `shared` module, not code to keep. All scripts only read their
input files.

- `inspect3mf.py`: plates, objects, parts, filament slots, presets, overrides.
- `flatten.py`: resolve a Bambu Studio preset's `inherits` and `include` chain
  (user folder, then system profiles) into the full JSON the command line needs.
- `apply_colorway.py`: write a job copy with filament colors and part-to-slot
  mapping changed.
- `render_preview.py`: flat preview of one object, parts colored by slot (SVG).

Slice command that worked (Bambu Studio 2.9.2):

    BambuStudio --slice <plate> --arrange 1 --outputdir <dir> \
      --load-settings "<machine.json>;<process.json>" \
      --load-filaments ";;;;<filament-for-slot-5.json>;" \
      --export-3mf out.gcode.3mf job.3mf

Hand-off: `open "bambu-connect://import-file?path=<urlencoded>&name=<name>&version=1.0.0"`
