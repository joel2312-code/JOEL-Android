package io.github.joel2312code.joel

import android.Manifest
import android.app.AlarmManager
import android.content.ActivityNotFoundException
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.provider.CalendarContract
import android.provider.Settings
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.view.View
import android.view.WindowInsetsController
import android.webkit.JavascriptInterface
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URL
import java.security.KeyStore
import java.util.concurrent.Executors
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlin.math.roundToInt

/**
 * What JOEL needs to work on the phone without a PC (assets/brain.js decides when to use it):
 *
 * - AI keys: encrypted with a key that never leaves the phone's Android Keystore. The page can save or remove one and
 *   see which companies have one, but can't read one back.
 * - ai(): asks the AI. The address comes from the list here, so a key is only ever sent to the company it belongs to.
 * - web(): the few public, key-free sites JOEL reads (weather, Wikipedia, news headlines).
 * - busy(), tell(): keeps working when you leave the app, and a notification when the answer is there (Answers.kt).
 * - setAlarms(): reminders and timers that ring when the app is closed (Alarms.kt).
 * - open(): other apps, the map, the dialler, a message... It only ever opens them: the person taps call or send.
 * - calendar(), torch(), volume(), quiet(), bars(): the phone itself.
 */
open class PhoneTools(private val activity: MainActivity, private val js: (String) -> Unit) {
    companion object {
        const val CALENDAR_REQUEST = 8
        const val NOTIFY_REQUEST = 9
        private const val VAULT = "joel-ai-keys"
        private val AI = mapOf(
            "groq" to "https://api.groq.com/openai/v1", "openai" to "https://api.openai.com/v1",
            "anthropic" to "https://api.anthropic.com/v1", "openrouter" to "https://openrouter.ai/api/v1",
            "gemini" to "https://generativelanguage.googleapis.com/v1beta/openai", "mistral" to "https://api.mistral.ai/v1",
            "deepseek" to "https://api.deepseek.com/v1", "xai" to "https://api.x.ai/v1",
            "together" to "https://api.together.xyz/v1", "cerebras" to "https://api.cerebras.ai/v1",
            "nvidia" to "https://integrate.api.nvidia.com/v1", "moonshot" to "https://api.moonshot.ai/v1",
            "zai" to "https://api.z.ai/api/paas/v4", "qwen" to "https://dashscope-intl.aliyuncs.com/compatible-mode/v1",
            "minimax" to "https://api.minimax.io/v1", "cohere" to "https://api.cohere.ai/compatibility/v1",
            "fireworks" to "https://api.fireworks.ai/inference/v1", "deepinfra" to "https://api.deepinfra.com/v1/openai",
            "sambanova" to "https://api.sambanova.ai/v1", "huggingface" to "https://router.huggingface.co/v1"
        )
        private val READABLE = setOf("api.open-meteo.com", "geocoding-api.open-meteo.com", "en.wikipedia.org", "feeds.bbci.co.uk")

        /** A computer on the home network, written as numbers so nothing is looked up. */
        fun isHomeAddress(host: String): Boolean {
            if (!Regex("""\d{1,3}(\.\d{1,3}){3}""").matches(host)) return false
            return try { InetAddress.getByName(host).isSiteLocalAddress } catch (e: Exception) { false }
        }
    }

    private val saved = activity.getSharedPreferences("ai", Context.MODE_PRIVATE)
    private val jobs = Executors.newFixedThreadPool(3)

    private fun answer(id: Int, status: Int, text: String) = js("window.JOEL && JOEL._done($id,$status,${JSONObject.quote(text)})")

    fun closeTools() { jobs.shutdownNow() }

    // ------------------------------------------------------------------ AI keys

