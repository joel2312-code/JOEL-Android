package io.github.joel2312code.joel

import android.Manifest
import android.app.AlertDialog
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
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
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
 * - openLink(): pairing when the QR code was scanned with the phone's own camera (a joel:// link).
 * - listen(): the phone's speech recognition, so you can talk to JOEL from the phone.
 * - speak(): reads replies in JOEL's own voice, made by JOEL on the PC (/api/voice, the same British male neural
 *   voice he uses there). If the PC can't make it, the phone's built-in British male voice is used instead.
 * - rediscover(): finds JOEL again on the home network when the PC's address has changed.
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
    private var pageReady = false              // both only touched on the main thread
    private var pendingPage: String? = null    // where a widget wants to go, if the page hasn't loaded yet
    private var pendingLink: String? = null    // a joel:// link that arrived before the page had loaded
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
    fun ready() {
        activity.requestInsets()
        main.post {
            pageReady = true
            pendingLink?.let { pendingLink = null; openLink(it) }
            pendingPage?.let { pendingPage = null; goTo(it) }
        }
    }

    /** "_talk" or "_neural": opened from a widget. */
    fun goTo(page: String) {
        if (pageReady) call(page) else pendingPage = page
    }

    // ------------------------------------------------------------------ shared with the widgets

    @JavascriptInterface
    fun getNeural(): String = Widgets.store(activity).getString("neural", "{}") ?: "{}"

    /** The graph's look was changed here: keep it, and remember that the PC hasn't got it yet. */
    @JavascriptInterface
    fun saveNeural(look: String) = Widgets.keepNeural(activity, look, pending = true)

    @JavascriptInterface
    fun keepNeural(look: String) = Widgets.keepNeural(activity, look, pending = false)

    @JavascriptInterface
    fun neuralPending(): Boolean = Widgets.store(activity).getBoolean("neuralPending", false)

    @JavascriptInterface
    fun neuralSent() = Widgets.store(activity).edit().putBoolean("neuralPending", false).apply()

    /** What the phone knows without the PC: the weather, the last reminders and its own battery. */
    @JavascriptInterface
    fun phoneInfo(): String = Widgets.phoneInfo(activity)

    @JavascriptInterface
    fun media(what: String) { if (what == "next" || what == "play") Widgets.phoneMedia(activity, what) }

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
        // the QR code says joel:// (so the camera opens this app, not a browser); the address itself is plain HTTP
        val scheme = if (uri.scheme == "joel") "http" else uri.scheme
        if (scheme != "http" && scheme != "https") return "That isn't JOEL's link. Use the QR code or address from JOEL's HUD (Show QR)."
        val host = uri.host
        if (host.isNullOrEmpty()) return "That link has no address in it."
        val code = uri.getQueryParameter("code")
        if (code.isNullOrEmpty()) return "That link has no key in it. Use the QR code from JOEL's HUD (Show QR)."
        val port = if (uri.port > 0) ":${uri.port}" else ""
        val hostPart = if (host.contains(':')) "[$host]" else host   // IPv6
        prefs.edit().putString("base", "$scheme://$hostPart$port").putString("code", code).apply()
        return ""
    }

    /** A joel:// link opened from outside the app. Any web page can open one too, so it may only point at a computer
     *  on the home network, and switching to a different computer needs a tap first. */
    fun openLink(link: String) {
        if (!pageReady) { pendingLink = link; return }
        val uri = Uri.parse(link)
        val host = uri.host ?: ""
        if (!isHomeAddress(host)) {
            call("_linked", "That link doesn't point to a computer on your home network, so I ignored it.")
            return
        }
        val saved = Uri.parse(prefs.getString("base", "") ?: "")
        if (saved.host == host && saved.port == uri.port) {   // same computer, new key
            call("_linked", pair(link))
            return
        }
        AlertDialog.Builder(activity)
            .setTitle("Connect to JOEL?")
            .setMessage("Connect this phone to the computer at $host? Only continue if you just scanned the QR code on your own PC.")
            .setPositiveButton("Connect") { _, _ -> call("_linked", pair(link)) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun isHomeAddress(host: String): Boolean {
        if (!Regex("""\d{1,3}(\.\d{1,3}){3}""").matches(host)) return false   // numbers only, so nothing is looked up
        return try { InetAddress.getByName(host).isSiteLocalAddress } catch (e: Exception) { false }
    }

    @JavascriptInterface
    fun forget() {
        prefs.edit().clear().apply()
        Widgets.forget(activity)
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
                val joiner = if (path.contains('?')) "&" else "?"
                conn = URL(base + path + joiner + "code=" + URLEncoder.encode(code, "UTF-8")).openConnection() as HttpURLConnection
                conn.connectTimeout = 3000
                conn.readTimeout = if (path.contains("wait=")) 30000 else 8000   // JOEL holds "wait" requests open up to 20 s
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
            if (status == 200 && path.startsWith("/api/state")) Widgets.fromApp(activity, text)
            js("window.JOEL && JOEL._done($id,$status,${JSONObject.quote(text)})")
        }
    }

    /** POST to JOEL on the PC; returns (status, content type, body bytes). Status 0 = no connection. */
    private fun postBytes(path: String, json: String, timeoutMs: Int): Triple<Int, String, ByteArray> {
        val base = prefs.getString("base", "") ?: ""
        val code = prefs.getString("code", "") ?: ""
        if (base.isEmpty()) return Triple(0, "", ByteArray(0))
        var conn: HttpURLConnection? = null
        return try {
            conn = URL(base + path + "?code=" + URLEncoder.encode(code, "UTF-8")).openConnection() as HttpURLConnection
            conn.connectTimeout = 3000
            conn.readTimeout = timeoutMs
            conn.useCaches = false
            conn.instanceFollowRedirects = false
            conn.requestMethod = "POST"
            val bytes = json.toByteArray(Charsets.UTF_8)
            conn.doOutput = true
            conn.setFixedLengthStreamingMode(bytes.size)
            conn.setRequestProperty("Content-Type", "application/json")
            conn.outputStream.use { it.write(bytes) }
            val status = conn.responseCode
            val body = (if (status >= 400) conn.errorStream else conn.inputStream)?.use { it.readBytes() } ?: ByteArray(0)
            Triple(status, conn.contentType ?: "", body)
        } catch (e: Exception) {
            Triple(0, "", ByteArray(0))
        } finally {
            conn?.disconnect()
        }
    }

    /** JOEL's PC moved to a new address (routers hand those out): look for it on this Wi-Fi network. First only
     *  JOEL's public icon is asked for, so the key is only sent to computers that really run JOEL. Answers with
     *  JOEL._found(id, newAddressOrEmpty). */
    @JavascriptInterface
    fun rediscover(id: Int) {
        pool.execute {
            val found = try { findJoel() } catch (e: Exception) { null }
            if (found != null) prefs.edit().putString("base", found).apply()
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

    private var retriedListen = false   // one quiet retry when the phone's speech service drops out

    @JavascriptInterface
    fun listen() = main.post { retriedListen = false; startListening() }

    /** Let go of the phone's speech service once we're done, so the next TALK starts clean. */
    private fun releaseRecognizer() {
        recognizer?.let { try { it.destroy() } catch (e: Exception) {} }
        recognizer = null
    }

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
        // JOEL must not talk over the microphone: stop his voice first
        speechGeneration.incrementAndGet()
        player?.let { try { it.stop() } catch (e: Exception) {}; it.release() }
        player = null
        tts?.stop()
        js("window.JOEL && JOEL._speaking(false)")
        releaseRecognizer()
        val r = try { SpeechRecognizer.createSpeechRecognizer(activity) } catch (e: Exception) {
            call("_listen", "error", "The phone's speech recognition couldn't start. Try again in a moment.")
            return
        }
        recognizer = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = call("_listen", "ready", "")
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(rmsdB: Float) = call("_listen", "level", rmsdB.toString())
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onPartialResults(partial: Bundle?) =
                call("_listen", "partial", partial?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull() ?: "")
            override fun onResults(results: Bundle?) {
                call("_listen", "final", results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull() ?: "")
                main.post { if (recognizer === r) releaseRecognizer() }
            }
            override fun onEvent(eventType: Int, params: Bundle?) {}
            override fun onError(error: Int) {
                if (recognizer !== r) return   // an old session ending after a new one started
                // 11 = the speech service disconnected (it restarted or crashed), 4 = server error, 8 = busy:
                // these usually clear at once, so start a fresh session and try once more without bothering you.
                if (error in listOf(11, SpeechRecognizer.ERROR_SERVER, SpeechRecognizer.ERROR_RECOGNIZER_BUSY) && !retriedListen) {
                    retriedListen = true
                    releaseRecognizer()
                    main.postDelayed({ startListening() }, 450)
                    return
                }
                releaseRecognizer()
                call("_listen", "error", when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "Didn't catch that. Tap and try again."
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "JOEL needs microphone permission to hear you."
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Speech recognition needs the internet."
                    SpeechRecognizer.ERROR_AUDIO -> "The microphone isn't available. Is another app using it?"
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY, 11, SpeechRecognizer.ERROR_SERVER ->
                        "The phone's speech service is restarting. Tap TALK again in a second."
                    10 -> "Too many tries in a row. Wait a few seconds, then tap TALK."
                    12, 13 -> "Your phone's voice typing doesn't have this language ready. Check Settings › Google › voice typing languages."
                    SpeechRecognizer.ERROR_CLIENT -> ""   // we stopped it ourselves
                    else -> "Speech recognition stopped (code $error). Tap TALK to try again."
                })
            }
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
        releaseRecognizer()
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
