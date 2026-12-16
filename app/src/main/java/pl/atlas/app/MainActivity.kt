package pl.atlas.app

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.*
import java.util.concurrent.Executors

class MainActivity : Activity() {
    private val io = Executors.newSingleThreadExecutor()
    private lateinit var keys: SecureKeyStore
    private val api = ProviderClient()
    private lateinit var engine: AtlasTaskEngine
    private val history = mutableListOf<Pair<String,String>>()
    private var model = "openrouter/free"
    private lateinit var output: TextView
    private lateinit var status: TextView
    private lateinit var input: EditText
    private val bg = Color.rgb(7,17,31)
    private val panel = Color.rgb(15,35,58)
    private val cyan = Color.rgb(22,207,255)
    private val white = Color.rgb(235,245,255)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        keys = SecureKeyStore(this)
        engine = AtlasTaskEngine(this, api)
        showHome()
    }

    private fun base(): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(22,28,22,18)
            setBackgroundColor(bg)
        }
    }

    private fun text(value: String, size: Float = 16f, color: Int = white, bold: Boolean = false) =
        TextView(this).apply {
            text = value; textSize = size; setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
            setPadding(0,8,0,8)
        }

    private fun button(label: String, action: () -> Unit) =
        Button(this).apply { text = label; setOnClickListener { action() } }

    private fun showHome() {
        val root = base()
        root.addView(text("ATLAS",34f,cyan,true))
        root.addView(text("AUTONOMOUS TEAM & LEARNING AGENT SYSTEM",11f))
        root.addView(text("Jeden MASTER. Zespół specjalistów. Wspólna pamięć.",17f))
        root.addView(statusView().also { status = it })
        root.addView(button("CZAT Z ATLAS MASTER") { showChat() })
        root.addView(button("ZESPÓŁ AGENTÓW") { showAgents() })
        root.addView(button("DOSTAWCA I MODELE") { showSetup() })
        root.addView(button("PAMIĘĆ I HISTORIA ZADAŃ") { showMemory() })\n        root.addView(button("DIAGNOSTYKA") { showDiagnostics() })
        root.addView(text("ATLAS 0.1.0 • niezależny projekt Android"))
        setContentView(ScrollView(this).apply { addView(root) })
        refreshStatus()
    }

    private fun statusView() = text("Konfiguracja API wymagana.",14f,cyan)

    private fun refreshStatus() {
        status.text = if (keys.read("openrouter").isNullOrBlank()) "● Brak klucza API — skonfiguruj dostawcę." else "● OpenRouter skonfigurowany • model: $model"
    }

    private fun showSetup() {
        val root = base()
        root.addView(text("DOSTAWCA I MODELE",25f,cyan,true))
        root.addView(text("Dostawca domyślny: OpenRouter • obsługuje bezpłatne modele i automatyczny wybór modelu."))
        root.addView(text("Klucz API",14f))
        val key = EditText(this).apply {
            hint = "Wklej klucz OpenRouter"
            setTextColor(white); setHintTextColor(Color.LTGRAY)
            inputType = 129
            setBackgroundColor(panel)
        }
        root.addView(key)
        root.addView(button("ZAPISZ KLUCZ BEZPIECZNIE") {
            val value = key.text.toString()
            if (keys.save("openrouter",value)) {
                key.text.clear(); status.text = "Klucz zapisany w Android Keystore."
                Toast.makeText(this,"Klucz zapisany.",Toast.LENGTH_SHORT).show()
            } else Toast.makeText(this,"Nie udało się zapisać klucza.",Toast.LENGTH_LONG).show()
        })
        root.addView(button("POBIERZ LISTĘ DARMOWYCH MODELI") {
            val secret = keys.read("openrouter")
            if (secret.isNullOrBlank()) { Toast.makeText(this,"Najpierw wpisz klucz API.",Toast.LENGTH_SHORT).show(); return@button }
            root.addView(text("Pobieranie katalogu…"))
            io.execute {
                try {
                    val models = api.listFreeModels(secret)
                    runOnUiThread {
                        root.addView(text("Dostępne bezpłatne modele (${models.size}):",17f,cyan,true))
                        models.take(40).forEach { m ->
                            root.addView(button("${m.name}  •  ${m.id}") { model = m.id; Toast.makeText(this,"Wybrano ${m.id}",Toast.LENGTH_SHORT).show() })
                        }
                    }
                } catch (e: Exception) { runOnUiThread { Toast.makeText(this,e.message ?: "Błąd katalogu",Toast.LENGTH_LONG).show() } }
            }
        })
        root.addView(text("Klucz utworzysz na oficjalnej stronie:",14f))
        root.addView(text("https://openrouter.ai/keys",14f,cyan))
        root.addView(button("WRÓĆ") { showHome() })
        setContentView(ScrollView(this).apply { addView(root) })
    }

    private fun showAgents() {
        val root = base()
        root.addView(text("ZESPÓŁ ATLAS",25f,cyan,true))
        root.addView(text("ATLAS MASTER przydziela zadania i scala wyniki. Agenci poniżej są profilami wykonawczymi."))
        AgentCatalog.agents.forEach { agent ->
            root.addView(text(agent.name,18f,white,true))
            root.addView(text("${agent.domain} • ${agent.mission}",13f))
        }
        root.addView(button("WRÓĆ") { showHome() })
        setContentView(ScrollView(this).apply { addView(root) })
    }

    private fun showChat() {
        val root = base()
        root.addView(text("ATLAS MASTER",24f,cyan,true))
        output = text("Jestem Atlas. Skonfiguruj klucz OpenRouter, a następnie zadaj mi zadanie.",15f)
        root.addView(ScrollView(this).apply { addView(output) }, LinearLayout.LayoutParams(-1,0,1f))
        input = EditText(this).apply { hint = "Napisz do Atlas…"; setTextColor(white); setHintTextColor(Color.LTGRAY); setBackgroundColor(panel) }
        root.addView(input)
        root.addView(button("WYŚLIJ") { send() })
        root.addView(button("WRÓĆ") { showHome() })
        setContentView(root)
    }

    private fun send() {
        val prompt = input.text.toString().trim()
        if (prompt.isBlank()) return
        val secret = keys.read("openrouter")
        if (secret.isNullOrBlank()) { Toast.makeText(this,"Najpierw dodaj klucz API w Dostawca i modele.",Toast.LENGTH_LONG).show(); return }
        history.add("user" to prompt)
        output.append("\n\nTY: $prompt\n\nATLAS: pracuję…")
        input.text.clear()
        io.execute {
            try {
                val answer = engine.execute(secret, model, history.takeLast(16)) { stage ->
                    runOnUiThread { output.append("\\n\\n[$stage]") }
                }
                history.add("assistant" to answer)
                runOnUiThread { output.append("\\n\\n$answer") }
            } catch (e: Exception) { runOnUiThread { output.append("\nBŁĄD: ${e.message}") } }
        }
    }


    private fun showMemory() {
        val root = base()
        root.addView(text("PAMIĘĆ I HISTORIA ZADAŃ",24f,cyan,true))
        root.addView(text("Pamięć lokalna: ${engine.memoryCount()} zapisanych podsumowań (limit 80)."))
        root.addView(text("Zapisywane są krótkie wnioski z ukończonych zadań, bez kluczy API i pełnych rozmów.",13f))
        root.addView(button("WYCZYŚĆ PAMIĘĆ DŁUGOTERMINOWĄ") {
            val cleared = engine.clearMemory()
            Toast.makeText(this, if (cleared) "Pamięć wyczyszczona." else "Nie udało się wyczyścić pamięci.", Toast.LENGTH_SHORT).show()
            showMemory()
        })
        root.addView(text("OSTATNIE ZADANIA",18f,cyan,true))
        val tasks = engine.recentTasks(30)
        if (tasks.isEmpty()) root.addView(text("Brak zapisanych zadań."))
        tasks.forEach { item ->
            root.addView(text(item.optString("state") + " • " + item.optString("detail"),15f,white,true))
            root.addView(text(item.optString("request"),13f))
            root.addView(text(java.text.DateFormat.getDateTimeInstance().format(java.util.Date(item.optLong("updatedAt"))),11f,Color.LTGRAY))
        }
        root.addView(button("WRÓĆ") { showHome() })
        setContentView(ScrollView(this).apply { addView(root) })
    }

    private fun showDiagnostics() {
        val root = base()
        root.addView(text("DIAGNOSTYKA",25f,cyan,true))
        root.addView(text("Dostawca: OpenRouter API"))
        root.addView(text("Model: $model"))
        val keyStatus = if (keys.read("openrouter").isNullOrBlank()) "nie skonfigurowano" else "zapisany lokalnie (wartość ukryta)"
        root.addView(text("Klucz: $keyStatus"))
        root.addView(text("Agenci: ${AgentCatalog.agents.size} profili"))
        root.addView(button("WRÓĆ") { showHome() })
        setContentView(root)
    }
}
