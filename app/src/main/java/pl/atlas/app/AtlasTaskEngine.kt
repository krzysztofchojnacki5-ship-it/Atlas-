package pl.atlas.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Bounded LLM-backed specialist pipeline with durable, secret-free task journal. */
class AtlasTaskEngine(context: Context, private val provider: ProviderClient) {
    private val journal = AtlasTaskJournal(context.applicationContext)
    private val memory = AtlasMemoryStore(context.applicationContext)
    private val webSearch = AtlasWebSearch()

    fun recentTasks(limit: Int = 20) = journal.recent(limit)
    fun memoryCount(): Int = memory.count()
    fun clearMemory(): Boolean = memory.clear()

    fun execute(
        apiKey: String,
        model: String,
        conversation: List<Pair<String, String>>,
        onProgress: (String) -> Unit
    ): String {
        val request = conversation.lastOrNull { it.first == "user" }?.second
            ?: return "Nie otrzymałem polecenia."
        val id = UUID.randomUUID().toString()
        journal.record(id, request, "PLANNING", "MASTER analizuje polecenie")
        return try {
            onProgress("MASTER: analizuję cel i dobieram specjalistów…")
            val proposedPlan = createPlan(apiKey, model, conversation)
            val plan = if (requiresResearch(request) && "research" !in proposedPlan) {
                (listOf("research") + proposedPlan).distinct().take(3)
            } else proposedPlan
            journal.record(id, request, "RUNNING", "Plan: " + plan.joinToString())
            val recalled = memory.recall(request)
            val memoryContext = recalled.joinToString("\n") { item ->
                "Wcześniejszy wniosek: ${item.optString("request")} → ${item.optString("summary")}"
            }
            val results = mutableListOf<Pair<String, String>>()

            plan.forEachIndexed { index, agentId ->
                val agent = AgentCatalog.agents.first { it.id == agentId }
                onProgress("${agent.name}: etap ${index + 1}/${plan.size}")
                journal.record(id, request, "RUNNING", "Aktywny agent: ${agent.id}")
                val researchContext = if (agent.id == "research") {
                    onProgress("Research: wyszukuję źródła internetowe…")
                    try { webSearch.search(request) } catch (error: Exception) {
                        "WYSZUKIWANIE NIEDOSTĘPNE: ${error.message?.take(180) ?: error.javaClass.simpleName}. Nie przedstawiaj odpowiedzi jako zweryfikowanej w sieci."
                    }
                } else ""
                val shared = buildString {
                    appendLine("ZADANIE UŻYTKOWNIKA:")
                    appendLine(request)
                    if (researchContext.isNotBlank()) {
                        appendLine("\nWYNIKI WYSZUKIWANIA INTERNETOWEGO (źródła do weryfikacji):")
                        appendLine(researchContext)
                    }
                    if (memoryContext.isNotBlank()) {
                        appendLine("\nISTOTNY KONTEKST Z PAMIĘCI:")
                        appendLine(memoryContext)
                    }
                    if (results.isNotEmpty()) {
                        appendLine("\nWYNIKI POPRZEDNICH SPECJALISTÓW:")
                        results.forEach { (name, value) -> appendLine("\n[$name]\n${value.take(4500)}") }
                    }
                }
                val system = """
                    Jesteś agentem ${agent.name} w zespole ATLAS.
                    Specjalizacja: ${agent.domain}. Misja: ${agent.mission}
                    Wykonaj konkretną część zadania. Uwzględnij wcześniejsze wyniki.
                    Jeśli otrzymałeś wyniki wyszukiwania, cytuj adresy URL i nie dopisuj faktów, których źródła nie wspierają.
                    Wskaż niepewność. Nie udawaj użycia narzędzi, których nie masz.
                    Zwróć użyteczny wynik dla MASTER-a po polsku.
                """.trimIndent()
                try {
                    val output = provider.chatWithFreeFallback(apiKey, model, listOf("user" to shared), system)
                    results += agent.name to output
                    journal.record(id, request, "RUNNING", "Zakończono: ${agent.id}")
                } catch (agentError: Exception) {
                    val reason = agentError.message?.take(180) ?: agentError.javaClass.simpleName
                    results += agent.name to "AGENT NIE UKOŃCZYŁ ETAPU: $reason"
                    journal.record(id, request, "RUNNING", "Agent ${agent.id} niedostępny: $reason")
                    onProgress("${agent.name}: etap pominięty — $reason")
                }
            }

            if (results.none { !it.second.startsWith("AGENT NIE UKOŃCZYŁ ETAPU:") }) {
                throw IllegalStateException("Żaden specjalista nie dostarczył wyniku. Sprawdź klucz API, limit dostawcy i połączenie.")
            }
            onProgress("MASTER: scala i weryfikuje wyniki…")
            val combined = buildString {
                appendLine("POLECENIE:")
                appendLine(request)
                if (memoryContext.isNotBlank()) appendLine("\nKONTEKST PAMIĘCI:\n$memoryContext")
                results.forEach { (name, value) -> appendLine("\n### $name\n${value.take(5500)}") }
            }
            val answer = provider.chatWithFreeFallback(apiKey, model, listOf("user" to combined), """
                Jesteś ATLAS MASTER. Scal wyniki specjalistów w jedną precyzyjną odpowiedź po polsku.
                Uwzględnij oznaczone niepowodzenia agentów i nie traktuj ich jako ustaleń. Usuń sprzeczności albo jawnie je wskaż. Oddziel fakty od przypuszczeń.
                Nie twierdź, że wykonano czynności zewnętrzne bez dowodu. Wskaż ograniczenia.
            """.trimIndent())
            memory.remember(request, answer)
            journal.record(id, request, "COMPLETED", "Ukończono ${results.size} etapów specjalistycznych")
            onProgress("Zespół zakończył pracę.")
            answer
        } catch (error: Exception) {
            val message = error.message?.take(220) ?: error.javaClass.simpleName
            journal.record(id, request, "FAILED", message)
            onProgress("Zadanie przerwane: $message")
            "Nie udało się ukończyć zadania. $message"
        }
    }

