#!/bin/bash
# Starts the slicer whose folder this lies in, as `run`, with a display that nobody sees: without one
# it slices, but leaves the plate's pictures out of the file. Each run has a display of its own.
# TMPDIR is a folder of this run's own, which whoever started it deletes.
here=$(dirname "$(readlink -f "$0")")
export LC_ALL=C TMPDIR="${TMPDIR:-/tmp}"
began="$TMPDIR/began" code="$TMPDIR/code"

# The server must stay quick and alive: the slicer goes last, and is the first to be stopped for want of memory.
renice -n 10 $$ > /dev/null 2>&1
echo 1000 2> /dev/null > /proc/self/oom_score_adj

# What the display starts. Its exit code is written down, as not every display passes it on.
inside=(/bin/bash -c ': > "$1"; out="$2"; shift 2; "$@"; echo $? > "$out"' inside "$began" "$code")

for try in 1 2 3; do
  case "$(basename "$here")" in
    bambu-studio)
      # It speaks only Wayland and draws with OSMesa; osmesa-glew.c says why that needs help.
      export XDG_RUNTIME_DIR="$TMPDIR/x$try"
      mkdir -m 700 "$XDG_RUNTIME_DIR"
      WLR_BACKENDS=headless WLR_RENDERER=pixman WLR_LIBINPUT_NO_DEVICES=1 \
        cage -- "${inside[@]}" env LD_PRELOAD="$here/osmesa-glew.so:libOSMesa.so.8" "$here/app/AppRun" "$@"
      ;;
    *) xvfb-run -a -s "-screen 0 1280x1024x24" "${inside[@]}" "$here/app/AppRun" "$@" ;;
  esac
  [ -f "$began" ] && break
done
# It began, so what became of it is the answer. Without a code it was stopped along with its display.
if [ -f "$began" ]; then exit "$(cat "$code" 2> /dev/null || echo 137)"; fi
echo "no display could be started, so the file has no pictures" >&2
exec "$here/app/AppRun" "$@"
