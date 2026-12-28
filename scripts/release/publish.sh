#!/usr/bin/env bash
# Publishes a release of the Windows app to the release feed (ADR 0034): the five programs built for Windows, zipped,
# the sealed Linux image, the bare setup program, and stable/latest.json signed with Ed25519.
#
#   scripts/release/publish.sh --version 0.2.0 --rollout 10        production: signs with the key at $IDLEO_RELEASE_KEY
#                                                                   and uploads to $IDLEO_RELEASE_S3_ENDPOINT (R2)
#   scripts/release/publish.sh --dev --version 0.2.1 --rollout 100 development: the development key and local MinIO
#   scripts/release/publish.sh --version 0.2.0 --rollout 50 --manifest-only
#                                                                   the same files, a new signed manifest: how a rollout
#                                                                   is raised, or stopped (--rollout 0)
#
# 1. builds the Windows programs with this version (scripts/build-windows.sh; --release-keys unless --dev);
# 2. Authenticode-signs them (scripts/release/sign-windows.sh), before anything is hashed, and once a certificate is set
#    (IDLEO_SIGN_WITH; private/release-signing.env is read if it is there) refuses to publish a program in the zip, or the
#    setup program, that isn't signed by IDLEO_SIGN_PUBLISHER and timestamped, also when only the manifest is new;
# 3. zips the app, takes the distro tarball from dist/distro/ (scripts/build-distro.sh makes and signs it), and refuses one
#    whose signature isn't from this release's key: a changed file, or a development image in a real release;
# 4. a real release also writes a CycloneDX software bill of materials for the app and for the Linux image
#    (scripts/release/sbom.py), which go to the feed beside them;
# 5. writes the manifest and signs it, and, for a real release, its public record in docs/site/releases/<version>/
#    (release-page.py; notes.md there says what changed and is committed first); 6. uploads the files, then the manifest
#    and its signature.
#
# The record is then committed and pushed (the website draws it as /releases/<version>/), and the release workflow
# (.github/workflows/release.yml) run by hand for that version: it checks the feed against the record, attests the files
# on GitHub and makes the GitHub release from the record. It takes no key and no upload credential: it reads the public
# feed.
#
# A real release is built only from a clean checkout of main, with a Linux image from that code (own-code.sh), and its
# Windows programs from an empty target folder, so it holds nothing but its own code (ADR 0094).
#
# Production needs IDLEO_RELEASE_KEY (the private key's path, which only idleo-release sign reads),
# IDLEO_RELEASE_S3_ENDPOINT, IDLEO_RELEASE_S3_ACCESS_KEY_ID and IDLEO_RELEASE_S3_SECRET_ACCESS_KEY, and the setup
# program's IDLEO_SETUP_* addresses. --dev uses private/release-dev/ (scripts/release/dev-key.sh) and the local
# stack's MinIO (IDLEO_RELEASE_S3_ENDPOINT moves it), and bakes the setup program's addresses from
# private/release-dev/setup.env, which ./start.sh --lan writes, unless IDLEO_SETUP_* are set: so the next development
# release reaches the same laptop. It notes what it published, and a fingerprint of what it was built from
# (source-fingerprint.sh), in private/release-dev/published: ./start.sh --lan publishes again when the code has moved.
#
# IDLEO_TEST_FAIL_TRIAL=1 with --dev builds a version whose update trial never confirms, so the launcher rolls it back:
# how a rollback is tried (docs/windows-laptop-test.md). A release build ignores it, and publish.sh refuses it.
set -euo pipefail
cd "$(dirname "$0")/../.."
root="$(pwd)"
version=""
rollout=""
dev=false
manifest_only=false
while (($# > 0)); do
  case "$1" in
    --version) version="$2"; shift ;;
    --rollout) rollout="$2"; shift ;;
    --dev) dev=true ;;
    --manifest-only) manifest_only=true ;;
    *) echo "publish: unknown option $1" >&2; exit 2 ;;
  esac
  shift
done
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || { echo "publish: --version must be X.Y.Z" >&2; exit 2; }
[[ "$rollout" =~ ^[0-9]+$ ]] && ((rollout <= 100)) || { echo "publish: --rollout must be 0 to 100" >&2; exit 2; }
if ! $dev && [[ -n "${IDLEO_TEST_FAIL_TRIAL:-}" ]]; then
  echo "publish: IDLEO_TEST_FAIL_TRIAL is only for --dev releases" >&2
  exit 2
