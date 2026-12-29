package com.grokbookreader.app

import com.google.common.truth.Truth.assertThat
import com.grokbookreader.app.memory.BookMemoryJson
import com.grokbookreader.app.memory.BookMemoryLimits
import com.grokbookreader.app.memory.BookMemoryMerger
import com.grokbookreader.app.memory.BookMemoryPrompt
import com.grokbookreader.app.memory.BookMemoryRepository
import com.grokbookreader.app.memory.BookMemorySnapshot
import com.grokbookreader.app.memory.BookMemoryUpdate
import com.grokbookreader.app.memory.BookProfile
import com.grokbookreader.app.memory.CharacterNote
import com.grokbookreader.app.memory.GlossaryEntry
import com.grokbookreader.app.memory.GlossaryRewriteApplier
import com.grokbookreader.app.memory.GlossaryRewritePrompt
import com.grokbookreader.app.memory.GlossaryTermMatcher
import com.grokbookreader.app.memory.InMemoryBookMemoryPersistence
import com.grokbookreader.app.translation.TranslationPrompt
import kotlinx.coroutines.runBlocking
import org.junit.Test

class BookMemoryTest {
    @Test
    fun repositoryPersistsProfilesActiveSwitchCreateDeleteAndOff() {
        val persistence = InMemoryBookMemoryPersistence()
        var nextId = 0
        val repository = BookMemoryRepository(
            persistence = persistence,
            clock = { 1_000L },
            idFactory = { "id-${++nextId}" },
        )

        val created = repository.current()
        assertThat(created.profiles).hasSize(1)
        assertThat(created.profiles.first().title).isEqualTo("Book 1")
        assertThat(created.activeBookProfileId).isEqualTo("id-1")

        val second = repository.createAndActivate()
        assertThat(second.title).isEqualTo("Book 2")
        assertThat(repository.current().activeBookProfileId).isEqualTo(second.id)

        repository.setActive(null)
        assertThat(repository.current().activeBookProfileId).isNull()
        assertThat(repository.activeProfile()).isNull()

        repository.rename(second.id, "Harbor")
        repository.setActive(second.id)
        repository.delete("id-1")
        assertThat(repository.current().profiles.map { it.title }).containsExactly("Harbor")
        assertThat(repository.current().activeBookProfileId).isEqualTo(second.id)

        val reloaded = BookMemoryRepository(persistence, clock = { 2_000L }, idFactory = { "id-new" })
        assertThat(reloaded.current().profiles.single().title).isEqualTo("Harbor")
        assertThat(reloaded.current().activeBookProfileId).isEqualTo(second.id)

        reloaded.clearMemory(second.id)
        assertThat(reloaded.activeProfile()?.glossary).isEmpty()
        assertThat(reloaded.activeProfile()?.pagesProcessed).isEqualTo(0)

        reloaded.setActive(null)
        val offReload = BookMemoryRepository(persistence, clock = { 3_000L }, idFactory = { "unused" })
        assertThat(offReload.current().activeBookProfileId).isNull()
        assertThat(offReload.current().profiles.single().title).isEqualTo("Harbor")
    }

    @Test
    fun jsonRoundTripKeepsGlossaryCharactersAndOffState() {
        val snapshot = BookMemorySnapshot(
            profiles = listOf(
                BookProfile(
                    id = "book",
                    title = "Harbor",
                    glossary = listOf(
                        GlossaryEntry(
                            "tide",
                            "marée",
                            "sea",
                            userEdited = true,
                            seenCount = 4,
                            firstSeenPage = 1,
                            lastSeenPage = 4,
                        ),
                    ),
                    charactersAndAddress = listOf(CharacterNote("Mara", "Mara", "vous", userEdited = true)),
                    toneAndStyle = "Spare narration.",
                    rollingSummary = "Mara reached the harbor.",
                    pagesProcessed = 4,
                    updatedAtMs = 12L,
                    toneLocked = true,
                    summaryLocked = true,
                    customTranslationRule = "Use consistent harbor terms.",
                ),
            ),
            activeBookProfileId = null,
        )
        val decoded = BookMemoryJson.decode(BookMemoryJson.encode(snapshot))
        assertThat(decoded).isEqualTo(snapshot)
    }

    @Test
    fun malformedStoredJsonFallsBackToDefaultBook() {
        val repository = BookMemoryRepository(
            persistence = InMemoryBookMemoryPersistence("{not-json"),
            clock = { 5L },
            idFactory = { "fresh" },
        )
        assertThat(repository.current().profiles.single().id).isEqualTo("fresh")
        assertThat(repository.current().activeBookProfileId).isEqualTo("fresh")
    }

