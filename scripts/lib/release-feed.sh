# The release feed's signed lists (ADR 0038, ADR 0092): the key, the bucket and how a list is signed, checked and uploaded, for
# scripts/release/blocklist.sh and host-minimums.sh. Source it; don't run it.
# shellcheck shell=bash

# release_feed DEV: development's own key and local MinIO when DEV is true, else the key at $IDLEO_RELEASE_KEY and R2 with
# IDLEO_RELEASE_S3_ENDPOINT, IDLEO_RELEASE_S3_ACCESS_KEY_ID and IDLEO_RELEASE_S3_SECRET_ACCESS_KEY. Needs $root; builds $tool.
release_feed() {
  # shellcheck source=scripts/lib/toolchains.sh
  . "$root/scripts/lib/toolchains.sh"
  if "$1"; then
    "$root/scripts/release/dev-key.sh"
    key="$root/private/release-dev/release.key"
    public="$root/private/release-dev/release.pub"
    export IDLEO_RELEASE_S3_ENDPOINT="${IDLEO_RELEASE_S3_ENDPOINT:-http://localhost:${LOCAL_STORAGE_PORT:-9100}}"
    export IDLEO_RELEASE_S3_ACCESS_KEY_ID="${IDLEO_RELEASE_S3_ACCESS_KEY_ID:-local-storage-root}"
    export IDLEO_RELEASE_S3_SECRET_ACCESS_KEY="${IDLEO_RELEASE_S3_SECRET_ACCESS_KEY:-local-only-not-a-secret}"
    region=us-east-1
    create=(--create-bucket)
  else
    key="${IDLEO_RELEASE_KEY:?set IDLEO_RELEASE_KEY to the path of the private release key}"
    public="$root/agent/release-keys/release.pub"
    : "${IDLEO_RELEASE_S3_ENDPOINT:?set IDLEO_RELEASE_S3_ENDPOINT}"
    region=auto
    create=()
  fi
  bucket="${IDLEO_RELEASE_S3_BUCKET:-releases}"
  (cd "$root/agent" && cargo build --release --locked --quiet -p release --bin idleo-release)
  tool="$root/agent/target/release/idleo-release"
}

# publish_list FILE CHECK: signs FILE, checks it as an agent will (`idleo-release CHECK`), and uploads it and its signature as
# stable/<its name>.
publish_list() {
  local file="$1" check="$2" name
  name="$(basename "$file")"
  "$tool" sign --key "$key" "$file"
  "$tool" "$check" --public "$public" "$file"
  "$tool" upload --endpoint "$IDLEO_RELEASE_S3_ENDPOINT" --bucket "$bucket" --region "$region" \
    ${create[@]+"${create[@]}"} "$file=stable/$name" "$file.sig=stable/$name.sig"
}
