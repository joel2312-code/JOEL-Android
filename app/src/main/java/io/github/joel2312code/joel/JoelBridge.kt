package io.github.joel2312code.joel

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.webkit.JavascriptInterface
import android.webkit.WebView
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors

/**
 * Everything the page (assets/index.html) can ask the phone to do. It is exposed to the page as `JoelNative`.
 *
 * - request(): talks to companion.py on the PC (the same /api/state, /api/command and /api/action the phone
 *   web page uses), always adding the pairing key. Only the PC address saved when pairing is ever contacted.
 * - scan() / pair() / forget(): pairing with the QR code from JOEL's HUD (Show QR).
 * - listen() / speak(): the phone's own speech recognition and voice, so you can talk to JOEL from the phone.
 *
 * Results go back to the page by calling functions on `window.JOEL`.
 */
class JoelBridge(private val activity: MainActivity, private val web: WebView) {
    companion object {
        const val MIC_REQUEST = 7
    }

    private val prefs = activity.getSharedPreferences("joel", Context.MODE_PRIVATE)
    private val main = Handler(Looper.getMainLooper())
    private val pool = Executors.newFixedThreadPool(4)
    private var recognizer: SpeechRecognizer? = null
    private var waitingForMic = false
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var pendingSpeech: String? = null
    private var utterance = 0

    /** Run JavaScript in the page (from any thread). */
    fun js(code: String) {
        main.post { web.evaluateJavascript(code, null) }
    }

    private fun call(fn: String, vararg args: String) =
        js("window.JOEL && JOEL.$fn(" + args.joinToString(",") { JSONObject.quote(it) } + ")")

    // ------------------------------------------------------------------ page lifecycle

    @JavascriptInterface
    fun ready() = activity.requestInsets()

    @JavascriptInterface
    fun version(): String = try {
        activity.packageManager.getPackageInfo(activity.packageName, 0).versionName ?: ""
    } catch (e: PackageManager.NameNotFoundException) {
        ""
    }

    @JavascriptInterface
    fun vibrate(ms: Int) {
        @Suppress("DEPRECATION")
        val v = activity.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator ?: return
        if (v.hasVibrator()) v.vibrate(VibrationEffect.createOneShot(ms.coerceIn(1, 200).toLong(), VibrationEffect.DEFAULT_AMPLITUDE))
    }

    // ------------------------------------------------------------------ pairing

    @JavascriptInterface
    fun getPairing(): String = JSONObject()
        .put("base", prefs.getString("base", "") ?: "")
        .put("hasCode", !prefs.getString("code", "").isNullOrEmpty())
        .toString()

    /** Save the link from JOEL's QR code. Returns "" when it worked, otherwise what's wrong with it. */
    @JavascriptInterface
    fun pair(link: String): String {
        val uri = try { Uri.parse(link.trim()) } catch (e: Exception) { null }
            ?: return "That isn't a link."
        if (uri.scheme != "http" && uri.scheme != "https") return "That isn't JOEL's link. It starts with http://"
        val host = uri.host
        if (host.isNullOrEmpty()) return "That link has no address in it."
        val code = uri.getQueryParameter("code")
        if (code.isNullOrEmpty()) return "That link has no key in it. Use the QR code from JOEL's HUD (Show QR)."
        val port = if (uri.port > 0) ":${uri.port}" else ""
        val hostPart = if (host.contains(':')) "[$host]" else host   // IPv6
        prefs.edit().putString("base", "${uri.scheme}://$hostPart$port").putString("code", code).apply()
        return ""
    }

    @JavascriptInterface
    fun forget() {
        prefs.edit().clear().apply()
    }

    @JavascriptInterface
    fun scan() = main.post {
        val options = GmsBarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
            .build()
        try {
            GmsBarcodeScanning.getClient(activity, options).startScan()
                .addOnSuccessListener { code -> call("_scanned", pair(code.rawValue ?: "")) }
                .addOnCanceledListener { call("_scanned", "cancelled") }
                .addOnFailureListener { e ->
                    call("_scanned", "The QR scanner isn't available on this phone (${e.message ?: "no Google Play services"}). Paste the link instead.")
                }
        } catch (e: Exception) {
            call("_scanned", "The QR scanner isn't available on this phone. Paste the link instead.")
        }
    }

    // ------------------------------------------------------------------ talking to JOEL on the PC

