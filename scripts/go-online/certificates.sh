#!/usr/bin/env bash
# The agents' certificates for production (ADR 0010; docs/runbooks/certificate-authority.md): our own root, the intermediate
# it signs, and the certificate agents.<domain> shows them. Run by the product owner, once, before launch.sh; it asks for a
# passphrase for the root's key, twice, and then to use it.
#
#   scripts/go-online/certificates.sh           make what isn't there yet
#   scripts/go-online/certificates.sh renew     a new certificate for agents.<domain> (good for 90 days)
#   scripts/go-online/certificates.sh rotate    a new intermediate (once a year, or at once if its key may be out), signed
#                                               by the root, whose key is copied back from its USB drive for it
#
# It writes to private/go-online/ca/ (gitignored), and the root's certificate, which is public, to
# deploy/clusters/production/agents-root.pem. Afterwards, copy ca/root.key to two USB drives and delete it here.
set -euo pipefail
. "$(dirname "${BASH_SOURCE[0]}")/lib.sh"
private_folder
openssl=""
for candidate in /opt/homebrew/opt/openssl@3/bin/openssl /usr/local/opt/openssl@3/bin/openssl openssl; do
  command -v "$candidate" >/dev/null && "$candidate" version | grep -q '^OpenSSL 3' && { openssl="$candidate"; break; }
done
[[ -n "$openssl" ]] || stop "this needs OpenSSL 3 (macOS ships another): brew install openssl@3"
ca="$online/ca"
mkdir -p "$ca"
chmod 700 "$ca"
umask 077
host="agents.$(domain)"
new_key=(genpkey -algorithm EC -pkeyopt ec_paramgen_curve:P-256 -pkeyopt ec_param_enc:named_curve)
serial() { printf '0x%s' "$("$openssl" rand -hex 16)"; }
# The rehearsal types nothing: its passphrase is in a file.
root_passphrase=()
new_root_passphrase=()
if [[ -n "${IDLEO_ROOT_PASSPHRASE_FILE:-}" ]]; then
  root_passphrase=(-passin "file:$IDLEO_ROOT_PASSPHRASE_FILE")
  new_root_passphrase=(-pass "file:$IDLEO_ROOT_PASSPHRASE_FILE")
fi

if [[ ! -s "$ca/root.pem" ]]; then
  say "the root's key: choose a long passphrase, and put it in the password manager"
  "$openssl" "${new_key[@]}" -aes-256-cbc ${new_root_passphrase[@]+"${new_root_passphrase[@]}"} -out "$ca/root.key"
  printf 'basicConstraints=critical,CA:true,pathlen:1\nkeyUsage=critical,keyCertSign,cRLSign\nsubjectKeyIdentifier=hash\n' >"$ca/root.ext"
  say "the same passphrase again, to sign with it"
  "$openssl" req -new -key "$ca/root.key" ${root_passphrase[@]+"${root_passphrase[@]}"} -subj "/CN=IdleO Root CA" -out "$ca/root.csr"
  say "and once more"
  "$openssl" x509 -req -in "$ca/root.csr" -key "$ca/root.key" ${root_passphrase[@]+"${root_passphrase[@]}"} -days 3650 -sha256 \
    -set_serial "$(serial)" -extfile "$ca/root.ext" -out "$ca/root.pem.new"
  mv "$ca/root.pem.new" "$ca/root.pem"
fi
# The old intermediate is kept beside the new one. Laptops' certificates it signed stay good: they chain to the same root,
# and a laptop sends its own chain. The server's certificate is made again, under the new one.
if [[ "${1:-}" == rotate && -s "$ca/intermediate.pem" ]]; then
  [[ -s "$ca/root.key" ]] || stop "the root's key isn't in private/go-online/ca/: copy it back from its USB drive to sign a new intermediate"
  stamp="$(date -u +%Y%m%d%H%M%S)"
  for file in intermediate.pem intermediate.key intermediate.pass server.pem server.key; do
    [[ ! -e "$ca/$file" ]] || mv "$ca/$file" "$ca/$file.$stamp"
  done
fi
if [[ ! -s "$ca/intermediate.pem" ]]; then
  [[ -s "$ca/root.key" ]] || stop "the root's key isn't in private/go-online/ca/: copy it back from its USB drive to sign a new intermediate"
  # Its own key is sealed with a passphrase this machine makes up, which the control plane's Secret holds.
  made CA_INTERMEDIATE_PASSPHRASE "$openssl" rand -hex 24 >"$ca/intermediate.pass"
  "$openssl" "${new_key[@]}" -aes-256-cbc -pass "file:$ca/intermediate.pass" -out "$ca/intermediate.key"
  printf 'basicConstraints=critical,CA:true,pathlen:0\nkeyUsage=critical,keyCertSign,cRLSign\nsubjectKeyIdentifier=hash\nauthorityKeyIdentifier=keyid\n' >"$ca/intermediate.ext"
  "$openssl" req -new -key "$ca/intermediate.key" -passin "file:$ca/intermediate.pass" \
    -subj "/CN=IdleO Intermediate CA $(date +%Y)" -out "$ca/intermediate.csr"
  say "the root's passphrase, to sign the intermediate"
  "$openssl" x509 -req -in "$ca/intermediate.csr" -CA "$ca/root.pem" -CAkey "$ca/root.key" ${root_passphrase[@]+"${root_passphrase[@]}"} \
    -days 395 -sha256 -set_serial "$(serial)" -extfile "$ca/intermediate.ext" -out "$ca/intermediate.pem.new"
  mv "$ca/intermediate.pem.new" "$ca/intermediate.pem"
fi
# Again if the domain has changed since, or it's within a month of its end.
if [[ "${1:-}" == renew || ! -s "$ca/server.pem" ]] ||
  ! "$openssl" x509 -in "$ca/server.pem" -noout -checkhost "$host" | grep -q 'does match' ||
  ! "$openssl" x509 -in "$ca/server.pem" -noout -checkend $((30 * 86400)) >/dev/null; then
  "$openssl" "${new_key[@]}" -out "$ca/server.key"
  printf 'basicConstraints=critical,CA:false\nkeyUsage=critical,digitalSignature\nextendedKeyUsage=serverAuth\nsubjectAltName=DNS:%s\nsubjectKeyIdentifier=hash\nauthorityKeyIdentifier=keyid\n' "$host" >"$ca/server.ext"
  "$openssl" req -new -key "$ca/server.key" -subj "/CN=$host" -out "$ca/server.csr"
  "$openssl" x509 -req -in "$ca/server.csr" -CA "$ca/intermediate.pem" -CAkey "$ca/intermediate.key" -passin "file:$ca/intermediate.pass" \
    -days 90 -sha256 -set_serial "$(serial)" -extfile "$ca/server.ext" -out "$ca/server.pem.new"
  mv "$ca/server.pem.new" "$ca/server.pem"
fi
cat "$ca/server.pem" "$ca/intermediate.pem" >"$ca/server-chain.pem"
"$openssl" verify -CAfile "$ca/root.pem" -untrusted "$ca/intermediate.pem" "$ca/server.pem" >/dev/null ||
  stop "the certificates don't follow from one another: look in private/go-online/ca/"
rm -f "${ca:?}"/*.csr "${ca:?}"/*.ext
umask 022
cat "$ca/root.pem" >"$cluster_folder/agents-root.pem"
say "ready: $host's certificate is good until $("$openssl" x509 -in "$ca/server.pem" -noout -enddate | sed 's/notAfter=//')"
[[ ! -s "$ca/root.key" ]] || say "now copy private/go-online/ca/root.key to two USB drives, kept apart, and delete it here"