    private fun createPlan(apiKey: String, model: String, conversation: List<Pair<String, String>>): List<String> {
        val contextText = conversation.takeLast(8).joinToString("\n") { "${it.first}: ${it.second}" }
        val prompt = """
            Dobierz od 1 do 3 specjalistów. Dozwolone identyfikatory:
            architect, android, debugger, reviewer, tester, github, ux, research, security, memory, planner.
            Zwróć wyłącznie JSON: {"agents":["research","reviewer"]}.
            Nie wybieraj master, nie wymyślaj identyfikatorów, wybierz tylko potrzebne role.
            Kontekst rozmowy: $contextText
        """.trimIndent()
        return try {
            val raw = provider.chatWithFreeFallback(
                apiKey, model, listOf("user" to prompt),
                "Jesteś planerem ATLAS. Zwracaj wyłącznie poprawny JSON."
            )
            val from = raw.indexOf('{')
            val to = raw.lastIndexOf('}')
            require(from >= 0 && to > from)
            val array = JSONObject(raw.substring(from, to + 1)).optJSONArray("agents") ?: JSONArray()
            (0 until array.length()).map { array.optString(it) }
                .filter { it != "master" && AgentCatalog.agents.any { agent -> agent.id == it } }
                .distinct().take(3).ifEmpty { fallback(contextText) }
        } catch (_: Exception) {
            fallback(contextText)
        }
    }

    /** Forces live lookup for explicit discovery, current-fact and comparison requests. */
    private fun requiresResearch(value: String): Boolean {
        val q = value.lowercase()
        val phrases = listOf(
            "znajdź", "znajdz", "wyszukaj", "poszukaj", "sprawdź", "sprawdz",
            "aktualny", "aktualna", "aktualne", "najnowszy", "najnowsza", "najnowsze",
            "dzisiaj", "teraz", "obecnie", "pogoda", "kurs walut", "cena", "ceny",
            "porównaj", "porownaj", "opinie", "recenzje", "ranking", "gdzie kupić",
            "gdzie kupic", "link do", "oferta", "otwarte teraz", "godziny otwarcia",
            "news", "latest", "current", "weather", "price", "compare", "search for",
            "find me", "look up"
        )
        return phrases.any(q::contains)
    }

    private fun fallback(value: String): List<String> {
        val q = value.lowercase()
        return when {
            listOf("kod", "program", "aplikac", "android", "kotlin", "repo", "github").any(q::contains) ->
                listOf("architect", "android", "reviewer")
            listOf("błąd", "blad", "nie działa", "problem", "error", "crash").any(q::contains) ->
                listOf("debugger", "android", "reviewer")
            listOf("bezpieczeń", "klucz", "hasło", "uprawn").any(q::contains) ->
                listOf("security", "reviewer")
            listOf("znajdź", "sprawdź", "aktual", "porównaj", "pogoda", "internet").any(q::contains) ->
                listOf("research", "reviewer")
            else -> listOf("planner", "research")
        }
    }
}

/** Stores only short task metadata; API credentials and complete transcripts are never journaled. */
class AtlasTaskJournal(context: Context) {
    private val prefs = context.getSharedPreferences("atlas_task_journal", Context.MODE_PRIVATE)

    @Synchronized fun record(id: String, request: String, state: String, detail: String) {
        val old = try { JSONArray(prefs.getString("entries", "[]")) } catch (_: Exception) { JSONArray() }
        val next = JSONArray()
        for (i in maxOf(0, old.length() - 48) until old.length()) next.put(old.getJSONObject(i))
        next.put(JSONObject().put("id", id).put("request", AtlasPrivacy.redact(request).take(240))
            .put("state", state).put("detail", AtlasPrivacy.redact(detail).take(300)).put("updatedAt", System.currentTimeMillis()))
        prefs.edit().putString("entries", next.toString()).commit()
    }

    fun recent(limit: Int = 20): List<JSONObject> {
        val all = try { JSONArray(prefs.getString("entries", "[]")) } catch (_: Exception) { JSONArray() }
        return (maxOf(0, all.length() - limit) until all.length()).map { all.getJSONObject(it) }.reversed()
    }
}
