#!/usr/bin/env bash
# A release holds exactly its own code (ADR 0094): the one place that is decided.
#
#   scripts/release/own-code.sh commit           the commit the sealed Linux image's code is from, "-dirty" if the files
#                                                differ from it; build-distro.sh writes it into the image and its manifest
#   scripts/release/own-code.sh checkout         refuses a checkout that isn't clean and on main
#   scripts/release/own-code.sh image MANIFEST   refuses a Linux image built from other code than this checkout's
set -euo pipefail
cd "$(dirname "$0")/../.."
# What the image is built from: build-distro.sh copies these files into it, and nothing else of the repository's.
inputs=(agent proto api/internet-sites.json phase0/wsl/gpu-common.sh scripts/build-distro.sh)
refuse() { echo "own-code: REFUSED: $*" >&2; exit 1; }
commit() {
  local sha
  sha="$(git log -1 --format=%H HEAD -- "${inputs[@]}")"
  [[ -z "$(git status --porcelain -- "${inputs[@]}")" ]] || sha="$sha-dirty"
  printf '%s\n' "$sha"
}
case "${1:-}" in
  commit) commit ;;
  checkout)
    branch="$(git branch --show-current)"
    [[ "$branch" == main ]] || refuse "a release is built from main, and this checkout is on ${branch:-no branch}"
    changed="$(git status --porcelain)"
    [[ -z "$changed" ]] || refuse "a release is built from committed code, and this checkout has changes:"$'\n'"$changed"
    ;;
  image)
    manifest="${2:?usage: scripts/release/own-code.sh image MANIFEST}"
    built="$(python3 -I -c 'import json, sys; print(json.load(open(sys.argv[1])).get("commit", ""))' "$manifest")"
    here="$(commit)"
    [[ "$here" != *-dirty ]] || refuse "the code the image is built from has changes that aren't committed"
    [[ "$built" == "$here" ]] || refuse "the Linux image is from ${built:-a build that does not say}, and this checkout is $here;" \
      "delete $(dirname "$manifest")/idleo-distro-* and build it again (raise agent/distro/VERSION if the runner changed)"
    ;;
  *) echo "usage: scripts/release/own-code.sh commit | checkout | image MANIFEST" >&2; exit 2 ;;
esac
