# Comic & Book Character Name Pipeline (v71)

This document defines the single source of truth for character names and explains how every prompt input is kept free of stale or invented translations.

## 1. Inventory of Name-Carrying Inputs (Pre-v71 Audit)

| Input | Where Stored | How It Enters the Prompt | Could Carry Non-Authoritative Target Name? | v71 Fix |
|---|---|---|---|---|
| Book profile: characters & address | `SharedPreferences` (`grok_book_memory`) | `BookMemoryPrompt.formatBookMemoryForPrompt` | **Yes** — duplicate entries (`AN XUEYUN` vs `XUEYUN`), nicknames in `addressStyle` | Merged duplicates; cleaned `addressStyle`; stripped nicknames persisted to `deniedNames` |
| Book profile: glossary | `SharedPreferences` (`grok_book_memory`) | `BookMemoryPrompt.formatBookMemoryForPrompt` & mandatory glossary | **Yes** — non-user glossary entry could shadow a character's `targetName` | Non-user glossary entries shadowing a character are removed; conflicting targets added to `deniedNames` |
| Book profile: relationships | `SharedPreferences` (`grok_book_memory`) | `RelationshipRules.formatBlock` | **Yes** — quoted/unquoted nicknames in `relation`/`ageOrStatus`/`since` | Cleaned on merge and migration; stripped strings added to `deniedNames` |
| Book profile: rollingSummary & toneAndStyle | `SharedPreferences` (`grok_book_memory`) | `BookMemoryPrompt.formatBookMemoryForPrompt` | **Yes** — memory job copied bad names from prior translations | Memory job no longer sees translations; sanitizer strips `deniedNames` on load |
| Book profile: appearance & pronunciation | `SharedPreferences` (`grok_book_memory`) | `appendCharacterBlock` (appearance); TTS only (pronunciation) | Low — appearance is visual; pronunciation does not enter translation prompt | Appearance cleaned of `deniedNames` |
| Mandatory page glossary | Computed per page in `ReaderEngine` | `BookMemoryPrompt.formatMandatoryGlossary` | **Gap** — only matched exact full `note.name`, missing `XUEYUN` | Matches full name, spacing/hyphen variants, given name, and aliases; emits full + given mapping |
| Recent cast & speaker/listener hints | `comic_store/<bookId>/context.json` | `ComicSpeakers.formatRecentCast` | Low — canonical cast names | Canonicalized against profile |
| Scene context | `comic_store/<bookId>/scene.json` | `SceneContext.promptLine` | **Yes** — `setting` written by model can hold bad target names | Sanitized on load against `deniedNames` |
| Previous-page comic context | `comic_store/<bookId>/context.json` (`lastComicContext`) | `previousContext` in `ComicTranslationPrompt` | **YES (primary poison)** — stored raw `Translation:` lines from previous page | Now stores **Source text only**; legacy `Translation:` blocks stripped on load |
| Memory-update job input | Transient per page | `BookMemoryExtractorPrompt.userPrompt` | **YES (self-reinforcing loop)** — fed `Newly translated page (<target>)` back to extractor | Now receives **Source text only**; never learns names from our own translation output |
| Comic stamp cache | `comic_store/<bookId>/stamps.json` | Replayed directly as stamps | **Yes** — serves pre-fix stamps until invalidated | Cache prefix bumped to `v71` + `userGlossaryRevision` bumped on migration |
| Per-page book storage | `book_pages/<bookId>/` | Book-mode TTS cache (not fed into comic prompt) | Cached TTS text only | Invalidated when glossary revision changes |

## 2. Single Source of Truth

1. **Authoritative Name Table**: `CharacterNote.targetName` (precedence: `userEdited` > Sino-Vietnamese / memory-job rendering).
2. **No Target Names Outside the Name Table**: `previousContext` (`context.json`) carries source-language lines only. The memory extractor receives source-language text only. `scene.json`, `rollingSummary`, `addressStyle`, and `relationships` are sanitized against `BookProfile.deniedNames`.
3. **Partial & Given-Name Variants**: A multi-word character such as `AN XUEYUN => An Tuyết Vân` automatically matches:
   - Full-name spacing/hyphen/case variants (`AN XUEYUN`, `AN XUE YUN`, `An Xue-yun`) -> `An Tuyết Vân`
   - Given-name forms (`XUEYUN`, `XUE YUN`, `Xueyun`) -> `Tuyết Vân`
   - Explicit `aliases` -> `An Tuyết Vân`
4. **Explicit Prompt Rule**: Both comic and book prompts state: *"Character names: translate only using the Name table; never invent nicknames; a name in the source must appear as its listed rendering."*
5. **Deterministic Post-Translation Guard (`ComicConsistency`)**:
   - Detects every character name (full, given, or alias) in the source bubble.
   - Verifies the translation contains that character's authoritative target rendering (full or given name).
   - If the translation instead contains another character's name, a leaked nickname, or any entry in `BookProfile.deniedNames`, deterministically replaces it with the authoritative target rendering (given name for given-name source, full name for full-name source).
6. **Automatic On-Device Cleanup (Migration v2)**:
   - Runs automatically on app load via `CharacterNamePolicy.migrate`: merges duplicate characters, drops non-user glossary entries shadowing characters, cleans `addressStyle` / `relationships` / `rollingSummary`, persists cleaned strings into `deniedNames`, strips legacy `Translation:` blocks from `context.json`, sanitizes `scene.json`, bumps `userGlossaryRevision`, and logs a summary to the Error Log.


## v80: name guards only use names written in that bubble

Local name guards (`ComicConsistency.fixNames`, `guardSwappedNames`, `restoreForeignNickname`, `CharacterGraphGuard.guardNames`) may change a translation only when the character being written is named in that bubble's source, using the tolerant `GlossaryTermMatcher`.

- A guard must not insert a name where the translation had none, and must not replace a pronoun or kinship term with a name.
- A swap is applied only when both names appear in that source.
- A leaked nickname is restored only when that nickname appears in that source.
- A node id returned by the model is ignored unless that character is written in the source.
- Graph `set_edge` rejects `selfPronoun` or `addressPronoun` values that match a character name or alias.

**Auto-fix names** (Settings, default ON) gates these guards. It is part of the comic stamp cache key, together with cache prefix `v80`.

Every applied or rejected name/pronoun change is written to the Error Log and shown in the debug overlay.

**Auto-fix pronouns** still does nothing when the listener is unknown. The slim comic reply omits the listener, so comic pronoun auto-fix stays inactive unless a listener is present (for example on some Vision extras). This is documented rather than adding listener back to the slim reply.
