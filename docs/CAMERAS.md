# Watching a printer's camera

Printdesk can show what a printer's own camera sees, on the Machines page, from
a job that is being printed, and in the desktop app (D121). It is off for every
machine until you switch it on for that machine.

**It has only been tried against simulated cameras.** The last part of this page
lists what to find out with the real printers.

## What each model gives

| Model | What Printdesk shows | Port on the printer |
| --- | --- | --- |
| P1P, P1S, A1, A1 mini | One picture after another, about one a second | TCP 6000 |
| P2S, X1, X2, H2 series | Real video, less than two seconds behind in the tests, which run on one computer | TCP 322 |

The slow feed of the first row is all those printers offer; no setting makes it
faster. A model Printdesk does not know is tried as a video one, and then as the
other.

## Switching it on

1. **On the printer.**
   - P1 and A1 series: no setting for the camera on the local network is
     publicly known. Printers differ by firmware in whether they answer on port
     6000 at all while they are connected to Bambu's cloud; see the trial below.
   - P2S and the other video models: **LAN Mode Liveview**, which some firmware
     calls LAN Only Liveview, under Settings. By what owners report it works on its
     own, without LAN Only Mode or Developer Mode. While it is off the printer
     says so in its status, and Printdesk shows that.
2. **In the firewall.** Let the server reach the printer on the port above, as it
   already does on 8883. The apps never connect to a printer, so nothing else
   needs to be opened.
3. **In Printdesk.** Under Machines, Setup, tick **Camera** for the machine, and
   press **Try it now**. It says below the switch how that went.

Everyone who can sign in to Printdesk can then watch. There is no finer
permission.

## What the server does and never does

- It connects to a camera only while someone has its live view open, and for a
  few seconds after. However many watch, the printer has one connection.
- The picture on a machine's card is a still. It is taken when someone has that
  card on screen and the last one is more than two minutes old, and that
  connects to the camera for a few seconds.
- It stores nothing. The newest picture of each camera is kept in memory until
  the camera is switched off or the server stops. There is no recording and no
  timelapse.
- It reads only. Nothing on the printer is changed: not the light, not the
  camera's own settings.
- It sends the access code only to a device that shows the certificate the
  machine was added with. For video the code itself is not sent at all when the
  printer takes a digest of it, which printers are reported to do. A code the printer seems to refuse is not sent again
  until you ask for it, as some printers shut out whoever keeps trying.
- Its log names the machine and what went wrong, never a picture, an address, a
  serial or a code.

A live view pauses after an hour and asks whether to go on. At most 8 people can
watch one machine, and at most 6 cameras are connected at once.

## When it shows nothing

| It says | What it can be |
| --- | --- |
| Camera can't be reached | The printer is off, the firewall is in the way, or this firmware does not offer its camera now. |
| The printer turned the camera's connection away | Most often another program is watching, such as Bambu Studio or Home Assistant. Many printers show their camera to one at a time. It is tried again every half minute. |
| Access code refused | Enter the code again under Setup. Without the machine's status to go by, a busy camera can look the same. |
| Not the printer that was added | Another device answers at that address, or the printer has a new certificate. |
| Camera off on the printer | LAN Mode Liveview is off. Try it now connects all the same, should the printer be wrong about that. |
| Not supported for this model | The camera sends another kind of video than H.264, or something else Printdesk does not know. The sentence below says which. |
| Interrupted | It was connected and broke off or went quiet. It is tried again by itself. |

An X1 is reported to end each connection after about a minute, and a P2S now and
then. Printdesk connects again at once, and the picture stands still for a moment.

The desktop app plays video with the Mac's own decoder. On another system it
says that it cannot, and shows pictures as they are where the printer sends those.

In a browser that is signed in with an API token there is no live view, only
stills: a browser cannot send a token with a WebSocket.

## For other clients

`GET /api/v1/machines/{id}/camera/live` is a WebSocket, signed in to like the
live connection (`LIVE.md`): by the session cookie from the server's own pages,
or by an API token in the `Authorization` header. The client only listens.

