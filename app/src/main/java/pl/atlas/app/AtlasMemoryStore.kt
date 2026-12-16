package pl.atlas.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Local bounded memory for completed task summaries.
 * Stores only the final summary and a short user-request label; never credentials or raw chat history.
 */
class AtlasMemoryStore(context: Context) {
    private val prefs = context.getSharedPreferences("atlas_long_term_memory", Context.MODE_PRIVATE)
    private val lock = Any()

    fun remember(request: String, summary: String) = synchronized(lock) {
        if (request.isBlank() || summary.isBlank()) return@synchronized
        val old = readAll()
        val normalized = AtlasPrivacy.redact(request.trim()).take(180)
        val duplicate = old.indexOfFirst { it.optString("request").equals(normalized, ignoreCase = true) }
        if (duplicate >= 0) old.removeAt(duplicate)
        old.add(JSONObject()
            .put("request", normalized)
            .put("summary", AtlasPrivacy.redact(summary.trim()).take(1800))
            .put("savedAt", System.currentTimeMillis()))
        while (old.size > MAX_ITEMS) old.removeAt(0)
        val array = JSONArray()
        old.forEach(array::put)
        prefs.edit().putString(KEY, array.toString()).commit()
    }

    fun recall(query: String, limit: Int = 4): List<JSONObject> = synchronized(lock) {
        val terms = tokens(query)
        if (terms.isEmpty()) return@synchronized emptyList()
        readAll().mapNotNull { item ->
            val text = (item.optString("request") + " " + item.optString("summary")).lowercase(Locale.ROOT)
            val score = terms.count { text.contains(it) }
            if (score == 0) null else item to score
        }.sortedWith(compareByDescending<Pair<JSONObject, Int>> { it.second }
            .thenByDescending { it.first.optLong("savedAt") })
            .take(limit).map { it.first }
    }

    fun count(): Int = synchronized(lock) { readAll().size }

    fun clear(): Boolean = synchronized(lock) { prefs.edit().remove(KEY).commit() }

    private fun readAll(): MutableList<JSONObject> {
        val array = try { JSONArray(prefs.getString(KEY, "[]")) } catch (_: Exception) { JSONArray() }
        return (0 until array.length()).mapNotNull { array.optJSONObject(it) }.toMutableList()
    }

    private fun tokens(value: String): Set<String> =
        Regex("[\\p{L}\\p{N}]{3,}").findAll(value.lowercase(Locale.ROOT))
            .map { it.value }.toSet()

    companion object {
        private const val KEY = "completed_summaries_v1"
        private const val MAX_ITEMS = 80
    }
}
