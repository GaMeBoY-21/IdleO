#!/usr/bin/env bash
# Cuts the app's font files (web/DESIGN.md "Typography"): Latin (Basic Latin, Latin-1), the punctuation, arrows,
# minus and almost-equal signs we use, and the rupee sign; tabular figures kept.
#   - Inter, one variable file for weights 400 to 700 at its 14 px optical size, and its accented letters as a second;
#     Inter Display (its 32 px optical size) at 600, for the marketing pages' headlines.
#   - JetBrains Mono, weight 400, for logs.
# The sources are the google/fonts repository at a pinned commit (SIL Open Font License 1.1, copied beside each file).
# Needs Python's fonttools and brotli (pip install fonttools brotli). Run it only to change the subset; the output is
# committed.
set -euo pipefail
cd "$(dirname "$0")/.."
commit=a4c0b21f839d7ac65a7d8b49eb81bddd110774a3
base="https://raw.githubusercontent.com/google/fonts/$commit/ofl"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
# The first screen's file holds Basic Latin and the few signs we use; Inter's accented letters are a second file the
# browser fetches only for a page that has one (unicode-range in src/design/tokens.ts keeps the two in step).
basic="U+0020-007E,U+00A0,U+00A7,U+00A9,U+00B0,U+00B7,U+00D7,U+2013-2014,U+2018-201D,U+2022,U+2026,U+20B9,U+2190-2193,U+2212,U+2248"
accents="U+00A1-00A6,U+00A8,U+00AA-00AF,U+00B1-00B6,U+00B8-00D6,U+00D8-00FF"
unicodes="$basic,$accents"
# No ligatures or contextual alternates: they cost 2.7 KB of the first screen's budget and change nothing we draw.
features="kern,tnum,case,ccmp,locl,mark,mkmk"
mkdir -p public/fonts

fetch() { curl -fsSL -o "$work/$2" "$base/$1/$3"; }
cut() { # source, axes, output, characters, layout features
  python3 -m fontTools.varLib.instancer "$work/$1" $2 -o "$work/instance.ttf" -q
  python3 -m fontTools.subset "$work/instance.ttf" --unicodes="${4:-$basic}" --layout-features="${5:-$features}" \
    --flavor=woff2 --output-file="public/fonts/$3"
}

fetch inter inter.ttf 'Inter%5Bopsz,wght%5D.ttf'
fetch inter OFL-Inter.txt OFL.txt
fetch jetbrainsmono jbmono.ttf 'JetBrainsMono%5Bwght%5D.ttf'
fetch jetbrainsmono OFL-JetBrainsMono.txt OFL.txt

cut inter.ttf "opsz=14 wght=400:700" inter-400-700.woff2
cut inter.ttf "opsz=14 wght=400:700" inter-400-700-latin1.woff2 "$accents"
# Inter Display, the marketing pages' headlines (web/DESIGN.md "Marketing expression"): its 32 px optical size at 600, only
# letters, figures and a headline's punctuation, kerned; small enough to preload beside Inter.
display="U+0020-002F,U+0030-003F,U+0041-005A,U+0061-007A,U+00A0,U+2013-2014,U+2018-2019,U+201C-201D,U+20B9"
cut inter.ttf "opsz=32 wght=600" inter-display-600.woff2 "$display" "kern"
cut jbmono.ttf "wght=400" jetbrains-mono-400.woff2 "$unicodes" "$features,liga,calt" # the logs keep the font's own ligatures

# The control plane's PDFs (PdfStyle): Inter at 400 and 700 as plain TrueType, with the letters names and addresses in Europe
# are written in and every currency sign (ADR 0066). A PDF embeds only the letters it uses.
printed="$unicodes,U+0100-024F,U+0300-036F,U+0370-03FF,U+0400-045F,U+0490-0491,U+1E00-1EFF,U+201E-2020,U+2030,U+2039-203A,U+20A0-20C0"
pdf_fonts=../control-plane/src/main/resources/fonts
for face in "400 Regular" "700 Bold"; do
  read -r weight style <<<"$face"
  python3 -m fontTools.varLib.instancer "$work/inter.ttf" opsz=14 "wght=$weight" --update-name-table -o "$work/instance.ttf" -q
  python3 -m fontTools.subset "$work/instance.ttf" --unicodes="$printed" --layout-features="$features" \
    --output-file="$pdf_fonts/Inter-$style.ttf"
done
cp "$work/OFL-Inter.txt" "$pdf_fonts/LICENSE-Inter.txt"

cp "$work/OFL-Inter.txt" public/fonts/LICENSE-Inter.txt
cp "$work/OFL-JetBrainsMono.txt" public/fonts/LICENSE-JetBrainsMono.txt
ls -l public/fonts
