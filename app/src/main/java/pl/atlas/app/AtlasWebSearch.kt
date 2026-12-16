package pl.atlas.app

import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Performs a bounded public web search and returns source titles, snippets and URLs. */
class AtlasWebSearch {
    fun search(query: String, limit: Int = 6): String {
        require(query.isNotBlank()) { "Puste zapytanie wyszukiwania." }
        val encoded = URLEncoder.encode(query.take(240), "UTF-8")
        val connection = (URL("https://html.duckduckgo.com/html/?q=$encoded").openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 10000
            readTimeout = 15000
            setRequestProperty("User-Agent", "Mozilla/5.0 (Android) ATLAS/0.1")
            setRequestProperty("Accept", "text/html")
        }
        try {
            val code = connection.responseCode
            if (code !in 200..299) throw IllegalStateException("Wyszukiwarka zwróciła HTTP $code")
            val html = connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText().take(1_500_000) }
            val pattern = Regex(
                """<a[^>]*class=["'][^"']*result__a[^"']*["'][^>]*href=["']([^"']+)["'][^>]*>(.*?)</a>""",
                setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
            )
            val results = pattern.findAll(html).take(limit).mapIndexed { index, match ->
                val url = decode(match.groupValues[1])
                val title = clean(match.groupValues[2])
                val start = match.range.last + 1
                val nearby = html.substring(start, minOf(html.length, start + 1800))
                val snippetMatch = Regex(
                    """class=["'][^"']*result__snippet[^"']*["'][^>]*>(.*?)</(?:a|div|span)>""",
                    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
                ).find(nearby)
                val snippet = snippetMatch?.groupValues?.getOrNull(1)?.let(::clean).orEmpty()
                if (url.isBlank() || title.isBlank()) null
                else "${index + 1}. $title\n$snippet\nŹródło: $url"
            }.filterNotNull().toList()
            if (results.isEmpty()) throw IllegalStateException("Wyszukiwarka nie zwróciła czytelnych wyników.")
            return "Zapytanie: $query\n\n" + results.joinToString("\n\n")
        } finally {
            connection.disconnect()
        }
    }

    private fun clean(value: String): String = decode(
        value.replace(Regex("<[^>]+>"), " ")
            .replace(Regex("\\s+"), " ")
    ).trim().take(700)

    private fun decode(value: String): String = value
        .replace("&amp;", "&").replace("&quot;", "\"")
        .replace("&#39;", "'").replace("&lt;", "<").replace("&gt;", ">")
        .replace("&nbsp;", " ")
}
