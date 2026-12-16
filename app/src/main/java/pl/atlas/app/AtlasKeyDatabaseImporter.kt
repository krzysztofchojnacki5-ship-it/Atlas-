package pl.atlas.app

import org.json.JSONObject
import java.net.URI

data class AtlasImportedKey(
    val providerId: String,
    val providerName: String,
    val apiKey: String,
    val model: String,
    val baseUrl: String,
    val kind: String
) {
    val isOpenRouter: Boolean
        get() = runCatching { URI(baseUrl).host.equals("openrouter.ai", true) }.getOrDefault(false)
}

/** Reads the authenticated AiMaster provider backup and maps provider credentials into ATLAS storage. */
object AtlasKeyDatabaseImporter {
    fun parseAiMasterBackup(decryptedPayload: String): List<AtlasImportedKey> {
        require(decryptedPayload.length <= 4 * 1024 * 1024) { "Odszyfrowana baza przekracza limit 4 MB." }
        val payload = JSONObject(decryptedPayload)
        require(payload.optString("app") == "AI_MASTER_PRO_ANDROID") {
            "To nie jest eksport konfiguracji AiMaster Android."
        }
        require(payload.optInt("schemaVersion", -1) == 1) {
            "Nieobsługiwana wersja formatu bazy AiMaster."
        }
        val providers = payload.optJSONArray("providers")
            ?: throw IllegalArgumentException("Baza AiMaster nie zawiera listy dostawców.")
        require(providers.length() in 1..500) { "Nieprawidłowa liczba profili dostawców." }

        val found = LinkedHashMap<String, AtlasImportedKey>()
        for (index in 0 until providers.length()) {
            val item = providers.optJSONObject(index) ?: continue
            if (item.optString("parentProviderId").isNotBlank()) continue
            val id = item.optString("id").trim()
            val kind = item.optString("kind").trim()
            val baseUrl = item.optString("baseUrl").trim()
            val uri = runCatching { URI(baseUrl) }.getOrNull()
            if (!id.matches(Regex("[A-Za-z0-9._:-]{1,128}"))) continue
            if (kind !in setOf("OPENAI_COMPATIBLE", "GEMINI", "ANTHROPIC")) continue
            if (uri == null || !uri.scheme.equals("https", true) || uri.host.isNullOrBlank()) continue

            val apiKey = item.optString("apiKey").trim().removePrefix("Bearer ").trim()
            if (apiKey.length !in 8..8192) continue
            val name = item.optString("name").take(160).ifBlank { id }
            val model = item.optString("model").take(512)
            require(!found.containsKey(id)) { "Kopia zawiera powtórzony identyfikator dostawcy." }
            found[id] = AtlasImportedKey(id, name, apiKey, model, baseUrl, kind)
        }
        return found.values.toList()
    }

    /** Legacy plaintext import remains supported only for explicit OpenRouter key records. */
    fun parseLegacyOpenRouterJson(source: String): List<AtlasImportedKey> {
        require(source.isNotBlank() && source.length <= 2 * 1024 * 1024) {
            "Plik jest pusty lub przekracza limit 2 MB."
        }
        val root = JSONObject(source)
        val providers = root.optJSONArray("providers")
        if (root.optString("app") == "AI_MASTER_PRO_ANDROID" && providers != null) {
            return parseAiMasterBackup(source)
        }
        val found = LinkedHashMap<String, AtlasImportedKey>()
        fun walk(value: Any?, providerHint: String, depth: Int) {
            require(depth <= 10) { "Struktura pliku jest zbyt głęboka." }
            when (value) {
                is JSONObject -> {
                    val hint = listOf("provider", "providerId", "name", "id", "baseUrl", "url")
                        .mapNotNull { value.opt(it) as? String }.joinToString(" ")
                        .ifBlank { providerHint }
                    val model = listOf("model", "modelId", "defaultModel")
                        .firstNotNullOfOrNull { value.opt(it) as? String }.orEmpty().take(512)
                    value.keys().forEach { field ->
                        val child = value.opt(field)
                        if (field.lowercase().replace("_", "").replace("-", "") in
                            setOf("apikey", "key", "secret", "token") && child is String) {
                            val key = child.trim().removePrefix("Bearer ").trim()
                            if (key.length in 12..8192 &&
                                (hint.contains("openrouter", true) || key.startsWith("sk-or-v1-"))) {
                                found.putIfAbsent(key, AtlasImportedKey("openrouter", "OpenRouter", key,
                                    model, "https://openrouter.ai/api/v1", "OPENAI_COMPATIBLE"))
                            }
                        } else if (child is JSONObject || child is org.json.JSONArray) {
                            walk(child, hint, depth + 1)
                        }
                    }
                }
                is org.json.JSONArray -> for (i in 0 until value.length()) walk(value.opt(i), providerHint, depth + 1)
            }
        }
        walk(root, "", 0)
        return found.values.toList()
    }
}
