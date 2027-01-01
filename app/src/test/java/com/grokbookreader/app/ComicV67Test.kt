package com.grokbookreader.app

import com.grokbookreader.app.comic.ComicConsistency
import com.grokbookreader.app.comic.ComicOcrBlock
import com.grokbookreader.app.comic.ComicPageArt
import com.grokbookreader.app.comic.ComicRect
import com.grokbookreader.app.memory.BookProfile
import com.grokbookreader.app.memory.CharacterNote
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ComicV67Test {
    private val profile = BookProfile(
        id = "b",
        title = "Star Martial God Technique",
        charactersAndAddress = listOf(
            CharacterNote(name = "Ha Vu Ninh", targetName = "Hạ Vũ Ninh", addressStyle = ""),
            CharacterNote(name = "Elder Brother", targetName = "Hạ Vũ Ninh", addressStyle = ""),
        ),
    )

    @Test fun swappedNamesAreRestoredToSourceNames() {
        val names = ComicConsistency.knownNames(profile)
        val source = "ELDER BROTHER XINGYUN, STOP HITTING ELDER BROTHER XINGHE!"
        val bad = "Sư huynh Hạ Vũ Ninh, đừng đánh sư huynh Hạ Vũ Ninh nữa!"
        val fixed = ComicConsistency.guardSwappedNames(source, bad, names)
        assertTrue(fixed.text, fixed.text.contains("Xingyun"))
        assertTrue(fixed.text, fixed.text.contains("Xinghe"))
        assertFalse(fixed.text, fixed.text.contains("Hạ Vũ Ninh"))
    }

    @Test fun correctNamesAreLeftAlone() {
        val names = ComicConsistency.knownNames(profile)
        val ok = "Huynh trưởng Tinh Vân, đừng đánh huynh trưởng Tinh Hà nữa!"
        // Unknown renderings cannot be verified; the guard only acts when a known other character appears.
        val source = "ELDER BROTHER XINGYUN, STOP HITTING ELDER BROTHER XINGHE!"
        assertEquals(ok, ComicConsistency.guardSwappedNames(source, ok, names).text)
    }

    @Test fun genericTitlesAreNotNames() {
        assertTrue(ComicConsistency.isGenericTitle("Elder Brother"))
        assertTrue(ComicConsistency.isGenericTitle("Senior"))
        assertFalse(ComicConsistency.isGenericTitle("Xingyun"))
        val names = ComicConsistency.knownNames(profile)
        assertTrue(names.none { it.canonical == "Elder Brother" })
    }

    private val art = ComicPageArt.ArtArea(ComicRect(64, 161, 1185, 1814), true)

    @Test fun creditOnBottomBorderIsDropped() {
        val credit = ComicOcrBlock("CASVAL-SUBS", ComicRect(200, 1790, 420, 1825))
        assertTrue(ComicPageArt.isNonTranslatable(credit, art, 1248, 1972))
    }

    @Test fun dialogueNearEdgeIsKept() {
        val bubble = ComicOcrBlock("LET ME GO! JUST LET ME BASH HIM TO DEATH!", ComicRect(150, 1700, 420, 1800))
        assertFalse(ComicPageArt.isNonTranslatable(bubble, art, 1248, 1972))
        val subsWord = ComicOcrBlock("WE SUBSCRIBE AND SUBS ARE FINE", ComicRect(150, 1780, 500, 1810))
        assertFalse(ComicPageArt.isNonTranslatable(subsWord, art, 1248, 1972))
    }

    @Test fun watermarkOutsideStillDropped() {
        val wm = ComicOcrBlock("最快更新 manhuatai.com", ComicRect(160, 100, 1100, 140))
        assertTrue(ComicPageArt.isNonTranslatable(wm, art, 1248, 1972))
    }
}
