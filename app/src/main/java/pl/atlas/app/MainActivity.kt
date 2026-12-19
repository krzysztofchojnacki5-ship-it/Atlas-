package pl.atlas.app

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.content.Intent
import android.net.Uri
import android.app.AlertDialog
import org.json.JSONObject
import org.json.JSONArray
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
    private lateinit var sendButton: Button
    private lateinit var chatStatus: TextView
    private lateinit var chatScroll: ScrollView
    private var requestInFlight = false
    private val importRequestCode = 4107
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
        root.addView(button("TŁUMACZ OFFLINE PL ↔ EN") {
            startActivity(Intent(this, OfflineTranslatorActivity::class.java))
        })
        root.addView(button("ZESPÓŁ AGENTÓW") { showAgents() })
        root.addView(button("DOSTAWCA I MODELE") { showSetup() })
        root.addView(button("PAMIĘĆ I HISTORIA ZADAŃ") { showMemory() })
        root.addView(button("DIAGNOSTYKA") { showDiagnostics() })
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
        root.addView(button("IMPORTUJ BAZĘ KLUCZY Z PLIKU JSON") {
            val picker = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "application/json"
                putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("application/json", "text/json", "application/octet-stream"))
            }
            startActivityForResult(picker, importRequestCode)
        })
        root.addView(text("Import zaszyfrowanej kopii AiMaster: ATLAS wczytuje wszystkie klucze z profili dostawców, a klucz OpenRouter ustawia jako aktywny dla bieżącego czatu.", 12f))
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


    @Deprecated("Using the Storage Access Framework result callback for broad Android compatibility.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != importRequestCode || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        io.execute {
            try {
                val source = readImportFile(uri)
                if (AtlasBackupCrypto.isAiMasterEnvelope(source)) {
                    runOnUiThread { promptAiMasterPassword(source) }
                } else {
                    val candidates = AtlasKeyDatabaseImporter.parseLegacyOpenRouterJson(source)
                    runOnUiThread { showImportCandidates(candidates) }
                }
            } catch (error: Exception) {
                runOnUiThread { showImportError(error.message ?: "Nie można odczytać bazy kluczy.") }
            }
        }
    }

    private fun readImportFile(uri: Uri): String {
        val stream = contentResolver.openInputStream(uri)
            ?: throw IllegalArgumentException("Nie można otworzyć wybranego pliku.")
        val output = java.io.ByteArrayOutputStream()
        stream.use { input ->
            val buffer = ByteArray(8192)
            var total = 0
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                total += count
                require(total <= 6 * 1024 * 1024) { "Plik przekracza limit 6 MB." }
                output.write(buffer, 0, count)
            }
            buffer.fill(0)
        }
        val bytes = output.toByteArray()
        return try { String(bytes, Charsets.UTF_8).removePrefix("\uFEFF") }
        finally { bytes.fill(0) }
    }

    private fun promptAiMasterPassword(envelope: String) {
        val password = EditText(this).apply {
            hint = "Hasło eksportu AiMaster (min. 8 znaków)"
            inputType = 129
            setTextColor(white)
            setHintTextColor(Color.LTGRAY)
        }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 8, 24, 0)
            addView(text("ATLAS odszyfruje kopię wyłącznie w pamięci urządzenia. Hasło nie jest zapisywane.", 13f))
            addView(password)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle("Hasło do bazy AiMaster")
            .setView(container)
            .setNegativeButton("ANULUJ", null)
            .setPositiveButton("ODSZYFRUJ", null)
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (password.text.length < 8) {
                    password.error = "Minimum 8 znaków"
                    return@setOnClickListener
                }
                val chars = CharArray(password.text.length)
                password.text.getChars(0, password.text.length, chars, 0)
                password.text.clear()
                dialog.dismiss()
                io.execute {
                    try {
                        val decrypted = try { AtlasBackupCrypto.decrypt(envelope, chars) }
                        finally { chars.fill('\u0000') }
                        val candidates = AtlasKeyDatabaseImporter.parseAiMasterBackup(decrypted)
                        runOnUiThread { showImportCandidates(candidates) }
                    } catch (error: Exception) {
                        chars.fill('\u0000')
                        runOnUiThread { showImportError(error.message ?: "Nie można odszyfrować bazy AiMaster.") }
                    }
                }
            }
        }
        dialog.show()
    }

    private fun showImportCandidates(candidates: List<AtlasImportedKey>) {
        if (candidates.isEmpty()) {
            showImportError("Nie znaleziono kluczy API w obsługiwanych profilach AiMaster.")
            return
        }
        val openRouterCount = candidates.count { it.isOpenRouter }
        val details = candidates.joinToString("\n") { item ->
            "• ${item.providerName} (${item.kind})" +
                if (item.model.isNotBlank()) " — ${item.model}" else ""
        }
        AlertDialog.Builder(this)
            .setTitle("Znaleziono ${candidates.size} kluczy dostawców")
            .setMessage(details + "\n\nOpenRouter: $openRouterCount. Pozostałe klucze zostaną bezpiecznie zapisane do magazynu ATLAS, ale bieżący silnik czatu używa obecnie OpenRouter.")
            .setPositiveButton("IMPORTUJ WSZYSTKIE") { _, _ -> confirmImport(candidates) }
            .setNegativeButton("ANULUJ", null)
            .show()
    }

    private fun showImportError(message: String) {
        AlertDialog.Builder(this)
            .setTitle("Import bazy nieudany")
            .setMessage(message)
            .setPositiveButton("OK", null)
            .show()
    }

    private fun confirmImport(candidates: List<AtlasImportedKey>) {
        val values = candidates.associate { it.providerId to it.apiKey }
        val openRouter = candidates.firstOrNull { it.isOpenRouter }
        val existing = values.keys.filter { !keys.read(it).isNullOrBlank() }
        val save = {
            if (keys.saveAll(values)) {
                if (!openRouter?.model.isNullOrBlank()) model = openRouter!!.model
                if (::status.isInitialized) refreshStatus()
                val message = if (openRouter != null) {
                    "Zaimportowano ${values.size} kluczy. OpenRouter jest gotowy do użycia."
                } else {
                    "Zaimportowano ${values.size} kluczy. Bieżący czat nadal wymaga profilu OpenRouter."
                }
                Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            } else {
                Toast.makeText(this, "Import nie został zapisany. Dotychczasowe klucze pozostały bez zmian.", Toast.LENGTH_LONG).show()
            }
        }
        if (existing.isNotEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("Zastąpić istniejące klucze?")
                .setMessage("Zastąpione zostaną wyłącznie klucze o tych samych identyfikatorach dostawców: ${existing.joinToString(", ")}. Pozostałe wpisy pozostaną bez zmian.")
                .setPositiveButton("ZASTĄP I IMPORTUJ") { _, _ -> save() }
                .setNegativeButton("ANULUJ", null)
                .show()
        } else save()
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
        chatStatus = text("Gotowy do pracy.",13f,cyan)
        root.addView(chatStatus)
        output = text("Jestem Atlas. Skonfiguruj klucz OpenRouter, a następnie zadaj mi zadanie.",15f)
        chatScroll = ScrollView(this).apply { addView(output) }
        root.addView(chatScroll, LinearLayout.LayoutParams(-1,0,1f))
        input = EditText(this).apply { hint = "Napisz do Atlas…"; setTextColor(white); setHintTextColor(Color.LTGRAY); setBackgroundColor(panel) }
        root.addView(input)
        sendButton = button("WYŚLIJ") { send() }
        root.addView(sendButton)
        root.addView(button("WRÓĆ") { showHome() })
        setContentView(root)
    }

    private fun send() {
        if (requestInFlight) return
        val prompt = input.text.toString().trim()
        if (prompt.isBlank()) return
        val secret = keys.read("openrouter")
        if (secret.isNullOrBlank()) { Toast.makeText(this,"Najpierw dodaj klucz API w Dostawca i modele.",Toast.LENGTH_LONG).show(); return }
        requestInFlight = true
        sendButton.isEnabled = false
        sendButton.text = "ZESPÓŁ PRACUJE…"
        chatStatus.text = "MASTER przygotowuje plan zespołu…"
        history.add("user" to prompt)
        output.append("\n\nTY: $prompt\n\nATLAS: pracuję…")
        input.text.clear()
        chatScroll.post { chatScroll.fullScroll(View.FOCUS_DOWN) }
        io.execute {
            try {
                val answer = engine.execute(secret, model, history.takeLast(16)) { stage ->
                    runOnUiThread {
                        chatStatus.text = stage
                        output.append("\n\n[$stage]")
                        chatScroll.post { chatScroll.fullScroll(View.FOCUS_DOWN) }
                    }
                }
                runOnUiThread {
                    history.add("assistant" to answer)
                    output.append("\n\n$answer")
                    chatStatus.text = "Zadanie zakończone."
                    requestInFlight = false
                    sendButton.isEnabled = true
                    sendButton.text = "WYŚLIJ"
                    chatScroll.post { chatScroll.fullScroll(View.FOCUS_DOWN) }
                }
            } catch (e: Exception) {
                runOnUiThread {
                    output.append("\nBŁĄD: ${e.message}")
                    chatStatus.text = "Zadanie zakończone błędem."
                    requestInFlight = false
                    sendButton.isEnabled = true
                    sendButton.text = "WYŚLIJ"
                    chatScroll.post { chatScroll.fullScroll(View.FOCUS_DOWN) }
                }
            }
        }
    }

    private fun showMemory() {
        val root = base()
        root.addView(text("PAMIĘĆ I HISTORIA ZADAŃ",25f,cyan,true))
        root.addView(text("Pamięć lokalna: ${engine.memoryCount()}/80 zapisanych podsumowań."))
        root.addView(text("Pamięć przechowuje krótkie wnioski z ukończonych zadań, a nie klucze API ani pełne rozmowy.",13f))
        root.addView(button("WYCZYŚĆ PAMIĘĆ DŁUGOTERMINOWĄ") {
            if (engine.clearMemory()) {
                Toast.makeText(this,"Pamięć została wyczyszczona.",Toast.LENGTH_SHORT).show()
                showMemory()
            } else Toast.makeText(this,"Nie udało się wyczyścić pamięci.",Toast.LENGTH_LONG).show()
        })
        root.addView(text("OSTATNIE ZADANIA",19f,cyan,true))
        val tasks = engine.recentTasks(30)
        if (tasks.isEmpty()) root.addView(text("Brak zapisanych zadań."))
        tasks.forEach { task ->
            val state = task.optString("state","UNKNOWN")
            val title = task.optString("request","Zadanie")
            val detail = task.optString("detail","")
            val time = task.optLong("updatedAt",0L)
            val stamp = if (time > 0L) java.text.DateFormat.getDateTimeInstance().format(java.util.Date(time)) else "—"
            root.addView(text("$state • $stamp",14f,cyan,true))
            root.addView(text(title,15f,white,true))
            if (detail.isNotBlank()) root.addView(text(detail,13f))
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
