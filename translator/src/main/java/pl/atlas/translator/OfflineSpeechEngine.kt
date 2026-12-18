package pl.atlas.translator

import android.content.Context
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.SpeechService
import org.vosk.android.RecognitionListener
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipInputStream

/**
 * Fully local speech-to-text engine. Models are downloaded once and kept in app-private storage.
 * No audio is sent to a remote service.
 */
internal class OfflineSpeechEngine(
    context: Context,
    private val onStatus: (String) -> Unit,
    private val onText: (String) -> Unit,
    private val onPartialText: (String) -> Unit,
    private val onFinalText: (String) -> Unit
) {
    private val appContext = context.applicationContext
    private val executor = Executors.newSingleThreadExecutor()
    private val downloading = AtomicBoolean(false)
    private val listening = AtomicBoolean(false)
    private val sessionGeneration = AtomicInteger(0)
    private val serviceLock = Any()
    private val installLock = Any()
    private val maxModelArchiveBytes = 1_000_000_000L
    private val finalResultLock = Any()
    private var lastDeliveredFinalText = ""
    private var model: Model? = null
    private var modelLanguage: String? = null
    private var service: SpeechService? = null

    private fun key(language: String) = when (language) {
        "pl" -> "pl"
        "en" -> "en"
        "de" -> "de"
        else -> "pl"
    }

    private fun modelUrl(language: String) = when (key(language)) {
        "pl" -> "https://alphacephei.com/vosk/models/vosk-model-small-pl-0.22.zip"
        "en" -> "https://alphacephei.com/vosk/models/vosk-model-small-en-us-0.15.zip"
        else -> "https://alphacephei.com/vosk/models/vosk-model-small-de-0.15.zip"
    }

    private fun directory(language: String) =
        File(appContext.filesDir, "speech-models/${key(language)}")

    private fun hasValidModel(root: File): Boolean =
        File(root, "am/final.mdl").isFile && File(root, "conf").isDirectory

    fun isInstalled(language: String): Boolean = synchronized(installLock) {
        val root = directory(language)
        val backup = File(root.parentFile, "${root.name}.previous")
        if (hasValidModel(root)) {
            // A crash after activation but before backup cleanup leaves a stale backup.
            if (backup.exists()) backup.deleteRecursively()
            true
        } else if (hasValidModel(backup)) {
            // Recover the last known-good model if the process died mid-swap.
            root.deleteRecursively()
            backup.renameTo(root) && hasValidModel(root)
        } else {
            false
        }
    }

    private fun partialArchive(language: String): File =
        File(appContext.filesDir, "speech-model-downloads/vosk-${key(language)}.zip.part")

    fun partialDownloadBytes(language: String): Long {
        val partial = partialArchive(language)
        return if (partial.isFile) partial.length() else 0L
    }

    fun download(language: String, onReady: (() -> Unit)? = null) {
        if (isInstalled(language)) {
            // A completed installation makes any leftover partial archive obsolete.
            partialArchive(language).delete()
            onStatus("Pakiet rozpoznawania mowy jest już zainstalowany.")
            onReady?.invoke()
            return
        }
        if (!downloading.compareAndSet(false, true)) {
            onStatus("Trwa już pobieranie pakietu mowy.")
            return
        }
        onStatus("Pobieram model mowy. To jednorazowe pobranie wymaga internetu.")
        executor.execute {
            var connection: HttpURLConnection? = null
            var responseCode = -1
            val archive = partialArchive(language)
            val staging = File(appContext.filesDir, "speech-models/${key(language)}-staging")
            var extractionStarted = false
            try {
                archive.parentFile?.mkdirs()
                staging.deleteRecursively()
                val existingBytes = if (archive.isFile) archive.length() else 0L
                check(existingBytes <= maxModelArchiveBytes) {
                    archive.delete()
                    "Częściowy plik modelu przekracza dozwolony rozmiar i został usunięty"
                }
                connection = (URL(modelUrl(language)).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 20000
                    readTimeout = 90000
                    instanceFollowRedirects = true
                    if (existingBytes > 0L) setRequestProperty("Range", "bytes=${existingBytes}-")
                    connect()
                }
                responseCode = connection.responseCode
                check(responseCode == HttpURLConnection.HTTP_OK ||
                    responseCode == HttpURLConnection.HTTP_PARTIAL) { "HTTP $responseCode" }

                // Append only after a valid 206 response. Some mirrors ignore Range
                // and return 200; in that case restart cleanly instead of corrupting ZIP.
                check(existingBytes == 0L || responseCode != HttpURLConnection.HTTP_PARTIAL ||
                    connection.getHeaderField("Content-Range") != null) {
                    "Serwer nie podał zakresu wznawiania pobierania"
                }
                check(existingBytes > 0L || responseCode == HttpURLConnection.HTTP_OK) {
                    "Serwer zwrócił nieoczekiwany częściowy plik"
                }
                val append = existingBytes > 0L && responseCode == HttpURLConnection.HTTP_PARTIAL
                var rangeTotal = -1L
                if (append) {
                    val contentRange = connection.getHeaderField("Content-Range").orEmpty()
                    val match = Regex("^bytes (\\d+)-(\\d+)/(\\d+|\\*)$").matchEntire(contentRange)
                        ?: error("Serwer zwrócił nieprawidłowy zakres pobierania")
                    val rangeStart = match.groupValues[1].toLong()
                    val rangeEnd = match.groupValues[2].toLong()
                    rangeTotal = match.groupValues[3].toLongOrNull() ?: -1L
                    check(rangeStart == existingBytes && rangeEnd >= rangeStart) {
                        "Serwer zwrócił niezgodny zakres pobierania"
                    }
                    if (rangeTotal > 0L) check(rangeEnd < rangeTotal) {
                        "Nieprawidłowa całkowita długość pliku modelu"
                    }
                    val declaredRangeLength = rangeEnd - rangeStart + 1L
                    if (connection.contentLengthLong > 0L) check(connection.contentLengthLong == declaredRangeLength) {
                        "Długość odpowiedzi nie zgadza się z zakresem pobierania"
                    }
                }
                val offset = if (append) existingBytes else 0L
                val responseLength = connection.contentLengthLong
                val expectedBytes = when {
                    append && rangeTotal > 0L -> rangeTotal
                    responseLength > 0L -> offset + responseLength
                    else -> -1L
                }
                var downloadedBytes = offset
                var lastProgressBucket = -1
                var lastUnknownLengthReport = downloadedBytes
                onStatus(if (append) {
                    "Wznawiam pobieranie modelu Vosk od ${offset / (1024L * 1024L)} MB…"
                } else {
                    if (existingBytes > 0L) "Serwer nie obsługuje wznawiania. Pobieram model od początku…"
                    else "Połączono. Pobieram model Vosk…"
                })
                connection.inputStream.use { input ->
                    FileOutputStream(archive, append).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                            downloadedBytes += count
                            if (downloadedBytes > maxModelArchiveBytes) {
                                archive.delete()
                                error("Archiwum modelu przekracza limit 1 GB")
                            }
                            if (expectedBytes > 0L) {
                                val percent = ((downloadedBytes * 100L) / expectedBytes).toInt().coerceIn(0, 100)
                                val bucket = percent / 5
                                if (bucket > lastProgressBucket) {
                                    lastProgressBucket = bucket
                                    onStatus("Pobieranie modelu Vosk: $percent%")
                                }
                            } else if (downloadedBytes - lastUnknownLengthReport >= 5L * 1024L * 1024L) {
                                lastUnknownLengthReport = downloadedBytes
                                onStatus("Pobrano ${downloadedBytes / (1024L * 1024L)} MB modelu Vosk…")
                            }
                        }
                    }
                }
                check(archive.isFile && archive.length() > 0L) { "Serwer zwrócił pusty plik modelu" }
                if (expectedBytes > 0L) check(archive.length() == expectedBytes) {
                    "Pobieranie niekompletne: ${archive.length()} z $expectedBytes bajtów"
                }
                onStatus("Pobieranie zakończone. Rozpakowuję model Vosk…")
                extractionStarted = true
                staging.mkdirs()
                ZipInputStream(BufferedInputStream(archive.inputStream())).use { zip ->
                    var entry = zip.nextEntry
                    var entryCount = 0
                    var expandedBytes = 0L
                    val buffer = ByteArray(64 * 1024)
                    while (entry != null) {
                        entryCount++
                        check(entryCount <= 100_000) { "Archiwum zawiera zbyt wiele elementów" }
                        val relative = entry.name.trimStart('/')
                        if (relative.isNotBlank()) {
                            val output = File(staging, relative)
                            check(output.canonicalPath.startsWith(staging.canonicalPath + File.separator)) {
                                "Nieprawidłowa ścieżka w archiwum"
                            }
                            if (entry.isDirectory) {
                                output.mkdirs()
                            } else {
                                output.parentFile?.mkdirs()
                                FileOutputStream(output).use { stream ->
                                    while (true) {
                                        val count = zip.read(buffer)
                                        if (count < 0) break
                                        expandedBytes += count
                                        check(expandedBytes <= 1_500_000_000L) {
                                            "Rozpakowany model przekracza dozwolony rozmiar"
                                        }
                                        stream.write(buffer, 0, count)
                                    }
                                }
                            }
                        }
                        zip.closeEntry()
                        entry = zip.nextEntry
                    }
                }
                val root = if (File(staging, "am/final.mdl").isFile) staging
                    else staging.listFiles()?.firstOrNull { File(it, "am/final.mdl").isFile }
                        ?: error("Archiwum nie zawiera kompletnego modelu")
                check(File(root, "conf").isDirectory) { "Model nie zawiera konfiguracji" }
                synchronized(installLock) {
                    val destination = directory(language)
                    val parent = destination.parentFile ?: error("Brak katalogu docelowego modelu")
                    parent.mkdirs()
                    val candidate = File(parent, "${destination.name}.installing")
                    val backup = File(parent, "${destination.name}.previous")
                    candidate.deleteRecursively()
                    backup.deleteRecursively()

                    // Prepare and validate the replacement before touching the active model.
                    root.copyRecursively(candidate, overwrite = true)
                    check(hasValidModel(candidate)) { "Przygotowany model jest niekompletny" }
                    val hadPreviousModel = destination.exists()
                    if (hadPreviousModel) check(destination.renameTo(backup)) {
                        "Nie można zabezpieczyć poprzedniego modelu"
                    }
                    if (!candidate.renameTo(destination)) {
                        if (hadPreviousModel) backup.renameTo(destination)
                        error("Nie można aktywować pobranego modelu")
                    }
                    if (!hasValidModel(destination)) {
                        destination.deleteRecursively()
                        if (hadPreviousModel) backup.renameTo(destination)
                        error("Weryfikacja zainstalowanego modelu nie powiodła się")
                    }
                    backup.deleteRecursively()
                }
                staging.deleteRecursively()
                archive.delete()
                onStatus("Model mowy zainstalowany. Dyktowanie działa teraz bez internetu.")
                onReady?.invoke()
            } catch (error: Exception) {
                staging.deleteRecursively()
                synchronized(installLock) {
                    val destination = directory(language)
                    val candidate = File(destination.parentFile, "${destination.name}.installing")
                    val backup = File(destination.parentFile, "${destination.name}.previous")
                    candidate.deleteRecursively()
                    if (hasValidModel(destination)) {
                        backup.deleteRecursively()
                    } else if (hasValidModel(backup)) {
                        destination.deleteRecursively()
                        backup.renameTo(destination)
                    }
                }
                val failure = error.localizedMessage ?: "błąd"
                // A server can reject a Range request when the saved partial file
                // is already complete or its representation changed (HTTP 416).
                // Keeping that file would make every subsequent retry fail at the
                // same offset, so discard it and let the next attempt start cleanly.
                val rejectedResume = responseCode == HttpURLConnection.HTTP_REQUESTED_RANGE_NOT_SATISFIABLE
                if (extractionStarted || rejectedResume) archive.delete()
                val recoveryHint = when {
                    rejectedResume -> "Nieaktualny fragment usunięto. Wybierz model ponownie, aby pobrać go od początku."
                    !extractionStarted && archive.length() > 0L -> "Możesz wznowić pobieranie."
                    else -> ""
                }
                onStatus("Pobieranie modelu mowy nie powiodło się: $failure. $recoveryHint")
            } finally {
                connection?.disconnect()
                downloading.set(false)
            }
        }
    }

    fun start(language: String) {
        if (!isInstalled(language)) {
            onStatus("Brak lokalnego modelu mowy. Pobierz pakiet dla wybranego języka.")
            return
        }

        // Invalidate any queued startup before creating a new session. This
        // prevents a fast START-STOP-START sequence from opening two microphones.
        stop()
        val session = sessionGeneration.incrementAndGet()
        synchronized(finalResultLock) { lastDeliveredFinalText = "" }
        listening.set(true)
        onStatus("Uruchamiam lokalne rozpoznawanie mowy…")
        executor.execute {
            try {
                if (!isCurrentSession(session)) return@execute
                val modelKey = key(language)
                val loaded = if (model != null && modelLanguage == modelKey) {
                    model!!
                } else {
                    try { model?.close() } catch (_: Exception) { }
                    Model(directory(language).absolutePath).also {
                        model = it
                        modelLanguage = modelKey
                    }
                }
                if (!isCurrentSession(session)) return@execute

                val recognizer = Recognizer(loaded, 16000.0f)
                val speech = SpeechService(recognizer, 16000.0f)
                synchronized(serviceLock) {
                    if (!isCurrentSession(session)) {
                        try { speech.stop() } catch (_: Exception) { }
                        try { speech.shutdown() } catch (_: Exception) { }
                        return@synchronized
                    }
                    service = speech
                    speech.startListening(object : RecognitionListener {
                        override fun onPartialResult(hypothesis: String?) {
                            if (!isCurrentSession(session)) return
                            val text = parse(hypothesis)
                            if (text.isNotBlank()) {
                                synchronized(finalResultLock) { lastDeliveredFinalText = "" }
                                onPartialText(text)
                                onStatus("Słucham… rozpoznano: $text")
                            }
                        }
                        // Vosk emits onResult when an utterance endpoint is detected.
                        // Use that silence boundary for hands-free turn handoff.
                        override fun onResult(hypothesis: String?) {
                            if (isCurrentSession(session)) deliver(hypothesis, final = true)
                        }
                        override fun onFinalResult(hypothesis: String?) {
                            if (isCurrentSession(session)) deliver(hypothesis)
                        }
                        override fun onError(exception: Exception?) {
                            if (isCurrentSession(session)) {
                                onStatus("Błąd rozpoznawania mowy: ${exception?.localizedMessage ?: "nieznany błąd"}")
                                stop()
                            }
                        }
                        override fun onTimeout() {
                            if (isCurrentSession(session)) {
                                onStatus("Nasłuchiwanie zakończone.")
                                stop()
                            }
                        }
                    })
                }
                if (isCurrentSession(session)) {
                    onStatus("DYKTOWANIE OFFLINE AKTYWNE. Mów teraz. Naciśnij STOP po zakończeniu.")
                }
            } catch (error: Exception) {
                if (sessionGeneration.get() == session) {
                    listening.set(false)
                    synchronized(serviceLock) {
                        val failedService = service
                        service = null
                        try { failedService?.stop() } catch (_: Exception) { }
                        try { failedService?.shutdown() } catch (_: Exception) { }
                    }
                    onStatus("Nie można uruchomić modelu mowy: ${error.localizedMessage ?: "błąd"}")
                }
            }
        }
    }

    private fun isCurrentSession(session: Int): Boolean =
        listening.get() && sessionGeneration.get() == session

    private fun parse(json: String?): String = try {
        val payload = JSONObject(json ?: "{}")
        // Vosk partial hypotheses use the "partial" key; completed
        // utterances use "text". Reading only "text" made live dictation
        // appear completely silent while the user was speaking.
        payload.optString("text").ifBlank { payload.optString("partial") }
    } catch (_: Exception) { "" }

    private fun deliver(json: String?, final: Boolean = false) {
        val text = parse(json)
        if (text.isBlank()) return
        // Vosk may report the same completed utterance through onResult and
        // onFinalResult. Commit it once; a new partial hypothesis opens the
        // next utterance and clears this guard.
        val isNewResult = synchronized(finalResultLock) {
            if (text == lastDeliveredFinalText) false
            else {
                lastDeliveredFinalText = text
                true
            }
        }
        if (!isNewResult) return
        onText(text)
        if (final) onFinalText(text)
    }

    fun stop() {
        // Invalidate queued or in-flight starts before releasing the service.
        sessionGeneration.incrementAndGet()
        listening.set(false)
        synchronized(serviceLock) {
            val activeService = service
            service = null
            try { activeService?.stop() } catch (_: Exception) { }
            try { activeService?.shutdown() } catch (_: Exception) { }
        }
    }

    fun close() {
        stop()
        try { model?.close() } catch (_: Exception) { }
        model = null
        modelLanguage = null
        executor.shutdownNow()
    }
}
