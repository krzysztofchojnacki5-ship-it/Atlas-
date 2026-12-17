package pl.atlas.app

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions

/**
 * On-device Polish/English translator.
 * Models are downloaded once and then used locally by ML Kit.
 */
class OfflineTranslatorActivity : Activity() {
    private var sourceLanguage = TranslateLanguage.POLISH
    private var targetLanguage = TranslateLanguage.ENGLISH
    private var translator: Translator? = null
    private lateinit var status: TextView
    private lateinit var input: EditText
    private lateinit var result: TextView
    private lateinit var translateButton: Button
    private lateinit var directionButton: Button
    private val screenBackground = Color.rgb(7, 17, 31)
    private val panel = Color.rgb(15, 35, 58)
    private val cyan = Color.rgb(22, 207, 255)
    private val white = Color.rgb(235, 245, 255)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        render()
        createTranslator()
    }

    private fun createTranslator() {
        translator?.close()
        val options = TranslatorOptions.Builder()
            .setSourceLanguage(sourceLanguage)
            .setTargetLanguage(targetLanguage)
            .build()
        translator = Translation.getClient(options)
        status.text = "Model ${languageName(sourceLanguage)} → ${languageName(targetLanguage)}. Gotowy do pobrania."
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
                val oldSource = sourceLanguage
                sourceLanguage = targetLanguage
                targetLanguage = oldSource
                text = directionLabel()
                result.text = "Tutaj pojawi się tłumaczenie."
                createTranslator()
            }
        }
        directionButton.text = directionLabel()
        root.addView(directionButton)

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
            text = "WRÓĆ DO ATLAS"
            setOnClickListener { finish() }
        })
        setContentView(ScrollView(this).apply { addView(root) })
    }

    private fun translate() {
        val textToTranslate = input.text.toString().trim()
        if (textToTranslate.isBlank()) {
            Toast.makeText(this, "Wpisz tekst do tłumaczenia.", Toast.LENGTH_SHORT).show()
            return
        }
        val activeTranslator = translator ?: run {
            createTranslator()
            translator ?: return
        }
        translateButton.isEnabled = false
        translateButton.text = "PRZYGOTOWUJĘ MODEL…"
        status.text = "Sprawdzam model. Pierwsze pobranie wymaga internetu."
        val conditions = DownloadConditions.Builder().requireWifi().build()
        activeTranslator.downloadModelIfNeeded(conditions)
            .addOnSuccessListener {
                status.text = "Model gotowy. Tłumaczenie lokalne…"
                translateButton.text = "TŁUMACZĘ…"
                activeTranslator.translate(textToTranslate)
                    .addOnSuccessListener { translated ->
                        result.text = translated
                        status.text = "Gotowe • tłumaczenie wykonane na urządzeniu."
                        translateButton.isEnabled = true
                        translateButton.text = "TŁUMACZ"
                    }
                    .addOnFailureListener { error ->
                        showFailure("Nie udało się przetłumaczyć tekstu", error)
                    }
            }
            .addOnFailureListener { error ->
                showFailure("Nie można pobrać modelu. Po pobraniu model działa offline. Sprawdź Wi-Fi i usługi Google Play.", error)
            }
    }

    private fun showFailure(message: String, error: Exception) {
        status.text = message
        result.text = "Błąd: ${error.localizedMessage ?: "nieznany błąd"}"
        translateButton.isEnabled = true
        translateButton.text = "TŁUMACZ"
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun directionLabel(): String =
        "${languageName(sourceLanguage)}  ⇄  ${languageName(targetLanguage)}  •  ZMIEŃ KIERUNEK"

    private fun languageName(language: String): String = when (language) {
        TranslateLanguage.POLISH -> "POLSKI"
        TranslateLanguage.ENGLISH -> "ANGIELSKI"
        else -> language.uppercase()
    }

    override fun onDestroy() {
        translator?.close()
        translator = null
        super.onDestroy()
    }
}
