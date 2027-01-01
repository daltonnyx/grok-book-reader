package com.grokbookreader.app

import com.grokbookreader.app.comic.ComicConsistency
import com.grokbookreader.app.memory.BookProfile
import com.grokbookreader.app.memory.CharacterNamePolicy
import com.grokbookreader.app.memory.CharacterNote
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CharacterNameV68Test {
    @Test fun sinoVietnameseNames() {
        assertEquals("Diệp Tinh Hà", CharacterNamePolicy.sinoVietnameseName("YE XINGHE"))
        assertEquals("An Tuyết Vân", CharacterNamePolicy.sinoVietnameseName("AN XUEYUN"))
        assertEquals("Diệp Tinh Vân", CharacterNamePolicy.sinoVietnameseName("Ye Xingyun"))
    }

    @Test fun backfillDoesNotOverrideUserEditedName() {
        val auto = CharacterNote("AN XUEYUN", "An Xueyun", "same-age peer", userEdited = false)
        assertEquals("An Tuyết Vân", CharacterNamePolicy.cleanCharacter(auto, "vi").targetName)
        val edited = auto.copy(userEdited = true)
        assertEquals("An Xueyun", CharacterNamePolicy.cleanCharacter(edited, "vi").targetName)
        val english = CharacterNamePolicy.cleanCharacter(auto, "en")
        assertEquals("An Xueyun", english.targetName)
    }

    @Test fun nicknameIsStrippedFromAddressStyle() {
        val style = "same-age peer / best friend of Ye Xinghe; addressed affectionately as \"Hành Hạ\" by juniors"
        val cleaned = CharacterNamePolicy.cleanAddressText(style)
        assertFalse(cleaned.text.contains("Hành Hạ"))
        assertTrue(cleaned.text.contains("same-age peer"))
        assertTrue(cleaned.aliases.isEmpty())
        val inSource = CharacterNamePolicy.cleanAddressText(style, "They called her Hành Hạ.")
        assertEquals(listOf("Hành Hạ"), inSource.aliases)
    }

    @Test fun leakedNicknameIsRestoredToTargetName() {
        val names = listOf(
            ComicConsistency.KnownName("YE XINGHE", listOf("YE XINGHE"), "Diệp Tinh Hà", true),
            ComicConsistency.KnownName("AN XUEYUN", listOf("AN XUEYUN", "AN XUE YUN"), "An Tuyết Vân", true),
        )
        val a = ComicConsistency.restoreForeignNickname("YE XINGHE", "Hành Hạ", names, listOf("Hành Hạ"), "vi")
        assertEquals("Diệp Tinh Hà", a.text)
        val b = ComicConsistency.restoreForeignNickname(
            "DO YOU LIKE AN XUE YUN?",
            "Cậu có thích Hành Hạ không?",
            names,
            listOf("Hành Hạ"),
            "vi",
        )
        assertEquals("Cậu có thích An Tuyết Vân không?", b.text)
    }

    @Test fun profileCleanupKeepsOtherCharacters() {
        val profile = BookProfile(
            id = "b",
            title = "t",
            charactersAndAddress = listOf(
                CharacterNote("YE XINGHE", "Ye Xinghe", "peer"),
                CharacterNote("AN XUEYUN", "An Xueyun", "addressed affectionately as \"Hành Hạ\" by juniors"),
            ),
        )
        val cleaned = CharacterNamePolicy.cleanProfile(profile, "vi")
        assertEquals("Diệp Tinh Hà", cleaned.charactersAndAddress[0].targetName)
        assertEquals("An Tuyết Vân", cleaned.charactersAndAddress[1].targetName)
        assertFalse(cleaned.charactersAndAddress[1].addressStyle.contains("Hành Hạ"))
    }
}
