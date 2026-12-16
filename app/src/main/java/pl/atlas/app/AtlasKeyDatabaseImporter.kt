package pl.atlas.app

import org.json.JSONArray
import org.json.JSONObject

data class AtlasImportedKey(
    val providerName: String,
    val apiKey: String,
    val model: String
)

/**
 * Reads portable, plaintext provider exports locally. Device-bound Android Keystore
 * ciphertext is intentionally not accepted: it can only be decrypted by its source app/device.
 */
object AtlasKeyDatabaseImporter {
    private const val MAX_JSON_CHARS = 2 * 1024 * 1024
    private const val MAX_NODES = 5_000
    private const val MAX_DEPTH = 10
    private val secretFields = setOf("apikey", "api_key", "key", "secret", "token", "apitoken", "api_token")

    fun parse(source: String): List<AtlasImportedKey> {
        require(source.isNotBlank()) { "Plik jest pusty." }
        require(source.length <= MAX_JSON_CHARS) { "Plik przekracza limit 2 MB." }
        val root = when (source.trim().firstOrNull()) {
            '{' -> JSONObject(source)
            '[' -> JSONArray(source)
            else -> throw IllegalArgumentException("Nieobsługiwany format. Wybierz eksport bazy w formacie JSON.")
        }
        val found = LinkedHashMap<String, AtlasImportedKey>()
        var visited = 0

        fun walk(value: Any?, inheritedProvider: String, inheritedModel: String, depth: Int) {
            if (value == null || value === JSONObject.NULL) return
            require(depth <= MAX_DEPTH) { "Struktura pliku jest zbyt głęboka." }
            visited++
            require(visited <= MAX_NODES) { "Baza zawiera zbyt wiele elementów." }

            when (value) {
                is JSONObject -> {
                    val hints = mutableListOf(inheritedProvider)
                    val hintFields = listOf("provider", "providerId", "provider_id", "name", "id", "type", "baseUrl", "base_url", "endpoint", "url")
                    hintFields.forEach { field ->
                        val candidate = value.opt(field)
                        if (candidate is String) hints += candidate.take(300)
                    }
                    val provider = hints.filter { it.isNotBlank() }.joinToString(" ")
                    val model = listOf("model", "modelId", "model_id", "defaultModel")
                        .firstNotNullOfOrNull { field -> value.opt(field).takeIf { it is String } as? String }
                        ?.take(512) ?: inheritedModel

                    value.keys().forEach { field ->
                        val child = value.opt(field)
                        val normalized = field.lowercase().replace("-", "").replace("_", "")
                        if (normalized in secretFields && child is String) {
                            val secret = child.trim().removePrefix("Bearer ").trim()
                            val explicitlyOpenRouter = provider.contains("openrouter", ignoreCase = true)
                            val recognizedOpenRouterKey = secret.startsWith("sk-or-v1-", ignoreCase = true)
                            if (secret.length in 12..8192 && (recognizedOpenRouterKey || explicitlyOpenRouter)) {
                                val label = if (explicitlyOpenRouter) "OpenRouter" else "OpenRouter (wykryty po prefiksie)"
                                found.putIfAbsent(secret, AtlasImportedKey(label, secret, model))
                            }
                        } else {
                            walk(child, provider, model, depth + 1)
                        }
                    }
                }
                is JSONArray -> for (i in 0 until value.length()) walk(value.opt(i), inheritedProvider, inheritedModel, depth + 1)
            }
        }

        walk(root, "", "", 0)
        return found.values.toList()
    }
}
