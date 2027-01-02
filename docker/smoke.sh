#!/bin/bash
# Runs the server image as it is meant to be run (its own user, nothing writable but /data and /tmp) and
# has it slice. smoke.sh <image> <folder with the slicers' stock profiles, by slicer> <slicer>...
# /tmp has to allow programs, which Docker's own default for a tmpfs does not: SQLite loads its library from there.
# The container is only reachable from this computer, and is removed again.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
image=$1 profiles=$2; shift 2
declare -A folders=([bambu]=bambu-studio [orca]=orca-slicer)

slice() { # <name> <what the log has to say of the network> <more docker options>
  local name=$1 network=$2 wanted=() token slicer release; shift 2
  echo "== $name"
  docker run -d --name smoke --read-only --tmpfs /tmp:exec --memory 3g --memory-swap 3g -v smoke-data:/data -p 127.0.0.1:18080:8080 -e PRINTDESK_CATALOG_URL=off "$@" "$image" > /dev/null
  for _ in $(seq 60); do curl -fsS http://127.0.0.1:18080/healthz > /dev/null 2>&1 && break; sleep 1; done
  curl -fsS http://127.0.0.1:18080/healthz > /dev/null || { echo "WRONG: the server did not start"; return 1; }
  token=$(docker exec smoke printdesk create-token smoke | tail -1)
  for slicer in "${slicers[@]}"; do
    release=$(docker exec smoke cat "/opt/slicers/${folders[$slicer]}/version")
    grep -q "v$release" "$here/../THIRD_PARTY.md" || { echo "WRONG: THIRD_PARTY.md does not name $slicer $release"; return 1; }
    wanted+=("$slicer=$release=$profiles/$slicer/resources/profiles/BBL")
  done
  PRINTDESK_TOKEN=$token python3 -I "$here/smoke.py" http://127.0.0.1:18080 "${wanted[@]}"
  [ -z "$(docker exec smoke find /data/slicing -mindepth 1 2> /dev/null)" ] || { echo "WRONG: something is left in the scratch folder"; return 1; }
  ! docker exec smoke sh -c 'cat /proc/[0-9]*/comm' | grep -E 'bambu-studio|orca-slicer|cage|Xvfb' || { echo "WRONG: a slicer or its display is still running"; return 1; }
  docker logs smoke 2>&1 | grep -E 'network|sliced ' || true
  # Not with -q, which stops reading at the first match: docker then fails on the closed pipe, and with it the check.
  docker logs smoke 2>&1 | grep "$network" > /dev/null || { echo "WRONG: the log does not say: $network"; return 1; }
  docker rm -f smoke > /dev/null; docker volume rm smoke-data > /dev/null
}

slicers=("$@")
trap 'status=$?; [ $status -eq 0 ] || docker logs smoke 2>&1 | tail -60 || true; docker rm -f smoke > /dev/null 2>&1 || true; docker volume rm smoke-data > /dev/null 2>&1 || true; exit $status' EXIT
slice "as a server would be run" "the slicers it runs\|slicers run without a network"
# Here the slicers' network can be taken away, which a container does not allow unless told to, and the
# system under it may not either: Ubuntu needs kernel.apparmor_restrict_unprivileged_userns=0.
slice "allowed to cut off the slicers' network" "slicers run without a network" --security-opt seccomp=unconfined --security-opt apparmor=unconfined
echo "image, unpacked: $(docker run --rm --user 0 --entrypoint du "$image" -sxm / 2> /dev/null | cut -f1) MB, of which slicers: $(docker run --rm --entrypoint du "$image" -sm /opt/slicers | cut -f1) MB"
echo "image, to download: $(docker save "$image" | gzip -1 | wc -c | awk '{print int($1 / 1000000)}') MB or a little less"
