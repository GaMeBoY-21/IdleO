#!/usr/bin/env bash
# Cuts the fonts the control plane's PDFs use for what Inter hasn't got (PdfText, ADR 0066): Google's Noto Sans, one file a script,
# at its regular weight, with the rules each script needs to be joined up. A document embeds only the letters it uses.
#   - India's scripts, Sinhala, Arabic, Hebrew and Thai, whole;
#   - Chinese: every Han character Noto Sans SC has, simplified and traditional;
#   - Japanese: kana, and the kanji of JIS X 0208 and 0213's first three levels in their Japanese forms;
#   - Korean: every Hangul syllable.
# The sources are the google/fonts repository at a pinned commit (SIL Open Font License 1.1, copied beside them). Inter's are cut by
# web/scripts/subset-font.sh. Needs Python's fonttools (pip install fonttools). Run it only to change them: the output is committed.
#
#   scripts/fonts/pdf-fonts.sh [folder of already downloaded sources]
set -euo pipefail
cd "$(dirname "$0")/../.."
commit=a4c0b21f839d7ac65a7d8b49eb81bddd110774a3
base="https://raw.githubusercontent.com/google/fonts/$commit/ofl"
out=control-plane/src/main/resources/fonts
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
sources="${1:-$work}"

cut() { # family, the source's axes, what to keep of them, characters (all of them when not given)
  local folder file="$1.ttf"
  folder="$(tr '[:upper:]' '[:lower:]' <<<"$1")"
  [[ -s "$sources/$file" ]] || curl -fsSL -o "$sources/$file" "$base/$folder/$1%5B$2%5D.ttf"
  python3 -m fontTools.varLib.instancer "$sources/$file" $3 -o "$work/instance.ttf" -q
  python3 -m fontTools.subset "$work/instance.ttf" --unicodes="${4:-*}" --layout-features='*' --glyph-names --no-hinting \
    --notdef-outline --output-file="$out/$1.ttf"
}

for script in Devanagari Bengali Gurmukhi Gujarati Oriya Tamil Telugu Kannada Malayalam Sinhala Arabic Hebrew Thai; do
  cut "NotoSans$script" wdth,wght "wdth=100 wght=400"
done
cut NotoSansMeeteiMayek wght wght=400
cut NotoSansOlChiki wght wght=400

# What each of these is for; the rest is another's. Their vertical and stylistic forms aren't used.
cut NotoSansSC wght wght=400 "U+3000-303F,U+3100-312F,U+31A0-31BF,U+31C0-31E3,U+3400-4DBF,U+4E00-9FFF,U+F900-FAFF,U+FF00-FFEF,U+20000-2FFFF"
kanji="$(python3 - <<'PY'
found = set()
for codec in ("euc_jis_2004",):
    for lead in range(0xA1, 0xFF):
        for trail in range(0xA1, 0xFF):
            try:
                text = bytes((lead, trail)).decode(codec)
            except UnicodeDecodeError:
                continue
            found.update(ord(c) for c in text)
print(",".join(f"U+{c:04X}" for c in sorted(found) if c >= 0x2E80))
PY
)"
cut NotoSansJP wght wght=400 "U+3000-30FF,U+31F0-31FF,U+FF00-FFEF,$kanji"
cut NotoSansKR wght wght=400 "U+1100-11FF,U+3000-303F,U+3130-318F,U+A960-A97F,U+AC00-D7FF"

curl -fsSL -o "$out/LICENSE-NotoSans.txt" "$base/notosansdevanagari/OFL.txt"
ls -l "$out"
