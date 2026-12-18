package pl.atlas.translator

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ActivityNotFoundException
import android.net.Uri
import android.provider.MediaStore
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.content.pm.PackageManager
import android.os.Build
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.Voice
import android.speech.tts.UtteranceProgressListener
import androidx.core.content.FileProvider
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.common.model.RemoteModelManager
import com.google.mlkit.nl.translate.TranslateRemoteModel
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * On-device Polish/English/German translator.
 * Translation history and favourites are stored locally on the device.
 * Language models are downloaded once and then used locally by ML Kit.
 */
class OfflineTranslatorActivity : Activity() {
    private var sourceLanguage = TranslateLanguage.POLISH
    private var targetLanguage = TranslateLanguage.ENGLISH
    private val supportedLanguages = listOf(
        TranslateLanguage.POLISH,
        TranslateLanguage.ENGLISH,
        TranslateLanguage.GERMAN
    )
    private var translator: Translator? = null
    private var textRecognizer: TextRecognizer? = null
    private var textToSpeech: TextToSpeech? = null
    private var ttsInitialized = false
    private var speechRecognizer: SpeechRecognizer? = null
    private var offlineSpeechEngine: OfflineSpeechEngine? = null
    private val speechPermissionRequestCode = 4109
    private val ocrRequestCode = 4108
    private val cameraRequestCode = 4110
    private var cameraPhotoUri: Uri? = null
    private lateinit var status: TextView
    private lateinit var input: EditText
    private lateinit var result: TextView
    private lateinit var translateButton: Button
    private lateinit var directionButton: Button
    private lateinit var languageButton: Button
    private lateinit var languagePacksButton: Button
    private var translationInProgress = false
    private val storage by lazy { getSharedPreferences("atlas_translator_local", MODE_PRIVATE) }
    private var lastSourceText = ""
    private var lastTranslatedText = ""
    private var lastSourceLanguage = TranslateLanguage.POLISH
    private var lastTargetLanguage = TranslateLanguage.ENGLISH
    private var conversationMode = false
    private var autoConversationMode = false
    private var pendingAutoConversationPermission = false
    private lateinit var conversationButton: Button
    private lateinit var autoConversationButton: Button
    private lateinit var dictationButton: Button
    private var dictationBaseText = ""
    private var dictationActive = false
    private val screenBackground = Color.rgb(7, 17, 31)
    private val panel = Color.rgb(15, 35, 58)
    private val cyan = Color.rgb(22, 207, 255)
    private val white = Color.rgb(235, 245, 255)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        restoreSettings()
        render()
        createTranslator()
        initializeTextToSpeech()
        offlineSpeechEngine = OfflineSpeechEngine(this, { message ->
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    status.text = message
                    if (message.startsWith("Błąd rozpoznawania") ||
                        message.startsWith("Nie można uruchomić") ||
                        message == "Nasłuchiwanie zakończone.") {
                        if (autoConversationMode) {
                            stopAutoConversation()
                            status.text = message
                        } else {
                            dictationActive = false
                            if (::dictationButton.isInitialized) dictationButton.text = "START DYKTOWANIA OFFLINE"
                        }
                    }
                }
            }
        }, { recognized ->
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    val clean = recognized.trim()
                    if (clean.isNotBlank()) {
                        input.setText(listOf(dictationBaseText, clean).filter { it.isNotBlank() }.joinToString(" "))
                        input.setSelection(input.text.length)
                        dictationBaseText = input.text.toString()
                    }
                    status.text = "Rozpoznano lokalnie. Możesz mówić dalej albo nacisnąć STOP."
                }
            }
        }, { partial ->
            runOnUiThread {
                if (!isFinishing && !isDestroyed) {
                    val clean = partial.trim()
                    if (clean.isNotBlank()) {
                        input.setText(listOf(dictationBaseText, clean).filter { it.isNotBlank() }.joinToString(" "))
                        input.setSelection(input.text.length)
                    }
                }
            }
        }, { finalText ->
            runOnUiThread {
                if (autoConversationMode && !isFinishing && !isDestroyed) {
                    input.setText(finalText.trim())
                    input.setSelection(input.text.length)
                    offlineSpeechEngine?.stop()
                    dictationActive = false
                    translate()
                }
            }
        })
    }

    private fun restoreSettings() {
        val savedSource = storage.getString("source_language", TranslateLanguage.POLISH)
        val savedTarget = storage.getString("target_language", TranslateLanguage.ENGLISH)
        if (savedSource != null && savedTarget != null &&
            savedSource in supportedLanguages && savedTarget in supportedLanguages &&
            savedSource != savedTarget
        ) {
            sourceLanguage = savedSource
            targetLanguage = savedTarget
        }
        conversationMode = storage.getBoolean("conversation_mode", false)
    }

    private fun persistSettings() {
        storage.edit()
            .putString("source_language", sourceLanguage)
            .putString("target_language", targetLanguage)
            .putBoolean("conversation_mode", conversationMode)
            .apply()
    }

    private fun createTranslator() {
        translator?.close()
        val options = TranslatorOptions.Builder()
            .setSourceLanguage(sourceLanguage)
            .setTargetLanguage(targetLanguage)
            .build()
        translator = Translation.getClient(options)
        updateModelReadiness(sourceLanguage, targetLanguage)
    }

    /**
     * Report the actual offline readiness of the selected language pair.
     * ML Kit stores language models independently, so both sides must be present
     * before this pair can be used without a network connection.
     */
    private fun updateModelReadiness(source: String, target: String) {
        val manager = RemoteModelManager.getInstance()
        val sourceModel = TranslateRemoteModel.Builder(source).build()
        val targetModel = TranslateRemoteModel.Builder(target).build()

        manager.isModelDownloaded(sourceModel)
            .addOnSuccessListener { sourceReady ->
                if (isFinishing || isDestroyed || sourceLanguage != source || targetLanguage != target) return@addOnSuccessListener
                manager.isModelDownloaded(targetModel)
                    .addOnSuccessListener { targetReady ->
                        if (isFinishing || isDestroyed || sourceLanguage != source || targetLanguage != target) return@addOnSuccessListener
                        status.text = if (sourceReady && targetReady) {
                            "OFFLINE GOTOWY • ${languageName(source)} → ${languageName(target)}. Oba pakiety są na urządzeniu."
                        } else {
                            val missing = buildList {
                                if (!sourceReady) add(languageName(source))
                                if (!targetReady) add(languageName(target))
                            }.joinToString(" i ")
                            "Brak pakietu: $missing. Pobierz go przez Wi-Fi lub transmisję danych; potem tłumaczysz bez internetu."
                        }
                    }
                    .addOnFailureListener { error ->
                        if (!isFinishing && !isDestroyed && sourceLanguage == source && targetLanguage == target) {
                            status.text = "Nie można sprawdzić pakietu ${languageName(target)}: ${error.localizedMessage ?: "błąd"}"
                        }
                    }
            }
            .addOnFailureListener { error ->
                if (!isFinishing && !isDestroyed && sourceLanguage == source && targetLanguage == target) {
                    status.text = "Nie można sprawdzić pakietu ${languageName(source)}: ${error.localizedMessage ?: "błąd"}"
                }
            }
    }

    private fun render() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(22, 24, 22, 18)
            setBackgroundColor(screenBackground)
        }
        root.addView(TextView(this).apply {
            text = "TŁUMACZ OFFLINE"
            textSize = 25f
            setTextColor(cyan)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, 8, 0, 12)
        })
        root.addView(TextView(this).apply {
            text = "Po jednorazowym pobraniu modelu tłumaczenie działa lokalnie, również bez internetu."
            textSize = 14f
            setTextColor(white)
            setPadding(0, 0, 0, 12)
        })
        directionButton = Button(this).apply {
            setOnClickListener {
                if (dictationActive || autoConversationMode) {
                    Toast.makeText(this@OfflineTranslatorActivity, "Zatrzymaj dyktowanie przed zmianą kierunku.", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val oldSource = sourceLanguage
                sourceLanguage = targetLanguage
                targetLanguage = oldSource
                persistSettings()
                text = directionLabel()
                result.text = "Tutaj pojawi się tłumaczenie."
                lastSourceText = ""
                lastTranslatedText = ""
                createTranslator()
            }
        }
        directionButton.text = directionLabel()
        root.addView(directionButton)

        languageButton = Button(this).apply {
            text = "WYBIERZ JĘZYKI"
            setOnClickListener { selectLanguages() }
        }
        root.addView(languageButton)

        languagePacksButton = Button(this).apply {
            text = "ZARZĄDZAJ PAKIETAMI JĘZYKOWYMI"
            setOnClickListener { showLanguagePacks() }
        }
        root.addView(languagePacksButton)

        conversationButton = Button(this).apply {
            text = "TRYB ROZMOWY: WYŁĄCZONY"
            setOnClickListener {
                if (dictationActive || autoConversationMode) {
                    Toast.makeText(this@OfflineTranslatorActivity, "Zatrzymaj dyktowanie przed zmianą trybu rozmowy.", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                conversationMode = !conversationMode
                text = if (conversationMode) "TRYB ROZMOWY: WŁĄCZONY" else "TRYB ROZMOWY: WYŁĄCZONY"
                persistSettings()
                status.text = if (conversationMode) {
                    "Tryb rozmowy aktywny. Teraz mówi osoba: ${languageName(sourceLanguage)}. Po tłumaczeniu odczytam wynik i oddam głos drugiej osobie."
                } else {
                    "Tryb rozmowy wyłączony. Kierunek zmieniasz ręcznie."
                }
            }
        }
        root.addView(conversationButton)
        autoConversationButton = Button(this).apply {
            text = "AUTO ROZMOWA: START"
            setOnClickListener {
                if (autoConversationMode) stopAutoConversation() else startAutoConversation()
            }
        }
        root.addView(autoConversationButton)
        status = TextView(this).apply {
            textSize = 13f
            setTextColor(cyan)
            setPadding(0, 10, 0, 10)
            text = "Przygotowanie tłumacza…"
        }
        root.addView(status)

        input = EditText(this).apply {
            hint = "Wpisz tekst do przetłumaczenia…"
            setTextColor(white)
            setHintTextColor(Color.LTGRAY)
            setBackgroundColor(panel)
            minLines = 5
            gravity = android.view.Gravity.TOP
            setPadding(14, 12, 14, 12)
        }
        root.addView(input, LinearLayout.LayoutParams(-1, dp(150)))

        translateButton = Button(this).apply {
            text = "TŁUMACZ"
            setOnClickListener { translate() }
        }
        root.addView(translateButton)

        root.addView(TextView(this).apply {
            text = "WYNIK"
            textSize = 13f
            setTextColor(cyan)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, 12, 0, 4)
        })
        result = TextView(this).apply {
            text = "Tutaj pojawi się tłumaczenie."
            textSize = 18f
            setTextColor(white)
            setBackgroundColor(panel)
            setPadding(14, 14, 14, 14)
            minLines = 4
            setTextIsSelectable(true)
        }
        root.addView(result, LinearLayout.LayoutParams(-1, dp(130)))

        root.addView(Button(this).apply {
            text = "KOPIUJ TŁUMACZENIE"
            setOnClickListener {
                val translatedText = result.text.toString().trim()
                if (translatedText.isBlank() || translatedText == "Tutaj pojawi się tłumaczenie.") {
                    Toast.makeText(this@OfflineTranslatorActivity, "Najpierw wykonaj tłumaczenie.", Toast.LENGTH_SHORT).show()
                } else {
                    val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("ATLAS Translator", translatedText))
                    Toast.makeText(this@OfflineTranslatorActivity, "Tłumaczenie skopiowane.", Toast.LENGTH_SHORT).show()
                }
            }
        })
        root.addView(Button(this).apply {
            text = "UDOSTĘPNIJ TŁUMACZENIE"
            setOnClickListener {
                val translatedText = result.text.toString().trim()
                if (translatedText.isBlank() || translatedText == "Tutaj pojawi się tłumaczenie.") {
                    Toast.makeText(this@OfflineTranslatorActivity, "Najpierw wykonaj tłumaczenie.", Toast.LENGTH_SHORT).show()
                } else {
                    startActivity(Intent.createChooser(
                        Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, translatedText)
                        },
                        "Udostępnij tłumaczenie"
                    ))
                }
            }
        })

        dictationButton = Button(this).apply {
            text = "START DYKTOWANIA OFFLINE"
            setOnClickListener {
                when {
                    autoConversationMode -> stopAutoConversation()
                    dictationActive -> stopOfflineDictation()
                    else -> startOfflineDictation()
                }
            }
        }
        root.addView(dictationButton)
        root.addView(Button(this).apply {
            text = "POBIERZ / ZARZĄDZAJ MODELEM VOSK"
            setOnClickListener { showSpeechLanguagePacks() }
        })
        root.addView(Button(this).apply {
            text = "ODCZYTAJ WYNIK — GŁOS OFFLINE"
            setOnClickListener { speakResultOffline() }
        })
        root.addView(Button(this).apply {
            text = "KAMERA — TŁUMACZ NA ŻYWO"
            setOnClickListener {
                startActivity(Intent(this@OfflineTranslatorActivity, LiveCameraTranslationActivity::class.java).apply {
                    putExtra(LiveCameraTranslationActivity.EXTRA_SOURCE, sourceLanguage)
                    putExtra(LiveCameraTranslationActivity.EXTRA_TARGET, targetLanguage)
                })
            }
        })
        root.addView(Button(this).apply {
            text = "ZDJĘCIE APARATEM — OCR"
            setOnClickListener { capturePhotoForOcr() }
        })
        root.addView(Button(this).apply {
            text = "OCR — ODCZYTAJ TEKST Z GALERII"
            setOnClickListener { chooseImageForOcr() }
        })
        root.addView(Button(this).apply {
            text = "ZAPISZ W ULUBIONYCH"
            setOnClickListener { saveFavourite() }
        })
        root.addView(Button(this).apply {
            text = "HISTORIA TŁUMACZEŃ"
            setOnClickListener { showSavedEntries("history", "Historia tłumaczeń") }
        })
        root.addView(Button(this).apply {
            text = "ULUBIONE ZWROTY"
            setOnClickListener { showSavedEntries("favourites", "Ulubione zwroty") }
        })
        root.addView(Button(this).apply {
            text = "WYCZYŚĆ HISTORIĘ"
            setOnClickListener { clearHistory() }
        })
        root.addView(Button(this).apply {
            text = "ZAMKNIJ TŁUMACZ"
            setOnClickListener { finish() }
        })
        setContentView(ScrollView(this).apply { addView(root) })
    }

    private fun showSpeechLanguagePacks() {
        if (dictationActive || autoConversationMode) {
            Toast.makeText(this, "Zatrzymaj mikrofon przed zarządzaniem modelami mowy.", Toast.LENGTH_SHORT).show()
            return
        }
        val engine = offlineSpeechEngine
        if (engine == null) {
            status.text = "Silnik Vosk jest jeszcze uruchamiany. Spróbuj ponownie za chwilę."
            return
        }
        val languages = supportedLanguages
        val labels = languages.map { language ->
            val state = when {
                engine.isInstalled(language) -> "ZAINSTALOWANY"
                engine.partialDownloadBytes(language) > 0L ->
                    "WZNÓW POBIERANIE • ${engine.partialDownloadBytes(language) / (1024L * 1024L)} MB"
                else -> "POBIERZ MODEL"
            }
            "${languageName(language)} — $state"
        }.toTypedArray()
        // AlertDialog cannot reliably show both setMessage() and setItems():
        // Android displays the message but can suppress the selectable language rows.
        // Use one custom view so the instructions and all model actions are visible.
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val padding = (20 * resources.displayMetrics.density).toInt()
            setPadding(padding, padding / 2, padding, 0)
        }
        content.addView(TextView(this).apply {
            text = "Wybierz język, w którym będziesz mówić. Model pobiera się jednorazowo przez internet, a później rozpoznawanie działa lokalnie."
            textSize = 16f
            setPadding(0, 0, 0, (12 * resources.displayMetrics.density).toInt())
        })
        lateinit var dialog: AlertDialog
        languages.forEachIndexed { index, language ->
            val button = Button(this).apply {
                text = labels[index]
                isAllCaps = false
                setOnClickListener {
                    dialog.dismiss()
                    if (engine.isInstalled(language)) {
                        status.text = "Model Vosk dla ${languageName(language)} jest już zainstalowany."
                    } else {
                        status.text = "Pobieram model Vosk dla ${languageName(language)}…"
                        engine.download(language) {
                            runOnUiThread {
                                if (!isFinishing && !isDestroyed && engine.isInstalled(language)) {
                                    status.text = "Model Vosk dla ${languageName(language)} gotowy. Możesz uruchomić dyktowanie."
                                    Toast.makeText(this@OfflineTranslatorActivity, "Model Vosk zainstalowany.", Toast.LENGTH_LONG).show()
                                }
                            }
                        }
                    }
                }
            }
            val margin = (4 * resources.displayMetrics.density).toInt()
            content.addView(button, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = margin
                bottomMargin = margin
            })
        }
        dialog = AlertDialog.Builder(this)
            .setTitle("Modele Vosk — dyktowanie offline")
            .setView(content)
            .setNegativeButton("ZAMKNIJ", null)
            .create()
        dialog.show()
    }

    private fun startOfflineDictation() {
        if (autoConversationMode) {
            Toast.makeText(this, "Zatrzymaj najpierw auto rozmowę.", Toast.LENGTH_SHORT).show()
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), speechPermissionRequestCode)
            return
        }
        val engine = offlineSpeechEngine ?: return
        if (!engine.isInstalled(sourceLanguage)) {
            AlertDialog.Builder(this)
                .setTitle("Brak pakietu dyktowania")
                .setMessage("Pobierz jednorazowo lokalny model dla języka ${languageName(sourceLanguage)}. Po instalacji dyktowanie nie wymaga internetu.")
                .setPositiveButton("POBIERZ MODEL") { _, _ ->
                    val languageToLoad = sourceLanguage
                    status.text = "Pobieram lokalny model mowy dla ${languageName(languageToLoad)}…"
                    engine.download(languageToLoad) {
                        runOnUiThread {
                            if (!isFinishing && !isDestroyed &&
                                !autoConversationMode &&
                                sourceLanguage == languageToLoad &&
                                engine.isInstalled(languageToLoad)
                            ) {
                                // This path belongs to manual dictation. Do not
                                // silently switch the user into auto-conversation.
                                startOfflineDictation()
                            }
                        }
                    }
                }
                .setNegativeButton("ANULUJ", null)
                .show()
            return
        }
        // Each START begins a fresh dictation. Keep the previous translation in
        // the result panel, but clear the source field so phrases cannot mix.
        input.text.clear()
        dictationBaseText = ""
        dictationActive = true
        dictationButton.text = "STOP — ZAKOŃCZ DYKTOWANIE"
        status.text = "Uruchamiam mikrofon i lokalny model mowy…"
        engine.start(sourceLanguage)
    }

    private fun stopOfflineDictation() {
        if (autoConversationMode) {
            stopAutoConversation()
            return
        }
        offlineSpeechEngine?.stop()
        dictationActive = false
        dictationButton.text = "START DYKTOWANIA OFFLINE"
        status.text = "Dyktowanie zatrzymane. Rozpoznany tekst pozostał w polu. Naciśnij TŁUMACZ."
    }


    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == speechPermissionRequestCode) {
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
                if (pendingAutoConversationPermission) {
                    pendingAutoConversationPermission = false
                    startAutoConversationListening()
                } else {
                    startOfflineDictation()
                }
            } else {
                Toast.makeText(this, "Bez zgody na mikrofon dyktowanie nie zadziała.", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun startAutoConversation() {
        if (!conversationMode) {
            conversationMode = true
            conversationButton.text = "TRYB ROZMOWY: WŁĄCZONY"
            persistSettings()
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            pendingAutoConversationPermission = true
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), speechPermissionRequestCode)
            return
        }
        startAutoConversationListening()
    }

    private fun startAutoConversationListening() {
        if (isFinishing || isDestroyed) return
        val engine = offlineSpeechEngine ?: return
        autoConversationMode = true
        autoConversationButton.text = "AUTO ROZMOWA: STOP"
        if (!engine.isInstalled(sourceLanguage)) {
            AlertDialog.Builder(this)
                .setTitle("Brak pakietu mowy")
                .setMessage("Pobierz lokalny model dla języka ${languageName(sourceLanguage)}. Auto rozmowa wymaga także głosu TTS offline.")
                .setPositiveButton("POBIERZ MODEL") { _, _ ->
                    val languageToLoad = sourceLanguage
                    status.text = "Pobieram lokalny model mowy dla ${languageName(languageToLoad)}…"
                    engine.download(languageToLoad) {
                        runOnUiThread {
                            if (!isFinishing && !isDestroyed &&
                                autoConversationMode &&
                                sourceLanguage == languageToLoad &&
                                engine.isInstalled(languageToLoad)
                            ) {
                                startAutoConversationListening()
                            }
                        }
                    }
                }
                .setNegativeButton("ANULUJ") { _, _ -> stopAutoConversation() }
                .show()
            return
        }
        dictationActive = true
        dictationBaseText = ""
        input.text.clear()
        autoConversationButton.text = "AUTO ROZMOWA: STOP"
        dictationButton.text = "DYKTOWANIE STEROWANE AUTO ROZMOWĄ"
        status.text = "AUTO ROZMOWA aktywna. Mów po ${languageName(sourceLanguage)}; po zakończeniu wypowiedzi wynik zostanie przetłumaczony i odczytany."
        engine.start(sourceLanguage)
    }

    private fun stopAutoConversation() {
        autoConversationMode = false
        pendingAutoConversationPermission = false
        offlineSpeechEngine?.stop()
        textToSpeech?.stop()
        dictationActive = false
        dictationButton.text = "START DYKTOWANIA OFFLINE"
        autoConversationButton.text = "AUTO ROZMOWA: START"
        status.text = "Auto rozmowa zatrzymana."
    }

    private fun initializeTextToSpeech() {
        textToSpeech = TextToSpeech(this) { resultCode ->
            ttsInitialized = resultCode == TextToSpeech.SUCCESS
            if (!ttsInitialized) {
                status.text = "Syntezator mowy systemu Android jest niedostępny."
            }
        }
    }

    private fun speakResultOffline(onCompleted: (() -> Unit)? = null) {
        val text = result.text.toString().trim()
        if (text.isBlank() || text == "Tutaj pojawi się tłumaczenie.") {
            Toast.makeText(this, "Najpierw wykonaj tłumaczenie.", Toast.LENGTH_SHORT).show()
            return
        }
        val engine = textToSpeech
        if (!ttsInitialized || engine == null) {
            Toast.makeText(this, "Syntezator mowy nie jest jeszcze gotowy.", Toast.LENGTH_SHORT).show()
            if (onCompleted != null) stopAutoConversation()
            return
        }
        val languageCode = when (lastTargetLanguage) {
            TranslateLanguage.POLISH -> "pl"
            TranslateLanguage.ENGLISH -> "en"
            TranslateLanguage.GERMAN -> "de"
            else -> "pl"
        }
        val offlineVoice: Voice? = engine.voices?.firstOrNull {
            it.locale.language == languageCode && !it.isNetworkConnectionRequired
        }
        if (offlineVoice == null) {
            Toast.makeText(
                this,
                "Brak zainstalowanego głosu offline dla języka ${languageName(lastTargetLanguage)}. Pobierz głos offline w ustawieniach syntezatora Androida.",
                Toast.LENGTH_LONG
            ).show()
            if (onCompleted != null) stopAutoConversation()
            return
        }
        engine.voice = offlineVoice
        engine.language = offlineVoice.locale
        if (onCompleted != null) {
            val completion = onCompleted
            engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = Unit
                override fun onDone(utteranceId: String?) {
                    runOnUiThread { if (autoConversationMode) completion() }
                }
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?) {
                    runOnUiThread { if (autoConversationMode) stopAutoConversation() }
                }
                override fun onError(utteranceId: String?, errorCode: Int) = onError(utteranceId)
            })
        }
        val speakResult = engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, "atlas-offline-result")
        if (speakResult == TextToSpeech.ERROR && onCompleted != null) stopAutoConversation()
    }

    private fun capturePhotoForOcr() {
        val photoFile = File(cacheDir, "atlas_ocr_${System.currentTimeMillis()}.jpg")
        try {
            photoFile.createNewFile()
        } catch (_: Exception) {
            Toast.makeText(this, "Nie można przygotować pliku zdjęcia.", Toast.LENGTH_LONG).show()
            return
        }
        val photoUri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", photoFile)
        cameraPhotoUri = photoUri
        val captureIntent = Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
            putExtra(MediaStore.EXTRA_OUTPUT, photoUri)
            clipData = ClipData.newUri(contentResolver, "ATLAS OCR capture", photoUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
        try {
            startActivityForResult(captureIntent, cameraRequestCode)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, "Nie znaleziono aplikacji aparatu.", Toast.LENGTH_LONG).show()
        }
    }

    private fun chooseImageForOcr() {
        val picker = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "image/*"
        }
        startActivityForResult(picker, ocrRequestCode)
    }

    @Deprecated("Using Android activity result callbacks for broad device compatibility.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        val imageUri = when (requestCode) {
            cameraRequestCode -> cameraPhotoUri
            ocrRequestCode -> data?.data
            else -> null
        } ?: return
        processImageForOcr(imageUri)
    }

    private fun processImageForOcr(imageUri: Uri) {
        status.text = "Odczytuję tekst ze zdjęcia lokalnie…"
        try {
            val image = InputImage.fromFilePath(this, imageUri)
            val recognizer = textRecognizer ?: TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS).also {
                textRecognizer = it
            }
            recognizer.process(image)
                .addOnSuccessListener { visionText ->
                    if (visionText.text.isBlank()) {
                        status.text = "Nie znaleziono tekstu na zdjęciu."
                        Toast.makeText(this, "Spróbuj wyraźniejszego zdjęcia.", Toast.LENGTH_SHORT).show()
                    } else {
                        input.setText(visionText.text)
                        input.setSelection(input.text.length)
                        status.text = "OCR zakończony lokalnie. Sprawdź tekst i wybierz TŁUMACZ."
                    }
                }
                .addOnFailureListener { error ->
                    status.text = "Nie udało się odczytać zdjęcia: ${error.localizedMessage ?: "błąd OCR"}"
                }
        } catch (error: Exception) {
            status.text = "Nie można otworzyć zdjęcia: ${error.localizedMessage ?: "błąd pliku"}"
        }
    }

    private fun translate() {
        if (translationInProgress) return
        if (dictationActive && !autoConversationMode) stopOfflineDictation()
        val textToTranslate = input.text.toString().trim()
        if (textToTranslate.isBlank()) {
            Toast.makeText(this, "Wpisz tekst do tłumaczenia.", Toast.LENGTH_SHORT).show()
            return
        }
        val activeTranslator = translator ?: run {
            createTranslator()
            translator ?: return
        }
        val requestSourceLanguage = sourceLanguage
        val requestTargetLanguage = targetLanguage
        val swapAfterTranslation = conversationMode
        val autoHandoffForRequest = autoConversationMode
        translationInProgress = true
        setTranslationControlsEnabled(false)
        translateButton.text = "PRZYGOTOWUJĘ MODEL…"
        status.text = "Sprawdzam model. Pierwsze pobranie wymaga internetu."
        val conditions = DownloadConditions.Builder().build()
        activeTranslator.downloadModelIfNeeded(conditions)
            .addOnSuccessListener {
                status.text = "Model gotowy. Tłumaczenie lokalne…"
                translateButton.text = "TŁUMACZĘ…"
                activeTranslator.translate(textToTranslate)
                    .addOnSuccessListener { translated ->
                        result.text = translated
                        lastSourceText = textToTranslate
                        lastTranslatedText = translated
                        lastSourceLanguage = requestSourceLanguage
                        lastTargetLanguage = requestTargetLanguage
                        saveEntry("history", textToTranslate, translated, keepDuplicates = true, fromLanguage = requestSourceLanguage, toLanguage = requestTargetLanguage)
                        if (swapAfterTranslation) {
                            sourceLanguage = requestTargetLanguage
                            targetLanguage = requestSourceLanguage
                            persistSettings()
                            directionButton.text = directionLabel()
                            createTranslator()
                            input.text.clear()
                            status.text = "Gotowe. Odczytuję wynik. Teraz mówi druga osoba: ${languageName(sourceLanguage)}."
                        } else {
                            status.text = "Gotowe • tłumaczenie wykonane na urządzeniu."
                        }
                        finishTranslationUi()
                        if (swapAfterTranslation) {
                            if (autoHandoffForRequest) {
                                if (autoConversationMode) {
                                    speakResultOffline {
                                        if (autoConversationMode) startAutoConversationListening()
                                    }
                                }
                            } else {
                                speakResultOffline()
                            }
                        }
                    }
                    .addOnFailureListener { error ->
                        showFailure("Nie udało się przetłumaczyć tekstu", error)
                    }
            }
            .addOnFailureListener { error ->
                showFailure("Nie można pobrać modelu. Po pobraniu model działa offline. Sprawdź Wi-Fi i usługi Google Play.", error)
            }
    }

    private fun saveFavourite() {
        if (lastSourceText.isBlank() || lastTranslatedText.isBlank()) {
            Toast.makeText(this, "Najpierw wykonaj tłumaczenie.", Toast.LENGTH_SHORT).show()
            return
        }
        val wasAlreadySaved = readEntries("favourites").any {
            it.optString("source") == lastSourceText &&
                it.optString("translated") == lastTranslatedText &&
                it.optString("from") == lastSourceLanguage &&
                it.optString("to") == lastTargetLanguage
        }
        if (wasAlreadySaved) {
            Toast.makeText(this, "Ten zwrot jest już w ulubionych.", Toast.LENGTH_SHORT).show()
            return
        }
        saveEntry("favourites", lastSourceText, lastTranslatedText, keepDuplicates = false, fromLanguage = lastSourceLanguage, toLanguage = lastTargetLanguage)
        Toast.makeText(this, "Zapisano zwrot lokalnie w ulubionych.", Toast.LENGTH_SHORT).show()
    }

    private fun saveEntry(
        key: String,
        source: String,
        translated: String,
        keepDuplicates: Boolean,
        fromLanguage: String = sourceLanguage,
        toLanguage: String = targetLanguage
    ) {
        val oldEntries = readEntries(key)
        val updated = JSONArray()
        updated.put(JSONObject()
            .put("source", source)
            .put("translated", translated)
            .put("from", fromLanguage)
            .put("to", toLanguage)
            .put("time", System.currentTimeMillis()))
        var copied = 0
        for (entry in oldEntries) {
            if (copied >= 99) break
            if (!keepDuplicates &&
                entry.optString("source") == source &&
                entry.optString("translated") == translated &&
                entry.optString("from") == fromLanguage &&
                entry.optString("to") == toLanguage) continue
            updated.put(entry)
            copied++
        }
        storage.edit().putString(key, updated.toString()).apply()
    }

    private fun readEntries(key: String): List<JSONObject> {
        return try {
            val array = JSONArray(storage.getString(key, "[]") ?: "[]")
            (0 until array.length()).mapNotNull { index ->
                array.optJSONObject(index)
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun showSavedEntries(key: String, title: String) {
        if (translationInProgress) {
            Toast.makeText(this, "Poczekaj na zakończenie tłumaczenia.", Toast.LENGTH_SHORT).show()
            return
        }
        val entries = readEntries(key)
        if (entries.isEmpty()) {
            Toast.makeText(this, "Brak zapisanych pozycji.", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = entries.map { entry ->
            val source = entry.optString("source")
            val translated = entry.optString("translated")
            "${source.take(55)}  →  ${translated.take(55)}"
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(title)
            .setItems(labels) { _, index ->
                val selected = entries[index]
                lastSourceText = selected.optString("source")
                lastTranslatedText = selected.optString("translated")
                sourceLanguage = selected.optString("from", TranslateLanguage.POLISH)
                targetLanguage = selected.optString("to", TranslateLanguage.ENGLISH)
                persistSettings()
                lastSourceLanguage = sourceLanguage
                lastTargetLanguage = targetLanguage
                input.setText(lastSourceText)
                result.text = lastTranslatedText
                directionButton.text = directionLabel()
                createTranslator()
                status.text = "Wczytano zapisany zwrot. Możesz go ponownie przetłumaczyć."
            }
            .setNegativeButton("ZAMKNIJ", null)
            .show()
    }

    private fun clearHistory() {
        if (readEntries("history").isEmpty()) {
            Toast.makeText(this, "Historia jest już pusta.", Toast.LENGTH_SHORT).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Wyczyścić historię?")
            .setMessage("Usunięte zostaną zapisane tłumaczenia. Ulubione zwroty pozostaną bez zmian.")
            .setNegativeButton("ANULUJ", null)
            .setPositiveButton("WYCZYŚĆ") { _, _ ->
                storage.edit().remove("history").apply()
                Toast.makeText(this, "Historia została wyczyszczona.", Toast.LENGTH_SHORT).show()
            }
            .show()
    }

    private fun showFailure(message: String, error: Exception) {
        status.text = message
        result.text = "Błąd: ${error.localizedMessage ?: "nieznany błąd"}"
        finishTranslationUi()
        if (autoConversationMode) stopAutoConversation()
    }

    private fun setTranslationControlsEnabled(enabled: Boolean) {
        directionButton.isEnabled = enabled
        languageButton.isEnabled = enabled
        languagePacksButton.isEnabled = enabled
        conversationButton.isEnabled = enabled
        input.isEnabled = enabled
    }

    private fun finishTranslationUi() {
        translationInProgress = false
        setTranslationControlsEnabled(true)
        translateButton.isEnabled = true
        translateButton.text = "TŁUMACZ"
    }

    private fun selectLanguages() {
        if (dictationActive || autoConversationMode) {
            Toast.makeText(this, "Zatrzymaj dyktowanie przed zmianą języków.", Toast.LENGTH_SHORT).show()
            return
        }
        val labels = supportedLanguages.map { languageName(it) }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Wybierz język, w którym wpisujesz lub mówisz")
            .setItems(labels) { _, sourceIndex ->
                val selectedSource = supportedLanguages[sourceIndex]
                val targetLanguages = supportedLanguages.filter { it != selectedSource }
                val targetLabels = targetLanguages.map { languageName(it) }.toTypedArray()
                AlertDialog.Builder(this)
                    .setTitle("Wybierz język tłumaczenia")
                    .setItems(targetLabels) { _, targetIndex ->
                        sourceLanguage = selectedSource
                        targetLanguage = targetLanguages[targetIndex]
                        persistSettings()
                        lastSourceText = ""
                        lastTranslatedText = ""
                        result.text = "Tutaj pojawi się tłumaczenie."
                        directionButton.text = directionLabel()
                        createTranslator()
                        status.text = "Wybrano parę ${languageName(sourceLanguage)} → ${languageName(targetLanguage)}. Model zostanie pobrany przy pierwszym tłumaczeniu przez Wi-Fi."
                    }
                    .setNegativeButton("ANULUJ", null)
                    .show()
            }
            .setNegativeButton("ANULUJ", null)
            .show()
    }

    private fun showLanguagePacks() {
        status.text = "Sprawdzam dostępność modeli językowych…"
        val manager = RemoteModelManager.getInstance()
        val states = mutableMapOf<String, Boolean>()
        val languagesToCheck = supportedLanguages
        fun checkNext(index: Int) {
            if (index >= languagesToCheck.size) {
                val labels = supportedLanguages.map { language ->
                    val state = if (states[language] == true) "pobrany" else "niepobrany"
                    "${languageName(language)} — $state"
                }.toTypedArray()
                status.text = "Stan pakietów językowych sprawdzony."
                AlertDialog.Builder(this)
                    .setTitle("Pakiety tłumaczeń na urządzeniu")
                    .setItems(labels) { _, selected ->
                        manageLanguagePack(supportedLanguages[selected])
                    }
                    .setNegativeButton("ZAMKNIJ", null)
                    .show()
                return
            }
            val language = languagesToCheck[index]
            val model = TranslateRemoteModel.Builder(language).build()
            manager.isModelDownloaded(model)
                .addOnSuccessListener { downloaded ->
                    states[language] = downloaded
                    checkNext(index + 1)
                }
                .addOnFailureListener { error ->
                    status.text = "Nie udało się sprawdzić modelu ${languageName(language)}: ${error.localizedMessage ?: "błąd"}"
                }
        }
        checkNext(0)
    }

    private fun manageLanguagePack(language: String) {
        val model = TranslateRemoteModel.Builder(language).build()
        val manager = RemoteModelManager.getInstance()
        manager.isModelDownloaded(model)
            .addOnSuccessListener { downloaded ->
                val message = if (downloaded) {
                    "Pakiet ${languageName(language)} jest pobrany. Możesz go pozostawić na urządzeniu albo usunąć, aby zwolnić pamięć."
                } else {
                    "Pakiet ${languageName(language)} nie jest pobrany. Możesz pobrać go przez Wi-Fi albo transmisję danych komórkowych."
                }
                val dialog = AlertDialog.Builder(this)
                    .setTitle("Pakiet ${languageName(language)}")
                    .setMessage(message)
                if (!downloaded) {
                    dialog.setPositiveButton("POBIERZ PRZEZ DOWOLNĄ SIEĆ") { _, _ ->
                        status.text = "Pobieram pakiet ${languageName(language)} przez dostępne połączenie internetowe…"
                        val conditions = DownloadConditions.Builder().build()
                        manager.download(model, conditions)
                            .addOnSuccessListener {
                                status.text = "Pakiet ${languageName(language)} został pobrany. Możesz tłumaczyć offline."
                                Toast.makeText(this, "Pakiet językowy gotowy.", Toast.LENGTH_LONG).show()
                            }
                            .addOnFailureListener { error ->
                                status.text = "Pobieranie nie powiodło się: ${error.localizedMessage ?: "błąd"}"
                            }
                    }
                    .setNeutralButton("TYLKO WI-FI") { _, _ ->
                        status.text = "Oczekiwanie na Wi-Fi dla pakietu ${languageName(language)}…"
                        val conditions = DownloadConditions.Builder().requireWifi().build()
                        manager.download(model, conditions)
                            .addOnSuccessListener {
                                status.text = "Pakiet ${languageName(language)} został pobrany. Możesz tłumaczyć offline."
                                Toast.makeText(this, "Pakiet językowy gotowy.", Toast.LENGTH_LONG).show()
                            }
                            .addOnFailureListener { error ->
                                status.text = "Pobieranie nie powiodło się: ${error.localizedMessage ?: "błąd"}"
                            }
                    }
                } else {
                    dialog.setPositiveButton("USUŃ PAKIET") { _, _ ->
                        if (!translateButton.isEnabled) {
                            Toast.makeText(this, "Poczekaj na zakończenie tłumaczenia.", Toast.LENGTH_SHORT).show()
                            return@setPositiveButton
                        }
                        val activePairUsesLanguage = sourceLanguage == language || targetLanguage == language
                        if (activePairUsesLanguage) {
                            translator?.close()
                            translator = null
                        }
                        status.text = "Usuwam pakiet ${languageName(language)}…"
                        manager.deleteDownloadedModel(model)
                            .addOnSuccessListener {
                                if (activePairUsesLanguage) createTranslator()
                                status.text = "Pakiet ${languageName(language)} usunięty z urządzenia."
                                Toast.makeText(this, "Pakiet językowy usunięty.", Toast.LENGTH_LONG).show()
                            }
                            .addOnFailureListener { error ->
                                if (activePairUsesLanguage) createTranslator()
                                status.text = "Nie udało się usunąć pakietu: ${error.localizedMessage ?: "błąd"}"
                            }
                    }
                }
                dialog.setNegativeButton("ANULUJ", null).show()
            }
            .addOnFailureListener { error ->
                status.text = "Nie można sprawdzić pakietu: ${error.localizedMessage ?: "błąd"}"
            }
    }

    private fun speechLanguageTag(language: String): String = when (language) {
        TranslateLanguage.POLISH -> "pl-PL"
        TranslateLanguage.ENGLISH -> "en-US"
        TranslateLanguage.GERMAN -> "de-DE"
        else -> "pl-PL"
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun directionLabel(): String =
        "${languageName(sourceLanguage)}  ⇄  ${languageName(targetLanguage)}  •  ZMIEŃ KIERUNEK"

    private fun languageName(language: String): String = when (language) {
        TranslateLanguage.POLISH -> "POLSKI"
        TranslateLanguage.ENGLISH -> "ANGIELSKI"
        TranslateLanguage.GERMAN -> "NIEMIECKI"
        else -> language.uppercase()
    }

    override fun onDestroy() {
        translator?.close()
        translator = null
        textRecognizer?.close()
        textRecognizer = null
        textToSpeech?.stop()
        textToSpeech?.shutdown()
        textToSpeech = null
        speechRecognizer?.cancel()
        speechRecognizer?.destroy()
        speechRecognizer = null
        offlineSpeechEngine?.close()
        offlineSpeechEngine = null
        super.onDestroy()
    }
}
