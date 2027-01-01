#!/bin/bash
# Runs a command with a compositor that shows nothing, private to this run.
export XDG_RUNTIME_DIR=$(mktemp -d); chmod 700 "$XDG_RUNTIME_DIR"
weston --backend=headless --socket=spike --idle-time=0 --no-config >"$XDG_RUNTIME_DIR/weston.log" 2>&1 &
weston=$!
for _ in $(seq 50); do [ -S "$XDG_RUNTIME_DIR/spike" ] && break; sleep 0.1; done
[ -S "$XDG_RUNTIME_DIR/spike" ] || cat "$XDG_RUNTIME_DIR/weston.log" >&2
WAYLAND_DISPLAY=spike "$@"; code=$?
kill $weston; wait $weston 2>/dev/null
rm -rf "$XDG_RUNTIME_DIR"
exit $code
