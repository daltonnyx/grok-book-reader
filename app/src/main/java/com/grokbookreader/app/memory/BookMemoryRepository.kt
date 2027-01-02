package com.grokbookreader.app.memory

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

interface BookMemoryPersistence {
    fun read(): String?
    fun write(json: String)
}

class InMemoryBookMemoryPersistence(
    initial: String? = null,
) : BookMemoryPersistence {
    private var stored: String? = initial

    override fun read(): String? = stored

    override fun write(json: String) {
        stored = json
    }
}

class SharedPreferencesBookMemoryPersistence(context: Context) : BookMemoryPersistence {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    override fun read(): String? = prefs.getString(KEY_SNAPSHOT, null)

    override fun write(json: String) {
        prefs.edit().putString(KEY_SNAPSHOT, json).apply()
    }

    companion object {
        private const val PREFS = "grok_book_memory"
        private const val KEY_SNAPSHOT = "snapshot_json"
    }
}

class BookMemoryRepository(
    private val persistence: BookMemoryPersistence,
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val idFactory: () -> String = { UUID.randomUUID().toString() },
    private val maxGlossaryTerms: () -> Int = { BookMemoryLimits.DEFAULT_MAX_GLOSSARY },
    private val maxRelationships: () -> Int = { RelationshipRules.DEFAULT_MAX_RELATIONSHIPS },
    private val onProfileDeleted: (String) -> Unit = {},
    private val targetLanguage: () -> String = { "vi" },
    private val onMigrationLog: (String) -> Unit = {},
    private val sourceLanguage: () -> String = { "en" },
) {
    private val mutex = Mutex()
    private val profileMutexes = mutableMapOf<String, Mutex>()
    private val _snapshot = MutableStateFlow(loadOrCreate())
    val snapshot: StateFlow<BookMemorySnapshot> = _snapshot.asStateFlow()

    fun current(): BookMemorySnapshot = _snapshot.value

    fun activeProfile(): BookProfile? = _snapshot.value.activeProfile()

    @Synchronized
    fun setActive(profileId: String?) {
        val nextId = profileId?.takeIf { id -> _snapshot.value.profiles.any { it.id == id } }
        publish(_snapshot.value.copy(activeBookProfileId = nextId))
    }

    @Synchronized
    fun createAndActivate(title: String? = null): BookProfile {
        val profiles = _snapshot.value.profiles
        val nextTitle = title?.trim().orEmpty().ifBlank { nextBookTitle(profiles) }
        val profile = BookProfile(
            id = idFactory(),
            title = nextTitle,
            updatedAtMs = clock(),
        )
        publish(
            BookMemorySnapshot(
                profiles = profiles + profile,
                activeBookProfileId = profile.id,
            ),
        )
        return profile
    }

    @Synchronized
    fun rename(profileId: String, title: String) {
        val clean = title.trim()
        if (clean.isBlank()) return
        updateProfile(profileId) { it.copy(title = clean, updatedAtMs = clock()) }
    }

    @Synchronized
    fun delete(profileId: String) {
        val remaining = _snapshot.value.profiles.filterNot { it.id == profileId }
        val active = _snapshot.value.activeBookProfileId.takeIf { id -> remaining.any { it.id == id } }
        profileMutexes.remove(profileId)
        publish(BookMemorySnapshot(profiles = remaining, activeBookProfileId = active))
        onProfileDeleted(profileId)
    }

    @Synchronized
    fun clearMemory(profileId: String) {
        updateProfile(profileId) { current ->
            current.cleared(clock()).copy(userGlossaryRevision = current.userGlossaryRevision + 1)
        }
    }

    @Synchronized
    fun replaceProfile(profile: BookProfile) {
        mutate(profile.id) { profile }
    }

    @Synchronized
    fun mutate(profileId: String, transform: (BookProfile) -> BookProfile) {
        updateProfile(profileId) { current ->
            BookMemoryMerger.enforceCaps(transform(current), maxGlossaryTerms(), maxRelationships()).copy(updatedAtMs = clock())
        }
    }

    /**
     * v54: applies appearance notes proposed by the comic Vision request and bumps seenCount of
     * relationship pairs that were used with decent speaker confidence. No network request.
     */
    @Synchronized
    fun applyComicObservations(
        profileId: String,
        appearances: List<CharacterNote>,
        usedPairs: List<Pair<String, String>>,
    ) {
        if (appearances.isEmpty() && usedPairs.isEmpty()) return
        val current = _snapshot.value.profiles.firstOrNull { it.id == profileId } ?: return
        val characters = BookMemoryMerger.mergeAppearances(current.charactersAndAddress, appearances)
        val keys = usedPairs.mapNotNull { (from, to) ->
            val f = RelationshipRules.resolveCharacter(from, characters) ?: return@mapNotNull null
            val t = RelationshipRules.resolveCharacter(to, characters) ?: return@mapNotNull null
            if (f == t) null else RelationshipRules.pairKey(f, t)
        }.toSet()
        val relationships = if (keys.isEmpty()) current.relationships else current.relationships.map { rel ->
            if (rel.key() in keys) rel.copy(seenCount = rel.seenCount.coerceAtLeast(1) + 1) else rel
        }
        if (characters == current.charactersAndAddress && relationships == current.relationships) return
        updateProfile(profileId) { it.copy(charactersAndAddress = characters, relationships = relationships) }
    }

    @Synchronized
    fun enforceGlossaryCaps() {
        val snapshot = _snapshot.value
        val capped = snapshot.profiles.map { profile ->
            BookMemoryMerger.enforceCaps(profile, maxGlossaryTerms(), maxRelationships())
        }
        if (capped != snapshot.profiles) {
            publish(snapshot.copy(profiles = capped))
        }
    }

    suspend fun applyUpdate(
        profileId: String,
        update: BookMemoryUpdate,
        sourceText: String = "",
    ): BookProfile? {
        val profileMutex = mutex.withLock {
            profileMutexes.getOrPut(profileId) { Mutex() }
        }
        return profileMutex.withLock {
            synchronized(this) {
                val current = _snapshot.value.profiles.firstOrNull { it.id == profileId } ?: return@synchronized null
                val merged = BookMemoryMerger.merge(
                    current,
                    update,
                    clock(),
                    maxGlossaryTerms(),
                    sourceText,
                    maxRelationships(),
                    targetLanguage(),
                    sourceLanguage(),
                )
                updateProfile(profileId) { merged }
                merged
            }
        }
    }

    private fun updateProfile(profileId: String, transform: (BookProfile) -> BookProfile) {
        val snapshot = _snapshot.value
        val profiles = snapshot.profiles.map { profile ->
            if (profile.id == profileId) transform(profile) else profile
        }
        publish(snapshot.copy(profiles = profiles))
    }

    private fun loadOrCreate(): BookMemorySnapshot {
        val decoded = BookMemoryJson.decode(persistence.read())
        if (decoded != null && decoded.profiles.isNotEmpty()) {
            val formsMigrated = RelationshipFormsMigration.migrate(decoded, targetLanguage())
            val nameResult = CharacterNamePolicy.migrateWithReport(formsMigrated, targetLanguage())
            val migrated = nameResult.snapshot
            if (migrated !== decoded) persistence.write(BookMemoryJson.encode(migrated))
            if (nameResult.logLines.isNotEmpty()) {
                onMigrationLog("Name sanitizer cleaned book memory: " + nameResult.logLines.joinToString(" | "))
            }
            return migrated
        }
        val profile = BookProfile(
            id = idFactory(),
            title = BookMemoryLimits.DEFAULT_TITLE,
            updatedAtMs = clock(),
        )
        val created = BookMemorySnapshot(profiles = listOf(profile), activeBookProfileId = profile.id)
        persistence.write(BookMemoryJson.encode(created))
        return created
    }

    private fun publish(snapshot: BookMemorySnapshot) {
        persistence.write(BookMemoryJson.encode(snapshot))
        _snapshot.value = snapshot
    }

    private fun nextBookTitle(profiles: List<BookProfile>): String {
        var index = profiles.size + 1
        val titles = profiles.map { it.title.lowercase() }.toSet()
        while ("book $index" in titles) index++
        return "Book $index"
    }
}
