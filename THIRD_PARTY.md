# Other people's programs in the server image

The container image `ghcr.io/r0adkll/printdesk` has two slicers in it. Printdesk
starts them as programs of their own. They are their makers' official builds,
unpacked and not changed, and each is under the GNU Affero General Public
License, version 3: the same text as Printdesk's own `LICENSE`, which is in the
image at `/usr/share/doc/printdesk/LICENSE`, beside this file.

| Program | Release | In the image | Its source for exactly this release |
|---|---|---|---|
| Bambu Studio, by Bambu Lab | v02.09.02.65, x86_64 only | `/opt/slicers/bambu-studio` | https://github.com/bambulab/BambuStudio/tree/v02.09.02.65, or as an archive: https://github.com/bambulab/BambuStudio/archive/refs/tags/v02.09.02.65.tar.gz |
| OrcaSlicer, by the OrcaSlicer project | v2.5.5, x86_64 and aarch64 | `/opt/slicers/orca-slicer` | https://github.com/OrcaSlicer/OrcaSlicer/tree/v2.5.5, or as an archive: https://github.com/OrcaSlicer/OrcaSlicer/archive/refs/tags/v2.5.5.tar.gz |

Both carry parts by others under licences of their own. Those notices are in the
slicers' folders and in their source.

What Printdesk adds to start them is in this repository under `docker/slicers/`:
`run.sh`, which gives a slicer a display, and `osmesa-glew.c`, a small library
loaded into Bambu Studio so that it can draw without a graphics card. Both are
under Printdesk's own licence.

The image is built on Eclipse Temurin's image of Ubuntu, with packages from
Ubuntu. Their licences are in the image under `/usr/share/doc` and in
`/opt/java/openjdk/legal`.

If a source above can no longer be had, open an issue at
https://github.com/r0adkll/printdesk/issues.

Whoever raises a slicer's release in the `Dockerfile` raises it here too; CI
checks that they agree.
