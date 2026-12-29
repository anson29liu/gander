# Vendored viewer libraries

Gander Office renders Word, Excel and PowerPoint with open source JavaScript
libraries bundled under `app/src/main/assets/viewer/lib/`. They are vendored
(not fetched at runtime) because documents are read offline; the app's only
network use is the manual update check, which fetches no library.

`scripts/fetch-viewer-libs.sh` re-downloads every file below from its upstream.

This table is the provenance record. The *shipped* notice is
`app/src/main/assets/licences.md`, reachable from the app's About dialog, and it
carries the full licence texts because Apache-2.0 §4(a) and the MIT and BSD
notice clauses require them to travel with the binary rather than sit in a repo.
Adding, dropping or upgrading a library here means editing that file in the same
commit.

| File | Project | Version | License | Upstream |
| --- | --- | --- | --- | --- |
| `jszip3.min.js` | JSZip | 3.10.1 | MIT or GPL-3.0 dual | https://github.com/Stuk/jszip |
| `docx-preview.min.js` | docx-preview | 0.4.1 | Apache-2.0 | https://github.com/VolodymyrBaydalka/docxjs |
| `xlsx.full.min.js` | SheetJS Community Edition | 0.20.3 | Apache-2.0 | https://git.sheetjs.com/sheetjs/sheetjs |
| `pptx/pptxjs.js` | PPTXjs | 1.21.1, with twelve changes (below) | MIT | https://github.com/meshesha/PPTXjs |
| `pptx/filereader.js` | FileReader.js (PPTXjs bundle) | 0.99 | MIT | https://github.com/meshesha/PPTXjs |
| `pptx/jquery.min.js` | jQuery | 1.11.3 | MIT | https://github.com/jquery/jquery |
| `pptx/jszip2.min.js` | JSZip 2 (PPTXjs bundle) | 2.4.0 | MIT or GPL-3.0 dual | https://github.com/meshesha/PPTXjs |
| `pptx/d3.min.js` | D3 | 3.5.10 | BSD-3-Clause | https://github.com/d3/d3 |
| `pptx/nv.d3.min.js` | NVD3 | 1.8.1-dev | Apache-2.0 | https://github.com/novus/nvd3 |
| `pptx/pptxjs.css`, `pptx/nv.d3.min.css` | PPTXjs / NVD3 styles | see above | see above | see above |
| `emf/browser.mjs`, `emf/browser-chunks/chunk-6M4YGIQZ.mjs`, `emf/browser-chunks/chunk-AKFBI6HO.mjs`, `emf/browser-chunks/chunk-B73K37N6.mjs`, `emf/browser-chunks/chunk-DOQZZ5LA.mjs`, `emf/browser-chunks/chunk-GB3YMP7Z.mjs`, `emf/browser-chunks/chunk-PO4H7QFT.mjs`, `emf/browser-chunks/chunk-VQRM3TC4.mjs`, `emf/browser-chunks/chunk-VSFHXEGM.mjs`, `emf/browser-chunks/svg-context-MQL34HRH.mjs`, `emf/browser-chunks/png-encoder-J4262WS7.mjs` | emf-converter (browser build, 11 of its 27 files) | 5.0.16 | Apache-2.0 | https://github.com/ChristopherVR/emf-converter |
| `emf/LICENSE`, `emf/THIRD_PARTY_NOTICES` | emf-converter's licence and its bundled decoders' notices | 5.0.16 | see above | see above |

## The Word floor

`docx.html` shows a card when the WebView is too old for the library that draws
it: below Chromium 80 for docx-preview, which is
`DOCX_PREVIEW_MIN_CHROMIUM_MAJOR` in
`app/src/main/java/com/arjun/gander/WebViewFloor.kt`. Until issue #31 it had no
floor, and on WebView 64 a .docx said "docx is not defined".

The library publishes no minimum, so the number is a measurement, and a
measurement is of one file. `VendoredLibsTest` pins the SHA-256 of the files
the page loads, JSZip included, and fails when a refetch changes one. Measure
the new file before updating its fingerprint:

    node scripts/js-floor.mjs app/src/main/assets/viewer/lib/docx-preview.min.js

