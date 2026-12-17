package io.github.joel2312code.joel

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.MediaPlayer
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
import android.speech.tts.Voice
import android.webkit.JavascriptInterface
import android.webkit.WebView
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.File
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Everything the page (assets/index.html) can ask the phone to do. It is exposed to the page as `JoelNative`.
 *
 * - request(): talks to companion.py on the PC (the same /api/state, /api/command and /api/action the phone
 *   web page uses), always adding the pairing key. Only the PC address saved when pairing is ever contacted.
 * - scan() / pair() / forget(): pairing with the QR code from JOEL's HUD (Show QR).
 * - listen(): the phone's speech recognition, so you can talk to JOEL from the phone.
 * - speak(): reads replies in JOEL's own voice, made by JOEL on the PC (/api/voice, the same British male neural
 *   voice he uses there). If the PC can't make it, the phone's built-in British male voice is used instead.
 * - rediscover(): finds JOEL again on the home network when the PC's address has changed.
 * - Away from home: JOEL tells the app his Tailscale address (a private network the user sets up on both
 *   devices). When the home address doesn't answer, the app tries that one, and keeps using whichever works.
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
    private val voiceQueue = Executors.newSingleThreadExecutor()   // replies are spoken one after another
    private val speechGeneration = AtomicInteger()                  // bumped by stopSpeaking() to drop queued replies
    @Volatile private var player: MediaPlayer? = null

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
        .put("active", activeBase())
        .put("remote", JSONArray(remotes()))
        .put("hasCode", !prefs.getString("code", "").isNullOrEmpty())
        .toString()

    /** JOEL's Tailscale addresses, sent by JOEL himself. Only real Tailscale addresses are kept. */
    @JavascriptInterface
    fun setRemote(json: String) {
        val list = try { JSONArray(json) } catch (e: Exception) { return }
        val ok = (0 until list.length()).map { list.optString(it) }.filter { isTailscale(it) }.distinct().take(4)
        if (ok != remotes()) prefs.edit().putString("remote", JSONArray(ok).toString()).apply()
    }

    private fun isTailscale(url: String): Boolean {
        val uri = Uri.parse(url)
        if (uri.scheme != "http") return false
        val host = uri.host ?: return false
        val parts = host.split('.').mapNotNull { it.toIntOrNull() }
        return (parts.size == 4 && parts[0] == 100 && parts[1] in 64..127) || host.lowercase().startsWith("fd7a:115c:a1e0:")
    }

    private fun remotes(): List<String> = try {
        val a = JSONArray(prefs.getString("remote", "[]") ?: "[]")
        (0 until a.length()).map { a.optString(it) }.filter { it.isNotEmpty() }
    } catch (e: Exception) { emptyList() }

    private fun activeBase(): String = prefs.getString("active", "").takeUnless { it.isNullOrEmpty() }
        ?: (prefs.getString("base", "") ?: "")

    /** Where to try JOEL, best first: the address that last worked, then home, then Tailscale. */
    private fun candidates(): List<String> =
        listOf(activeBase(), prefs.getString("base", "") ?: "").plus(remotes()).filter { it.isNotEmpty() }.distinct()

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
        prefs.edit().putString("base", "${uri.scheme}://$hostPart$port").putString("code", code)
            .remove("active").remove("remote").apply()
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
        if (candidates().isEmpty() || !path.startsWith("/") || (method != "GET" && method != "POST")) {
            js("window.JOEL && JOEL._done($id,0,\"\")")
            return
        }
        pool.execute {
            val readTimeout = if (path.contains("wait=")) 30000 else 8000   // JOEL holds "wait" requests open up to 20 s
            val (status, _, bytes) = send(method, path, body.toByteArray(Charsets.UTF_8), readTimeout)
            val text = if (status == 0) "" else String(bytes, Charsets.UTF_8)
            js("window.JOEL && JOEL._done($id,$status,${JSONObject.quote(text)})")
        }
    }

    /** Send to JOEL at the first address that answers (see candidates()) and remember it. Status 0 = none answered. */
    private fun send(method: String, path: String, body: ByteArray, readTimeoutMs: Int): Triple<Int, String, ByteArray> {
        val code = prefs.getString("code", "") ?: ""
        for ((i, base) in candidates().withIndex()) {
            var conn: HttpURLConnection? = null
            var connected = false
            try {
                val joiner = if (path.contains('?')) "&" else "?"
                conn = URL(base + path + joiner + "code=" + URLEncoder.encode(code, "UTF-8")).openConnection() as HttpURLConnection
                conn.connectTimeout = if (i == 0) 3000 else 2500
                conn.readTimeout = readTimeoutMs
                conn.useCaches = false
                conn.instanceFollowRedirects = false
                conn.requestMethod = method
                if (method == "POST") {
                    conn.doOutput = true
                    conn.setFixedLengthStreamingMode(body.size)
                    conn.setRequestProperty("Content-Type", "application/json")
                }
                conn.connect()
                connected = true   // from here on JOEL has (or will get) the request: never send it twice
                if (method == "POST") conn.outputStream.use { it.write(body) }
                val status = conn.responseCode
                val bytes = (if (status >= 400) conn.errorStream else conn.inputStream)?.use { it.readBytes() } ?: ByteArray(0)
                if (base != activeBase()) prefs.edit().putString("active", base).apply()
                return Triple(status, conn.contentType ?: "", bytes)
            } catch (e: IOException) {
                if (connected) return Triple(0, "", ByteArray(0))
                // not reachable this way (different Wi-Fi, Tailscale off...): try the next address
            } catch (e: Exception) {
                return Triple(0, "", ByteArray(0))
            } finally {
                conn?.disconnect()
            }
        }
        return Triple(0, "", ByteArray(0))
    }

    /** POST to JOEL on the PC; returns (status, content type, body bytes). Status 0 = no connection. */
    private fun postBytes(path: String, json: String, timeoutMs: Int) =
        send("POST", path, json.toByteArray(Charsets.UTF_8), timeoutMs)

    /** JOEL's PC moved to a new address (routers hand those out): look for it on this Wi-Fi network. First only
     *  JOEL's public icon is asked for, so the key is only sent to computers that really run JOEL. Answers with
     *  JOEL._found(id, newAddressOrEmpty). */
    @JavascriptInterface
    fun rediscover(id: Int) {
        pool.execute {
            val found = try { findJoel() } catch (e: Exception) { null }
            if (found != null) prefs.edit().putString("base", found).putString("active", found).apply()
            js("window.JOEL && JOEL._found($id,${JSONObject.quote(found ?: "")})")
        }
    }

    private fun findJoel(): String? {
        val saved = Uri.parse(prefs.getString("base", "") ?: "")
        val code = prefs.getString("code", "") ?: ""
        if (code.isEmpty() || saved.scheme != "http") return null
        val port = if (saved.port > 0) saved.port else 8765
        val mine = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            .filter { it.isUp && !it.isLoopback }
            .flatMap { it.inetAddresses.toList() }
            .firstOrNull { it is Inet4Address && it.isSiteLocalAddress } as? Inet4Address ?: return null
        val b = mine.address
        val prefix = "${b[0].toInt() and 255}.${b[1].toInt() and 255}.${b[2].toInt() and 255}."
        val self = b[3].toInt() and 255
        val scan = Executors.newFixedThreadPool(32)
        val hits = java.util.Collections.synchronizedList(mutableListOf<String>())
        for (n in 1..254) {
            if (n == self) continue
            scan.execute {
                var c: HttpURLConnection? = null
                try {
                    c = URL("http://$prefix$n:$port/icon.png").openConnection() as HttpURLConnection
                    c.connectTimeout = 600
                    c.readTimeout = 1200
                    c.instanceFollowRedirects = false
                    if (c.responseCode == 200 && (c.contentType ?: "").startsWith("image/png")) hits.add("$prefix$n")
                } catch (e: Exception) {
                } finally {
                    c?.disconnect()
                }
            }
        }
        scan.shutdown()
        scan.awaitTermination(20, TimeUnit.SECONDS)
        for (host in hits.toList()) {
            var c: HttpURLConnection? = null
            try {
                c = URL("http://$host:$port/api/state?code=" + URLEncoder.encode(code, "UTF-8")).openConnection() as HttpURLConnection
                c.connectTimeout = 2000
                c.readTimeout = 4000
                if (c.responseCode == 200) return "http://$host:$port"
            } catch (e: Exception) {
            } finally {
                c?.disconnect()
            }
        }
        return null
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

    // ------------------------------------------------------------------ JOEL's voice

    /** Read a reply aloud: in JOEL's own voice from the PC, or the phone's British male voice if that fails. */
    @JavascriptInterface
    fun speak(text: String) {
        if (text.isBlank()) return
        val generation = speechGeneration.get()
        voiceQueue.execute {
            if (generation != speechGeneration.get()) return@execute
            js("window.JOEL && JOEL._speaking(true)")
            val (status, type, audio) = postBytes("/api/voice", JSONObject().put("text", text).toString(), 30000)
            if (generation != speechGeneration.get()) return@execute
            val played = status == 200 && type.startsWith("audio/") && audio.isNotEmpty() && playMp3(audio, generation)
            if (!played && generation == speechGeneration.get()) speakOnPhone(text)
            else if (voiceQueueIsIdle(generation)) js("window.JOEL && JOEL._speaking(false)")
        }
    }

    private fun voiceQueueIsIdle(generation: Int) = generation == speechGeneration.get()

    /** Play MP3 bytes and wait until they finish (or stopSpeaking). Returns false if they couldn't be played. */
    private fun playMp3(audio: ByteArray, generation: Int): Boolean {
        val file = File(activity.cacheDir, "joel-voice.mp3")
        return try {
            file.writeBytes(audio)
            val done = CountDownLatch(1)
            val ok = booleanArrayOf(true)
            main.post {
                try {
                    val p = MediaPlayer()
                    p.setAudioAttributes(AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    p.setDataSource(file.path)
                    p.setOnCompletionListener { it.release(); if (player === it) player = null; done.countDown() }
                    p.setOnErrorListener { mp, _, _ -> ok[0] = false; mp.release(); if (player === mp) player = null; done.countDown(); true }
                    p.prepare()
                    player = p
                    p.start()
                } catch (e: Exception) {
                    ok[0] = false
                    done.countDown()
                }
            }
            while (!done.await(200, TimeUnit.MILLISECONDS)) {
                if (generation != speechGeneration.get()) return true   // stopped: don't fall back
            }
            ok[0]
        } catch (e: Exception) {
            false
        }
    }

    /** Fallback: the phone's own text-to-speech, set to a British male voice where the phone has one. */
    private fun speakOnPhone(text: String) = main.post {
        val t = tts
        when {
            t == null -> {
                pendingSpeech = text
                tts = TextToSpeech(activity) { status ->
                    ttsReady = status == TextToSpeech.SUCCESS
                    if (ttsReady) {
                        tts?.let { chooseBritishMaleVoice(it) }
                        tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                            override fun onStart(id: String?) = js("window.JOEL && JOEL._speaking(true)")
                            override fun onDone(id: String?) { if (tts?.isSpeaking != true) js("window.JOEL && JOEL._speaking(false)") }
                            @Deprecated("Required by older Android versions")
                            override fun onError(id: String?) = js("window.JOEL && JOEL._speaking(false)")
                        })
                        pendingSpeech?.let { say(it) }
                    } else {
                        js("window.JOEL && JOEL._speaking(false)")
                    }
                    pendingSpeech = null
                }
            }
            ttsReady -> say(text)
            else -> pendingSpeech = text
        }
    }

    private fun chooseBritishMaleVoice(t: TextToSpeech) {
        val british = try { t.voices } catch (e: Exception) { null }.orEmpty()
            .filter { it.locale.language == "en" && it.locale.country == "GB" }
        // Google's British male voices; other engines often put "male" in the name.
        val known = listOf("-x-rjs-", "-x-gbd-", "-x-gbb-")
        fun prefer(list: List<Voice>) = list.sortedBy { if (it.isNetworkConnectionRequired) 1 else 0 }
        val pick = known.firstNotNullOfOrNull { id -> prefer(british.filter { it.name.contains(id) }).firstOrNull() }
            ?: prefer(british.filter { it.name.lowercase().let { n -> "male" in n && "female" !in n } }).firstOrNull()
        if (pick != null) t.voice = pick else t.language = Locale.UK
        t.setPitch(if (pick != null) 0.95f else 0.85f)   // a little deeper when we couldn't find a male voice
    }

    private fun say(text: String) {
        if (text.isBlank()) return
        tts?.speak(text.take(TextToSpeech.getMaxSpeechInputLength() - 1), TextToSpeech.QUEUE_ADD, null, "joel${utterance++}")
    }

    @JavascriptInterface
    fun stopSpeaking() = main.post {
        speechGeneration.incrementAndGet()
        player?.let { try { it.stop() } catch (e: Exception) {}; it.release() }
        player = null
        tts?.stop()
        js("window.JOEL && JOEL._speaking(false)")
    }

    // ------------------------------------------------------------------ cleanup

    fun onPause() {
        recognizer?.cancel()
        stopSpeaking()
    }

    fun shutdown() {
        recognizer?.destroy()
        recognizer = null
        tts?.shutdown()
        tts = null
        player?.release()
        player = null
        pool.shutdownNow()
        voiceQueue.shutdownNow()
    }
}
