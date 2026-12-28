#!/usr/bin/env bash
# Checks that a release can hold only its own code (ADR 0094): own-code.sh in a scratch repository refuses a changed or
# other checkout and an image from another commit, and the image's recipe compiles the released runner with no cache.
set -euo pipefail
here="$(cd "$(dirname "$0")" && pwd)"
root="$here/../.."
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
fail() { echo "own-code-test: $1" >&2; exit 1; }
repo="$work/repo"
mkdir -p "$repo/scripts/release" "$repo/agent/runner" "$repo/proto" "$repo/api" "$repo/phase0/wsl" "$repo/docs"
cp "$here/own-code.sh" "$repo/scripts/release/"
echo 'fn main() {}' >"$repo/agent/runner/main.rs"
echo 'ignored/' >"$repo/.gitignore"
touch "$repo/proto/a.proto" "$repo/api/internet-sites.json" "$repo/phase0/wsl/gpu-common.sh" "$repo/scripts/build-distro.sh"
git_() { git -C "$repo" -c user.name=t -c user.email=t@t "$@"; }
git_ init -q -b main
git_ add -A
git_ commit -qm base
own() { "$repo/scripts/release/own-code.sh" "$@"; }
refuses() { if own "${@:2}" >/dev/null 2>&1; then fail "it accepted $1"; fi; }
manifest="$work/manifest.json"
image_of() { printf '{"version":"0.1.0","commit":"%s"}\n' "$1" >"$manifest"; }

built="$(own commit)"
[[ "$built" =~ ^[0-9a-f]{40}$ ]] || fail "not a commit: $built"
own checkout || fail "a clean checkout of main was refused"
image_of "$built"; own image "$manifest" || fail "this tree's own image was refused"

echo 'words' >"$repo/docs/notes.md"
refuses "an untracked file" checkout
git_ add -A; git_ commit -qm docs
[[ "$(own commit)" == "$built" ]] || fail "a commit that doesn't touch the image's code changed its commit"

echo 'fn main() { other(); }' >"$repo/agent/runner/main.rs"
[[ "$(own commit)" == "$built-dirty" ]] || fail "an edited runner isn't marked dirty"
refuses "an edited file" checkout
image_of "$built"; refuses "a release with the runner edited" image "$manifest"
git_ commit -qam runner
image_of "$built"; refuses "an image from another commit" image "$manifest"
image_of "$(own commit)-dirty"; refuses "an image built from changed files" image "$manifest"
printf '{"version":"0.1.0"}\n' >"$manifest"; refuses "an image that doesn't say its commit" image "$manifest"

git_ checkout -qb other
refuses "a branch that isn't main" checkout
git_ checkout -q --detach
refuses "no branch" checkout

# The recipe: released by default, with no cache; the cached build keeps one per source tree.
recipe="$root/agent/distro/Dockerfile"
grep -qx 'ARG RUNNER_BUILD=clean' "$recipe" || fail "the image's runner isn't compiled from nothing by default"
clean="$(sed -n '/ AS runner-clean$/,/^FROM .* AS runner-cached$/p' "$recipe")"
[[ -n "$clean" ]] || fail "no runner-clean stage"
[[ "$clean" != *--mount* ]] || fail "the released runner is compiled with a mount"
if grep -E -- '--mount=type=cache' "$recipe" | grep -qv -- 'id=idleo-[a-z]*-${SOURCE_TREE},'; then
  fail "a cache that isn't one source tree's own"
fi
# build-distro.sh asks for the cached build only for the development image, which has no tarball and is never released.
[[ "$(grep -c 'RUNNER_BUILD=cached' "$root/scripts/build-distro.sh")" == 1 ]] &&
  sed -n '/^if \$dev; then$/,/^fi$/p' "$root/scripts/build-distro.sh" | grep -q 'RUNNER_BUILD=cached' ||
  fail "build-distro.sh uses the cache outside --dev"
echo "own-code-test: PASS"
