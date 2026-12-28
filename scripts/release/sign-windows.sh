#!/usr/bin/env bash
# Authenticode-signs the Windows app's programs (ADR 0034, ADR 0094): the one place it happens. publish.sh signs before
# anything is hashed, so the signed files are the ones the manifest names, and then checks what it is about to publish.
#
#   scripts/release/sign-windows.sh FOLDER          sign every .exe and .dll in it
#   scripts/release/sign-windows.sh --check PATH... refuse any program (a file starting "MZ", whatever its name) that isn't
#                                                   signed by IDLEO_SIGN_PUBLISHER, intact and timestamped; a .zip is opened
#
# A code-signing key lives in a USB token or in a signing service, never in a file, so one setting says which:
#
#   IDLEO_SIGN_WITH       token | cloud; unset: the programs are left unsigned, loudly
#   IDLEO_SIGN_PUBLISHER  the name on the certificate, as Windows shows it
#   IDLEO_SIGN_ALIAS      which certificate, when there is more than one
#   with a USB stick: IDLEO_SIGN_PKCS11 the library that drives it (PKCS#11), IDLEO_SIGN_SLOT which slot [0]
#     IDLEO_SIGN_PIN_FILE a file holding the PIN; without it the PIN is asked at the terminal
#   in the cloud: IDLEO_SIGN_SERVICE the service, as jsign names it: CERTUMCLOUD, ESIGNER, DIGICERTONE, ...
#     IDLEO_SIGN_SECRET_FILE   what jsign takes as --storepass for that service
#     IDLEO_SIGN_KEYPASS_FILE  what it takes as --keypass, when the service wants one (ESIGNER)
#   optional: IDLEO_SIGN_CERTFILE  the certificate's chain, when the token or service doesn't hold it
#             IDLEO_SIGN_TSA       the timestamp server [the service's own]
#             IDLEO_SIGN_ROOTS     the roots --check trusts [this machine's], for an authority they don't hold
#
# No PIN or password is ever an argument (another program could read it), written here, or committed. publish.sh reads the
# settings from private/release-signing.env when it is there.
set -euo pipefail

refuse() { echo "sign-windows: $*" >&2; exit 1; }
with="${IDLEO_SIGN_WITH:-}"
case "$with" in "" | token | cloud) ;; *) refuse "IDLEO_SIGN_WITH is token or cloud, not $with" ;; esac

# Every program under the paths given, zips opened into $work: by what it is, not by its name.
programs() {
  local path file
  for path in "$@"; do
    case "$path" in
      *.zip)
        file="$work/$(basename "$path").d"
        mkdir -p "$file"
        unzip -q -o "$path" -d "$file"
        programs "$file"
        ;;
      *)
        [[ -e "$path" ]] || refuse "there is no $path"
        while IFS= read -r -d '' file; do
          if [[ "$(head -c 2 "$file")" == MZ ]]; then printf '%s\n' "$file"; fi
        done < <(find "$path" -type f -print0)
        ;;
    esac
  done
}

roots() {
  local file
  for file in ${IDLEO_SIGN_ROOTS:-/opt/homebrew/etc/openssl@3/cert.pem /etc/ssl/certs/ca-certificates.crt /etc/ssl/cert.pem}; do
    [[ -r "$file" ]] && { printf '%s\n' "$file"; return; }
  done
  refuse "no certificate authorities to check against: set IDLEO_SIGN_ROOTS"
}

