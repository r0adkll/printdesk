# Sending prints straight to a printer

The server can put a sliced file on a printer over the local network and start
it, without Bambu Connect (D116). It is off for every machine until you switch it
on for that machine, and it only works with a printer in **Developer Mode**.

**It has only been tried against a simulated printer.** The first real print is
the trial described below.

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

There are no buttons for this yet. The commands need an API token in `TOKEN` and
the ids from `GET /api/v1/machines` and `GET /api/v1/jobs`.

1. Choose the printer you can best do without, and let it finish. Leave the
   others as they are.
2. On the printer: Settings, then WLAN (P1S) or LAN Mode (P2S). Switch on LAN Only
   Mode, and then Developer Mode. The names can differ with the firmware.
3. In Printdesk, check that the machine is still read. If not, save it again with
   the access code the printer shows now.
4. Let the server reach the printer on TCP port 990 as well as 8883, and on
   the high ports the printer opens for each file (1024 to 65535, as it is not
   documented which).
5. Switch it on, and read what comes back. `readiness` says whether the printer
   reports that it takes prints.

   ```
   curl -X PUT https://printdesk.example.com/api/v1/machines/$MACHINE/lan-send \
     -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
     -d '{"enabled": true}'
   ```
6. Make a job of something small in one color, for that machine, sliced on the
   server. Ask what would happen. Nothing is sent by this:

   ```
   curl -X POST https://printdesk.example.com/api/v1/jobs/$JOB/prints/$PRINT/send-lan/check \
     -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' -d '{}'
   ```

   Compare the tray it names with what is really in the printer. Another can be
   chosen with `{"trays": [{"filament": 1, "unit": 0, "position": 2}]}`, which is A3.
7. **Stand at the printer with the plate clear**, and send the same to
   `…/send-lan`. Be ready to stop it at the screen.
8. To undo it all: `{"enabled": false}`, and Developer Mode off at the printer.

Whatever goes wrong, the print stays ready and says why. If it says that the
machine did not answer, look at the machine before trying again.

## What to find out

Things no public source settles. Note the model and firmware with each.

1. Does the upload work at all: does port 990 show the same certificate as port
   8883, and does it take the file? (A refusal names the certificate or the TLS
   session.)
2. Does `readiness` say `ACCEPTS` with Developer Mode on and `REFUSES` with it off?
   The P1S may say `UNKNOWN` in both.
3. Does the print start, and is its name on the printer's screen the one with the
   print code? Does Printdesk then show it as printing?
4. Is the filament taken from the tray that `check` named? Then the same with two
   colors, where a mistake in the order would show, and from the external spool.
5. Does the bed get leveled when asked, and not with `{"levelBed": false}`?
6. Does a second print after the first start, and the same print sent again?
7. What happens with the SD card out (P1S), or nothing plugged in (P2S)?
8. What does the printer do when a print is sent with Developer Mode off: refuse,
   or nothing? Printdesk should say so either way, and the notice on the printer
   should go away once the mode is on.
9. How long is it from the start to "preparing"? Printdesk waits 90 seconds.
10. Is the plate type on the printer checked against the file? Printdesk cannot see
    which plate is in, and sends "auto".
