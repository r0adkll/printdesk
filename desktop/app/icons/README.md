# Desktop app icon

`printdesk.icns` is what the Mac app uses. It is made from `printdesk.svg`, so change the svg first.

1. `mkdir Printdesk.iconset`
2. For each size N of 16, 32, 128, 256 and 512, render the svg twice:
   `rsvg-convert -w N -h N printdesk.svg -o Printdesk.iconset/icon_NxN.png`, and again at twice N pixels as `icon_NxN@2x.png`.
3. `iconutil -c icns -o printdesk.icns Printdesk.iconset`, then delete the `Printdesk.iconset` folder.

The sidebar draws the same fan of swatches from numbers copied into `Logo` in
`src/main/kotlin/app/printdesk/desktop/app/ui/Icons.kt`. Change them with the svg.