fi
# shellcheck source=scripts/lib/toolchains.sh
. "$root/scripts/lib/toolchains.sh"

if $dev; then
  "$root/scripts/release/dev-key.sh"
  if [[ -f "$root/private/release-dev/setup.env" ]]; then
    while IFS='=' read -r name value; do
      [[ "$name" == IDLEO_SETUP_* && -z "${!name:-}" ]] && export "$name=$value"
    done <"$root/private/release-dev/setup.env"
  fi
  echo "publish: the setup program reaches ${IDLEO_SETUP_API_URL:-the local stack (http://localhost:8080)}"
  key="$root/private/release-dev/release.key"
  public="$root/private/release-dev/release.pub"
  export IDLEO_RELEASE_S3_ENDPOINT="${IDLEO_RELEASE_S3_ENDPOINT:-http://localhost:${LOCAL_STORAGE_PORT:-9100}}"
  export IDLEO_RELEASE_S3_ACCESS_KEY_ID="${IDLEO_RELEASE_S3_ACCESS_KEY_ID:-local-storage-root}"
  export IDLEO_RELEASE_S3_SECRET_ACCESS_KEY="${IDLEO_RELEASE_S3_SECRET_ACCESS_KEY:-local-only-not-a-secret}"
  region=us-east-1
  create=(--create-bucket)
  build_flags=()
else
  key="${IDLEO_RELEASE_KEY:?set IDLEO_RELEASE_KEY to the path of the private release key}"
  public="$root/agent/release-keys/release.pub"
  : "${IDLEO_RELEASE_S3_ENDPOINT:?set IDLEO_RELEASE_S3_ENDPOINT}"
  region=auto
  create=()
  build_flags=(--release-keys)
  # How this machine signs for Windows (sign-windows.sh): kept in a file, so a release can't forget the certificate.
  if [[ -f "$root/private/release-signing.env" ]]; then
    set -a
    # shellcheck source=/dev/null
    . "$root/private/release-signing.env"
    set +a
  fi
  # What changed, committed before publishing: it is the release's page and its GitHub release (ADR 0094).
  record="$root/docs/site/releases/$version"
  [[ -s "$record/notes.md" ]] || { echo "publish: say what changed in docs/site/releases/$version/notes.md, commit it, then publish" >&2; exit 1; }
  # A version is published once: what the website and GitHub list for it never changes (ADR 0094).
  if $manifest_only; then
    [[ -s "$record/SHA256SUMS" ]] || { echo "publish: $version has no record in docs/site/releases/; publish it without --manifest-only" >&2; exit 1; }
  else
    ! git ls-files --error-unmatch "$record/SHA256SUMS" >/dev/null 2>&1 || { echo "publish: $version is already published; publish a new version" >&2; exit 1; }
    "$root/scripts/release/own-code.sh" checkout
  fi
fi
bucket="${IDLEO_RELEASE_S3_BUCKET:-releases}"
# Taken before the build, so a change made during it shows as a difference next time. A manifest-only release builds
# nothing and keeps the fingerprint of the files it names.
if $manifest_only; then
  fingerprint="$(awk '{print $3}' "$root/private/release-dev/published" 2>/dev/null || true)"
else
  fingerprint="$("$root/scripts/release/source-fingerprint.sh")"
fi
release="$root/dist/release/$version"
distro_version="$(tr -d '[:space:]' <agent/distro/VERSION)"
tarball="$root/dist/distro/idleo-distro-$distro_version.tar.gz"
distro_manifest="$root/dist/distro/idleo-distro-$distro_version.manifest.json"
zip="$release/idleo-app-$version.zip"
setup="$release/IdleO-Setup.exe"
app_sbom="$release/idleo-app-$version.cdx.json"
distro_sbom="$root/dist/distro/idleo-distro-$distro_version.cdx.json"
manifest="$root/dist/release/latest.json"
idleo_release() { (cd "$root/agent" && cargo run --quiet --locked -p release --bin idleo-release -- "$@"); }