    @Test
    fun mergerDeduplicatesCaseInsensitivelyPreservesUserEditsAndCapsEntries() {
        val existing = BookProfile(
            id = "book",
            title = "Book 1",
            glossary = listOf(
                GlossaryEntry("Harbor", "Cảng", userEdited = true),
                GlossaryEntry("lantern", "đèn"),
            ),
            charactersAndAddress = listOf(
                CharacterNote("Mara", "Mara", "cô", userEdited = true),
            ),
            toneAndStyle = "Quiet literary narration.",
            toneLocked = true,
        )
        val merged = BookMemoryMerger.merge(
            existing,
            BookMemoryUpdate(
                glossaryUpdates = listOf(
                    GlossaryEntry("harbor", "bến cảng"),
                    GlossaryEntry("LANTERN", "đèn lồng", "light"),
                    GlossaryEntry("tide", "thủy triều"),
                ),
                characterUpdates = listOf(
                    CharacterNote("mara", "Ma-ra", "anh"),
                    CharacterNote("Jon", "Jon", "anh"),
                ),
                toneAndStyle = "Should not replace a locked tone.",
                rollingSummary = "Mara reached the harbor.",
            ),
            nowMs = 9L,
        )
        assertThat(merged.glossary.map { it.sourceTerm.lowercase() }).containsExactly("harbor", "lantern", "tide")
        assertThat(merged.glossary.first { it.sourceTerm.equals("Harbor", true) }.targetTerm).isEqualTo("Cảng")
        assertThat(merged.glossary.first { it.sourceTerm.equals("lantern", true) }.targetTerm).isEqualTo("đèn lồng")
        assertThat(merged.charactersAndAddress.first { it.name.equals("Mara", true) }.addressStyle).isEqualTo("cô")
        assertThat(merged.charactersAndAddress.map { it.name.lowercase() }).contains("jon")
        assertThat(merged.toneAndStyle).isEqualTo("Quiet literary narration.")
        assertThat(merged.rollingSummary).isEqualTo("Mara reached the harbor.")
        assertThat(merged.pagesProcessed).isEqualTo(1)
        assertThat(merged.updatedAtMs).isEqualTo(9L)

        val overflow = BookMemoryMerger.mergeGlossary(
            existing = emptyList(),
            updates = (1..120).map { GlossaryEntry("term$it", "nghĩa$it") },
            maxGlossaryTerms = BookMemoryLimits.MAX_GLOSSARY,
        )
        assertThat(overflow).hasSize(BookMemoryLimits.MAX_GLOSSARY)
        assertThat(BookMemoryLimits.MAX_GLOSSARY).isEqualTo(100)

        val characters = BookMemoryMerger.mergeCharacters(
            existing = emptyList(),
            updates = (1..30).map { CharacterNote("Name$it", "Name$it", "formal") },
        )
        assertThat(characters).hasSize(BookMemoryLimits.MAX_CHARACTERS)
    }

    @Test
    fun malformedUpdateJsonIsIgnored() {
        assertThat(BookMemoryJson.parseUpdate("not json")).isNull()
        assertThat(BookMemoryJson.parseUpdate("")).isNull()
        val parsed = BookMemoryJson.parseUpdate(
            """
            ```json
            {"glossaryUpdates":[{"sourceTerm":"tide","targetTerm":"thủy triều"}],"characterUpdates":[],"toneAndStyle":"Calm.","rollingSummary":"A quiet harbor."}
            ```
            """.trimIndent(),
        )
        assertThat(parsed).isNotNull()
        assertThat(parsed!!.glossaryUpdates.single().sourceTerm).isEqualTo("tide")
        assertThat(parsed.toneAndStyle).isEqualTo("Calm.")
    }

