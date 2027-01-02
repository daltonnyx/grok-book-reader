# Comic Translation & Placement Pipeline (v83)

One linear pipeline with a single owner per stage, shared by streaming early stamps and the final pass.

## Pipeline

1. **Capture** (`ScreenCaptureManager`)
   - Hides the overlay, captures the screen bitmap, and applies the active reading-region crop.

2. **OCR** (`ScreenCaptureManager`, `ComicOcrTiles`, `ComicOcrMerger`)
   - Downscales the full page (`<= 2000 px` long side) and runs ML Kit OCR; in parallel, splits wide pages into overlapping left/right tiles and merges detections once via `ComicOcrMerger`.

3. **Shared Coarse Page Grid** (`ComicPageGrid`)
   - Built once per page in parallel with OCR on `Dispatchers.Default` (4 px step, reading one row every 4 rows into a single reusable row buffer — no full-page `IntArray` allocation and no `bitmap.getPixel` JNI loops).
   - Shared by art-frame detection, white-region connectivity, boundary checks, and bubble color sampling.

4. **Art-Frame Detection & Filtering** (`ComicPageArt`)
   - `ComicPageArt.detect(grid)` finds the page art frame from the shared grid (cached on the grid).
   - After OCR, `ComicPageArt.validate` rejects any frame that excludes `> 20%` of non-credit OCR text area or covers `< 60%` of the page width or height while non-credit text lies outside it. Rejected frames are logged and added to `ComicPageTiming`.
   - `ComicPageArt.filter` drops margin credits, scanlation watermarks, and page numbers using the validated frame; translator notes (`ComicStampGeometry.isTranslatorNote`) are also removed.
   - The art frame is used **only** for margin/credit filtering, never to clamp stamps.

5. **White-Region Connectivity & Same-Bubble Grouping** (`ComicWhiteRegions`, `ComicBubbleGrouper`)
   - `ComicWhiteRegions.fromGrid(grid, blocks)` runs one connected-components fill over near-white cells (forcing OCR boxes interior so dark glyphs do not split a bubble).
   - `ComicBubbleGrouper.group` runs a **single Union-Find pass** with one pairwise rule (`shouldMerge`):
     - Different white regions never merge.
     - Same white region merges within bubble-scale geometry (including a speech bubble crossing a panel border).
     - Non-white text (narration / SFX on colored art) uses stricter distance thresholds and respects dark barriers (`ComicBoundaryDetector`).
     - Clipped left/right row pieces and thin vertical Latin edge fragments merge into their host lines without crossing a long panel border.
     - Translator notes, FX vs. speech, mismatched orientations, and >2.6x font-size mismatches never merge.
   - Groups are sorted in reading order (LTR or RTL) and assigned stable IDs (`1..N`).

6. **Translate & Stream** (`ReaderEngine`, `ComicTranslationPrompt`, `ComicStreamParser`)
   - Sends grouped bubbles (plus optional Vision context and glossary/cast memory) to Grok.
   - As each bubble finishes streaming, `onPartial` builds and displays its stamp using the same `ComicStampGeometry.buildStamp` path as the final pass.
   - In the final pass, matching Vision extras rescue untranslated OCR bubbles, and `ComicBubbleGrouper.expandTranslatedToAdjacent` absorbs smaller untranslated neighbor fragments in the same bubble.

7. **Stamp Geometry** (`ComicStampGeometry`)
   - Single owner (`placeOnOcrBox` / `buildStamp`): every stamp starts from its OCR union plus small cover padding, clamped **only** to screen bounds and trimmed against neighbors (never shrinking inside the OCR union).
   - Growth beyond the padded OCR box is a symmetric `<= 1.25x` last resort when text does not fit even at the `7 sp` floor.
   - Horizontal Latin text is always upright (`0 deg`); only vertical CJK columns may rotate.
   - SFX stamps are capped tightly around their OCR union (`capSfxCover`).
   - Bubble colors are sampled from the shared `ComicPageGrid` (`ComicBitmapSampler.colorsFor(grid, ...)`).

8. **Font Fill & Drawing** (`ComicStampLayout`, `ComicStampOverlayView`)
   - Picks the **largest** font size in `[7 sp, fontCapPx]` that fits the stamp's inner box without mid-word breaks (`fontCapPx = max(1.5 * originalLineHeight, 30 sp)` capped at `44 sp`).
   - On device, `ComicStampOverlayView` binary-searches with real `StaticLayout` measurements using `BREAK_STRATEGY_BALANCED`, avoids single-word orphans on the last line when narrowing slightly keeps the same line count, and centers text horizontally and vertically.
   - Prepared stamp plans and `StaticLayout` instances are cached so redraws do zero layout work on the main thread.
   - Overlapping upright stamps are resolved by trimming margins (`resolveOverlapsWithoutMoving`), never by nudging onto art.
   - Cache fingerprint prefix: `v83`.

## Debug Overlay

When debug overlay is enabled, `ComicStampOverlayView` draws:
- **Dashed red**: detected art frame (labelled `art frame REJECTED: ...` when rejected)
- **Orange**: OCR line boxes
- **Blue**: grouped bubble unions
- **Green**: connected white-region bounds
- **Yellow**: final stamp layout rectangles
- **Red labels**: placement path (`box`, `extra`, or `skipped`)

## v84: font fit uses the layout that is drawn, and tap-to-peek

v83 built every StaticLayout on one shared mutable TextPaint. Later measurements and word-width checks changed that paint's text size, so a cached layout was drawn at a different size from the one it was measured with. That produced the huge, overlapping, clipped text on Star Martial God 5/10.

In v84, ComicStampTextFit builds each layout on its own TextPaint copy, and the cache key stores the exact size bits and width. The layout returned for drawing is the one that was checked. A size fits only when the layout height is within the inner box height and every line width is within the inner width. Because balanced line breaking is not strictly monotonic, the search scans down from the cap in small steps and refines upward, instead of relying on a binary search. Line spacing stays at 1.05. The JVM estimator uses a conservative glyph width (0.80 of the font size) and line height (1.45 of the font size).

Tap-to-peek: the drawing overlay stays FLAG_NOT_TOUCHABLE. When "Tap bubble to peek" is on (default), ComicStampTouchWindows places one small transparent window over each visible stamp. Touches outside those rectangles reach the app underneath. A tap shorter than 200 ms with little movement toggles that stamp between shown and a thin outline. Per-stamp peek resets when the stamps are cleared or replaced by another page. The global eye-button peek still hides all stamps and removes the touch windows. A swipe that starts on a stamp is delivered to that stamp's touch window and cannot be forwarded to the reader, so it does not turn the page. Swipes that start outside stamps work as before.

Cache prefix: v84.
