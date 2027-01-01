#!/bin/bash
# Runs a command inside a compositor that shows nothing, private to this run.
export XDG_RUNTIME_DIR=$(mktemp -d); chmod 700 "$XDG_RUNTIME_DIR"
export WLR_BACKENDS=headless WLR_RENDERER=pixman WLR_LIBINPUT_NO_DEVICES=1
cage -- "$@"; code=$?
rm -rf "$XDG_RUNTIME_DIR"
exit $code