    @Test
    fun repositoryAppliesUpdatesWithoutLosingOtherProfiles() = runBlocking {
        val repository = BookMemoryRepository(
            persistence = InMemoryBookMemoryPersistence(),
            clock = { 3L },
            idFactory = { "only" },
        )
        repository.applyUpdate(
            "only",
            BookMemoryUpdate(
                glossaryUpdates = listOf(GlossaryEntry("tide", "thủy triều")),
                rollingSummary = "The tide came in.",
            ),
        )
        val profile = repository.activeProfile()
        assertThat(profile?.glossary?.single()?.targetTerm).isEqualTo("thủy triều")
        assertThat(profile?.pagesProcessed).isEqualTo(1)

        repository.mutate("only") { current ->
            current.copy(toneAndStyle = "Locked tone.", toneLocked = true)
        }
        val edited = repository.activeProfile()
        assertThat(edited?.glossary?.single()?.sourceTerm).isEqualTo("tide")
        assertThat(edited?.toneAndStyle).isEqualTo("Locked tone.")
        assertThat(edited?.toneLocked).isTrue()
    }

    @Test
    fun formatBookMemoryForPromptIsLanguageAgnosticAndCapped() {
        assertThat(BookMemoryPrompt.formatBookMemoryForPrompt(null, "fr")).isEmpty()
        assertThat(
            BookMemoryPrompt.formatBookMemoryForPrompt(BookProfile(id = "a", title = "Book 1"), "fr"),
        ).isEmpty()

        val profile = BookProfile(
            id = "a",
            title = "Book 1",
            glossary = listOf(GlossaryEntry("harbor", "port", "place")),
            charactersAndAddress = listOf(CharacterNote("Mara", "Mara", "vous")),
            toneAndStyle = " spare literary narration ".trim(),
            rollingSummary = "Mara arrived at the harbor.",
        )
        val french = BookMemoryPrompt.formatBookMemoryForPrompt(profile, "fr")
        assertThat(french).contains("French")
        assertThat(french).contains("harbor => port")
        assertThat(french).contains("Mara => Mara; vous")
        assertThat(french).contains("Follow these locked glossary terms")
        assertThat(french).doesNotContain("tôi/anh")

        val huge = profile.copy(
            glossary = (1..100).map { GlossaryEntry("source-term-$it", "target-term-$it", "note ".repeat(20)) },
            rollingSummary = "Summary sentence. ".repeat(80),
        )
        val capped = BookMemoryPrompt.formatBookMemoryForPrompt(huge, "de")
        assertThat(capped.length).isAtMost(BookMemoryLimits.MAX_PROMPT_CHARS)
        assertThat(BookMemoryLimits.MAX_PROMPT_CHARS).isEqualTo(5000)
        assertThat(capped).contains("German")

        val customCap = BookMemoryPrompt.formatBookMemoryForPrompt(huge, "de", maxPromptChars = 1200)
        assertThat(customCap.length).isAtMost(1200)
        assertThat(customCap.length).isLessThan(capped.length)
        assertThat(customCap).contains("German")

        val system = TranslationPrompt.systemPrompt("de", french)
        assertThat(system).contains("Follow the locked glossary terms")
        assertThat(system).contains("harbor => port")
        assertThat(system).contains("pronouns, honorifics, and forms of address consistent in German")
    }

    @Test
    fun configurableGlossaryCapKeepsUserEditedTermsFirst() {
        val existing = (1..8).map { GlossaryEntry("locked$it", "giữ$it", userEdited = true) } +
            (1..20).map { GlossaryEntry("learned$it", "học$it") }
        val capped = BookMemoryMerger.capGlossary(existing, maxGlossaryTerms = 10)
        assertThat(capped).hasSize(10)
        assertThat(capped.count { it.userEdited }).isEqualTo(8)
        assertThat(capped.filterNot { it.userEdited }.map { it.sourceTerm })
            .containsExactly("learned19", "learned20")
            .inOrder()

        val merged = BookMemoryMerger.mergeGlossary(
            existing = existing,
            updates = (1..10).map { GlossaryEntry("new$it", "mới$it") },
            maxGlossaryTerms = 15,
        )
        assertThat(merged).hasSize(15)
        assertThat(merged.filter { it.userEdited }.map { it.sourceTerm })
            .containsExactlyElementsIn((1..8).map { "locked$it" })
            .inOrder()

        val repository = BookMemoryRepository(
            persistence = InMemoryBookMemoryPersistence(),
            clock = { 4L },
            idFactory = { "cap" },
            maxGlossaryTerms = { 10 },
        )
        repository.replaceProfile(
            repository.activeProfile()!!.copy(
                glossary = (1..4).map { GlossaryEntry("user$it", "sửa$it", userEdited = true) } +
                    (1..12).map { GlossaryEntry("auto$it", "tự$it") },
            ),
        )
        val stored = repository.activeProfile()!!.glossary
        assertThat(stored).hasSize(10)
        assertThat(stored.count { it.userEdited }).isEqualTo(4)
    }

