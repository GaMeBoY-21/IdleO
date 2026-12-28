#!/usr/bin/env bash
# Publishes a release of the Windows app to production's feed, https://releases.<domain> (ADR 0034;
# docs/runbooks/going-online.md, "The Windows app"): scripts/release/publish.sh, with production's addresses baked in and
# the feed's own key to upload with, both of which it works out.
#
#   IDLEO_RELEASE_KEY=/Volumes/USB/idleo-release.key scripts/go-online/release-app.sh --version 0.2.0 --rollout 100
#
# IDLEO_RELEASE_KEY is where the private release key is (scripts/release/new-release-key.sh made it).
set -euo pipefail
. "$(dirname "${BASH_SOURCE[0]}")/lib.sh"
cd "$root"
(($# > 0)) || { sed -n '2,8p' "$0"; exit 2; }
[[ -r "${IDLEO_RELEASE_KEY:-}" ]] || stop "set IDLEO_RELEASE_KEY to where the private release key is"
[[ -s "$cluster_folder/agents-root.pem" ]] || stop "there are no certificates: run scripts/go-online/certificates.sh"
name="$(domain)"
export IDLEO_SETUP_API_URL="https://api.$name" IDLEO_SETUP_HOST_URL="https://host.$name" IDLEO_SETUP_SITE_URL="https://$name"
export IDLEO_SETUP_CONTROL_PLANE="agents.$name:9443" IDLEO_SETUP_CA_ROOT="$cluster_folder/agents-root.pem"
to_the_feed
# A release is built from a clean checkout of main; a new rollout share of one already built needs no build.
[[ " $* " == *" --manifest-only "* ]] || scripts/release/own-code.sh checkout
# The sealed Linux image the app installs, once for each version of it. publish.sh refuses one built from other code.
[[ -s "dist/distro/idleo-distro-$(tr -d '[:space:]' <agent/distro/VERSION).tar.gz" ]] || scripts/build-distro.sh
scripts/release/publish.sh "$@"
say "now commit and push docs/site/releases/<X.Y.Z>/, then run GitHub's release workflow: gh workflow run release.yml -f version=<X.Y.Z>"