It lists every construct newer than ES2015 with the Chromium that shipped it,
which is exact, and the newer runtime names the file mentions, which are only
candidates: a name in the file is not a call every document makes. JSZip
parses as ES2015 and reaches for newer names only behind `typeof` checks, so
it sets no floor today.

## Before upgrading docx-preview

docx-preview stays as upstream ships it, so `docx.js`, `docx-pages.js` and `docx-lines.js`
change it from outside, through the `h` option, which it calls as the renderer's own method.
From there they replace fourteen renderer methods by name: `renderRun` (subscript runs drawn
twice, docxjs#233, and the page-number fields), `splitBySection`, `groupByPageBreaks`,
`createPageElement`, `renderHeaderFooter`, `renderParagraph` and `renderTableRow` (Word's own
pages, issue #47), `renderText` and `createSectionContent` (measured pages, issue #55),
`refreshTabStops` (tabs lined up when Gander says, not on docx-preview's timer, with the page
laid out once for each tab a paragraph holds rather than once a tab, and again, a tab at a
time, for the paragraphs a float moved), `renderFootnoteReference`
and `renderNotes` (footnotes numbered through the document, each listed once), `styleToString`
(lines as Word sets them), and `renderTableCell` (a cell whose text direction is `lrTb`, Word's
plain left-to-right text, drawn on its side). They call two more as they are: `findStyle`, for
a paragraph's style and the styles it is `basedOn`, and `isPageBreakSection`, for whether a
continuous section still starts a page. `docx.js` also replaces one method of the parsed
document, `loadDocumentImage`, to draw Windows metafiles (#100), and calls `getPathById`,
`documentPart` and `_package.load` inside it; and it relies on docx-preview reading a VML
picture only inside a `w:pict`, which is why it turns each `w:object` into one before parsing.
The names survive minification. Check that each still exists in a new file, with the same
arguments, before upgrading; `test_docx.py` fails if the metafile drawing stops working.

Then read upstream's changes method by method. `splitBySection`, `groupByPageBreaks` and
`refreshTabStops` are replaced whole and never call upstream's, so a fix inside them never
reaches Gander: 0.4.1's fix for a paragraph's own "page break before" was one, and
`splitPieces` in `docx-pages.js` already did the same. The other eleven call upstream's, so a
fix inside them does reach Gander: 0.4.1's fix in `renderHeaderFooter`, which draws an even
page's own header only when the file asks for different odd and even pages, was one.

The tab pass is upstream's, copied. `vwTabPlan` and `vwSetTab` in `docx-pages.js` are its
`updateTabStop` (minified to `We`), cut where it stops reading and starts writing, and
`vwPointsPerPixel` is the probe its pass measures points with, so a change upstream makes to
how a tab is lined up has to be copied by hand. The copy makes one change: a right or centred
tab with nothing drawn after it, as at the end of a contents line, is placed from its own end
and never narrower than nothing, where upstream read the empty range after it as a box at the
page's left edge and drew the tab past its line. The copy also reads in a different order:
upstream reads each tab after every tab before it is set, where `vwLineUpTabs` reads one tab
of every paragraph before any moves, so where the page holds a float, beside which a paragraph's
growth moves the lines below it, it reads the page once more after its rounds and lines up the
paragraphs the float moved one at a time, as upstream reads them. The replacement reads the renderer's `currentTabs`,
each with its `span` and its paragraph's `stops`, each stop's `position`, `leader` and `style`,
and `defaultTabSize`, and finds what upstream floats by the inline `float` it sets on an
anchored drawing, a drop cap and a floating table. `test_docx_pages.py` fails if the copy and
upstream's pass line up a file's other tabs differently, beside a float too.

Two of them lean on how upstream's work inside. `renderNotes(ids, map)` lists the notes of
`ids` that `map` holds, in that order, returns the list for its caller to add, and is told
footnotes from endnotes by `map` being the renderer's `footnoteMap`. And `vwPages.pageRoom`
calls `createPageElement` and `renderHeaderFooter` itself, with the renderer's `className`,
to draw a page out of sight and measure the room it leaves.

`docx-lines.js` also rewrites the style objects `h` receives for `p` and `span`, so it reads
the three forms `parseSpacing` writes for `line-height`: a bare number for "auto",
`calc(100% + <length>)` for "atLeast" and a length for "exact". It reads the theme's fonts
from the `--docx-<name>-font` properties `renderTheme` writes, the paragraph mark's
`runProps.fontSize`, and the class `processStyleName` gives a style, `docx_` and its id.
`docx.js` draws through `parseAsync` and `renderDocument`, the two halves of `renderAsync`,
with `keepOrigin` set, so that `docx-lines.js` reads `contextualSpacing` from the styles
part's `_xmlDocument` rather than parsing `styles.xml` again, then clears every part's in
`document.parts`. `test_docx_lines.py` fails if any of these change shape.

They also read the shapes of the parsed document: a break whose `break` is
`"lastRenderedPageBreak"`, a run's `fieldRun` with `complexField` (by `charType`) and
`instruction` children, a paragraph's `sectionProps`, `styleName`, `pageBreakBefore`,
`keepNext` and `keepLines`, a style's `paragraphProps` and `basedOn`, a section's `type`,
`headerRefs` and `footerRefs` (each by its `type`), `pageNumber.start`, `pageNumber.format`
and `columns.numberOfColumns`, a row's `isHeader`, which is null for Word's
`<w:tblHeader/>`, and the page count Word saved, `document.extendedPropsPart.props.pages`.
For measured pages, `vwNumberModel` walks `documentPart.body` by each node's `type` and
`children`, and `vwAddTurns` writes runs holding that break into the parsed document before
it is drawn again, so docx-preview has to draw nodes it did not parse. The rest of a
paragraph a page cuts in two gets a `className`, which docx-preview draws as its class.
`test_docx_pages.py` fails if the pages stop splitting or numbering, or if a file that does
not ask for different odd and even pages shows its even-page header. Once upstream releases
the fix for #233 (PR #234), `drawRunsOnce` can go.

Print leans on how docx-preview lays out a page. `renderHeaderFooter` sets the footer in
the bottom margin with a negative `margin-bottom`, `calc(<footer> - <bottom>)` from the
section's `pageMargins`, and docx-preview's own stylesheet makes each page a flex column
whose `article` has `margin-bottom: auto`, which holds the footer at the foot of the page.
`vwPrintFooters` in `docx.js` reads that margin to give the page, in print, the part of its
bottom margin the footer reaches into. `test_print.py` fails if a Word page with a footer
prints on two sheets, or if its footer moves in print.

`test_docx.py` fails if a cell set `lrTb` is drawn vertical, or a cell set `tbRl` or `btLr`
is not. `drawLrTbAcross` can go once a release reads `lrTb` as horizontal text; 0.4.1,
which is upstream's c533f38 (21 September 2026), still reads it as vertical.

## emf-converter

emf-converter draws the Windows metafiles, WMF and EMF, that no browser draws (#100): diagrams
pasted from older programs, charts from MSGraph and formulas from Office's old equation editor,
all common in older decks and documents. `metafile.js` loads it the first time a page meets
one. `pptx.js` puts each such picture back drawn as SVG; `docx.js` draws one where docx-preview
fetches it (`vwWordMetafiles`), and turns each `w:object`, such as an old equation, into the
`w:pict` docx-preview reads (`vwWordObjectsAsPictures`); `prose-draw.js` draws one in a `.doc`,
`.odt` or `.rtf`, inflating the deflated ones Word 97 keeps (`vwProseMetafile`); and `xlsx.js`
draws one where a sheet anchors it (`vwSheetMetafile`).

It was chosen on 15 December 2026 against the other renderers in JavaScript, each run on the
36 metafiles in Apache POI's test decks and compared with LibreOffice 25.2's drawing of each.
It came within 0.8 of LibreOffice's picture on 18, wmf-emf-renderer 0.2.1 on 9 and rtf.js's
WMFJS and EMFJS 3.0.9 on 6. wmf-emf-renderer drew a file's own pictures as grey squares, and
rtf.js cut text short and has had no release since 2022. emf-renderer 0.1.0 reads no WMF, and
@s8fy/emf2svg is not open source. Java's wmf2svg was not tried.

Only the browser build and the parts it loads for every metafile ship, 210 KB under gzip of
the build's 730. Every one of the 36 loaded the same nine parts besides the build itself and
none of the rest, which it loads for some pictures only: a CMYK JPEG, a WebP, a TIFF, a Korean font name, a font passed
to it, or EMF+ colour curves. A picture that asks for a part left out fails, and keeps its box.
The PNG encoder ships too, 124 bytes that hand on a part already there, for an EMF+ picture
drawn with an effect.
The parts' names carry a hash that changes with each release, so upgrading means running a
deck of metafiles again and listing what it asks for, before changing the list in
`fetch-viewer-libs.sh`.

It parses from Chromium 80, by `scripts/js-floor.mjs`. `metafile.js` loads it with `import()`
from a module of its own, `metafile.mjs`, added only on an engine that has `import()`, so that
an older engine's parser never reaches `window.onerror`, where its complaint would put the
error card up over the deck. Below 80 the import fails, and the pictures keep their boxes.
`test_pptx.py` checks both.

## PPTXjs's fifteen changes

`pptx/pptxjs.js` is upstream's 1.21.1 with fifteen changes, all in `scripts/pptxjs.patch`, which
`fetch-viewer-libs.sh` applies after each fetch, stopping if upstream's file has moved under
it. Everything else is still put right from outside, in `pptx.js`, as the package opens.

The first is two catches added for issue #48, each marked `Gander, #48`. One is in
`processNodesInSlide`, which every shape comes through, a group's members and a layout's or
master's included; the other is around each chart nv.d3 draws once the slides are built. A
shape or chart PPTXjs throws on is left out and the rest of the deck drawn, where the throw
put the error card up in place of every slide, and `window.vwLeftOut` lists what was left
out. The first catch keeps the shape's place as an empty block marked with what it was
(`missingPlace`), and the second marks the chart's own box, so that `pptx.js` can put a box
there saying what is missing. `test_pptx.py` fails if either catch goes, or either mark.

The second, marked `Gander:`, is `base64ArrayBuffer`, which writes each picture out as the
text of a data: URL. Upstream added four characters at a time, so each picture became a chain
of short strings, and PPTXjs holds every slide's pictures before it draws any. A deck of
photos then needed many times its pictures' size in memory, and the viewer crashed on phones
with little of it. Gander's version hands the bytes to `btoa` in 32 KB pieces and returns the
same text. `test_pptx.py` checks that text against Python's base64, and opens a deck of
photos under a small JavaScript heap.

The third, marked `Gander, #86`, is in how pies are drawn. Upstream drew no doughnut chart, and
named a pie's slices by their numbers in nv.d3's own colours. A doughnut now goes to nv.d3's
pie with its hole, and both are named by their categories. `vwSlices` gives each slice the
fill the deck gives it, else the theme's accents in turn as Office does, and the labels the
chart asks for: percentages, values, names or none.
`test_pptx.py` checks names, fills, holes and labels on `slices.pptx`.

The fourth, marked `Gander:`, is in `genTextBody`. PPTXjs gathers a paragraph's runs and then
its fields, such as a slide number, and put them back in the paragraph's order only when the
paragraph had a line break, so a field came after the words that follow it: "Page 1 of 2" was
drawn "Page  of 21". The runs and fields are now always put in order. `test_pptx.py` checks
`slide-numbers.pptx`.

The fifth, marked `Gander:`, is in `getFontType`. A run's font name goes into a quoted
`style` attribute as the deck gives it, so a crafted name could close the attribute and add
markup or styles of its own. The name now keeps only letters, digits, spaces, dots and
dashes. `test_pptx.py` opens a deck whose font name tries it.

The sixth, marked `Gander, #100`, is in `processGraphicFrameNode`. An embedded object, such as a
formula or a chart pasted from Excel, comes with a picture of itself to show. PowerPoint 2010
and later put that picture in the slide, where PPTXjs draws it, but PowerPoint 2007 put it only
in the slide's VML drawing, where PPTXjs never looked, so such an object was drawn as nothing
at all, with no box either. `vmlObjectPicture` follows the object's `spid` to its shape in the
drawing and the shape's `o:relid` to the picture, and places that where the object is. An
object whose picture cannot be found that way gets the box `missingPlace` gives. Apache POI's
deck `aascu.org_workarea_downloadasset.aspx_id=5864.pptx` shows a chart on its tenth slide this
way. `test_pptx.py` checks `metafiles.pptx`.

The seventh, also marked `Gander, #100`, is a picture's brightness and contrast (`a:lum`),
which upstream left out: `pictureLum` and `pictureLumFilter`, used by `getSvgImagePattern` for
a shape filled with a picture and by `processPicNode` for a picture of its own. Formulas saved
as pictures are often white on a clear ground, which PowerPoint draws black by taking the
brightness to -100%, so they came out white on a white slide: 54 text boxes in the deck of #100.
Each channel goes through one straight line in an SVG filter, Office's own sum as LibreOffice
found it and draws it (`Bitmap::Adjust` with `msoBrightness`, `vcl/source/bitmap/bitmap.cxx`):
half the brightness added before contrast steepens or flattens the channel about its middle,
half after, and only the end held to black and white. That makes -100% black whatever the
picture, keeps Washout (+70% with -70% contrast) pale but visible, and gives slide 53 of the
deck, a scan at -12% and +72%, the white ground LibreOffice gives it. LibreOffice itself leaves
`a:lum` on a shape's fill out, and draws Washout as its own watermark mode. A picture of its
own takes the filter through CSS `filter: url()`, the filter kept beside it in an SVG of no
size. A fill with a duotone keeps upstream's duotone alone. `test_pptx.py` checks the third
slide of `metafiles.pptx`.

The eighth, also marked `Gander, #100`, is a picture's crop (`a:srcRect`), which upstream left
out, so a cropped picture was drawn whole and squeezed into its frame: in the deck of #100,
slide 63 showed one table twice, and slides 14, 15 and 62 the parts cut off. For a picture of
its own, `picCropStyle` draws it as much larger than its frame as the crop takes off, moved so
the part kept fills the frame, and its block clips the rest; a side below 0 leaves a margin, as
in PowerPoint. For a shape filled with a picture, `getSvgImagePattern` does the same inside the
pattern's tile. Those four slides match LibreOffice 25.2's. `test_pptx.py` checks the fourth
slide of `metafiles.pptx`.

The ninth, also marked `Gander, #100`, is in `processGroupSpNode`. A group's members are placed
in the group's own units (`a:chOff`, `a:chExt`), which PowerPoint maps onto the group's place
(`a:off`, `a:ext`). Upstream took the two as the same, so a moved or resized group's members
were drawn unmoved and unscaled. Decks from PowerPoint 97 keep a master's lines in groups of
units hundreds of times smaller than the slide's, which came out a fraction of a pixel long.
`groupInParentSpace` takes each member's place and size into the parent's units before the
group is drawn, and makes the group's own units those, so upstream's code is right as it is;
text and line widths keep their sizes, as in PowerPoint. An equation's picture, in an
`mc:AlternateContent`'s fallback, and an embedded object's, inside its frame, are members too.
Upstream also outlined every group in
red, a mark from its own testing: a dot in the corner of most slides with a group, and around
every slide of the deck of #100, whose master groups are resized. The outline is gone.
`test_pptx.py` checks the fifth slide of `metafiles.pptx`.

The tenth, marked `Gander:`, is in `genChart` and `processSingleMsg`. Upstream read a bar
chart's series and nothing else of it, so every bar chart was drawn as columns side by side:
bars running across came out standing up, stacked bars side by side, and each had nv.d3's own
switch between side by side and stacked over it, which no deck has. The chart's `c:barDir` and
`c:grouping` now choose nv.d3's chart across or up, stacked or not. `vwWhole` gives every
series a point for each category, 0 where a cell is empty or `#N/A`, which nv.d3 needs to stack
them and keeps the categories in order. `vwShares` turns each value of a chart stacked to 100%
into its share of its category's total of absolute values, so 3 and -1 are 75% and -25%. Bars
across list their first category at the foot, as PowerPoint does, unless the category axis, or
the date axis of a deck of dates, is reversed, and their left margin is the widest category
name where nv.d3 leaves 60 px, but no more than half the chart; a name still too long for the room
left is cut short with an ellipsis, so a narrow chart keeps its bars. Within a category, nv.d3
still lists the series from the top. `vwChartName`, in `extractChartData`, turns the XML's
entities back into text in the categories and series of every chart, the third change's pies
among them. nv.d3 writes those names as HTML into the box a tapped point opens, so
`processSingleMsg` escapes them there. `test_pptx.py` checks `bars.pptx`.

The eleventh, marked `Gander:`, is also in `genChart` and `processSingleMsg`, for combo charts:
columns with a line or an area, as PowerPoint makes them, which keep a group for each in one plot.
Upstream drew only the last group it read, so the columns went and the line was left. The columns
are now drawn as the tenth change draws them, and `vwLinesOverColumns` draws each line and area
with them on the bar chart's own scales, each point at the middle of its category. nv.d3's own
chart of bars and lines was not used: it puts the bars on a scale of their own, so its lines and
category names missed the bars. A line on the columns' axis stretches that axis to take it in, and
a line whose group names other axes gets an axis of its own on the other side, unless the deck
hides it. Areas go behind the columns and lines over them, as Office draws them; a group the deck
stacks is stacked, and one stacked to 100% on the columns' axis is stacked as it is, as LibreOffice
draws it. A blank cell leaves a gap, is 0 or is passed over, as the chart's `dispBlanksAs` says, and
a line runs on across an `#N/A`, as Office draws one, unless the chart's `dispNaAsBlank` asks for
it to be drawn as a blank. Of two groups of columns, one on each axis, the first is drawn, where
upstream read neither and said the chart had no data. nv.d3's legend is drawn in place of its own,
which made room for the columns' names alone: it names the lines and areas after the columns, a tap
there hides one and takes it off its axis, and the columns all come back when the last would go. A
tapped point of a line opens a box with its name and value, escaped as the tenth change escapes
them. The lines are drawn again straight after nv.d3 draws the columns again, on a resize or a tap,
and again when its animation ends. Bars across with a line are drawn as before, as only the last
group, since PowerPoint does not make that combination. `test_pptx.py` checks `combos.pptx`.

The twelfth, marked `Gander:`, is in `getContentTypes` and `processPPTX`. Upstream put the
slides in the order of the numbers in their files' names, which can stay as they were when a
slide is moved, so a rearranged deck could be drawn in its old order. `slidesInOrder` takes the order
from the deck's own list, `p:sldIdLst` in `ppt/presentation.xml`, by way of its relationships.
A slide the list leaves out is not drawn. Where there is no list, or it names a slide that
cannot be found, every slide is drawn in upstream's order. `test_pptx.py` checks
`deck.pptx` with its list changed.

The thirteenth, marked `Gander:`, is in `genSpanElement`. Upstream drew a slide number as the text
saved with its field, which is an old number once slides are moved: in one deck slide 9 said 19.
It is now the slide's place in the deck, counted from `firstSlideNum` in `ppt/presentation.xml`,
as PowerPoint draws it. `test_pptx.py` checks `slide-numbers.pptx` with its slides moved.

The fourteenth, marked `Gander:`, is in `shapeSnipRoundRect`, and in `genShape` for
`snipRoundRect`. A round or snipped corner is a share of the shape's shorter side, the same across
as down, where upstream took a share of the width and of the height, so a wide bar's corners were
stretched along it. Round corners are arcs, where upstream drew a flatter curve. `test_pptx.py`
checks where the outline of a wide shape leaves its edges.

The fifteenth, marked `Gander:`, is in `processSpNode` and `processNodesInSlide`. Upstream drew
the text of a layout's or master's own shape only if the shape was marked `userDrawn`, which
some programs leave out, so a footer typed into a layout was missing. Any such text is now
drawn, unless it is a placeholder's prompt or the slide hides its design's shapes with
`showMasterSp`. Upstream still draws those shapes themselves on such a slide. A shape or group
the layout or master itself hides, with `hidden`, is left out whole, where upstream drew it.
`test_pptx.py` checks each.

Upstream's `js/dingbat.js` is not shipped. PPTXjs looks a Wingdings 2 or 3 bullet up in its
global `dingbat_unicode` and throws when there is none, and many of the characters upstream's
table gives are ones a phone has no glyph for. `pptx.js` makes that table from
`symbol-fonts.js` instead, and since it rewrites such bullets as the package opens, only a
part DOMParser cannot read still reaches it.

The file keeps upstream's Windows line endings, and so does the patch. A script that writes
it back with Unix ones, as Python's text mode does, leaves git showing every line changed.