    @Test
    fun recurringEarlyTermStaysProtectedOverStaleOneOffTerms() {
        var profile = BookProfile(
            id = "book",
            title = "Book 1",
            glossary = listOf(
                GlossaryEntry("harbor", "cảng", seenCount = 1, firstSeenPage = 1, lastSeenPage = 1),
                GlossaryEntry("wick", "bấc", seenCount = 1, firstSeenPage = 2, lastSeenPage = 2),
                GlossaryEntry("cobble", "đá cuội", seenCount = 1, firstSeenPage = 3, lastSeenPage = 3),
            ),
            pagesProcessed = 3,
        )
        profile = BookMemoryMerger.merge(
            profile,
            BookMemoryUpdate(),
            nowMs = 1L,
            maxGlossaryTerms = 10,
            sourceText = "The harbor bell rang again.",
        )
        assertThat(profile.glossary.first { it.sourceTerm == "harbor" }.seenCount).isEqualTo(2)
        assertThat(profile.glossary.first { it.sourceTerm == "harbor" }.lastSeenPage).isEqualTo(4)

        val crowded = profile.glossary + (1..8).map { index ->
            GlossaryEntry(
                sourceTerm = "oneoff$index",
                targetTerm = "lẻ$index",
                seenCount = 1,
                firstSeenPage = 4,
                lastSeenPage = 4,
            )
        }
        val capped = BookMemoryMerger.capGlossary(crowded, maxGlossaryTerms = 4, currentPage = 40)
        assertThat(capped.map { it.sourceTerm }).contains("harbor")
        assertThat(capped.none { it.sourceTerm == "wick" || it.sourceTerm == "cobble" }).isTrue()
        assertThat(capped).hasSize(4)
    }

    @Test
    fun graceWindowProtectsBrandNewTermOverOldStaleTerm() {
        val brandNew = GlossaryEntry(
            sourceTerm = "moonwell",
            targetTerm = "giếng trăng",
            seenCount = 1,
            firstSeenPage = 120,
            lastSeenPage = 120,
        )
        val stale = GlossaryEntry(
            sourceTerm = "oldlamp",
            targetTerm = "đèn cũ",
            seenCount = 2,
            firstSeenPage = 1,
            lastSeenPage = 0,
        )
        val capped = BookMemoryMerger.capGlossary(
            entries = listOf(stale, brandNew),
            maxGlossaryTerms = 1,
            currentPage = 120,
        )
        assertThat(capped.map { it.sourceTerm }).containsExactly("moonwell")
        assertThat(120 - stale.lastSeenPage).isEqualTo(120)

        val frequentStale = stale.copy(sourceTerm = "harbor", seenCount = 8)
        assertThat(BookMemoryMerger.glossaryScore(frequentStale, 120)).isGreaterThan(
            BookMemoryMerger.glossaryScore(brandNew, 120),
        )
        val graceWins = BookMemoryMerger.capGlossary(
            entries = listOf(frequentStale, brandNew),
            maxGlossaryTerms = 1,
            currentPage = 120,
        )
        assertThat(graceWins.map { it.sourceTerm }).containsExactly("moonwell")
    }

    @Test
    fun lockedGlossaryTermsAreNeverEvictedWhenOldAndRare() {
        val locked = GlossaryEntry(
            sourceTerm = "Mara",
            targetTerm = "Mara",
            userEdited = true,
            seenCount = 1,
            firstSeenPage = 1,
            lastSeenPage = 1,
        )
        val learned = (1..6).map { index ->
            GlossaryEntry(
                sourceTerm = "fresh$index",
                targetTerm = "mới$index",
                seenCount = 4,
                firstSeenPage = 80,
                lastSeenPage = 80,
            )
        }
        val capped = BookMemoryMerger.capGlossary(
            entries = listOf(locked) + learned,
            maxGlossaryTerms = 3,
            currentPage = 80,
        )
        assertThat(capped.map { it.sourceTerm }).contains("Mara")
        assertThat(capped.single { it.sourceTerm == "Mara" }.userEdited).isTrue()
        assertThat(capped).hasSize(3)
    }

