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
made_by_tofu="$(scripts/go-online/tofu.sh output -json r2)"
from_tofu() { jq -er "$1" <<<"$made_by_tofu" || stop "OpenTofu made no $1: run scripts/go-online/launch.sh"; }
IDLEO_RELEASE_S3_ENDPOINT="$(from_tofu .endpoint)"
IDLEO_RELEASE_S3_BUCKET="$(from_tofu .buckets.releases)"
IDLEO_RELEASE_S3_ACCESS_KEY_ID="$(from_tofu .keys.releases.access_key_id)"
IDLEO_RELEASE_S3_SECRET_ACCESS_KEY="$(from_tofu .keys.releases.secret_access_key)"
export IDLEO_RELEASE_KEY IDLEO_RELEASE_S3_ENDPOINT IDLEO_RELEASE_S3_BUCKET IDLEO_RELEASE_S3_ACCESS_KEY_ID IDLEO_RELEASE_S3_SECRET_ACCESS_KEY
# The sealed Linux image the app installs, once for each version of it.
[[ -s "dist/distro/idleo-distro-$(tr -d '[:space:]' <agent/distro/VERSION).tar.gz" ]] || scripts/build-distro.sh
scripts/release/publish.sh "$@"
say "now run GitHub's release workflow for that version: gh workflow run release.yml -f version=<X.Y.Z>"
