package pl.atlas.app

import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder

/** Performs a bounded public web search and returns validated source titles, snippets and URLs. */
class AtlasWebSearch {
    fun search(query: String, limit: Int = 6): String {
        require(query.isNotBlank()) { "Puste zapytanie wyszukiwania." }
        val safeLimit = limit.coerceIn(1, 8)
        val encoded = URLEncoder.encode(query.take(240), "UTF-8")
        val connection = (URL("https://html.duckduckgo.com/html/?q=$encoded").openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10000
            readTimeout = 15000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Mozilla/5.0 (Android) ATLAS/0.1")
            setRequestProperty("Accept", "text/html")
        }
        try {
            val code = connection.responseCode
            if (code !in 200..299) throw IllegalStateException("Wyszukiwarka zwróciła HTTP $code")
            val html = connection.inputStream.use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                var total = 0
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    if (total > MAX_RESPONSE_BYTES) {
                        throw IllegalStateException("Odpowiedź wyszukiwarki przekracza limit 1,5 MB.")
                    }
                    output.write(buffer, 0, count)
                }
                output.toString(Charsets.UTF_8.name())
            }

            val anchorPattern = Regex(
                """<a\b([^>]*)>(.*?)</a>""",
                setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
            )
            val classPattern = Regex("""class\s*=\s*["']([^"']*)["']""", RegexOption.IGNORE_CASE)
            val hrefPattern = Regex("""href\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            val snippetPattern = Regex(
                """class\s*=\s*["'][^"']*result__snippet[^"']*["'][^>]*>(.*?)</(?:a|div|span)>""",
                setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
            )
            val results = mutableListOf<String>()
            for (match in anchorPattern.findAll(html)) {
                val attributes = match.groupValues[1]
                val classes = classPattern.find(attributes)?.groupValues?.getOrNull(1).orEmpty()
                if (!classes.split(Regex("\\s+")).contains("result__a")) continue
                val rawHref = hrefPattern.find(attributes)?.groupValues?.getOrNull(1) ?: continue
                val url = canonicalResultUrl(rawHref) ?: continue
                val title = clean(match.groupValues[2])
                if (title.isBlank()) continue
                val end = match.range.last + 1
                val nearby = html.substring(end, minOf(html.length, end + 2200))
                val snippet = snippetPattern.find(nearby)?.groupValues?.getOrNull(1)?.let(::clean).orEmpty()
                if (results.any { it.contains("Źródło: $url") }) continue
                results += (results.size + 1).toString() + ". " + title + "\n" + snippet + "\nŹródło: " + url
                if (results.size >= safeLimit) break
            }
            if (results.isEmpty()) throw IllegalStateException("Wyszukiwarka nie zwróciła czytelnych, poprawnych adresów źródeł.")
            return "Zapytanie: $query\n\n" + results.joinToString("\n\n")
        } finally {
            connection.disconnect()
        }
    }

    private fun canonicalResultUrl(raw: String): String? {
        val decoded = decodeEntities(raw)
        val candidate = try {
            val uri = URI(decoded)
            val redirect = uri.rawQuery.orEmpty().split('&')
                .firstOrNull { it.substringBefore('=') == "uddg" }
                ?.substringAfter('=', "")
            if (uri.host?.let { it == "duckduckgo.com" || it.endsWith(".duckduckgo.com") } == true && !redirect.isNullOrBlank()) {
                URLDecoder.decode(redirect, "UTF-8")
            } else decoded
        } catch (_: Exception) {
            decoded
        }
        return try {
            val uri = URI(candidate).normalize()
            val scheme = uri.scheme?.lowercase()
            val host = uri.host?.lowercase()
            val normalized = uri.toASCIIString()
            if (scheme !in setOf("http", "https") || host.isNullOrBlank() || normalized.length > 1800) null
            else normalized
        } catch (_: Exception) {
            null
        }
    }

    private fun clean(value: String): String = decodeEntities(
        value.replace(Regex("<[^>]+>"), " ")
            .replace(Regex("\\s+"), " ")
    ).trim().take(700)

    private fun decodeEntities(value: String): String {
        var result = value
            .replace("&amp;", "&").replace("&quot;", "\"")
            .replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">")
            .replace("&nbsp;", " ")
        val numeric = Regex("&#(x[0-9a-fA-F]+|[0-9]+);")
        result = numeric.replace(result) { match ->
            try {
                val token = match.groupValues[1]
                val codePoint = if (token.startsWith("x", true)) token.substring(1).toInt(16) else token.toInt()
                if (Character.isValidCodePoint(codePoint)) String(Character.toChars(codePoint)) else match.value
            } catch (_: Exception) { match.value }
        }
        return result
    }

    companion object {
        private const val MAX_RESPONSE_BYTES = 1_500_000
    }
}