    @Test
    fun sourceTextScanBumpsUsageWithoutDoubleCountingExtractorUpdate() {
        val profile = BookProfile(
            id = "book",
            title = "Book 1",
            glossary = listOf(
                GlossaryEntry("harbor", "cảng", seenCount = 2, firstSeenPage = 1, lastSeenPage = 3),
                GlossaryEntry("lantern", "đèn", seenCount = 1, firstSeenPage = 2, lastSeenPage = 2),
            ),
            pagesProcessed = 4,
        )
        val merged = BookMemoryMerger.merge(
            profile,
            BookMemoryUpdate(
                glossaryUpdates = listOf(GlossaryEntry("Harbor", "bến cảng", "place")),
            ),
            nowMs = 8L,
            sourceText = "They reached the harbor before dusk. The lantern stayed dark.",
        )
        val harbor = merged.glossary.first { it.sourceTerm.equals("harbor", ignoreCase = true) }
        val lantern = merged.glossary.first { it.sourceTerm == "lantern" }
        assertThat(merged.pagesProcessed).isEqualTo(5)
        assertThat(harbor.seenCount).isEqualTo(3)
        assertThat(harbor.lastSeenPage).isEqualTo(5)
        assertThat(harbor.firstSeenPage).isEqualTo(1)
        assertThat(harbor.targetTerm).isEqualTo("bến cảng")
        assertThat(lantern.seenCount).isEqualTo(2)
        assertThat(lantern.lastSeenPage).isEqualTo(5)
        assertThat(GlossaryTermMatcher.appearsIn("The artist left.", "art")).isFalse()
        assertThat(GlossaryTermMatcher.appearsIn("東京の夜", "東京")).isTrue()
    }

    @Test
    fun olderGlossaryJsonWithoutUsageFieldsStillLoads() {
        val decoded = BookMemoryJson.decode(
            """
            {
              "activeBookProfileId": "book",
              "profiles": [
                {
                  "id": "book",
                  "title": "Harbor",
                  "glossary": [
                    {"sourceTerm": "tide", "targetTerm": "thủy triều", "note": "sea", "userEdited": false}
                  ],
                  "charactersAndAddress": [],
                  "toneAndStyle": "",
                  "rollingSummary": "",
                  "pagesProcessed": 2,
                  "updatedAtMs": 9,
                  "toneLocked": false,
                  "summaryLocked": false
                }
              ]
            }
            """.trimIndent(),
        )
        val entry = decoded!!.profiles.single().glossary.single()
        assertThat(entry.sourceTerm).isEqualTo("tide")
        assertThat(entry.seenCount).isEqualTo(1)
        assertThat(entry.firstSeenPage).isEqualTo(0)
        assertThat(entry.lastSeenPage).isEqualTo(0)
        assertThat(entry.userEdited).isFalse()
    }

    @Test
    fun customTranslationRuleRoundTripsAndDefaultsWhenMissing() {
        val snapshot = BookMemorySnapshot(
            profiles = listOf(
                BookProfile(
                    id = "book",
                    title = "Harbor",
                    customTranslationRule = "Use academic terms and keep acronyms unchanged.",
                ),
            ),
            activeBookProfileId = "book",
        )
        val decoded = BookMemoryJson.decode(BookMemoryJson.encode(snapshot))
        assertThat(decoded!!.profiles.single().customTranslationRule)
            .isEqualTo("Use academic terms and keep acronyms unchanged.")

        val legacy = BookMemoryJson.decode(
            """
            {
              "activeBookProfileId": "book",
              "profiles": [
                {
                  "id": "book",
                  "title": "Harbor",
                  "glossary": [],
                  "charactersAndAddress": [],
                  "toneAndStyle": "",
                  "rollingSummary": "",
                  "pagesProcessed": 0,
                  "updatedAtMs": 1,
                  "toneLocked": false,
                  "summaryLocked": false
                }
              ]
            }
            """.trimIndent(),
        )
        assertThat(legacy!!.profiles.single().customTranslationRule).isEmpty()
    }