    /** method "GET" or "POST", path like "/api/state". Answers with JOEL._done(id, status, text); status 0 = no connection. */
    @JavascriptInterface
    fun request(id: Int, method: String, path: String, body: String) {
        val base = prefs.getString("base", "") ?: ""
        val code = prefs.getString("code", "") ?: ""
        if (base.isEmpty() || !path.startsWith("/") || (method != "GET" && method != "POST")) {
            js("window.JOEL && JOEL._done($id,0,\"\")")
            return
        }
        pool.execute {
            var status = 0
            var text = ""
            var conn: HttpURLConnection? = null
            try {
                conn = URL(base + path + "?code=" + URLEncoder.encode(code, "UTF-8")).openConnection() as HttpURLConnection
                conn.connectTimeout = 3000
                conn.readTimeout = 8000
                conn.useCaches = false
                conn.instanceFollowRedirects = false
                conn.requestMethod = method
                if (method == "POST") {
                    val bytes = body.toByteArray(Charsets.UTF_8)
                    conn.doOutput = true
                    conn.setFixedLengthStreamingMode(bytes.size)
                    conn.setRequestProperty("Content-Type", "application/json")
                    conn.outputStream.use { it.write(bytes) }
                }
                status = conn.responseCode
                val stream = if (status >= 400) conn.errorStream else conn.inputStream
                text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            } catch (e: Exception) {
                status = 0
                text = e.javaClass.simpleName
            } finally {
                conn?.disconnect()
            }
            js("window.JOEL && JOEL._done($id,$status,${JSONObject.quote(text)})")
        }
    }

    // ------------------------------------------------------------------ the phone's microphone

    @JavascriptInterface
    fun listen() = main.post { startListening() }

    @JavascriptInterface
    fun stopListening() = main.post { recognizer?.stopListening() }

    private fun startListening() {
        if (activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            waitingForMic = true
            activity.requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), MIC_REQUEST)
            return
        }
        if (!SpeechRecognizer.isRecognitionAvailable(activity)) {
            call("_listen", "error", "This phone has no speech recognition. Install or enable Google's voice typing.")
            return
        }
        tts?.stop()
        recognizer?.destroy()
        val r = SpeechRecognizer.createSpeechRecognizer(activity)
        recognizer = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = call("_listen", "ready", "")
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) = call("_listen", "level", rmsdB.toString())
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(partial: Bundle?) =
                call("_listen", "partial", partial?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull() ?: "")
            override fun onResults(results: Bundle?) =
                call("_listen", "final", results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull() ?: "")
            override fun onEvent(eventType: Int, params: Bundle?) {}
            override fun onError(error: Int) = call("_listen", "error", when (error) {
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Didn't catch that. Tap and try again."
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "JOEL needs microphone permission to hear you."
                SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Speech recognition needs the internet."
                SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "The microphone is busy. Try again in a moment."
                SpeechRecognizer.ERROR_CLIENT -> ""   // we stopped it ourselves
                else -> "Speech recognition failed (error $error)."
            })
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, activity.packageName)
        r.startListening(intent)
    }

    fun onMicPermission(granted: Boolean) {
        if (!waitingForMic) return
        waitingForMic = false
        if (granted) startListening()
        else call("_listen", "error", "JOEL needs microphone permission to hear you. You can allow it in the phone's Settings › Apps › JOEL.")
    }

    // ------------------------------------------------------------------ the phone's voice

    @JavascriptInterface
    fun speak(text: String) = main.post {
        val t = tts
        when {
            t == null -> {
                pendingSpeech = text
                tts = TextToSpeech(activity) { status ->
                    ttsReady = status == TextToSpeech.SUCCESS
                    if (ttsReady) {
                        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                            override fun onStart(id: String?) = js("window.JOEL && JOEL._speaking(true)")
                            override fun onDone(id: String?) { if (tts?.isSpeaking != true) js("window.JOEL && JOEL._speaking(false)") }
                            @Deprecated("Required by older Android versions")
                            override fun onError(id: String?) = js("window.JOEL && JOEL._speaking(false)")
                        })
                        pendingSpeech?.let { say(it) }
                    }
                    pendingSpeech = null
                }
            }
            ttsReady -> say(text)
            else -> pendingSpeech = text
        }
    }

    private fun say(text: String) {
        if (text.isBlank()) return
        tts?.speak(text.take(TextToSpeech.getMaxSpeechInputLength() - 1), TextToSpeech.QUEUE_ADD, null, "joel${utterance++}")
    }

    @JavascriptInterface
    fun stopSpeaking() = main.post {
        tts?.stop()
        js("window.JOEL && JOEL._speaking(false)")
    }

    // ------------------------------------------------------------------ cleanup

    fun onPause() {
        recognizer?.cancel()
        tts?.stop()
    }

    fun shutdown() {
        recognizer?.destroy()
        recognizer = null
        tts?.shutdown()
        tts = null
        pool.shutdownNow()
    }
}
