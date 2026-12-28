// The app's releases (ADR 0094, docs/site/releases/): each one's signed manifest and hashes, as scripts/release/publish.sh
// wrote them and the product owner committed them. The build refuses a record that isn't what was signed: a manifest the
// release key didn't sign, a list of hashes without the manifest's own, a folder named for another version.
import { createPublicKey, verify } from "node:crypto";
import { existsSync, readdirSync, readFileSync } from "node:fs";
import { join } from "node:path";
import { brand } from "../../src/brand/brand.ts";
import type { Release } from "../../src/site/context.ts";
import { RELEASE_KEY, releasePath, SECURITY } from "../../src/site/paths.ts";
import { toHtml, withProductName } from "./docs.ts";

/** What comes before the 32 bytes of an Ed25519 public key in the form OpenSSL and Node read (RFC 8410). */
const SPKI = Buffer.from("302a300506032b6570032100", "hex");

/** What a release's page says (ADR 0094): what changed, every file's SHA-256, and three lines on checking them. */
function body(version: string, notes: string, sums: string): string {
  const folder = releasePath(version);
  return toHtml(`## What changed

${notes}

## Files

The SHA-256 of every file of this release:

\`\`\`text
${sums}
\`\`\`

The signed list of this release: [latest.json](${folder}latest.json), its [signature](${folder}latest.json.sig) and [SHA256SUMS](${folder}SHA256SUMS).

## Check your download

1. In Windows PowerShell, in the folder with the file, run \`Get-FileHash .\\${brand.name}-Setup.exe\`.
2. The result must be the SHA-256 above for that file. If it isn't, delete the file and [tell us](${SECURITY}).
3. To check the list itself, get our [release key](${RELEASE_KEY}) and, with OpenSSL 3, run the two lines below in the folder with the list.

\`\`\`bash
openssl base64 -d -A -in latest.json.sig -out latest.sig
openssl pkeyutl -verify -pubin -inkey release-key.pem -rawin -in latest.json -sigfile latest.sig
\`\`\`
`);
}

/** The release key as a PEM file, from agent/release-keys/release.pub. */
export function releaseKey(publicKeyFile: string): string {
  const raw = Buffer.from(readFileSync(publicKeyFile, "utf8").trim(), "base64");
  if (raw.length !== 32) {
    return "";
  }
  return createPublicKey({ key: Buffer.concat([SPKI, raw]), format: "der", type: "spki" })
    .export({ format: "pem", type: "spki" })
    .toString();
}

function release(directory: string, version: string, key: string): Release {
  const folder = join(directory, version);
  const fail = (why: string): never => {
    throw new Error(`docs/site/releases/${version}: ${why}`);
  };
  const read = (name: string) => readFileSync(join(folder, name));
  const manifest = read("latest.json");
  const signature = read("latest.json.sig").toString("utf8").trim();
  if (!key || !verify(null, manifest, key, Buffer.from(signature, "base64"))) {
    fail("latest.json isn't signed by the release key");
  }
  const signed = JSON.parse(manifest.toString("utf8")) as {
    version: string;
    app: { sha256: string };
    distro: { sha256: string };
    setup: { sha256: string };
  };
  if (signed.version !== version) {
    fail(`latest.json is version ${signed.version}`);
  }
  const files = read("SHA256SUMS")
    .toString("utf8")
    .trim()
    .split("\n")
    .map((line) => {
      const [, sha256, name] = /^([0-9a-f]{64}) {2}(\S+)$/.exec(line) ?? fail(`SHA256SUMS: ${line}`);
      return { name: name!, sha256: sha256! };
    });
  const listed = new Set(files.map((file) => file.sha256));
  for (const part of [signed.app, signed.distro, signed.setup]) {
    if (!listed.has(part.sha256)) {
      fail("SHA256SUMS doesn't list what latest.json names");
    }
  }
  const sums = files.map((file) => `${file.sha256}  ${file.name}`).join("\n");
  return {
    version,
    released: read("released").toString("utf8").trim(),
    html: body(version, withProductName(read("notes.md").toString("utf8").trim()), sums),
    files,
    manifest: manifest.toString("base64"),
    signature,
  };
}

/** Every published release, newest first. A folder with only its notes is one not published yet. */
export function releases(directory: string, publicKeyFile: string): Release[] {
  if (!existsSync(directory)) {
    return [];
  }
  const key = releaseKey(publicKeyFile);
  const number = (version: string) => version.split(".").map(Number);
  return readdirSync(directory, { withFileTypes: true })
    .filter((entry) => entry.isDirectory() && existsSync(join(directory, entry.name, "latest.json")))
    .map((entry) => release(directory, entry.name, key))
    .sort((a, b) => {
      const [x, y] = [number(a.version), number(b.version)];
      return y[0]! - x[0]! || y[1]! - x[1]! || y[2]! - x[2]!;
    });
}
