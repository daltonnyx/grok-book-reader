package com.grokbookreader.app.translation

import org.json.JSONObject
import java.io.File

/**
 * v60: latest scene per book, saved as scene.json in the book's comic_store folder,
 * next to context.json. Keeps only the current scene and the one before it. No images.
 */
class SceneStore(private val storageDir: File?) {
    private val memory = HashMap<String, Pair<SceneContext?, SceneContext?>>()

    private fun safeBookId(bookId: String): String =
        bookId.ifBlank { "none" }.replace(Regex("[^A-Za-z0-9._-]"), "_").take(80)

    private fun file(bookId: String): File? = storageDir?.let { File(File(it, safeBookId(bookId)), FILE) }

    @Synchronized
    fun current(bookId: String): SceneContext? = load(bookId).first

    @Synchronized
    fun previous(bookId: String): SceneContext? = load(bookId).second

    private fun load(bookId: String): Pair<SceneContext?, SceneContext?> {
        memory[bookId]?.let { return it }
        var pair: Pair<SceneContext?, SceneContext?> = null to null
        val f = file(bookId)
        if (f != null && f.isFile) {
            pair = try {
                val root = JSONObject(f.readText(Charsets.UTF_8))
                SceneContext.decode(root.optJSONObject("scene")?.toString()) to
                    SceneContext.decode(root.optJSONObject("previous")?.toString())
            } catch (_: Exception) {
                null to null
            }
        }
        memory[bookId] = pair
        return pair
    }

    /** Applies a page result and returns the scene now stored. */
    @Synchronized
    fun update(bookId: String, parsed: SceneContext?, chapterChanged: Boolean = false): SceneContext? {
        val (cur, prev) = load(bookId)
        val next = SceneContext.next(cur, parsed, chapterChanged)?.copy(shift = false)
        val before = if (chapterChanged) null else if (next != cur) cur else prev
        save(bookId, next, before)
        return next
    }

    /** v71: strips any denied/poisoned character names from persisted scene settings. */
    @Synchronized
    fun sanitize(bookId: String, deniedNames: List<String>): Boolean {
        if (deniedNames.isEmpty()) return false
        val (cur, prev) = load(bookId)
        val cleanCur = cur?.let { c ->
            val nextSetting = com.grokbookreader.app.memory.CharacterNamePolicy.stripDeniedFromText(c.setting, deniedNames)
            if (nextSetting != c.setting) c.copy(setting = nextSetting) else c
        }
        val cleanPrev = prev?.let { pScene ->
            val nextSetting = com.grokbookreader.app.memory.CharacterNamePolicy.stripDeniedFromText(pScene.setting, deniedNames)
            if (nextSetting != pScene.setting) pScene.copy(setting = nextSetting) else pScene
        }
        if (cleanCur == cur && cleanPrev == prev) return false
        save(bookId, cleanCur, cleanPrev)
        return true
    }

    @Synchronized
    fun reset(bookId: String) {
        save(bookId, null, null)
    }

    private fun save(bookId: String, current: SceneContext?, previous: SceneContext?) {
        memory[bookId] = current to previous
        val f = file(bookId) ?: return
        try {
            if (current == null && previous == null) {
                f.delete()
                return
            }
            f.parentFile?.mkdirs()
            val json = JSONObject()
            if (current != null) json.put("scene", JSONObject(current.encode()))
            if (previous != null) json.put("previous", JSONObject(previous.encode()))
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText(json.toString(), Charsets.UTF_8)
            if (!tmp.renameTo(f)) {
                f.writeText(json.toString(), Charsets.UTF_8)
                tmp.delete()
            }
        } catch (_: Exception) {
        }
    }

    companion object {
        const val FILE = "scene.json"
    }
}