    @Test
    fun customTranslationRuleIsInjectedIntoTranslationAndExtractionPrompts() {
        val rule = "Use domain terms consistently and keep standard acronyms unchanged."
        val profile = BookProfile(
            id = "book",
            title = "Harbor",
            toneAndStyle = "Spare narration.",
            customTranslationRule = rule,
        )
        val memory = BookMemoryPrompt.formatBookMemoryForPrompt(profile, "fr")
        assertThat(memory).contains("Translation rule: $rule")
        val translation = TranslationPrompt.systemPrompt("fr", memory)
        assertThat(translation).contains(rule)
        assertThat(translation).contains("translation rule")

        val extraction = BookMemoryPrompt.buildExtractionPrompt(
            profile = profile,
            sourceText = "The harbor bell rang.",
            translatedText = "Chuông cảng vang lên.",
            sourceLanguage = "en",
            targetLanguage = "vi",
        )
        assertThat(extraction.system).contains(rule)
        assertThat(extraction.user).contains(rule)

        val blank = BookProfile(id = "book", title = "Harbor", toneAndStyle = "Spare narration.")
        val blankMemory = BookMemoryPrompt.formatBookMemoryForPrompt(blank, "fr")
        assertThat(blankMemory).doesNotContain("Translation rule:")
        val blankExtraction = BookMemoryPrompt.buildExtractionPrompt(
            profile = blank,
            sourceText = "The harbor bell rang.",
            translatedText = "Chuông cảng vang lên.",
            sourceLanguage = "en",
            targetLanguage = "vi",
        )
        assertThat(blankExtraction.system).doesNotContain("Follow this book translation rule")
        assertThat(blankExtraction.user).doesNotContain("Book translation rule:")
    }

    @Test
    fun extractionPromptTracksRelativeAgePeerStatusAndAddressPairs() {
        val extraction = BookMemoryPrompt.buildExtractionPrompt(
            profile = BookProfile(id = "book", title = "Harbor"),
            sourceText = "Mara and Jon are classmates.",
            translatedText = "Mara và Jon là bạn cùng lớp.",
            sourceLanguage = "en",
            targetLanguage = "vi",
        )
        assertThat(extraction.system).contains("relative age or peer group")
        assertThat(extraction.system).contains("same-age peer of X")
        assertThat(extraction.system).contains("elder/teacher")
        assertThat(extraction.system).contains("ONLY from lines where from speaks directly to to")
        assertThat(extraction.system).contains("same-age classmates, friends, and rivals should be recorded as peers")
        assertThat(extraction.user).contains("relative ages, peer status, or forms of address")
    }

    @Test
    fun batchRewriteParsesAndAppliesOnlySelectedItemsAsLocked() {
        val profile = BookProfile(
            id = "book",
            title = "Harbor",
            glossary = listOf(
                GlossaryEntry("harbor", "cảng", "place", seenCount = 3, firstSeenPage = 1, lastSeenPage = 4),
                GlossaryEntry("lantern", "đèn", "light"),
            ),
            charactersAndAddress = listOf(
                CharacterNote("Mara", "Mara", "cô"),
                CharacterNote("Jon", "Jon", "anh"),
            ),
        )
        val request = GlossaryRewritePrompt.requestJson(
            profile = profile,
            glossary = listOf(profile.glossary.first()),
            characters = listOf(profile.charactersAndAddress.first()),
            instruction = "Use a more formal register.",
            targetLanguage = "vi",
        )
        assertThat(request.getJSONArray("glossaryTerms").length()).isEqualTo(1)
        assertThat(request.getJSONArray("characters").length()).isEqualTo(1)
        assertThat(request.getString("instruction")).isEqualTo("Use a more formal register.")
        assertThat(GlossaryRewritePrompt.userPrompt(
            profile,
            listOf(profile.glossary.first()),
            listOf(profile.charactersAndAddress.first()),
            "Use a more formal register.",
            "vi",
        )).contains("harbor")

        val parsed = BookMemoryJson.parseUpdate(
            """
            {
              "glossaryUpdates": [
                {"sourceTerm": "harbor", "targetTerm": "bến cảng", "note": "formal"},
                {"sourceTerm": "lantern", "targetTerm": "đèn lồng", "note": "should stay unselected"}
              ],
              "characterUpdates": [
                {"name": "Mara", "targetName": "Ma-ra", "addressStyle": "chị"},
                {"name": "Jon", "targetName": "Giôn", "addressStyle": "ông"}
              ],
              "toneAndStyle": "",
              "rollingSummary": ""
            }
            """.trimIndent(),
        )
        assertThat(parsed).isNotNull()
        val preview = GlossaryRewriteApplier.preview(
            profile = profile,
            selectedGlossary = setOf("harbor"),
            selectedCharacters = setOf("Mara"),
            update = parsed!!,
        )
        assertThat(preview.map { it.key }).containsExactly("harbor", "Mara")

        val applied = GlossaryRewriteApplier.apply(
            profile = profile,
            selectedGlossary = setOf("harbor"),
            selectedCharacters = setOf("Mara"),
            update = parsed,
        )
        val harbor = applied.glossary.first { it.sourceTerm == "harbor" }
        val lantern = applied.glossary.first { it.sourceTerm == "lantern" }
        val mara = applied.charactersAndAddress.first { it.name == "Mara" }
        val jon = applied.charactersAndAddress.first { it.name == "Jon" }
        assertThat(harbor.targetTerm).isEqualTo("bến cảng")
        assertThat(harbor.note).isEqualTo("formal")
        assertThat(harbor.userEdited).isTrue()
        assertThat(harbor.seenCount).isEqualTo(3)
        assertThat(lantern.targetTerm).isEqualTo("đèn")
        assertThat(lantern.userEdited).isFalse()
        assertThat(mara.targetName).isEqualTo("Ma-ra")
        assertThat(mara.addressStyle).isEqualTo("chị")
        assertThat(mara.userEdited).isTrue()
        assertThat(jon.targetName).isEqualTo("Jon")
        assertThat(jon.userEdited).isFalse()
    }

