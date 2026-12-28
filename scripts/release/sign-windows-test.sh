#!/usr/bin/env bash
# Tries sign-windows.sh end to end (ADR 0094), in a container: a software PKCS#11 token (SoftHSM) holding the key of a test
# code-signing certificate, a test timestamp server, and a real program and DLL built for Windows. Only the real
# certificate, its authority and Windows itself are missing. Needs Docker.
#
#   scripts/release/sign-windows-test.sh
set -euo pipefail

if [[ "${1:-}" != --inside ]]; then
  here="$(cd "$(dirname "$0")" && pwd)"
  command -v docker >/dev/null && docker info >/dev/null 2>&1 || { echo "sign-windows-test: Docker isn't running" >&2; exit 1; }
  # jsign 7.7 from Maven Central, by content (its published SHA-1 is 9be796550065791129a98cc1e0afcac68b14e81a).
  docker build --quiet --tag idleo-sign-test - >/dev/null <<'DOCKERFILE'
FROM debian:trixie-slim@sha256:8aa5a7bf5a1955bddbe7d74fcdd0b91ab30e74362a8b73af672b0481b35b44a0
RUN apt-get update && apt-get install -y --no-install-recommends ca-certificates default-jre-headless gcc-mingw-w64-x86-64 \
    opensc openssl osslsigncode python3 softhsm2 unzip zip && rm -rf /var/lib/apt/lists/*
ADD --checksum=sha256:61045bff112a523422fc0a8aa90b45c3606666608ad07b180809adc25dea4db1 \
    https://repo1.maven.org/maven2/net/jsign/jsign/7.7/jsign-7.7.jar /opt/jsign.jar
RUN printf '#!/bin/sh\nexec java -jar /opt/jsign.jar "$@"\n' >/usr/local/bin/jsign && chmod +x /usr/local/bin/jsign
DOCKERFILE
  # No network: the signing, the timestamp and the checks are all inside.
  exec docker run --rm --network none -v "$here:/release:ro" idleo-sign-test bash /release/sign-windows-test.sh --inside
fi

work="$(mktemp -d)"
cd "$work"
sign=/release/sign-windows.sh
passed=0
pass() { echo "PASS  $1"; passed=$((passed + 1)); }
fail() { echo "FAIL  $1" >&2; [[ -s out.log ]] && sed 's/^/      /' out.log >&2; exit 1; }
accepts() { if "${@:2}" >out.log 2>&1; then pass "$1"; else fail "$1"; fi; }
# Refused, and for the reason given: a check that fails for another reason proves nothing.
refuses() {
  if "${@:3}" >out.log 2>&1; then fail "$1 (it was accepted)"; fi
  grep -q -- "$2" out.log || fail "$1 (refused, but not with \"$2\")"
  pass "$1"
}

publisher="IdleO Test Publisher"
# A certificate authority, a code-signing certificate, a timestamp certificate, and a stranger's authority.
authority() {
  openssl req -x509 -newkey rsa:3072 -nodes -days 30 -subj "/CN=$2" -keyout "$1.key" -out "$1.pem" \
    -addext 'basicConstraints=critical,CA:TRUE' -addext 'keyUsage=critical,keyCertSign,cRLSign' 2>/dev/null
}
issue() { # issue NAME CN AUTHORITY USAGE
  openssl req -newkey rsa:3072 -nodes -subj "/CN=$2" -keyout "$1.key" -out "$1.csr" 2>/dev/null
  printf 'basicConstraints=critical,CA:FALSE\nkeyUsage=critical,digitalSignature\nextendedKeyUsage=%s\n' "$4" >"$1.ext"
  openssl x509 -req -in "$1.csr" -CA "$3.pem" -CAkey "$3.key" -CAcreateserial -days 30 -extfile "$1.ext" -out "$1.pem" 2>/dev/null
}
authority root "IdleO Test Root"
issue signer "$publisher" root codeSigning
issue other "Somebody Else" root codeSigning
issue tsa "IdleO Test Timestamp" root critical,timeStamping
authority stranger "A Stranger's Root"
issue strange "$publisher" stranger codeSigning

# The token: the key and certificate are inside it, and only its PIN lets anything sign.
mkdir tokens
printf 'directories.tokendir = %s/tokens\nobjectstore.backend = file\nlog.level = ERROR\n' "$work" >softhsm.conf
export SOFTHSM2_CONF="$work/softhsm.conf"
module="$(find /usr/lib -name libsofthsm2.so | head -1)"
pin=73519042
softhsm2-util --init-token --free --label idleo --so-pin 1234567890 --pin "$pin" >/dev/null
softhsm2-util --import signer.key --token idleo --label signer --id 01 --pin "$pin" >/dev/null
openssl x509 -in signer.pem -outform der -out signer.der
pkcs11-tool --module "$module" --token-label idleo --login --pin "$pin" --write-object signer.der --type cert \
  --id 01 --label signer >/dev/null 2>&1
rm signer.key
printf '%s' "$pin" >pin

# A timestamp server (RFC 3161) on this machine.
cat >tsa.cnf <<EOF
[tsa]
default_tsa = tsa_config
[tsa_config]
serial = $work/tsa.serial
signer_cert = $work/tsa.pem
signer_key = $work/tsa.key
certs = $work/root.pem
signer_digest = sha256
default_policy = 1.2.3.4.1
digests = sha256
EOF
echo 01 >tsa.serial
cat >tsa.py <<'EOF'
import http.server, subprocess
class Timestamp(http.server.BaseHTTPRequestHandler):
    def do_POST(self):
        open("query", "wb").write(self.rfile.read(int(self.headers["Content-Length"])))
        subprocess.run(["openssl", "ts", "-reply", "-config", "tsa.cnf", "-queryfile", "query", "-out", "reply"],
                       check=True, capture_output=True)
        body = open("reply", "rb").read()
        self.send_response(200)
        self.send_header("Content-Type", "application/timestamp-reply")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)
    def log_message(self, *args):
        pass
http.server.HTTPServer(("127.0.0.1", 8318), Timestamp).serve_forever()
EOF
python3 tsa.py &
tsa_process=$!
trap 'kill $tsa_process 2>/dev/null || true' EXIT
for _ in $(seq 1 50); do (exec 3<>/dev/tcp/127.0.0.1/8318) 2>/dev/null && break; sleep 0.1; done

# A real program and a real DLL for Windows.
echo 'int main(void) { return 0; }' >program.c
echo '__declspec(dllexport) int helper(void) { return 1; }' >helper.c
mkdir built
x86_64-w64-mingw32-gcc -O2 program.c -o built/idleo-agent.exe
x86_64-w64-mingw32-gcc -O2 -shared helper.c -o built/helper.dll
cp built/idleo-agent.exe unsigned.exe
echo 'not a program' >built/LICENSE.txt

export IDLEO_SIGN_WITH=token IDLEO_SIGN_PKCS11="$module" IDLEO_SIGN_PIN_FILE="$work/pin" IDLEO_SIGN_PUBLISHER="$publisher"
export IDLEO_SIGN_TSA=http://127.0.0.1:8318 IDLEO_SIGN_ROOTS="$work/root.pem"
IDLEO_SIGN_SLOT="$(softhsm2-util --show-slots | awk '/^Slot /{slot++} /Label: *idleo/{print slot-1; exit}')"
export IDLEO_SIGN_SLOT

refuses "an unsigned program is refused" "isn't signed" "$sign" --check built
accepts "the token signs every program and DLL, timestamped" "$sign" built
grep -q 'checked helper.dll' out.log && grep -q 'checked idleo-agent.exe' out.log || fail "both were checked"
accepts "the signed folder passes the check" "$sign" --check built
(cd built && zip -q ../app.zip idleo-agent.exe helper.dll LICENSE.txt)
accepts "the zip of them passes the check" "$sign" --check app.zip
IDLEO_SIGN_PIN_FILE="$work/wrong-pin"
echo 00000000 >wrong-pin
cp unsigned.exe again.exe
mkdir again && mv again.exe again/
refuses "a wrong PIN signs nothing" "PIN" "$sign" again
cmp -s again/again.exe unsigned.exe || fail "the program was changed"
export IDLEO_SIGN_PIN_FILE="$work/pin"

mkdir mixed && cp built/idleo-agent.exe mixed/ && cp unsigned.exe mixed/helper.dll
(cd mixed && zip -q ../mixed.zip idleo-agent.exe helper.dll)
refuses "a zip with one unsigned DLL is refused" "helper.dll isn't signed" "$sign" --check mixed.zip
cp unsigned.exe hidden.dat
refuses "an unsigned program is found whatever it is called" "hidden.dat isn't signed" "$sign" --check hidden.dat

cp built/idleo-agent.exe changed.exe
printf 'X' | dd of=changed.exe bs=1 seek=1500 conv=notrunc 2>/dev/null
refuses "a program changed after signing is refused" "isn't signed, was changed" "$sign" --check changed.exe

by() { osslsigncode sign -certs "$1.pem" -key "$1.key" -h sha256 "${@:4}" -in "$2" -out "$3" >/dev/null 2>&1; }
by other unsigned.exe other.exe -ts http://127.0.0.1:8318
refuses "another publisher's certificate is refused" "isn't signed by $publisher" "$sign" --check other.exe
by strange unsigned.exe strange.exe -ts http://127.0.0.1:8318
refuses "a certificate from an authority not trusted is refused" "isn't trusted" "$sign" --check strange.exe
issue unstamped "$publisher" root codeSigning
by unstamped unsigned.exe unstamped.exe
refuses "a signature without a timestamp is refused" "no timestamp" "$sign" --check unstamped.exe

refuses "a setting other than token or cloud is refused" "token or cloud" env IDLEO_SIGN_WITH=file "$sign" built
refuses "signing without the publisher's name is refused" "IDLEO_SIGN_PUBLISHER" env IDLEO_SIGN_PUBLISHER= "$sign" built
cp unsigned.exe plain.exe && mkdir plain && mv plain.exe plain/
accepts "with no certificate, programs are left unsigned" env IDLEO_SIGN_WITH= "$sign" plain
grep -q 'Unsigned: Windows SmartScreen will warn' out.log && cmp -s plain/plain.exe unsigned.exe || fail "it said so and changed nothing"

# The cloud route: the same command with the service's storetype and its own timestamp server. No service can be reached
# from here, so a stand-in records what jsign would be given.
mkdir stand-in
printf '#!/bin/sh\nprintf "%%s\\n" "$@" >%s/asked\necho "stand-in signer" >&2\nexit 1\n' "$work" >stand-in/jsign && chmod +x stand-in/jsign
echo 'someone@example.com|TESTSEED' >cloud-secret
refuses "the cloud route calls the service's own signer" "stand-in signer" env PATH="$work/stand-in:$PATH" IDLEO_SIGN_WITH=cloud \
  IDLEO_SIGN_SERVICE=CERTUMCLOUD IDLEO_SIGN_SECRET_FILE="$work/cloud-secret" IDLEO_SIGN_TSA= "$sign" plain
grep -qx CERTUMCLOUD asked && grep -qx "file:$work/cloud-secret" asked && grep -qx 'http://time.certum.pl' asked &&
  ! grep -q TESTSEED asked || fail "what it was given"
pass "with the storetype, the secret by file (never on the command line) and Certum's timestamp server"

echo "sign-windows-test: $passed checks passed"
