package com.grokbookreader.app

import com.grokbookreader.app.memory.BookAppMappingStore
import com.grokbookreader.app.memory.BookMemoryRepository
import com.grokbookreader.app.memory.InMemoryBookAppMappingPersistence
import com.grokbookreader.app.memory.InMemoryBookMemoryPersistence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BookAppMappingStoreTest {
    private var now = 1L

    @Test
    fun persistsAcrossStoreInstances() {
        val persistence = InMemoryBookAppMappingPersistence()
        val store = BookAppMappingStore(persistence) { now++ }
        assertTrue(store.put("app.reader", "One Piece - Chapter 3", "op"))
        val reloaded = BookAppMappingStore(persistence)
        val found = reloaded.find("app.reader", "one piece")
        assertEquals("op", found?.profileId)
        assertEquals("one piece", found?.normalizedTitle)
    }

    @Test
    fun ignoresGenericTitlesAndBlankPackages() {
        val store = BookAppMappingStore(InMemoryBookAppMappingPersistence())
        assertFalse(store.put("app.reader", "Library", "a"))
        assertFalse(store.put("app.reader", "Chapter 2", "a"))
        assertFalse(store.put("", "Dune", "a"))
        assertTrue(store.all().isEmpty())
    }

    @Test
    fun newerMappingReplacesSameAppAndTitle() {
        val store = BookAppMappingStore(InMemoryBookAppMappingPersistence()) { now++ }
        store.put("app.reader", "Dune", "a")
        store.put("app.reader", "DUNE", "b")
        assertEquals(1, store.all().size)
        assertEquals("b", store.find("app.reader", "Dune")?.profileId)
        store.put("app.other", "Dune", "c")
        assertEquals("c", store.find("app.other", "Dune")?.profileId)
        assertEquals("b", store.latestFor("b")?.profileId)
    }

    @Test
    fun deletingProfileRemovesItsMappings() {
        val persistence = InMemoryBookAppMappingPersistence()
        val store = BookAppMappingStore(persistence) { now++ }
        var ids = 0
        val books = BookMemoryRepository(
            persistence = InMemoryBookMemoryPersistence(),
            idFactory = { "id" + (++ids) },
            onProfileDeleted = { store.removeProfile(it) },
        )
        val first = books.activeProfile()!!
        val second = books.createAndActivate("Second")
        store.put("app.reader", "Dune", first.id)
        store.put("app.reader", "Naruto", second.id)
        store.put("app.other", "Naruto", second.id)
        books.delete(second.id)
        assertEquals(1, store.all().size)
        assertNull(store.find("app.reader", "Naruto"))
        assertEquals(first.id, store.find("app.reader", "Dune")?.profileId)
        assertEquals(1, BookAppMappingStore(persistence).all().size)
    }

    @Test
    fun retainProfilesDropsOrphans() {
        val store = BookAppMappingStore(InMemoryBookAppMappingPersistence())
        store.put("app.reader", "Dune", "a")
        store.put("app.reader", "Naruto", "b")
        store.retainProfiles(setOf("a"))
        assertEquals(listOf("a"), store.all().map { it.profileId })
    }

    @Test
    fun corruptJsonLoadsAsEmpty() {
        assertTrue(BookAppMappingStore(InMemoryBookAppMappingPersistence("{not json")).all().isEmpty())
    }
}
