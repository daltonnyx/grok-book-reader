# Character & Relationship Graph (v72)

General per-book character/relationship graph for **both** comic/manga mode and text book/novel TTS mode across any language pair.

## 1. Schema (`graph.json`)

Stored as plain versioned JSON per book at `<filesDir>/comic_store/<bookId>/graph.json`.

- **Node (`CharacterNode`)**:
  - `id`: stable per-book ID (`C1`, `C2`, ...)
  - `canonicalSourceName`: canonical name as written in the source text
  - `targetName`: authoritative target-language rendering
  - `aliases`: list of `{ sourceForm, targetForm, page, evidence, pronunciation, userEdited }`
  - `gender`, `ageBand`, `appearance` (used by comic Vision), `notes`, `pronunciation` (TTS replace map)
  - `userEditedFields`: per-field lock set (`"targetName"`, `"aliases"`, `"gender"`, `"ageBand"`, `"appearance"`, `"notes"`, `"pronunciation"`)
- **Edge (`RelationshipEdge`, directed — one per direction)**:
  - `fromId`, `toId`
  - `relation` (e.g. `senior brother`, `best friend`, `master`)
  - `selfPronoun`, `addressPronoun` (target-language forms, e.g. `tớ` / `cậu`)
  - `tone` (register/tone), `since` (page/chapter), `confidence`, `evidence`, `userEdited`
- **Book-level `deniedNames`**: persisted denylist of previously cleaned or rejected bad target names.

## 2. Migration from v71

`CharacterGraphMigration.fromBookProfile(profile, targetLanguage)` runs automatically on load when `graph.json` does not exist yet:
1. Sanitizes `profile` with `CharacterNamePolicy.sanitizeProfile` (merging duplicates, dropping shadowing glossary terms, populating `deniedNames`).
2. Assigns stable IDs `C1..Cn` to characters, derives given-name aliases (e.g. `XUEYUN -> Tuyết Vân`), and preserves `userEdited` flags per field.
3. Converts `profile.relationships` into directed `RelationshipEdge`s with `selfPronoun` / `addressPronoun`.

## 3. Per-Page Subgraph Prompt Format

Static translation rules stay at the top of the system prompt for prompt caching. Only the active per-page/per-chunk subgraph is injected in the user prompt:
- Characters detected in the current page/chunk via **all** source forms (canonical name, spacing/hyphen variants, given-name forms, and aliases, case-insensitive)
- Up to 4 recent-cast nodes
- Directed edges whose endpoints are both in the selected node set

```text
CHARACTERS ON THIS PAGE (use these renderings exactly; never invent names)
[C1] YE XINGHE → Diệp Tinh Hà | also: XINGHE → Tinh Hà | male, teen
[C2] AN XUEYUN → An Tuyết Vân | also: XUEYUN → Tuyết Vân | female, teen
RELATIONSHIPS (speaker → listener: self / you, tone)
C1 → C2: ta / nàng, formal
```

### Mandatory glossary matching (v79)

Both comic and book modes select the per-page mandatory glossary and character names/aliases with the shared `GlossaryTermMatcher`. The normalized page is prepared once and reused for all terms.

- Page text and terms use Unicode NFKC, locale-independent lowercasing, and normalized curly quotes and apostrophes. Whitespace, including line breaks, collapses to a single space. Hyphens and spaces are equivalent (`Spirit-Stone` matches `Spirit Stone`). A word split by a hyphen at the end of a line (`TECH-` followed by `NIQUE`) is rejoined; the compound form is also tried as separate words. Comics match against the joined text of each grouped bubble.
- Spaced scripts retain a strict left word boundary. The final word may have the suffixes `s`, `es`, `'s`, or `s'`.
- Terms with at least 6 letters allow one OCR edit per word (substitution, insertion, or deletion) in words of at least 4 characters; `rn`/`m` also counts as one edit. Shorter terms and generic titles are not matched fuzzily.
- Non-spaced scripts (Chinese, Japanese, Korean, Thai, Lao, Khmer, and Myanmar) use substring matching with whitespace removed.

When **Debug overlay** is on, the floating reader shows the glossary terms and characters injected as mandatory for the current page (`source → target`). The same entries are written to the translation logs and comic timing information. A page loaded from the translation cache shows its current glossary matches, labelled as cached.

**Retranslating a page:** long-press Translate in comic mode, or the Read/play button in book mode. The long press gives haptic feedback, cancels the current work and prefetch, deletes the current page's cached translation, and translates the page again. A single tap acts immediately as a normal tap, and releasing a long press does not also trigger a tap.

## 4. Model Outputs & Guards

- **Comic mode**: each bubble returns `{"id":"b2","speaker":"C3","listener":"C1","names":["C2"],"translation":"..."}` (`"?"` for unknown).
- **Book/novel TTS mode**: each chunk appends a lightweight trailing tag `<<<GRAPH>>>{"names":["C1","C2"],"pairs":[["C3","C1"]]}<<<END_GRAPH>>>` that `BookChunkMeta.parseAndStrip` strips before TTS playback (preserving `<<<TRANSLATE>>>` and TTS text).
- **Name guard (`CharacterGraphGuard.guardNames`)**: uses returned node IDs + detected source forms to verify every named character's authoritative target rendering (full or alias/given form) appears, and deterministically repairs swapped character names or `deniedNames`.
- **Pronoun consistency (`CharacterGraphGuard.applyEdgePronouns`)**: applies directed edge `selfPronoun` / `addressPronoun` when an edge exists, falling back to seniority defaults otherwise.

## 5. Source-Verified Memory Ops

The memory job emits structured JSON ops (`add_node`, `add_alias`, `set_target_name`, `set_edge`, `merge_nodes`, `set_appearance`). Every op carries an `evidence` quote verified strictly against the **source text** of that page/chunk (never our translation output). Ops fail validation and are logged to the Error Log if:
- `evidence` is blank or does not appear in the source text
- an alias `sourceForm` is not in the source text or is a generic title
- a target name is in `deniedNames`
- an op attempts to overwrite a `userEdited` field or edge
