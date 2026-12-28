#!/usr/bin/env bash
# Fills Maven's repository with what one control plane's pom needs, asking again after a wait if Maven Central refuses
# (429 when too many runners share an address). From the third attempt it asks Google's copy of Central: the same files,
# Maven itself checked against the wrapper's sha256. The mirror is named central, so the files it fetched are recorded as
# Central's and a build that copies this repository without the mirror (the cluster suites' image builds) still takes
# them: under another name it refuses them as "present, but unavailable".
#
#   scripts/lib/maven-repository.sh <a control-plane directory>
set -euo pipefail
cd "${1:?usage: $0 <control-plane directory>}"

mirror=https://maven-central.storage-download.googleapis.com/maven2
settings="$(mktemp)"
trap 'rm -f "$settings"' EXIT
cat >"$settings" <<EOF
<settings><mirrors><mirror><id>central</id><mirrorOf>central</mirrorOf><url>$mirror</url></mirror></mirrors></settings>
EOF
for attempt in 1 2 3 4; do
  if ((attempt <= 2)); then
    ./mvnw -B -q dependency:go-offline -DexcludeReactor=true && exit 0
  else
    MVNW_REPOURL=$mirror ./mvnw -B -q -s "$settings" dependency:go-offline -DexcludeReactor=true && exit 0
  fi
  [[ $attempt == 4 ]] && exit 1
  echo "Maven's download failed (attempt $attempt); trying again in $((attempt * 90)) s$( ((attempt >= 2)) && echo ", from Google's copy of Central")"
  sleep $((attempt * 90))
done