    private fun vaultKey(): SecretKey {
        val vault = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (vault.getKey(VAULT, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(VAULT, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }

    private fun readKey(who: String): String? = try {
        saved.getString("key.$who", null)?.let {
            val all = Base64.decode(it, Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, vaultKey(), GCMParameterSpec(128, all, 0, 12))
            String(cipher.doFinal(all, 12, all.size - 12), Charsets.UTF_8)
        }
    } catch (e: Exception) {
        null    // the phone's vault was reset: the key has to be added again
    }

    /** Which companies have a key, as a JSON list. Never the keys themselves. */
    @JavascriptInterface
    fun keys(): String = JSONArray(saved.all.keys.filter { it.startsWith("key.") }.map { it.removePrefix("key.") }.sorted()).toString()

    /** Returns "" when the key was saved, otherwise what's wrong with it. */
    @JavascriptInterface
    fun setKey(who: String, key: String): String {
        val clean = key.trim()
        if (who != "custom" && who !in AI) return "I don't know that AI."
        if (who == "custom" && saved.getString("customBase", null) == null) return "Add the server's address first."
        if (clean.isEmpty() && who != "custom") return "Paste the key first."
        if (clean.length > 4096 || clean.any { it.code < 33 || it.code > 126 }) return "That doesn't look like a key. Copy it again, without spaces."
        return try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, vaultKey())
            val hidden = cipher.iv + cipher.doFinal(clean.toByteArray(Charsets.UTF_8))
            saved.edit().putString("key.$who", Base64.encodeToString(hidden, Base64.NO_WRAP)).apply()
            ""
        } catch (e: Exception) {
            "This phone couldn't store the key safely, so I didn't keep it."
        }
    }

    @JavascriptInterface
    fun removeKey(who: String) = saved.edit().remove("key.$who").apply()

    @JavascriptInterface
    fun customBase(): String = saved.getString("customBase", "") ?: ""

    /** Your own OpenAI-style server: over HTTPS, or a computer on your home network. A new address drops the old key. */
    @JavascriptInterface
    fun setCustom(address: String): String {
        val clean = address.trim().trimEnd('/')
        val uri = Uri.parse(clean)
        val host = uri.host.orEmpty()
        val fine = host.isNotEmpty() && uri.userInfo == null && uri.query == null && uri.fragment == null &&
            (uri.scheme == "https" || uri.scheme == "http" && isHomeAddress(host))
        if (!fine) return "Use an https:// address, or http:// with the number of a computer on your Wi-Fi."
        if (clean != customBase()) saved.edit().putString("customBase", clean).remove("key.custom").apply()
        return ""
    }

    /** kind "chat" sends body (JSON) to the AI, "models" asks what it offers. Answers with JOEL._done(id, status, text). */
    @JavascriptInterface
    fun ai(id: Int, who: String, kind: String, body: String) {
        val base = if (who == "custom") customBase().ifEmpty { null } else AI[who]
        val key = readKey(who)
        if (base == null || key == null || kind != "chat" && kind != "models") { answer(id, 401, ""); return }
        val claude = who == "anthropic"
        val headers = when {
            claude -> mapOf("x-api-key" to key, "anthropic-version" to "2023-06-01")
            key.isEmpty() -> emptyMap()
            else -> mapOf("Authorization" to "Bearer $key")
        }
        jobs.execute {
            val (status, text) = fetch(base + if (kind == "models") "/models" else if (claude) "/messages" else "/chat/completions",
                if (kind == "chat") body else null, headers, if (kind == "chat") 90000 else 15000)
            answer(id, status, text)
        }
    }

    @JavascriptInterface
    fun web(id: Int, address: String) {
        val uri = Uri.parse(address)
        if (uri.scheme != "https" || uri.host !in READABLE || uri.userInfo != null || uri.port != -1) { answer(id, 0, ""); return }
        jobs.execute { val (status, text) = fetch(address, null, emptyMap(), 10000); answer(id, status, text) }
    }

    private fun fetch(address: String, body: String?, headers: Map<String, String>, wait: Int): Pair<Int, String> {
        var link: HttpURLConnection? = null
        return try {
            link = URL(address).openConnection() as HttpURLConnection
            link.connectTimeout = 10000
            link.readTimeout = wait
            link.useCaches = false
            link.instanceFollowRedirects = false      // a redirect could carry the key somewhere else
            link.setRequestProperty("User-Agent", "JOEL-Android")
            for ((name, value) in headers) link.setRequestProperty(name, value)
            if (body != null) {
                val bytes = body.toByteArray(Charsets.UTF_8)
                link.requestMethod = "POST"
                link.doOutput = true
                link.setFixedLengthStreamingMode(bytes.size)
                link.setRequestProperty("Content-Type", "application/json")
                link.outputStream.use { it.write(bytes) }
            }
            val status = link.responseCode
            val stream = if (status >= 400) link.errorStream else link.inputStream
            status to (stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: "")
        } catch (e: Exception) {
            0 to e.javaClass.simpleName
        } finally {
            link?.disconnect()
        }
    }

    // ------------------------------------------------------------------ reminders and timers

    @JavascriptInterface
    fun setAlarms(list: String) {
        Alarms.replace(activity, list)
        Widgets.background { Widgets.showAll(activity) }
    }

    /** He's working on something that should go on when the app is left. */
    @JavascriptInterface
    fun busy(on: Boolean) = Answers.working(activity, on)

    @JavascriptInterface
    fun tell(title: String, text: String) = Answers.show(activity, title, text)

    /** "" when reminders can ring, "notify" when notifications are off, "exact" when Android may ring them late. */
    @JavascriptInterface
    fun alarmTrouble(): String {
        val alarms = activity.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        return when {
            !Alarms.canNotify(activity) -> "notify"
            Build.VERSION.SDK_INT >= 31 && !alarms.canScheduleExactAlarms() -> "exact"
            else -> ""
        }
    }

    @JavascriptInterface
    fun fixAlarms() {
        val own = Uri.parse("package:" + activity.packageName)
        when (alarmTrouble()) {
            "notify" -> if (Build.VERSION.SDK_INT >= 33 && (activity.shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS) || !saved.getBoolean("askedNotify", false))) {
                saved.edit().putBoolean("askedNotify", true).apply()
                activity.runOnUiThread { activity.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), NOTIFY_REQUEST) }
            } else start(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName))
            "exact" -> if (Build.VERSION.SDK_INT >= 31) start(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, own))
        }
    }

    // ------------------------------------------------------------------ the phone's calendar

    private var calendarAsk: Triple<Int, Long, Long>? = null

    /** Events between two times (ms, as text). Answers with JOEL._done; 403 when reading the calendar isn't allowed. */
    @JavascriptInterface
    fun calendar(id: Int, from: String, to: String, ask: Boolean) {
        val start = from.toLongOrNull() ?: 0
        val end = to.toLongOrNull() ?: 0
        if (activity.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED) {
            jobs.execute { readCalendar(id, start, end) }
        } else if (ask) {
            calendarAsk?.let { answer(it.first, 403, "") }
            calendarAsk = Triple(id, start, end)
            activity.runOnUiThread { activity.requestPermissions(arrayOf(Manifest.permission.READ_CALENDAR), CALENDAR_REQUEST) }
        } else answer(id, 403, "")
    }

    fun onPermission(request: Int, granted: Boolean) {
        if (request == NOTIFY_REQUEST) js("window.JOEL && JOEL._allowed && JOEL._allowed()")
        if (request != CALENDAR_REQUEST) return
        val (id, from, to) = calendarAsk ?: return
        calendarAsk = null
        if (granted) jobs.execute { readCalendar(id, from, to) } else answer(id, 403, "")
    }

    private fun readCalendar(id: Int, from: Long, to: Long) {
        val out = JSONArray()
        try {
            val where = CalendarContract.Instances.CONTENT_URI.buildUpon().also { ContentUris.appendId(it, from); ContentUris.appendId(it, to) }.build()
            activity.contentResolver.query(where, arrayOf(CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN, CalendarContract.Instances.END,
                CalendarContract.Instances.ALL_DAY, CalendarContract.Instances.EVENT_LOCATION, CalendarContract.Instances.EVENT_ID),
                CalendarContract.Instances.VISIBLE + "=1", null, CalendarContract.Instances.BEGIN + " ASC")?.use { row ->
                while (row.moveToNext() && out.length() < 300) {
                    val allDay = row.getInt(3) == 1
                    // all-day events are stored as midnight in Greenwich: move them to midnight here
                    fun local(t: Long) = if (allDay) t - java.util.TimeZone.getDefault().getOffset(t) else t
                    out.put(JSONObject().put("title", row.getString(0).orEmpty().ifBlank { "Event" }).put("start", local(row.getLong(1)))
                        .put("end", local(row.getLong(2))).put("allDay", allDay).put("where", row.getString(4).orEmpty()).put("id", row.getLong(5).toString()))
                }
            }
            answer(id, 200, out.toString())
        } catch (e: Exception) {
            answer(id, 500, "")
        }
    }

    // ------------------------------------------------------------------ other apps

    private fun start(intent: Intent): String = try {
        activity.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); ""
    } catch (e: ActivityNotFoundException) {
        "There's no app for that on this phone."
    } catch (e: Exception) {
        "The phone didn't let me open that."
    }

    /** Opens something and returns "", or what went wrong. Nothing is sent, called or saved from here. */
    @JavascriptInterface
    fun open(what: String, details: String): String {
        val about = try { JSONObject(details) } catch (e: Exception) { JSONObject() }
        fun said(name: String) = about.optString(name).trim().take(2000)
        fun link(address: String) = Intent(Intent.ACTION_VIEW, Uri.parse(address))
        return when (what) {
            "app" -> openApp(said("name"))
            "link" -> if (Uri.parse(said("url")).scheme == "https") start(link(said("url"))) else "That isn't a safe link."
            "search" -> start(link("https://www.google.com/search?q=" + Uri.encode(said("query"))))
            "play" -> start(link((if (said("where") == "spotify") "https://open.spotify.com/search/" else "https://www.youtube.com/results?search_query=") + Uri.encode(said("what"))))
            "map" -> start(link("https://www.google.com/maps/dir/?api=1&destination=" + Uri.encode(said("place"))))
            "call" -> start(Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", said("number").filter { it.isDigit() || it == '+' }, null)))
            "text" -> start(Intent(Intent.ACTION_SENDTO, Uri.fromParts("smsto", said("number").filter { it.isDigit() || it == '+' }, null)).putExtra("sms_body", said("text")))
            "email" -> start(Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:")).putExtra(Intent.EXTRA_EMAIL, arrayOf(said("to")))
                .putExtra(Intent.EXTRA_SUBJECT, said("subject")).putExtra(Intent.EXTRA_TEXT, said("text")))
            "share" -> start(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, about.optString("text")), null))
            "event" -> start(Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI).putExtra(CalendarContract.Events.TITLE, said("title"))
                .putExtra(CalendarContract.Events.EVENT_LOCATION, said("where")).putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, about.optLong("start"))
                .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, about.optLong("end")))
            "seeEvent" -> start(Intent(Intent.ACTION_VIEW, ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, about.optLong("id"))))
            else -> "I can't open that."
        }
    }

    private fun openApp(name: String): String {
        val wanted = name.lowercase()
        if (wanted.isEmpty()) return "Which app?"
        val packages = activity.packageManager
        val apps = packages.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it.loadLabel(packages).toString().lowercase() to it.activityInfo }
        fun squash(text: String) = text.filter { it.isLetterOrDigit() }
        val hit = apps.firstOrNull { it.first == wanted } ?: apps.firstOrNull { squash(it.first) == squash(wanted) }
            ?: apps.filter { it.first.startsWith(wanted) || it.first.split(' ').contains(wanted) }.minByOrNull { it.first.length }
            ?: return "There's no app called $name on this phone."
        return start(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setClassName(hit.second.packageName, hit.second.name)
            .addFlags(Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED))
    }

    // ------------------------------------------------------------------ the phone itself

    @JavascriptInterface
    fun torch(on: Boolean): String = try {
        val cameras = activity.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val light = cameras.cameraIdList.firstOrNull { cameras.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
        if (light == null) "This phone has no torch." else { cameras.setTorchMode(light, on); "" }
    } catch (e: Exception) {
        "The torch is busy. Is the camera open?"
    }

    @JavascriptInterface
    fun volume(percent: Int) {
        val audio = activity.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val most = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        try { audio.setStreamVolume(AudioManager.STREAM_MUSIC, (most * percent.coerceIn(0, 100) / 100f).roundToInt(), AudioManager.FLAG_SHOW_UI) } catch (e: SecurityException) { }
    }

    /** Do Not Disturb while focusing. False when it isn't allowed yet. */
    @JavascriptInterface
    fun quiet(on: Boolean): Boolean = Widgets.setQuiet(activity, on)

    @JavascriptInterface
    fun allowQuiet() { start(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)) }

    /** The look chosen in the app: clock and battery in dark or light letters, and the widgets in the same colours. */
    @Suppress("DEPRECATION")
    @JavascriptInterface
    fun bars(day: Boolean, background: String, accent: String) {
        Widgets.store(activity).edit().putString("accent", accent).apply()
        Widgets.background { Widgets.showAll(activity) }
        activity.runOnUiThread {
            try { activity.window.decorView.setBackgroundColor(Color.parseColor(background)) } catch (e: IllegalArgumentException) { }
            if (Build.VERSION.SDK_INT >= 30) {
                val both = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                activity.window.insetsController?.setSystemBarsAppearance(if (day) both else 0, both)
            } else {
                val both = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
                val view = activity.window.decorView
                view.systemUiVisibility = if (day) view.systemUiVisibility or both else view.systemUiVisibility and both.inv()
            }
        }
    }

    /** The galaxy as the app draws it now (a PNG, base64), for the widgets. */
    @JavascriptInterface
    fun widgetPicture(png: String) {
        if (png.length > 1_500_000) return
        jobs.execute {
            try { Widgets.keepPicture(activity, Base64.decode(png, Base64.DEFAULT)) } catch (e: IllegalArgumentException) { }
        }
    }

    /** The city and unit from the app's settings, for the weather on the widgets. */
    @JavascriptInterface
    fun place(city: String, unit: String) = Widgets.setPlace(activity, city.trim(), unit)
}
