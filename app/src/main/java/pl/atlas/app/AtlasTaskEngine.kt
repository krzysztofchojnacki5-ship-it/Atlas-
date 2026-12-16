package pl.atlas.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Bounded multi-agent execution with shared task context and durable, secret-free journal. */
class AtlasTaskEngine(context: Context, private val provider: ProviderClient) {
    private val journal = AtlasTaskJournal(context.applicationContext)
    private val memory = AtlasMemoryStore(context.applicationContext)\n\n    fun recentTasks(limit: Int = 20) = journal.recent(limit)\n    fun memoryCount(): Int = memory.count()\n    fun clearMemory(): Boolean = memory.clear()

    fun execute(apiKey: String, model: String, conversation: List<Pair<String, String>>, onProgress: (String) -> Unit): String {
        val request = conversation.lastOrNull { it.first == "user" }?.second ?: return "Nie otrzymałem polecenia."
        val id = UUID.randomUUID().toString()
        journal.record(id, request, "PLANNING", "MASTER analizuje polecenie")
        onProgress("MASTER: analizuję cel i dobieram specjalistów…")
        val plan = createPlan(apiKey, model, conversation)
        journal.record(id, request, "RUNNING", "Plan: " + plan.joinToString())
        val results = mutableListOf<Pair<String, String>>()
        val recalled = memory.recall(request)
        val memoryContext = recalled.joinToString("\\n") { item ->
            "Wcześniejszy wniosek: ${item.optString(\"request\")} → ${item.optString(\"summary\")}"
        }

        plan.forEachIndexed { index, agentId ->
            val agent = AgentCatalog.agents.first { it.id == agentId }
            onProgress("${agent.name}: etap ${index + 1}/${plan.size}")
            journal.record(id, request, "RUNNING", "Aktywny agent: ${agent.id}")
            val shared = buildString {
                appendLine("ZADANIE UŻYTKOWNIKA:")
                appendLine(request)
                if (results.isNotEmpty()) {
                    appendLine("\nWYNIKI POPRZEDNICH SPECJALISTÓW:")
                    results.forEach { (name, value) -> appendLine("\n[$name]\n${value.take(4500)}") }
                }
            }
            val system = """
                Jesteś agentem ${agent.name} w zespole ATLAS.
                Specjalizacja: ${agent.domain}. Misja: ${agent.mission}
                Wykonaj konkretną część zadania. Uwzględnij wcześniejsze wyniki.
                Wskaż niepewność. Nie udawaj użycia narzędzi, których nie masz.
                Zwróć użyteczny wynik dla MASTER-a po polsku.
            """.trimIndent()
            val output = provider.chatWithFreeFallback(apiKey, model, listOf("user" to shared), system)
            results += agent.name to output
            journal.record(id, request, "RUNNING", "Zakończono: ${agent.id}")
        }

        onProgress("MASTER: scala i weryfikuje wyniki…")
        val combined = buildString {
            appendLine("POLECENIE:"); appendLine(request)
            results.forEach { (name, value) -> appendLine("\n### $name\n${value.take(5500)}") }
        }
        val answer = provider.chatWithFreeFallback(apiKey, model, listOf("user" to combined), """
            Jesteś ATLAS MASTER. Scal wyniki specjalistów w jedną precyzyjną odpowiedź po polsku.
            Usuń sprzeczności albo jawnie je wskaż. Oddziel fakty od przypuszczeń.
            Nie twierdź, że wykonano czynności zewnętrzne bez dowodu. Wskaż ograniczenia.
        """.trimIndent())
        memory.remember(request, answer)\n        journal.record(id, request, "COMPLETED", "Ukończono ${results.size} etapów specjalistycznych")
        onProgress("Zespół zakończył pracę.")
        return answer
    }

    private fun createPlan(apiKey: String, model: String, conversation: List<Pair<String, String>>): List<String> {
        val context = conversation.takeLast(8).joinToString("\n") { "${it.first}: ${it.second}" }
        val prompt = """
            Dobierz od 1 do 3 specjalistów. Dozwolone identyfikatory:
            architect, android, debugger, reviewer, tester, github, ux, research, security, memory, planner.
            Zwróć wyłącznie JSON: {"agents":["research","reviewer"]}.
            Nie wybieraj master, nie wymyślaj identyfikatorów, wybierz tylko potrzebne role.
            Kontekst rozmowy: $context
        """.trimIndent()
        return try {
            val raw = provider.chatWithFreeFallback(apiKey, model, listOf("user" to prompt),
                "Jesteś planerem ATLAS. Zwracaj wyłącznie poprawny JSON.")
            val from = raw.indexOf('{'); val to = raw.lastIndexOf('}')
            require(from >= 0 && to > from)
            val array = JSONObject(raw.substring(from, to + 1)).optJSONArray("agents") ?: JSONArray()
            (0 until array.length()).map { array.optString(it) }
                .filter { it != "master" && AgentCatalog.agents.any { agent -> agent.id == it } }
                .distinct().take(3).ifEmpty { fallback(context) }
        } catch (_: Exception) { fallback(context) }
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
        next.put(JSONObject().put("id", id).put("request", request.take(240))
            .put("state", state).put("detail", detail.take(300)).put("updatedAt", System.currentTimeMillis()))
        prefs.edit().putString("entries", next.toString()).commit()
    }

    fun recent(limit: Int = 20): List<JSONObject> {
        val all = try { JSONArray(prefs.getString("entries", "[]")) } catch (_: Exception) { JSONArray() }
        return (maxOf(0, all.length() - limit) until all.length()).map { all.getJSONObject(it) }.reversed()
    }
}