- **Text frames** are JSON objects with a `type`. `state` carries the camera as
  `GET /api/v1/machines/{id}/camera` answers it. The first frame is one, and
  another comes whenever the state changes. Pass over a type you do not know.
- **Binary frames** are pieces of what the camera sends. Without a `video` message
  before it, each is a whole JPEG picture. A client that is slow misses pictures
  and gets the newest.
- **Video** is announced by a text frame `{"type":"video","codec":"avc1.4D4016",
  "width":640,"height":360}`. The next binary frame is the start of a fragmented
  MP4 (`ftyp` and `moov`), and each after it is one picture (`moof` and `mdat`),
  beginning with one that stands on its own. That is what Media Source Extensions
  take. The announcement comes again after a break, and when a client was so slow
  that pictures were left out. Times run on over a break, and leave a hole.
- After the states `OFF`, `TOO_MANY` and `PAUSED` the server closes the
  connection, and there is no use in connecting again until a person asks. After
  any other end, connect again with growing pauses.

`GET /api/v1/machines/{id}/camera/still` answers the newest picture, as `image/jpeg` or as
`video/mp4` with one picture in it, as the server never decodes video. When it
was taken is in the header `Printdesk-Taken-At`. It is 409 with the reason where
there is none.

## The trial with real printers

What a simulation cannot tell. One machine at a time.

### A P1S

1. Does a P1S answer on port 6000 as it is now, connected to the cloud? Switch
   the camera on and press Try it now. If it cannot be reached: the same with LAN
   Only Mode, and then with Developer Mode. Write down the firmware version and
   which of the three it took.
2. Does port 6000 show the same certificate as port 8883? If not, it says "Not
   the printer that was added".
3. How often do pictures come, and how large are they?
4. With Bambu Studio's own camera view open: does Printdesk's get turned away, or
   does it push Studio's out? And the other way round.
5. What does it say with a wrong access code? Change the code on the printer and
   not in Printdesk, and press Try it now **once**.
6. Does a print go on undisturbed with the live view open for an hour? Look at
   the machine's status line too: it must stay live.
7. After closing the live view and opening it again within a minute: does the
   picture come back at once, or does the printer hold on to the old connection?

### The P2S

1. With LAN Mode Liveview off: does it say "Camera off on the printer" without
   Try it now having been pressed?
2. Switch LAN Mode Liveview on, leaving the printer connected to the cloud. Press
   Try it now. If it cannot be reached, try again with LAN Only Mode.
3. Does port 322 show the same certificate as port 8883? If not, it says "Not the
   printer that was added".
4. Is the sign-in taken, and does video show in the web app, on an iPhone, and in the
   desktop app? If it says "Not supported", note the sentence below: it names the
   kind of video.
5. How long until the first picture? The first one that stands on its own has to
   be waited for, and how often those come is not known.
6. Move a hand in front of the camera: how far behind is it? Is the motion even, or
   do pictures jump back and forth? Jumping back would mean that they are not sent
   in the order they are shown in, which Printdesk does not expect.
7. Leave it open for ten minutes. How often does it break off, and how long is each
   gap?
8. With Bambu Studio's camera view open, and with Handy's: who gets turned away?
9. Does a wrong access code say "Access code refused"? Try it **once**.
10. Does a print go on undisturbed with the live view open for an hour?

## Where this comes from

No code was taken from any of these.

- OpenBambuAPI, `video.md`: the ports, the sign-in of 80 bytes, the address and
  user of the video, and `rtsp_url` in the status.
- ha-bambulab, and its issues 1627, 2126 and 2178: which model has which camera,
  what LAN Mode Liveview does without LAN Only Mode, and a P2S whose clock jumps.
- Bambuddy: the sign-in with a digest, clocks that stand still, sessions that end
  after a minute, and one connection at a time.
- RFC 2326 (RTSP), 2617 (digest), 4566 (SDP) and 6184 (H.264 in RTP), ISO/IEC
  14496-12 and -15 (MP4).
