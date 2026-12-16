package pl.atlas.app

import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

data class AtlasModel(val id: String, val name: String, val free: Boolean)

class ProviderClient {
    private val base = "https://openrouter.ai/api/v1"

    fun listFreeModels(apiKey: String): List<AtlasModel> {
        val conn = (URL("$base/models").openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"; connectTimeout = 15000; readTimeout = 20000
            setRequestProperty("Authorization", "Bearer $apiKey")
        }
        try {
            if (conn.responseCode !in 200..299) throw IllegalStateException("Katalog modeli: HTTP ${conn.responseCode}")
            val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            val arr = json.optJSONArray("data") ?: JSONArray()
            return (0 until arr.length()).mapNotNull { i ->
                val item = arr.optJSONObject(i) ?: return@mapNotNull null
                val id = item.optString("id")
                val pricing = item.optJSONObject("pricing")
                val prompt = pricing?.optString("prompt")?.toDoubleOrNull()
                val completion = pricing?.optString("completion")?.toDoubleOrNull()
                val free = id.endsWith(":free") || (prompt == 0.0 && completion == 0.0)
                if (free) AtlasModel(id, item.optString("name", id), true) else null
            }.sortedBy { it.name.lowercase() }
        } finally { conn.disconnect() }
    }

    fun chat(apiKey: String, model: String, messages: List<Pair<String,String>>, system: String): String {
        val arr = JSONArray()
        arr.put(JSONObject().put("role","system").put("content",system))
        messages.forEach { (role,content) -> arr.put(JSONObject().put("role",role).put("content",content)) }
        val payload = JSONObject().put("model",model).put("messages",arr).put("temperature",0.4)
        val conn = (URL("$base/chat/completions").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"; doOutput = true; connectTimeout = 20000; readTimeout = 90000
            setRequestProperty("Authorization","Bearer $apiKey")
            setRequestProperty("Content-Type","application/json")
        }
        try {
            conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val body = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) throw IllegalStateException("Dostawca zwrócił HTTP $code: ${body.take(500)}")
            val root = JSONObject(body)
            return root.getJSONArray("choices").getJSONObject(0).getJSONObject("message").optString("content").ifBlank { "Model zwrócił pustą odpowiedź." }
        } finally { conn.disconnect() }
    }

    /**
     * Tries the configured model first, then at most two catalogued free models.
     * Paid models are never selected by fallback.
     */
    fun chatWithFreeFallback(
        apiKey: String,
        preferredModel: String,
        messages: List<Pair<String, String>>,
        system: String
    ): String {
        var firstFailure: Exception? = null
        try {
            return chat(apiKey, preferredModel, messages, system)
        } catch (error: Exception) {
            firstFailure = error
        }
        val candidates = try {
            listFreeModels(apiKey).asSequence()
                .map { it.id }
                .filter { it != preferredModel }
                .distinct()
                .take(2)
                .toList()
        } catch (catalogError: Exception) {
            throw IllegalStateException(
                "Model $preferredModel nie zadziałał (${firstFailure?.message}); nie udało się pobrać katalogu darmowych modeli: ${catalogError.message}",
                firstFailure
            )
        }
        for (candidate in candidates) {
            try {
                return chat(apiKey, candidate, messages, system)
            } catch (_: Exception) {
                // Continue only through the small, explicitly free candidate set.
            }
        }
        throw IllegalStateException(
            "Model $preferredModel i dostępne modele darmowe nie odpowiedziały poprawnie.",
            firstFailure
        )
    }

}
