# Comic Bubble Placement Pipeline (v70)

One linear pipeline with one owner per decision. No stage duplicates or overrides an earlier stage's geometry.

## Stages (in order)

1. **Capture & Reading Region** (`ScreenCaptureManager`, `OverlayService`)
   - Captures the screen bitmap and resolves `crop` from the user's reading region (or full bitmap).

2. **OCR, Downscale & Tile Merge** (`ScreenCaptureManager`, `ComicOcrMerger`)
   - Downscales the cropped bitmap when its long side exceeds 2000 px, runs the full pass and left/right tiles in parallel, maps tile boxes back to full-res bitmap coordinates, and merges duplicate lines (IoU >= 0.50 or containment >= 0.80).
   - Never merges margin text or translator notes with dialogue lines.

3. **Page Art Frame & Non-Dialogue Filter** (`ComicPageArt`, `ComicStampGeometry`)
   - Detects the comic art frame from long dark panel borders.
   - Drops margin credits/watermarks outside art, strong credits in the 3% margin band, and translator notes (`*Tl Note:`, `TL Note:`, `Translator's Note:`).

4. **Bubble Grouping & Edge-Fragment Absorption** (`ComicBubbleGrouper`)
   - Groups OCR lines into bubbles using angle, FX-vs-speech separation, glyph thickness ratio, stacked/side-by-side/CJK-vertical proximity, gap cap (<= 1.5x line height), union area ratio (<= 1.9), and dark pixel boundary checks.
   - Absorbs tiny adjacent edge fragments (e.g. clipped right-edge letters like `E / U- / E / TH`) into their neighboring same-kind bubble when there is no dark boundary between them and they overlap vertically by >= 50%, so no source letters are left uncovered.

5. **Translation, Matching & Script-Leak Check** (`ReaderEngine`, `ComicBubbleMatch`, `ComicConsistency`, `LanguageMismatchCheck`)
   - Assigns `b1..` (speech) and `f1..` (FX) ids in reading order and streams the translation.
   - Resolves ids and echoed `src` snippets conservatively (never dropping real translations on ambiguous/partial `src`, skipping only when `src` clearly belongs to no local box).
   - Applies character name and pronoun consistency guards.
   - Checks translated bubbles for mixed-script leaks (e.g. CJK characters inside Vietnamese/Latin output via `LanguageMismatchCheck.hasScriptLeak`) and runs one targeted repair call for leaked bubbles.

6. **Vision Extra Conversion & Filtering** (`ComicVisionExtraMapper`, `ComicStampGeometry`)
   - Converts normalized 0..1000 boxes to full-res bitmap pixels (applying `crop.left` / `crop.top`).
   - Drops margin credits, translator notes, short voice notes (e.g. "giọng trầm"), and extras that overlap no detected OCR block (when OCR found blocks).

7. **Single Box Geometry & Stamp Placement** (`ComicStampGeometry`, `ComicStampOverlay`)
   - **One owner** (`ComicStampGeometry.computeStampBox` / `buildStamp`) decides every stamp box for both streaming early stamps and the final pass, and for both OCR bubbles and Vision extras:
     1. **Base box**: union of the bubble's OCR line boxes (the OCR lines' own shape is the truth), clamped only to page/screen bounds (v82).
     2. **Small padding**: adds `padH` / `padV`, clamped to page bounds and neighboring boxes (never shrinking inside the core OCR union).
     3. **Orientation**: rotation is allowed **only** for vertical CJK source (`allowRotation`). Horizontal Latin source always gets an upright (`0°`) stamp.
     4. **Font fit & bounded local growth**: fits translated text by shrinking font (down to `ABSOLUTE_MIN_FONT_SP`) with word wrapping. If it still does not fit at the comfortable font floor, grows **only** within the bubble's local free area: bounded by the detected white bubble interior (cheap 4 px-grid flood fill over near-white pixels from the OCR box), neighboring boxes, page bounds, and a hard cap of `1.6x` original width and height. Tall, narrow English manga bubbles stay tall and narrow with a smaller font and more lines.
     5. **Overlap resolution**: `ComicStampGeometry.resolveOverlapsWithoutMoving` trims overlapping margins without moving any stamp onto art, and refits the font inside any trimmed box.

