#!/usr/bin/env bash
# Re-fetch the vendored viewer libraries from their upstreams.
# Gander Office only: the Office renderers. pdf.js, marked, DOMPurify and KaTeX
# served formats this fork does not open and are not fetched.
# See docs/VENDORED.md for the provenance table.
set -euo pipefail

LIB="$(cd "$(dirname "$0")/.." && pwd)/app/src/main/assets/viewer/lib"
mkdir -p "$LIB/pptx"

get() { curl -sfL --retry 2 -o "$LIB/$1" "$2" && echo "fetched $1"; }

get jszip3.min.js       "https://cdnjs.cloudflare.com/ajax/libs/jszip/3.10.1/jszip.min.js"
# Pinned. Unpinned, this took whatever was latest, which on the first fetch was
# 0.4.0 while every record said 0.3.x, and a later run would have swapped the
# library silently.
get docx-preview.min.js "https://cdn.jsdelivr.net/npm/docx-preview@0.4.1/dist/docx-preview.min.js"
get xlsx.full.min.js    "https://cdn.sheetjs.com/xlsx-0.20.3/package/dist/xlsx.full.min.js"

# emf-converter draws Windows metafiles (WMF and EMF), the format of many diagrams and equations
# in older decks, which no browser draws (#100). Only its browser build and the parts that build
# loads for every metafile ship, 210 KB under gzip of the build's 730. The rest it loads only for some
# pictures, such as a CMYK JPEG or a Korean font name, and a picture that asks for a part
# left out keeps its box, as every metafile had before. The part names carry a hash that
# changes with each release, so a new version means measuring again (docs/VENDORED.md).
EMF_VER="5.0.16"
EMF_TMP="$(mktemp -d)"
curl -sfL --retry 2 "https://registry.npmjs.org/emf-converter/-/emf-converter-$EMF_VER.tgz" \
  | tar xz -C "$EMF_TMP"
rm -rf "$LIB/emf"
mkdir -p "$LIB/emf/browser-chunks"
for f in browser.mjs browser-chunks/chunk-6M4YGIQZ.mjs browser-chunks/chunk-AKFBI6HO.mjs \
         browser-chunks/chunk-B73K37N6.mjs browser-chunks/chunk-DOQZZ5LA.mjs \
         browser-chunks/chunk-GB3YMP7Z.mjs browser-chunks/chunk-PO4H7QFT.mjs \
         browser-chunks/chunk-VQRM3TC4.mjs browser-chunks/chunk-VSFHXEGM.mjs \
         browser-chunks/svg-context-MQL34HRH.mjs browser-chunks/png-encoder-J4262WS7.mjs; do
  cp "$EMF_TMP/package/dist/$f" "$LIB/emf/$f"
done
cp "$EMF_TMP/package/LICENSE" "$EMF_TMP/package/THIRD_PARTY_NOTICES" "$LIB/emf/"
rm -rf "$EMF_TMP"
echo "fetched emf/ (emf-converter $EMF_VER)"

# Pinned to the release Gander ships. master is PPTXjs 2.0 since November 2026, a rewrite
# without js/pptxjs.js, so fetching from it found nothing to patch.
P="https://cdn.jsdelivr.net/gh/meshesha/PPTXjs@v1.21.1"
get pptx/jquery.min.js  "$P/js/jquery-1.11.3.min.js"
get pptx/jszip2.min.js  "$P/js/jszip.min.js"
get pptx/filereader.js  "$P/js/filereader.js"
get pptx/d3.min.js      "$P/js/d3.min.js"
get pptx/nv.d3.min.js   "$P/js/nv.d3.min.js"
get pptx/pptxjs.js      "$P/js/pptxjs.js"
# Gander's fifteen changes to PPTXjs, each told in docs/VENDORED.md.
# patch stops this script if upstream's file has moved under it, rather than the change
# going quietly: on a line of its own, since set -e lets a command fail unnoticed on the
# left of &&.
patch -s "$LIB/pptx/pptxjs.js" < "$(dirname "$0")/pptxjs.patch"
echo "patched pptx/pptxjs.js"
# Not upstream's dingbat.js: pptx.js makes PPTXjs's Wingdings 2 and 3 table itself (docs/VENDORED.md).
get pptx/pptxjs.css     "$P/css/pptxjs.css"
get pptx/nv.d3.min.css  "$P/css/nv.d3.min.css"

echo "done"