if [[ "${1:-}" == --check ]]; then
  shift
  (($# > 0)) || refuse "usage: scripts/release/sign-windows.sh --check PATH..."
  publisher="${IDLEO_SIGN_PUBLISHER:?sign-windows: set IDLEO_SIGN_PUBLISHER to the name on the certificate}"
  command -v osslsigncode >/dev/null || refuse "osslsigncode isn't installed: brew install osslsigncode"
  work="$(mktemp -d)"
  trap 'rm -rf "$work"' EXIT
  trusted="$(roots)"
  list="$(programs "$@")"
  [[ -n "$list" ]] || refuse "there is no program in $*"
  failed=0
  while IFS= read -r program; do
    name="$(basename "$program")"
    # Its exit status is the chain and the file's digest; the rest is read from what it prints.
    if ! report="$(osslsigncode verify -CAfile "$trusted" -TSA-CAfile "$trusted" -in "$program" 2>&1)"; then
      echo "sign-windows: REFUSED: $name isn't signed, was changed after signing, or its authority isn't trusted" >&2
      failed=1
    elif ! grep -q 'Timestamp time:' <<<"$report"; then
      echo "sign-windows: REFUSED: $name has no timestamp, so its signature would end with the certificate" >&2
      failed=1
    elif [[ "$(sed -n "/Signer's certificate:/,/Issuer/s/^[[:space:]]*Subject:.*\/CN=\([^\/]*\).*/\1/p" <<<"$report" | head -1)" != "$publisher" ]]; then
      echo "sign-windows: REFUSED: $name isn't signed by $publisher" >&2
      failed=1
    else
      echo "sign-windows: checked $name"
    fi
  done <<<"$list"
  exit $failed
fi

dir="${1:?usage: scripts/release/sign-windows.sh <folder of programs> | --check PATH...}"
if [[ -z "$with" ]]; then
  echo "sign-windows: ##############################################################" >&2
  echo "sign-windows: Unsigned: Windows SmartScreen will warn (IDLEO_SIGN_WITH isn't set)" >&2
  echo "sign-windows: ##############################################################" >&2
  exit 0
fi
: "${IDLEO_SIGN_PUBLISHER:?sign-windows: set IDLEO_SIGN_PUBLISHER to the name on the certificate}"
command -v jsign >/dev/null || refuse "jsign isn't installed: brew install jsign"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT

tsa=http://timestamp.digicert.com
secrets=()
if [[ "$with" == token ]]; then
  library="${IDLEO_SIGN_PKCS11:?sign-windows: set IDLEO_SIGN_PKCS11 to the PKCS#11 library of the token}"
  [[ -r "$library" ]] || refuse "there is no PKCS#11 library at $library"
  printf 'name = idleo-token\nlibrary = %s\nslotListIndex = %s\n' "$library" "${IDLEO_SIGN_SLOT:-0}" >"$work/pkcs11.cfg"
  secrets=(--storetype PKCS11 --keystore "$work/pkcs11.cfg")
  if [[ -n "${IDLEO_SIGN_PIN_FILE:-}" ]]; then
    [[ -r "$IDLEO_SIGN_PIN_FILE" ]] || refuse "can't read IDLEO_SIGN_PIN_FILE"
    secrets+=(--storepass "file:$IDLEO_SIGN_PIN_FILE")
  else
    [[ -t 0 ]] || refuse "no terminal to ask for the token's PIN: run this at one, or set IDLEO_SIGN_PIN_FILE"
    read -rsp "The signing token's PIN: " IDLEO_SIGN_PIN
    echo >&2
    export IDLEO_SIGN_PIN
    secrets+=(--storepass env:IDLEO_SIGN_PIN)
  fi
else
  service="${IDLEO_SIGN_SERVICE:?sign-windows: set IDLEO_SIGN_SERVICE to the signing service, as jsign names it}"
  secret="${IDLEO_SIGN_SECRET_FILE:?sign-windows: set IDLEO_SIGN_SECRET_FILE to the file holding the secret for the service}"
  [[ -r "$secret" ]] || refuse "can't read IDLEO_SIGN_SECRET_FILE"
  secrets=(--storetype "$service" --storepass "file:$secret")
  [[ -z "${IDLEO_SIGN_KEYPASS_FILE:-}" ]] || secrets+=(--keypass "file:$IDLEO_SIGN_KEYPASS_FILE")
  case "$service" in
    CERTUMCLOUD) tsa=http://time.certum.pl ;;
    ESIGNER) tsa=http://ts.ssl.com ;;
  esac
fi
[[ -z "${IDLEO_SIGN_ALIAS:-}" ]] || secrets+=(--alias "$IDLEO_SIGN_ALIAS")
[[ -z "${IDLEO_SIGN_CERTFILE:-}" ]] || secrets+=(--certfile "$IDLEO_SIGN_CERTFILE")

files=()
while IFS= read -r program; do files+=("$program"); done < <(programs "$dir")
((${#files[@]} > 0)) || refuse "there is no program in $dir"
# Every file in one run: one login, and one PIN or code asked for.
jsign "${secrets[@]}" --alg SHA-256 --name IdleO --tsmode RFC3161 --tsaurl "${IDLEO_SIGN_TSA:-$tsa}" --replace "${files[@]}"
"$0" --check "$dir"
