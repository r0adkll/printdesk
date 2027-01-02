# Sending prints straight to a printer

The server can put a sliced file on a printer over the local network and start
it, without Bambu Connect (D116). It is off for every machine until you switch it
on for that machine. It only works with a printer in **Developer Mode** that has
**somewhere to put the file: a USB drive plugged into a P2S, or the SD card in a
P1S**. The P2S's built-in storage cannot be reached this way, even though Bambu
Connect and Bambu Studio print without a drive (D122).

**It has worked on one P2S** (2027-01-02). No P1S has been tried yet.

## What Developer Mode costs

Bambu Lab's firmware only takes prints from its own software. Developer Mode
switches that check off. It is a setting within LAN-only mode, so the printer
also leaves Bambu's cloud.

| You lose | You keep |
| --- | --- |
| The Handy app, and watching or controlling the printer from away | The printer's own screen |
| Sending through Bambu Connect | Printing from its SD card or USB stick |
| Cloud printing, print history and notifications from Bambu | Bambu Studio on the same network |
| Firmware updates over the internet: update by card, or leave the mode for it | Everything Printdesk does today: status, loaded filaments, following prints |

And one more thing to weigh: with Developer Mode on, **anyone on that network who
has the printer's access code can control it**. Keep the printer where only the
server and your own computers reach it. Bambu Lab gives no support for problems
in this mode.

It can be switched off again at the printer. Expect to have to add the printer to
your Bambu account again after that. If its access code is another once the mode
changed, enter it again in Printdesk.

This is how Bambu Lab's and others' public pages describe it, as of January 2027.
Read what the printer says before you confirm.

## What Printdesk does to the printer

Uploads the file, asks its size, starts the print, and deletes the file again if
the print did not start. Nothing else: no pausing, stopping, settings or firmware.
Files of prints that began stay on the card; clear them out now and then.

## Trying it on one printer

The steps are the same in the web app and the desktop app.

1. Choose the printer you can best do without, and let it finish. Leave the
   others as they are. Plug a USB drive into a P2S, or check that the SD card is
   in a P1S: formatted as FAT32 or exFAT, with room on it.
2. On the printer: Settings, then WLAN (P1S) or LAN Mode (P2S). Switch on LAN Only
   Mode, and then Developer Mode. The names can differ with the firmware.
3. In Printdesk, open Machines and then **Setup**, and check that the machine is
   still read. If not, press Edit and enter the access code the printer shows now.
4. Let the server reach the printer on TCP port 990 as well as 8883, and on
   the high ports the printer opens for each file (1024 to 65535, as it is not
   documented which).
5. Tick **Send from the server** on that machine, read what it says, and press
   **Switch on**. Below the switch it then says whether the printer reports that
   it takes prints: "Accepts prints", "Refuses prints" or "Can't tell whether it
   accepts prints". With the last, sending a print will tell.
6. Make a job of something small in one color, for that machine, sliced on the
   server. On the job's page press **Send from server**. This opens a check, and
   sends nothing yet.
7. Each filament of the print has a card with the tray it comes from, and below
   them the printer's AMS is drawn as it is loaded. **Compare the drawing with what
   is really in the printer.** To take another tray, press the filament's card and
   then the tray. Trays that cannot be used are dimmed and say why: another
   plastic, empty, or taken by another filament of the print. Another color can be
   chosen and is marked. Where Printdesk will not guess, it says why and asks for
   a tray; where there is none, it says what to load. **Reset to automatic** undoes
   your choices.
8. **Stand at the printer.** Tick that the plate is clear, and press **Send to**
   with the machine's name. The print's row says how far it is. Be ready to stop
   the print at the printer's screen: Printdesk cannot.
9. To undo it all: untick Send from the server, and switch Developer Mode off at
   the printer.

Whatever goes wrong, the print stays ready and says why, with the printer's own
answer where it gave one, and the button becomes **Try again**. For an upload that
failed, the server's log has a line with the step it failed at: "uploading print …
failed at STOR: 553 …". If it says that the machine did not answer, look at the machine
before trying again.

If the machine's serial number or certificate becomes another, the server
switches this off by itself, and Setup says so.

## The same without the apps

With an API token in `TOKEN` and the ids from `GET /api/v1/machines` and
`GET /api/v1/jobs`. Switch it on:

```
curl -X PUT https://printdesk.example.com/api/v1/machines/$MACHINE/lan-send \
  -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"enabled": true}'
```

Ask what would happen, which sends nothing:

```
curl -X POST https://printdesk.example.com/api/v1/jobs/$JOB/prints/$PRINT/send-lan/check \
  -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' -d '{}'
```

Another tray can be chosen with
`{"trays": [{"filament": 1, "unit": 0, "position": 2}]}`, which is A3. The same
body to `…/send-lan` sends it and starts the print.

## What to find out

Things no public source settles. Note the model and firmware with each.

Answered by the first P2S, on 2027-01-02:

- The upload works. Port 990 takes the access code and shows the certificate that
  port 8883 does, and the TLS session is used again as the printer wants.
- Without a USB drive it refuses the file within about a second. With one, the
  same print was taken and begun.
- The print starts, two seconds after pressing Send for a small file. It reports
  the name it was given, with the print code, and Printdesk follows it.

Still open:

1. The same for a P1S: does port 990 show the same certificate as port 8883, and
   does it take the file? (A refusal names the certificate or the TLS session.)
2. Does Setup say "Accepts prints" with Developer Mode on and "Refuses prints" with
   it off? For the P1S it may say that it can't tell in both.
3. Does the print start on a P1S, and does Printdesk then show it as printing?
4. Is the filament taken from the tray that the check named? Then the same with two
   colors, where a mistake in the order would show, and from the external spool.
   The first print on the P2S was to have four colors and was sliced in one by a
   fault since mended (D123), so several colors are still to be tried.
5. Does the bed get leveled when asked, and not when "Level the bed first" is off?
6. Does a second print after the first start, and the same print sent again?
7. What happens with the SD card out (P1S)? And does a P2S report whether a USB
   drive is in it? The check before sending warns when it says that there is
   none; if it does so with a drive in, or not without, that is worth knowing.
8. What does the printer do when a print is sent with Developer Mode off: refuse,
   or nothing? Printdesk should say so either way, and the notice on the printer
   should go away once the mode is on.
9. How long is it from the start to "preparing"? Printdesk waits 90 seconds.
10. Is the plate type on the printer checked against the file? Printdesk cannot see
    which plate is in, and sends "auto".