## Conflicting Rules Removed in v70

- Removed v69 `ComicStampGeometry.repairLatinBox`, which guessed width from character count using `line = bounds.width` for tall-narrow bubbles and blew narrow manga bubbles up to full page width across panels.
- Removed duplicated inline `artArea` clamping in `OverlayService` (previously done separately for OCR bubbles and Vision extras, and then broken by `repairLatinBox`).
- Replaced nudging in `ComicStampOverlay` (which called `ComicStampLayout.resolveOverlaps` and shifted stamps off source text onto art) with `ComicStampGeometry.resolveOverlapsWithoutMoving`.
- Unified streaming early stamps (`onPartial`) and final stamps in `OverlayService` through `ComicStampGeometry.buildStamp`, applying the same filters and box geometry in both paths.

## v75: Bubble-first placement for white outlined speech bubbles

Before the v70-v74 geometry runs, each OCR bubble group tries the bubble-first path (`ComicBubbleRegion`, called from `ComicStampGeometry.buildStamp`):

1. **Region detection.** A grid (3 px cells, coarser only if the art frame is huge) marks interior cells: near-white cells, plus dark glyph cells surrounded by near-white cells. The fill starts from several seeds inside the OCR union (union centre, a grid of interior points, and gaps between the group's OCR lines), so a seed on a glyph does not fail. It stops at the dark outline or the page boundary (since v82, the art frame no longer limits it). Other OCR boxes inside the same bubble do **not** block the fill (in v72-v74 `detectBubbleInterior` stopped at neighbouring OCR boxes, so a thin left-edge fragment could not grow into a bubble whose other lines were separate groups).
2. **Leak rejection.** The region is rejected when it runs along the art frame on 2+ sides, when its area is more than 8x the OCR union (40x for a thin fragment whose width is under a third of its height, and never more than 30% of the art frame), or when it does not enclose most of the OCR union.
3. **Inscribed rectangle.** The largest axis-aligned rectangle inside the region is computed, preferring rectangles that cover the OCR union horizontally, and inset a few pixels from the outline. The stamp box is that rectangle unioned with the OCR union, so the white cover always covers the source text. Neighbouring bubbles outside the region still trim the box, never inside the OCR union.
4. **Sanity guard.** A candidate narrower than 50% of the OCR union width, or too narrow for `MIN_CHARS_PER_LINE` (4) characters per line, is rejected and the stamp falls back to the v70-v74 path.

Kept on the v70-v74 path: SFX (single short tokens of up to 8 characters), rotated vertical CJK, non-white bubbles, text without a white background, and Vision extras (`allowBubblePath = false`).

**Vision extras and real OCR bubbles.** An extra whose box lands on an OCR bubble is never stamped as a second stamp. If that OCR bubble has no translation, the extra's translation is placed on the OCR bubble instead.

**Debug overlay.** Settings > "Debug overlay" (default off) draws OCR line boxes (orange), group unions (blue), detected bubble regions (green), inscribed rectangles (pink), and the path label of each stamp (`bubble`, `fallback`, `extra`).

The stamp cache prefix is `v75`, so stamps placed by older versions are recomputed.

### Reported case: Star Martial God 7/10

The thin vertical stamp ("Bây giờ hành động…", about 35 px wide) sits on the left edge of the big bubble while the English stays visible. Its text does not match the bubble translation the model returns for this page ("QUÁ NGUY HIỂM ĐỂ HÀNH ĐỘNG…"), and the slim v73+ reply has no speaker field that could be drawn. The most consistent explanation is a thin box on the bubble's left edge (a left-edge fragment group or a misplaced extra) that received a translation, while the main OCR group of the bubble was not stamped. The v72 expansion could not grow it because `detectBubbleInterior` stops at neighbouring OCR boxes and because the growth is bounded by them. Bubble-first placement grows such a fragment into the confirmed bubble; an extra that lands on an untranslated OCR bubble is moved onto that bubble.

## v76: layout rect grown from the OCR union

The v75 device debug page (Star Martial God 4/10) showed the bubble path accepting the top-right bubble, but the pink inscribed rectangle was a narrow strip on the left of the English lines. The Vietnamese translation was laid out in that strip, one or two words per line, and the English stayed visible on the right.

Root cause: the largest inscribed rectangle was chosen anywhere inside the filled region. A white pocket beside the text can be a valid inscribed rectangle, and it does not have to contain the OCR union. The stamp box was the inscribed rectangle unioned with the OCR union, so the thin-stamp guard saw a wide cover and did not reject it. The overlay lays the translation out in the stamp box only when that box is the layout rect; on this page the drawn text followed the narrow inscribed strip. The detected region (green) also stopped left of most of the OCR union, which means thick glyphs and the clipped right edge kept the fill from treating the text block as one interior.

Changes:

- Cells covered by the OCR union, the group's OCR line boxes, and the gaps between those lines are forced interior before the flood fill, so thick dark glyphs cannot split the bubble into a side pocket.
- The text layout rect is grown outward from the OCR union while each new edge stays inside the bubble region. It always contains the union. The largest inscribed rectangle is still computed for the pink debug outline, but it is not used for layout.
- If the region does not contain most of the OCR union, the bubble path is rejected and the stamp falls back.
- The thin-stamp guard is applied to the layout rect. It also rejects a layout rect that does not cover at least 85% of the OCR union, and a rect whose centre is far from the union centre when it does not contain the union.
- The stamp cover is the layout rect unioned with the OCR union. The overlay draws the translation in that box.
- Fallback stamps also use a box that covers the OCR union.
- SFX (short single-token source, or an FX label) stay on the fallback path, but the cover is capped to the source box plus small padding, allowing growth of at most about 1.3x. The font shrinks to fit. On 4/10 the fallback "rên rỉ" stamp was about 285x239 px while its blue OCR group union was about 153x125 px, and the translated text was wider than that union. The legacy growth path expanded the cover because the text did not fit at the comfortable font floor, which is derived from the OCR box height. The cap keeps that cover close to the source.
- Debug overlay still draws OCR lines (orange), group unions (blue), bubble region (green), inscribed rectangle (pink), and the path label, and now also draws the layout rect (yellow).

The stamp cache prefix is `v76`.

## v77: stamp the OCR union box

On Star Martial God 5/10 with the debug overlay on, every stamp was labelled `fallback`. The bubble "FLAME, DRAGON, AND STAR MARTIAL ARTS; THERE ARE THREE WHOLE STACKS HERE!" had no stamp over its main text. A thin vertical stamp, one character per line ("Lửa, Rồng…"), sat just to the right of that text in its own small blue box.

Root cause: the clipped right-edge letters of those lines (L / , / S / S / !) were a separate OCR group. The bubble outline between the main text and those letters is a dark boundary, so the earlier edge-fragment absorption refused to merge them. The thin group received the bubble translation, and the main group was left unstamped. Bubble-region placement did not run on this page, so the stamps used the fallback box.

The user asked to use the original blue OCR box as the stamp and shrink the font to fit.

- The stamp box is the group's OCR union plus the existing small cover padding. Bubble-first flood fill, region growth, and inscribed-rectangle layout are not used on the hot path.
- Text is fitted by shrinking the font down to 7sp, wrapping on word boundaries. If the floor still does not fit, mid-word wrapping is allowed. Only then may the box grow symmetrically, by the minimum amount needed and at most 1.25x, staying inside the screen (v82).
- The overlay measures with the real `StaticLayout` / `TextPaint`. The JVM estimator uses a conservative character width (0.68em) so it does not claim a fit that the drawn text cannot make. The drawn text is clipped to the stamp box.
- Before translation, a thin Latin fragment group (tall and narrow, or lines of one or two characters) is merged into the adjacent group it touches or nearly touches (gap under about one line height, overlap at least 50%), even when a small dark gap separates them. Ids are assigned after this merge, and streaming and the final pass use the same group list.
- If a one-column Latin fragment still survives, it is not stamped, and the debug overlay labels it `skipped`.
- SFX covers keep the v76 cap: source box plus small padding, growth at most about 1.3x.
- Debug path labels for OCR stamps are `box`. The cache prefix is `v77`.

## v78: join clipped row pieces with the main bubble

On Star Martial God 3/10 with the debug overlay on, the bottom-right bubble "OH, SO IT'S [BR]OTHER LING..." had a big blue group with no stamp. A small yellow `box` stamp sat on the bubble's left edge, over the partly hidden letters, with tiny font.

Confirmed from the screenshot pixels: the yellow stamp is about x 739–852, y 1529–1725, and the blue group union is about x 771–1149, y 1565–1778. The yellow box overlaps the left side of the blue group and extends left of it. The main English lines stay visible inside the blue box. The left-edge pieces became a separate group that received the translation. v77's thin-fragment merge missed this because those pieces are several characters wide, not a one-column group of single letters.

- Before grouping, OCR lines that overlap vertically by at least 60% of the smaller height, have similar height (ratio at most 1.6), and have a horizontal gap under about 1.5 line heights are joined into one line, left-to-right text in reading order. FX is not joined with speech. A long panel border blocks the join; a short dark clip or bubble outline does not.
- After grouping, a group whose lines row-align with an adjacent group (at least 50% of its lines vertically overlap lines of that group, gap under 1.5 line heights) is merged into it, regardless of width, unless a long panel border separates them. Two separate side-by-side bubbles are not merged.
- After translation mapping, if one of two adjacent same-bubble groups is translated and the other is not, and the smaller area is under 40% of the larger, the translation is stamped on the union of both groups.
- Stamp geometry stays the v77 behaviour: OCR union plus padding, font shrinks to fit down to 7sp, growth at most 1.25x, StaticLayout measuring, clip.
- The cache prefix is `v78`.


## v80: same white region decides every join

`ComicWhiteRegions` builds one coarse luminance grid per page (4 px cells). OCR line cells are forced interior so glyphs do not split a bubble. The fill travels only through near-white cells and stops at dark outlines and panel borders.

- If two pieces are in white bubbles and their regions differ, they are never merged, even when close. This keeps adjacent bubbles in different panels separate.
- If they share one white region, they may join even when a panel border lies between their boxes, because the bubble itself crosses that border.
- If neither piece sits on a white bubble, the older distance rules stay, but stricter: smaller gap, and no merge across a long dark line.

This test is applied to row joining, cluster merging, edge-fragment absorption, thin-fragment merging, row-aligned group merging, and the translation safety net (`expandTranslatedToAdjacent`). The timing line reports the region build as `region N ms` inside `prep`.

Translator notes are never stamped. OCR notes, Vision extras whose source or translation is a note, and translated notes such as `*Ghi chú: Nguyên văn ...` are dropped. A note the model appends to a bubble translation is stripped before stamping.

## v82: art frame only filters margins and credits

Stamp geometry (current placement, legacy computeStampBox, bubble-first placement, SFX caps, and Vision extras) clamps only to the screen or page bounds. Every stamp covers at least its OCR union, clamped to the screen. Previously, an art frame wrongly ending at a panel gutter could clip a wide bubble to a narrow column.

After OCR, ComicPageArt.validate treats a detected frame as not detected when more than 20% of the non-credit OCR line area lies outside it, or when the frame is less than 60% of the page width or height and non-credit text lies outside it. Credits, margin text, and translator notes are excluded from this check. A rejected frame is logged and added to the comic timing information. With the debug overlay on, the art frame is drawn as a dashed red rectangle and labelled when rejected. Cache prefix: v82.