    @Test
    fun manualGlossaryAndCharacterEditsStayLockedAgainstBackgroundUpdates() {
        val edited = BookProfile(
            id = "book",
            title = "Harbor",
            glossary = listOf(GlossaryEntry("harbor", "bến cảng", "chosen", userEdited = true)),
            charactersAndAddress = listOf(CharacterNote("Mara", "Ma-ra", "chị", userEdited = true)),
        )
        val merged = BookMemoryMerger.merge(
            edited,
            BookMemoryUpdate(
                glossaryUpdates = listOf(GlossaryEntry("harbor", "cảng", "model")),
                characterUpdates = listOf(CharacterNote("Mara", "Mara", "cô")),
            ),
            nowMs = 4L,
            sourceText = "Mara reached the harbor.",
        )
        val harbor = merged.glossary.single()
        val mara = merged.charactersAndAddress.single()
        assertThat(harbor.targetTerm).isEqualTo("bến cảng")
        assertThat(harbor.note).isEqualTo("chosen")
        assertThat(harbor.userEdited).isTrue()
        assertThat(mara.targetName).isEqualTo("Ma-ra")
        assertThat(mara.addressStyle).isEqualTo("chị")
        assertThat(mara.userEdited).isTrue()
    }

    @Test
    fun glossaryPriorityPutsUserEditsBeforeFrequentThenNewestTerms() {
        val ordered = BookMemoryPrompt.prioritizeGlossary(
            listOf(
                GlossaryEntry("rare-old", "a", seenCount = 1, firstSeenPage = 1, lastSeenPage = 1),
                GlossaryEntry("frequent", "b", seenCount = 8, firstSeenPage = 2, lastSeenPage = 4),
                GlossaryEntry("newer", "c", seenCount = 2, firstSeenPage = 6, lastSeenPage = 9),
                GlossaryEntry("user-earlier", "d", userEdited = true, updatedAtMs = 10L, seenCount = 1),
                GlossaryEntry("user-latest", "e", userEdited = true, updatedAtMs = 30L, seenCount = 1),
            ),
        )
        assertThat(ordered.map { it.sourceTerm }).containsExactly(
            "user-latest",
            "user-earlier",
            "frequent",
            "newer",
            "rare-old",
        ).inOrder()

        val characters = BookMemoryPrompt.prioritizeCharacters(
            listOf(
                CharacterNote("Learned", "Learned", ""),
                CharacterNote("Edited", "Edited", "", userEdited = true, updatedAtMs = 5L),
            ),
        )
        assertThat(characters.map { it.name }).containsExactly("Edited", "Learned").inOrder()

        val displayed = BookMemoryPrompt.alphabeticalGlossary(
            listOf(
                GlossaryEntry("tide", "thủy triều", userEdited = true),
                GlossaryEntry("Harbor", "cảng"),
                GlossaryEntry("anchor", "neo"),
                GlossaryEntry("harbor", "bến"),
            ),
        )
        assertThat(displayed.map { it.sourceTerm }).containsExactly("anchor", "Harbor", "harbor", "tide").inOrder()
        assertThat(
            BookMemoryPrompt.alphabeticalCharacters(
                listOf(
                    CharacterNote("mara", "mara", ""),
                    CharacterNote("An", "An", ""),
                    CharacterNote("Mara", "Mara", ""),
                ),
            ).map { it.name },
        ).containsExactly("An", "Mara", "mara").inOrder()
        assertThat(
            BookMemoryPrompt.prioritizeGlossary(displayed).first().sourceTerm,
        ).isEqualTo("tide")
    }

