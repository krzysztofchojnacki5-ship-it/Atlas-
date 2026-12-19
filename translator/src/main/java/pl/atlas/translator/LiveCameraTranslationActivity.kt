package pl.atlas.translator

import android.Manifest
import androidx.activity.ComponentActivity
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.os.SystemClock
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ExperimentalGetImage
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.core.content.ContextCompat
import com.google.mlkit.common.model.DownloadConditions
import com.google.mlkit.nl.translate.TranslateLanguage
import com.google.mlkit.nl.translate.Translation
import com.google.mlkit.nl.translate.Translator
import com.google.mlkit.nl.translate.TranslatorOptions
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

class LiveCameraTranslationActivity : ComponentActivity() {
    companion object {
        const val EXTRA_SOURCE = "atlas.camera.source"
        const val EXTRA_TARGET = "atlas.camera.target"
        private const val CAMERA_PERMISSION_REQUEST = 4111
    }

    private lateinit var previewView: PreviewView
    private lateinit var statusView: TextView
    private lateinit var detectedView: TextView
    private lateinit var translatedView: TextView
    private lateinit var cameraExecutor: ExecutorService
    private lateinit var recognizer: TextRecognizer
    private var translator: Translator? = null
    private var cameraProvider: ProcessCameraProvider? = null
    private var activeCamera: Camera? = null
    private lateinit var torchButton: Button
    private lateinit var scanButton: Button
    @Volatile private var scanningEnabled = true
    private var torchEnabled = false
    private val analyzing = AtomicBoolean(false)
    private val translating = AtomicBoolean(false)
    @Volatile private var lastSubmittedText = ""
    @Volatile private var lastSubmissionAt = 0L
    private var sourceLanguage = TranslateLanguage.POLISH
    private var targetLanguage = TranslateLanguage.ENGLISH

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        sourceLanguage = intent.getStringExtra(EXTRA_SOURCE) ?: TranslateLanguage.POLISH
        targetLanguage = intent.getStringExtra(EXTRA_TARGET) ?: TranslateLanguage.ENGLISH
        cameraExecutor = Executors.newSingleThreadExecutor()
        recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        buildScreen()
        translator = Translation.getClient(
            TranslatorOptions.Builder().setSourceLanguage(sourceLanguage).setTargetLanguage(targetLanguage).build()
        )
        statusView.text = "Przygotowuję model tłumaczenia…"
        translator?.downloadModelIfNeeded(DownloadConditions.Builder().build())
            ?.addOnSuccessListener {
                statusView.text = "Model gotowy. Skieruj kamerę na napis."
                checkCameraPermissionAndStart()
            }
            ?.addOnFailureListener { error ->
                statusView.text = "Brak modelu lub internetu. Pobierz pakiet językowy i spróbuj ponownie. " + (error.localizedMessage ?: "")
            }
    }

    private fun buildScreen() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16, 16, 16, 16)
            setBackgroundColor(Color.rgb(7, 17, 31))
        }
        root.addView(TextView(this).apply {
            text = "TŁUMACZENIE NA ŻYWO"
            textSize = 23f
            setTextColor(Color.rgb(22, 207, 255))
            setPadding(0, 0, 0, 10)
        })
        statusView = TextView(this).apply {
            textSize = 14f
            setTextColor(Color.rgb(22, 207, 255))
            setPadding(0, 4, 0, 10)
            text = "Uruchamianie…"
        }
        root.addView(statusView)
        previewView = PreviewView(this).apply {
            scaleType = PreviewView.ScaleType.FILL_CENTER
            setBackgroundColor(Color.BLACK)
        }
        root.addView(previewView, LinearLayout.LayoutParams(-1, dp(250)))
        val cameraControls = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        torchButton = Button(this).apply {
            text = "LATARKA"
            isEnabled = false
            setOnClickListener { toggleTorch() }
        }
        scanButton = Button(this).apply {
            text = "WSTRZYMAJ ODCZYT"
            setOnClickListener { toggleScanning() }
        }
        cameraControls.addView(torchButton, LinearLayout.LayoutParams(0, dp(52), 1f))
        cameraControls.addView(scanButton, LinearLayout.LayoutParams(0, dp(52), 1f))
        root.addView(cameraControls)
        root.addView(TextView(this).apply {
            text = "ROZPOZNANY TEKST"
            setTextColor(Color.rgb(22, 207, 255))
            setPadding(0, 10, 0, 4)
        })
        detectedView = makePanel("Skieruj kamerę na tekst…")
        root.addView(detectedView, LinearLayout.LayoutParams(-1, dp(85)))
        root.addView(TextView(this).apply {
            text = "TŁUMACZENIE"
            setTextColor(Color.rgb(22, 207, 255))
            setPadding(0, 10, 0, 4)
        })
        translatedView = makePanel("Tutaj pojawi się tłumaczenie.")
        root.addView(translatedView, LinearLayout.LayoutParams(-1, dp(95)))
        root.addView(Button(this).apply {
            text = "ZAMKNIJ KAMERĘ"
            setOnClickListener { finish() }
        })
        setContentView(root)
    }

    private fun makePanel(initial: String) = TextView(this).apply {
        text = initial
        textSize = 17f
        setTextColor(Color.rgb(235, 245, 255))
        setBackgroundColor(Color.rgb(15, 35, 58))
        setPadding(12, 12, 12, 12)
        gravity = Gravity.CENTER_VERTICAL
    }

    private fun checkCameraPermissionAndStart() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), CAMERA_PERMISSION_REQUEST)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == CAMERA_PERMISSION_REQUEST) {
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) startCamera()
            else {
                Toast.makeText(this, "Zezwól na dostęp do kamery, aby używać tłumaczenia na żywo.", Toast.LENGTH_LONG).show()
                finish()
            }
        }
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                val provider = future.get()
                cameraProvider = provider
                val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                analysis.setAnalyzer(cameraExecutor) { proxy -> analyzeFrame(proxy) }
                provider.unbindAll()
                activeCamera = provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                torchButton.isEnabled = activeCamera?.cameraInfo?.hasFlashUnit() == true
                torchButton.text = if (torchButton.isEnabled) "WŁĄCZ LATARKĘ" else "BRAK LATARKI"
                statusView.text = "Kamera aktywna • tłumaczenie lokalne"
            } catch (error: Exception) {
                statusView.text = "Nie można uruchomić kamery: " + (error.localizedMessage ?: "błąd")
            }
        }, ContextCompat.getMainExecutor(this))
    }

    @OptIn(ExperimentalGetImage::class)
    private fun analyzeFrame(proxy: androidx.camera.core.ImageProxy) {
        if (!scanningEnabled) {
            proxy.close()
            return
        }
        if (!analyzing.compareAndSet(false, true)) {
            proxy.close()
            return
        }
        val mediaImage = proxy.image
        if (mediaImage == null) {
            proxy.close()
            analyzing.set(false)
            return
        }
        val image = InputImage.fromMediaImage(mediaImage, proxy.imageInfo.rotationDegrees)
        recognizer.process(image)
            .addOnSuccessListener { visionText ->
                val detected = visionText.text.replace(Regex("\\s+"), " ").trim()
                if (detected.isNotBlank()) {
                    runOnUiThread { if (!isFinishing && !isDestroyed) detectedView.text = detected }
                    val now = SystemClock.elapsedRealtime()
                    if (detected.length >= 2 && detected != lastSubmittedText &&
                        now - lastSubmissionAt >= 900L && translating.compareAndSet(false, true)) {
                        lastSubmittedText = detected
                        lastSubmissionAt = now
                        translateDetectedText(detected)
                    }
                }
            }
            .addOnFailureListener { error ->
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) statusView.text = "Błąd OCR: " + (error.localizedMessage ?: "odczyt obrazu")
                }
            }
            .addOnCompleteListener {
                proxy.close()
                analyzing.set(false)
            }
    }

    private fun toggleTorch() {
        val camera = activeCamera ?: return
        if (!camera.cameraInfo.hasFlashUnit()) {
            statusView.text = "To urządzenie nie ma lampy błyskowej."
            return
        }
        torchEnabled = !torchEnabled
        val torchFuture = camera.cameraControl.enableTorch(torchEnabled)
        torchFuture.addListener({
            try {
                torchFuture.get()
                torchButton.text = if (torchEnabled) "WYŁĄCZ LATARKĘ" else "WŁĄCZ LATARKĘ"
            } catch (_: Exception) {
                torchEnabled = !torchEnabled
                statusView.text = "Nie udało się zmienić stanu latarki."
            }
        }, ContextCompat.getMainExecutor(this))
    }

    private fun toggleScanning() {
        scanningEnabled = !scanningEnabled
        scanButton.text = if (scanningEnabled) "WSTRZYMAJ ODCZYT" else "WZNÓW ODCZYT"
        statusView.text = if (scanningEnabled) {
            "Odczyt tekstu wznowiony."
        } else {
            "Odczyt wstrzymany. Podgląd kamery pozostaje aktywny."
        }
    }

    private fun translateDetectedText(text: String) {
        val activeTranslator = translator
        if (activeTranslator == null) {
            translating.set(false)
            return
        }
        activeTranslator.translate(text)
            .addOnSuccessListener { translated ->
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        translatedView.text = translated
                        statusView.text = "Tłumaczenie na żywo: " + languageName(sourceLanguage) + " → " + languageName(targetLanguage)
                    }
                }
            }
            .addOnFailureListener { error ->
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) statusView.text = "Błąd tłumaczenia: " + (error.localizedMessage ?: "spróbuj ponownie")
                }
            }
            .addOnCompleteListener { translating.set(false) }
    }

    private fun languageName(language: String) = when (language) {
        TranslateLanguage.POLISH -> "polski"
        TranslateLanguage.ENGLISH -> "angielski"
        TranslateLanguage.GERMAN -> "niemiecki"
        else -> language
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    override fun onDestroy() {
        cameraProvider?.unbindAll()
        activeCamera = null
        cameraExecutor.shutdown()
        recognizer.close()
        translator?.close()
        translator = null
        super.onDestroy()
    }
}