if ! $manifest_only; then
  [[ -s "$tarball" ]] || { echo "publish: $tarball is missing: run scripts/build-distro.sh first" >&2; exit 1; }
  [[ -s "$distro_manifest.sig" ]] || { echo "publish: $tarball isn't signed: build it again with scripts/build-distro.sh" >&2; exit 1; }
  idleo_release verify-distro --public "$public" --tarball "$tarball" "$distro_manifest"
  $dev || "$root/scripts/release/own-code.sh" image "$distro_manifest"
  IDLEO_APP_VERSION="$version" "$root/scripts/build-windows.sh" ${build_flags[@]+"${build_flags[@]}"}
  "$root/scripts/release/sign-windows.sh" "$root/dist/windows"
  rm -rf "$release"
  mkdir -p "$release"
  (cd "$root/dist/windows" && zip -q -X -j "$zip" idleo-agent.exe idleo-hostd.exe idleo-tray.exe idleo-launcher.exe \
    IdleO-Setup.exe LICENSE-Inter.txt)
  cp "$root/dist/windows/IdleO-Setup.exe" "$setup"
fi
[[ -s "$zip" && -s "$setup" ]] || { echo "publish: no built files for $version in dist/release/; publish it without --manifest-only first" >&2; exit 1; }
# What ships is what is checked: every program inside the zip, and the setup program.
[[ -z "${IDLEO_SIGN_WITH:-}" ]] || "$root/scripts/release/sign-windows.sh" --check "$zip" "$setup"
# The bills of materials: of the crates the Windows programs are built from, and of the Linux image's packages and its
# runner. A development release doesn't need them; a real one is not published without.
if ! $dev && ! $manifest_only; then
  packages="$root/dist/distro/idleo-distro-$distro_version.packages.txt"
  [[ -s "$packages" ]] || { echo "publish: $packages is missing: scripts/build-distro.sh writes it" >&2; exit 1; }
  "$root/scripts/release/sbom.py" --name idleo-app --version "$version" --out "$app_sbom" \
    --workspace agent --target x86_64-pc-windows-msvc --package agent --package tray --package launcher --package setup
  "$root/scripts/release/sbom.py" --name idleo-distro --version "$distro_version" --out "$distro_sbom" \
    --packages "$packages" --distro ubuntu-24.04 --workspace agent --target x86_64-unknown-linux-gnu --package runner
fi

idleo_release manifest --version "$version" --rollout "$rollout" --app "$zip" --distro "$tarball" \
  --distro-version "$distro_version" --setup "$setup" --out "$manifest"
idleo_release sign --key "$key" "$manifest"
idleo_release verify --public "$public" "$manifest"
# A new share of hosts signs a new manifest for the record; it is refused here, before the upload, if its files differ.
if ! $dev && $manifest_only; then
  "$root/scripts/release/release-page.py" write --folder "$record" --manifest "$manifest"
fi

uploads=()
if ! $manifest_only; then
  uploads+=("$zip=stable/$version/idleo-app-$version.zip" "$setup=stable/$version/IdleO-Setup.exe"
    "$tarball=stable/distro/idleo-distro-$distro_version.tar.gz"
    "$distro_manifest=stable/distro/idleo-distro-$distro_version.manifest.json"
    "$distro_manifest.sig=stable/distro/idleo-distro-$distro_version.manifest.json.sig")
  if ! $dev; then
    uploads+=("$app_sbom=stable/$version/idleo-app-$version.cdx.json" "$distro_sbom=stable/distro/idleo-distro-$distro_version.cdx.json")
  fi
fi
# The files first, then the manifest and its signature: the feed never names a file that isn't there.
uploads+=("$manifest=stable/latest.json" "$manifest.sig=stable/latest.json.sig")
idleo_release upload --endpoint "$IDLEO_RELEASE_S3_ENDPOINT" --bucket "$bucket" --region "$region" \
  ${create[@]+"${create[@]}"} "${uploads[@]}"
# The public record, of what is now on the feed: the signed manifest and every file's SHA-256.
if ! $dev && ! $manifest_only; then
  rm -f "$record/latest.json" "$record/latest.json.sig" "$record/SHA256SUMS" "$record/released"
  "$root/scripts/release/release-page.py" write --folder "$record" --manifest "$manifest" \
    "$zip" "$setup" "$tarball" "$distro_manifest" "$distro_manifest.sig" "$app_sbom" "$distro_sbom"
  echo "publish: commit and push docs/site/releases/$version/, then run the release workflow"
fi
if $dev; then
  printf '%s %s %s\n' "$version" "${IDLEO_SETUP_API_URL:-http://localhost:8080}" "$fingerprint" >"$root/private/release-dev/published"
fi
echo "publish: $version at $rollout% is the latest release; control planes read it within 5 minutes"