    @Test
    fun formatBookMemoryKeepsUserEditedTermsUnderTightPromptCap() {
        val profile = BookProfile(
            id = "book",
            title = "Harbor",
            glossary = listOf(
                GlossaryEntry("gracefully", "một cách duyên dáng", userEdited = true, updatedAtMs = 9L),
                GlossaryEntry("harbor", "cảng", seenCount = 4),
            ),
            rollingSummary = "Long summary. ".repeat(200),
            customTranslationRule = "Keep locked names.",
        )
        val full = BookMemoryPrompt.formatBookMemoryForPrompt(profile, "vi")
        assertThat(full.indexOf("gracefully =>")).isLessThan(full.indexOf("harbor =>"))
        val capped = BookMemoryPrompt.formatBookMemoryForPrompt(profile, "vi", maxPromptChars = 420)
        assertThat(capped.length).isAtMost(420)
        assertThat(capped).contains("gracefully => một cách duyên dáng")
        assertThat(capped).contains("Translation rule: Keep locked names.")
    }

    @Test
    fun matchTermsForPageFindsLatinCjkAndVietnameseTermsForThePrompt() {
        val profile = BookProfile(
            id = "book",
            title = "Harbor",
            glossary = listOf(
                GlossaryEntry("harbor", "cảng", seenCount = 3),
                GlossaryEntry("gracefully", "một cách duyên dáng", userEdited = true, updatedAtMs = 4L),
                GlossaryEntry("東京", "Tokyo"),
                GlossaryEntry("duyên dáng", "graceful"),
            ),
            charactersAndAddress = listOf(CharacterNote("Mara", "Ma-ra", "chị", userEdited = true)),
        )
        val page = "Gracefully, Mara crossed the harbor toward 東京, duyên dáng."
        val matches = BookMemoryPrompt.matchTermsForPage(profile, page)
        assertThat(matches.glossary.map { it.sourceTerm }).containsExactly(
            "gracefully",
            "harbor",
            "duyên dáng",
            "東京",
        ).inOrder()
        assertThat(matches.characters.map { it.name }).containsExactly("Mara")
        assertThat(BookMemoryPrompt.matchTermsForPage(profile, "She moved ungracefully.").glossary).isEmpty()

        val mandatory = BookMemoryPrompt.formatMandatoryGlossary(matches)
        val prompt = TranslationPrompt.userPrompt(
            pageText = page,
            sourceLanguage = "en",
            targetLanguage = "vi",
            previousContext = null,
            mandatoryGlossary = mandatory,
        )
        assertThat(prompt).contains("Mandatory glossary for this page (must use these exact translations):")
        assertThat(prompt.indexOf("gracefully => một cách duyên dáng")).isLessThan(prompt.indexOf(com.grokbookreader.app.translation.TranslationPrompt.TRANSLATE_OPEN))
        assertThat(prompt).contains("東京 => Tokyo")
        assertThat(prompt).contains("duyên dáng => graceful")
        assertThat(TranslationPrompt.systemPrompt("vi", "Glossary")).contains(
            "Locked and mandatory glossary translations always take precedence over general literary phrasing.",
        )
    }

    @Test
    fun backgroundExtractionKeepsGlossaryRevisionWhileLegacyJsonDefaultsToZero() = runBlocking {
        val repository = BookMemoryRepository(
            persistence = InMemoryBookMemoryPersistence(),
            clock = { 3L },
            idFactory = { "only" },
        )
        repository.mutate("only") { current -> current.copy(userGlossaryRevision = 4L) }
        repository.applyUpdate(
            "only",
            BookMemoryUpdate(glossaryUpdates = listOf(GlossaryEntry("tide", "thủy triều"))),
        )
        assertThat(repository.activeProfile()?.userGlossaryRevision).isEqualTo(4L)

        val legacy = BookMemoryJson.decode(
            """
            {"activeBookProfileId":"book","profiles":[{"id":"book","title":"Harbor","glossary":[{"sourceTerm":"tide","targetTerm":"marée"}],"charactersAndAddress":[],"toneAndStyle":"","rollingSummary":"","pagesProcessed":0,"updatedAtMs":1,"toneLocked":false,"summaryLocked":false}]}
            """.trimIndent(),
        )
        assertThat(legacy!!.profiles.single().userGlossaryRevision).isEqualTo(0L)
        assertThat(legacy.profiles.single().glossary.single().updatedAtMs).isEqualTo(0L)
    }
}
