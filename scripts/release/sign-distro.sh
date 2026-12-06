#!/usr/bin/env bash
# Signs the sealed Linux image's manifest with the release key (ADR 0034) and checks the result as publish.sh will:
#
#   scripts/release/sign-distro.sh MANIFEST TARBALL PUBLIC     development: the development key (private/release-dev/)
#   IDLEO_RELEASE_KEY=/path/to/key scripts/release/sign-distro.sh MANIFEST TARBALL PUBLIC
#                                                              production: signed by that key
#
# PUBLIC is the public key the image carries (sign-distro-blocklist.sh put it there), so an image and its signature can't come
# from two keys. Writes MANIFEST.sig. scripts/build-distro.sh calls it.
set -euo pipefail
(($# == 3)) || { echo "usage: sign-distro.sh MANIFEST TARBALL PUBLIC" >&2; exit 2; }
# Made absolute first: this script changes directory.
absolute() { printf '%s/%s\n' "$(cd "$(dirname "$1")" && pwd)" "$(basename "$1")"; }
image_manifest="$(absolute "$1")"
image_tarball="$(absolute "$2")"
image_public="$(absolute "$3")"
cd "$(dirname "$0")/../.."
root="$(pwd)"
# shellcheck source=scripts/lib/toolchains.sh
. "$root/scripts/lib/toolchains.sh"
signing_key="${IDLEO_RELEASE_KEY:-$root/private/release-dev/release.key}"
(cd agent && cargo build --release --locked --quiet -p release --bin idleo-release)
tool="$root/agent/target/release/idleo-release"
"$tool" sign --key "$signing_key" "$image_manifest"
"$tool" verify-distro --public "$image_public" --tarball "$image_tarball" "$image_manifest"
