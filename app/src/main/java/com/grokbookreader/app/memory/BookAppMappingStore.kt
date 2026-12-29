package com.grokbookreader.app.memory

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

interface BookAppMappingPersistence {
    fun read(): String?
    fun write(json: String)
}

class InMemoryBookAppMappingPersistence(initial: String? = null) : BookAppMappingPersistence {
    private var stored: String? = initial
    override fun read(): String? = stored
    override fun write(json: String) {
        stored = json
    }
}

class SharedPreferencesBookAppMappingPersistence(context: Context) : BookAppMappingPersistence {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    override fun read(): String? = prefs.getString(KEY, null)
    override fun write(json: String) {
        prefs.edit().putString(KEY, json).apply()
    }

    companion object {
        private const val PREFS = "grok_book_app_mappings"
        private const val KEY = "mappings_json"
    }
}

/** Persisted app + normalized reader title -> book profile mappings. */
class BookAppMappingStore(
    private val persistence: BookAppMappingPersistence,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    private var mappings: MutableList<BookAppMapping> = decode(persistence.read()).toMutableList()

    @Synchronized
    fun all(): List<BookAppMapping> = mappings.toList()

    @Synchronized
    fun find(packageName: String?, title: String?): BookAppMapping? {
        val pkg = packageName?.takeIf { it.isNotBlank() } ?: return null
        val normalized = BookTitleNormalizer.normalize(title)
        if (normalized.isEmpty()) return null
        return mappings.firstOrNull { it.packageName == pkg && it.normalizedTitle == normalized }
    }

    /** Most recently confirmed mapping for [profileId], used as "the app/title last linked to the book". */
    @Synchronized
    fun latestFor(profileId: String): BookAppMapping? =
        mappings.filter { it.profileId == profileId }.maxByOrNull { it.updatedAtMs }

    /** Remembers that [title] in [packageName] is [profileId]. Requires a meaningful title. */
    @Synchronized
    fun put(packageName: String?, title: String?, profileId: String): Boolean {
        val pkg = packageName?.takeIf { it.isNotBlank() } ?: return false
        if (!BookTitleNormalizer.isMeaningful(title)) return false
        val normalized = BookTitleNormalizer.normalize(title)
        if (normalized.isEmpty() || profileId.isBlank()) return false
        mappings.removeAll { it.packageName == pkg && it.normalizedTitle == normalized }
        mappings += BookAppMapping(pkg, normalized, profileId, BookTitleNormalizer.displayTitle(title), clock())
        if (mappings.size > MAX_MAPPINGS) {
            mappings = mappings.sortedByDescending { it.updatedAtMs }.take(MAX_MAPPINGS).toMutableList()
        }
        persist()
        return true
    }

    /** Reverts only the entries changed between [before] and [after], unless changed again since. */
    @Synchronized
    fun revertChanges(
        before: List<BookAppMapping>,
        after: List<BookAppMapping>,
        existingProfiles: Set<String>,
    ) {
        val keys = (before + after).map { it.packageName to it.normalizedTitle }.distinct()
        var changed = false
        for (key in keys) {
            fun matches(m: BookAppMapping) = m.packageName == key.first && m.normalizedTitle == key.second
            val old = before.firstOrNull { matches(it) }
            val applied = after.firstOrNull { matches(it) }
            if (old == applied) continue
            val current = mappings.firstOrNull { matches(it) }
            if (current != applied) continue
            mappings.removeAll { matches(it) }
            if (old != null && old.profileId in existingProfiles) mappings += old
            changed = true
        }
        if (changed) persist()
    }

    @Synchronized
    fun remove(packageName: String?, title: String?): Boolean {
        val pkg = packageName?.takeIf { it.isNotBlank() } ?: return false
        val normalized = BookTitleNormalizer.normalize(title)
        val removed = mappings.removeAll { it.packageName == pkg && it.normalizedTitle == normalized }
        if (removed) persist()
        return removed
    }

    @Synchronized
    fun removeProfile(profileId: String): Int {
        val before = mappings.size
        mappings.removeAll { it.profileId == profileId }
        val removed = before - mappings.size
        if (removed > 0) persist()
        return removed
    }

    /** Drops mappings whose book no longer exists. */
    @Synchronized
    fun retainProfiles(existingIds: Set<String>) {
        if (mappings.removeAll { it.profileId !in existingIds }) persist()
    }

    private fun persist() {
        persistence.write(encode(mappings))
    }

    companion object {
        const val MAX_MAPPINGS = 500

        fun encode(mappings: List<BookAppMapping>): String {
            val array = JSONArray()
            mappings.forEach { m ->
                array.put(
                    JSONObject()
                        .put("package", m.packageName)
                        .put("title", m.normalizedTitle)
                        .put("display", m.displayTitle)
                        .put("profileId", m.profileId)
                        .put("updatedAtMs", m.updatedAtMs),
                )
            }
            return JSONObject().put("version", 1).put("mappings", array).toString()
        }

        fun decode(raw: String?): List<BookAppMapping> {
            if (raw.isNullOrBlank()) return emptyList()
            return runCatching {
                val array = JSONObject(raw).optJSONArray("mappings") ?: JSONArray()
                buildList {
                    for (i in 0 until array.length()) {
                        val item = array.optJSONObject(i) ?: continue
                        val pkg = item.optString("package").trim()
                        val title = item.optString("title").trim()
                        val id = item.optString("profileId").trim()
                        if (pkg.isEmpty() || title.isEmpty() || id.isEmpty()) continue
                        add(
                            BookAppMapping(
                                packageName = pkg,
                                normalizedTitle = title,
                                profileId = id,
                                displayTitle = item.optString("display").trim(),
                                updatedAtMs = item.optLong("updatedAtMs", 0L),
                            ),
                        )
                    }
                }
            }.getOrDefault(emptyList())
        }
    }
}
