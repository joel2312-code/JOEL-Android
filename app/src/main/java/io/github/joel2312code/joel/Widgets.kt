package io.github.joel2312code.joel

import android.app.NotificationManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.format.DateFormat
import android.view.KeyEvent
import android.view.View
import android.widget.RemoteViews
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Date
import java.util.TimeZone
import java.util.concurrent.Executors
import kotlin.math.min
import kotlin.math.roundToInt

/*
 * JOEL's home screen widgets: Galaxy, Today, Controls, PC status and Panel. Each one can have its own look (dark,
 * see-through or light) and its own reactor tap, chosen in WidgetConfigActivity.
 *
 * They don't need a PC: the weather comes straight from Open-Meteo, reminders are the ones set in the app, the battery
 * is the phone's, play/next control the phone's own music and focus switches the phone's Do Not Disturb. With JOEL on a
 * PC connected, his reminders join in, and the same buttons work there. Only locking the PC needs the PC.
 *
 * The galaxy is a picture of the one in the app, sent over when its look changes (keepPicture).
 */
class ReactorWidget : JoelWidget()
class TodayWidget : JoelWidget()
class ControlsWidget : JoelWidget()
class PcWidget : JoelWidget()
class PanelWidget : JoelWidget()

abstract class JoelWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        ids.forEach { Widgets.show(context, manager, it) }        // what we know, straight away
        val done = goAsync()
        Widgets.background { try { Widgets.refresh(context) } finally { done.finish() } }
    }

    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) =
        Widgets.show(context, manager, id)                        // resized

    override fun onDeleted(context: Context, ids: IntArray) {
        val edit = Widgets.store(context).edit()
        ids.forEach { edit.remove("look$it").remove("tap$it") }
        edit.apply()
    }
}

/** A tap on a widget button. */
class WidgetTap : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val what = intent.action ?: return
        val done = goAsync()
        Widgets.background { try { Widgets.press(context, what) } finally { done.finish() } }
    }
}

object Widgets {
    const val TALK = "io.github.joel2312code.joel.TALK"
    val KINDS = mapOf(
        "reactor" to ReactorWidget::class.java, "today" to TodayWidget::class.java, "controls" to ControlsWidget::class.java,
        "pc" to PcWidget::class.java, "panel" to PanelWidget::class.java
    )
    private val pool = Executors.newSingleThreadExecutor()
    private const val FRESH = 40 * 60 * 1000L                    // after this long without news, the PC counts as off

    fun background(job: () -> Unit) = pool.execute(job)
    fun store(context: Context): SharedPreferences = context.getSharedPreferences("widgets", Context.MODE_PRIVATE)

    // ------------------------------------------------------------------ news

    /** The app just heard from JOEL: use it for the widgets too (at most once every half minute). */
    fun fromApp(context: Context, state: String) {
        if (System.currentTimeMillis() - store(context).getLong("seen", 0) < 30_000 && store(context).getBoolean("online", false)) return
        if (save(context, state)) showAll(context)
    }

    fun forget(context: Context) {
        store(context).edit().remove("state").remove("seen").remove("online").apply()
        showAll(context)
    }

    private fun save(context: Context, text: String): Boolean {
        val state = try { JSONObject(text) } catch (e: Exception) { return false }
        // the widgets only need these; the conversation stays out of storage
        val keep = JSONObject()
        for (name in listOf("state", "reminders", "stats", "focus")) state.opt(name)?.let { keep.put(name, it) }
        val edit = store(context).edit().putString("state", keep.toString()).putBoolean("online", true)
            .putLong("seen", System.currentTimeMillis())
        val info = state.optJSONObject("info")
        val weather = info?.optString("weather").orEmpty()
        if (weather.any { it.isDigit() }) edit.putString("weather", weather).putLong("weatherAt", System.currentTimeMillis())
        val city = info?.optString("city").orEmpty()
        if (city.isNotBlank() && city != "null" && !store(context).getBoolean("ownCity", false)) edit.putString("city", city)
        edit.apply()
        return true
    }

    fun phoneInfo(context: Context): String {
        val battery = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        return JSONObject().put("weather", store(context).getString("weather", "").orEmpty().lowercase().replace("°c", "°C").replace("°f", "°F"))
            .put("city", city(context)).put("battery", battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY))
            .put("charging", battery.isCharging).toString()
    }

    /** Your city: from the widget's settings or JOEL on the PC, otherwise the one in the phone's time zone. */
    fun city(context: Context): String = store(context).getString("city", "").orEmpty().ifBlank {
        val zone = TimeZone.getDefault().id
        if (zone.contains('/') && !zone.startsWith("Etc")) zone.substringAfterLast('/').replace('_', ' ') else ""
    }

    /** Ask the PC; if it doesn't answer, get the weather ourselves. Takes a few seconds, so never on the main thread. */
    fun refresh(context: Context) {
        val answer = pc(context, "GET", "/api/state", null)
        if (answer == null || !save(context, answer)) store(context).edit().putBoolean("online", false).apply()
        if (System.currentTimeMillis() - store(context).getLong("weatherAt", 0) > 25 * 60 * 1000L) weather(context)
        showAll(context)
    }

    private fun http(address: String, method: String = "GET", body: String? = null): String? {
        var link: HttpURLConnection? = null
        return try {
            link = URL(address).openConnection() as HttpURLConnection
            link.connectTimeout = 2500
            link.readTimeout = 4000
            link.instanceFollowRedirects = false
            link.requestMethod = method
            if (body != null) {
                link.doOutput = true
                link.setRequestProperty("Content-Type", "application/json")
                link.outputStream.use { it.write(body.toByteArray()) }
            }
            if (link.responseCode == 200) link.inputStream.bufferedReader().use { it.readText() } else null
        } catch (e: Exception) {
            null
        } finally {
            link?.disconnect()
        }
    }

    private fun pc(context: Context, method: String, path: String, body: String?): String? {
        val pairing = context.getSharedPreferences("joel", Context.MODE_PRIVATE)
        val base = pairing.getString("base", "").orEmpty()
        if (base.isEmpty()) return null
        return http(base + path + "?code=" + URLEncoder.encode(pairing.getString("code", "").orEmpty(), "UTF-8"), method, body)
    }

    private fun weather(context: Context) {
        val saved = store(context)
        val city = city(context)
        if (city.isBlank()) return
        try {
            if (saved.getString("placeOf", "") != city) {
                val found = http("https://geocoding-api.open-meteo.com/v1/search?count=1&name=" + URLEncoder.encode(city, "UTF-8")) ?: return
                val place = JSONObject(found).getJSONArray("results").getJSONObject(0)
                saved.edit().putString("placeOf", city)
                    .putString("place", "latitude=${place.getDouble("latitude")}&longitude=${place.getDouble("longitude")}").apply()
            }
            val fahrenheit = (saved.getString("unit", null) ?: if (saved.getString("weather", "").orEmpty().contains("°F")) "F" else "C") == "F"
            val answer = http("https://api.open-meteo.com/v1/forecast?${saved.getString("place", "")}&current=temperature_2m,weather_code" +
                if (fahrenheit) "&temperature_unit=fahrenheit" else "") ?: return
            val now = JSONObject(answer).getJSONObject("current")
            val text = "${now.getDouble("temperature_2m").roundToInt()}°${if (fahrenheit) "F" else "C"} ${sky(now.getInt("weather_code"))}"
            saved.edit().putString("weather", text).putLong("weatherAt", System.currentTimeMillis()).apply()
        } catch (e: Exception) {
            // no such city, or an odd answer: keep the last weather
        }
    }

    private fun sky(code: Int) = when (code) {
        0 -> "clear skies"; 1 -> "mostly clear"; 2 -> "partly cloudy"; 3 -> "overcast"; 45, 48 -> "fog"
        in 51..57 -> "drizzle"; 61, 80 -> "light rain"; 63, 66, 81 -> "rain"; 65, 67, 82 -> "heavy rain"
        in 71..77, 85, 86 -> "snow"; in 95..99 -> "thunderstorm"; else -> ""
    }

    // ------------------------------------------------------------------ buttons

    fun press(context: Context, what: String) {
        val online = online(context)
        fun action(name: String, value: Any) =
            pc(context, "POST", "/api/action", JSONObject().put("name", name).put("value", value).toString()) != null
        fun command(text: String) = pc(context, "POST", "/api/command", JSONObject().put("text", text).toString()) != null
        if (what == "focus" && !online && phoneFocusAllowed(context)) { phoneFocus(context); return }
        val worked = when (what) {
            "refresh" -> { note(context, "Updating"); refresh(context); note(context, ""); return }
            "play" -> command("pause") || phoneMedia(context, "play")
            "next" -> command("next song") || phoneMedia(context, "next")
            "lock" -> command("lock my laptop")
            "focus" -> action("focus", !(state(context).optJSONObject("focus")?.optBoolean("on") ?: false))
            "listen" -> action("talk", true)
            else -> return
        }
        if (!worked) {
            store(context).edit().putBoolean("online", false).apply()
            note(context, "PC is off")
        } else {
            note(context, when (what) { "lock" -> "PC locked"; "listen" -> "PC is listening"; "focus" -> "Focus changed"; else -> "Done" })
            if (what == "focus" || !online) { Thread.sleep(400); pc(context, "GET", "/api/state", null)?.let { save(context, it) } }
        }
        Thread.sleep(1800)
        note(context, "")
    }

    /** With the PC off, play and next are for whatever is playing on the phone. */
    fun phoneMedia(context: Context, what: String): Boolean {
        val key = if (what == "next") KeyEvent.KEYCODE_MEDIA_NEXT else KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
        val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key))
        return true
    }

    private fun quiet(context: Context) = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private fun phoneFocusAllowed(context: Context) = quiet(context).isNotificationPolicyAccessGranted
    private fun phoneFocusOn(context: Context) = quiet(context).currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_PRIORITY

    /** Do Not Disturb for a focus session. It's only switched off again if JOEL switched it on. */
    fun setQuiet(context: Context, on: Boolean): Boolean {
        if (!phoneFocusAllowed(context)) return false
        if (on == phoneFocusOn(context) || !on && !store(context).getBoolean("quietByJoel", false)) return true
        store(context).edit().putBoolean("quietByJoel", on).apply()
        quiet(context).setInterruptionFilter(if (on) NotificationManager.INTERRUPTION_FILTER_PRIORITY else NotificationManager.INTERRUPTION_FILTER_ALL)
        background { showAll(context) }
        return true
    }

    fun setPlace(context: Context, city: String, unit: String) {
        val saved = store(context)
        val now = city.ifEmpty { if (saved.getBoolean("ownCity", false)) saved.getString("city", "").orEmpty() else "" }   // a city typed in a widget stays
        if (saved.getString("city", "") == now && saved.getString("unit", "") == unit) return
        saved.edit().putString("city", now).putBoolean("ownCity", now.isNotEmpty()).putString("unit", if (unit == "F") "F" else "C").putLong("weatherAt", 0).apply()
        background { weather(context); showAll(context) }
    }

    fun keepPicture(context: Context, png: ByteArray) {
        val picture = BitmapFactory.decodeByteArray(png, 0, png.size) ?: return
        if (picture.width > 600 || picture.height > 600) return
        File(context.filesDir, "galaxy.png").writeBytes(png)
        background { showAll(context) }
    }

    private fun galaxy(context: Context): Bitmap =
        File(context.filesDir, "galaxy.png").takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.path) }
            ?: BitmapFactory.decodeResource(context.resources, R.drawable.widget_galaxy, BitmapFactory.Options().apply { inScaled = false })

    fun accent(context: Context): Int = accentOf(context, false)

    /** With the PC off, focus mode is the phone's Do Not Disturb (once you've allowed that). */
    private fun phoneFocus(context: Context) {
        val on = !phoneFocusOn(context)
        quiet(context).setInterruptionFilter(if (on) NotificationManager.INTERRUPTION_FILTER_PRIORITY else NotificationManager.INTERRUPTION_FILTER_ALL)
        note(context, if (on) "Focus on" else "Focus off")
        Thread.sleep(1800)
        note(context, "")
    }

    @Volatile private var noteText = ""
    private fun note(context: Context, text: String) {               // a short message where the status is
        noteText = text
        showAll(context)
    }

    // ------------------------------------------------------------------ drawing

    fun state(context: Context): JSONObject =
        try { JSONObject(store(context).getString("state", "{}") ?: "{}") } catch (e: Exception) { JSONObject() }

    fun online(context: Context) =
        store(context).getBoolean("online", false) && System.currentTimeMillis() - store(context).getLong("seen", 0) < FRESH

    fun showAll(context: Context) {
        val manager = AppWidgetManager.getInstance(context) ?: return
        for (type in KINDS.values) manager.getAppWidgetIds(ComponentName(context, type)).forEach { show(context, manager, it) }
    }

    fun kindOf(manager: AppWidgetManager, id: Int): String {
        val name = manager.getAppWidgetInfo(id)?.provider?.className ?: return "panel"
        return KINDS.entries.firstOrNull { it.value.name == name }?.key ?: "panel"
    }

    fun show(context: Context, manager: AppWidgetManager, id: Int) {
        val saved = store(context)
        val size = manager.getAppWidgetOptions(id)
        val portrait = context.resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE
        val width = size.getInt(if (portrait) AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH else AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 0)
        val height = size.getInt(if (portrait) AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT else AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0)
        manager.updateAppWidget(id, build(context, kindOf(manager, id), saved.getString("look$id", "dark")!!,
            saved.getString("tap$id", "app")!!, if (width > 0) width else 280, if (height > 0) height else 220))
    }

    private fun tap(context: Context, what: String): PendingIntent {
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        if (what == "quiet") return PendingIntent.getActivity(context, 0,
            Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), flags)
        if (what == "app" || what == "talk") {
            val open = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (what != "app") open.action = TALK else open.setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            return PendingIntent.getActivity(context, 0, open, flags)
        }
        return PendingIntent.getBroadcast(context, 0, Intent(context, WidgetTap::class.java).setAction(what)
            .addFlags(Intent.FLAG_RECEIVER_FOREGROUND), flags)
    }

    /** One widget's picture. width and height are in dp. */
    fun build(context: Context, kind: String, look: String, reactorTap: String, width: Int, height: Int): RemoteViews {
        val saved = store(context)
        val state = state(context)
        val online = online(context)
        val light = look == "light"
        val accent = accentOf(context, light)
        val text = if (light) Color.parseColor("#2B1512") else Color.WHITE
        val faint = if (light) Color.parseColor("#A62B1512") else Color.parseColor("#B3FFFFFF")
        val views = RemoteViews(context.packageName, when (kind) {
            "reactor" -> R.layout.widget_reactor; "today" -> R.layout.widget_today; "controls" -> R.layout.widget_controls
            "pc" -> R.layout.widget_pc; else -> R.layout.widget_panel
        })
        fun line(id: Int, value: String, colour: Int = text) { views.setTextViewText(id, value); views.setTextColor(id, colour) }
        fun visible(id: Int, on: Boolean) = views.setViewVisibility(id, if (on) View.VISIBLE else View.GONE)
        views.setInt(android.R.id.background, "setBackgroundResource",
            when (look) { "glass" -> R.drawable.widget_bg_glass; "light" -> R.drawable.widget_bg_light; else -> R.drawable.widget_bg_dark })
        val focused = state.optJSONObject("focus")?.optBoolean("on") == true && online

        val paired = !context.getSharedPreferences("joel", Context.MODE_PRIVATE).getString("base", "").isNullOrEmpty()
        val status = noteText.ifEmpty {
            when {
                kind == "pc" -> if (!paired) "No PC connected" else if (online) "PC is on" else "PC is off"
                focused || !online && phoneFocusOn(context) -> "Focus"
                else -> "Ready"
            }
        }
        if (kind != "today" && kind != "controls") line(R.id.w_status, status, if (kind != "pc" || online || noteText.isNotEmpty()) accent else faint)

        if (kind == "reactor" || kind == "panel") {
            views.setImageViewBitmap(R.id.w_reactor, galaxy(context))
            views.setOnClickPendingIntent(R.id.w_reactor_box, tap(context, reactorTap))
        }
        if (kind == "reactor") visible(R.id.w_status, height >= 90 && width >= 90)

        if (kind == "today" || kind == "panel") {
            val sky = Regex("(-?\\d+)\\s*°?\\s*([CF])?\\s*(.*)").find(saved.getString("weather", "").orEmpty())
            line(R.id.w_temp, sky?.let { it.groupValues[1] + "°" } ?: "–")
            line(R.id.w_cond, sky?.groupValues?.get(3)?.lowercase()
                ?: if (city(context).isBlank()) "set your city" else "no weather yet", faint)
            val coming = coming(context, state)
            fun reminder(at: Int, whenId: Int, whatId: Int, label: String) {
                val item = coming.getOrNull(at)
                val due = item?.let { Date((it.optDouble("due") * 1000).toLong()) }
                line(whenId, if (due == null) label else "$label · ${DateFormat.getTimeFormat(context).format(due)}", faint)
                line(whatId, item?.optString("text") ?: "Nothing set")
            }
            reminder(0, R.id.w_when, R.id.w_next, "Next")
            if (kind == "today") {
                reminder(1, R.id.w_when2, R.id.w_next2, "Later")
                visible(R.id.w_more, height >= 190 && coming.size > 1)
                visible(R.id.w_when, height >= 115)
                visible(R.id.w_next, height >= 115)
            }
        }

        if (kind == "pc" || kind == "panel") {
            val stats = if (online) state.optJSONObject("stats") else null
            val cpu = stats?.optDouble("cpu", -1.0)?.roundToInt() ?: -1
            line(R.id.w_cpu_label, "CPU", faint)
            line(R.id.w_cpu, if (cpu >= 0) "$cpu%" else "–")
            views.setImageViewBitmap(R.id.w_cpu_bar, bar(cpu.coerceAtLeast(0), accent, light))
            var battery = if (stats != null && !stats.isNull("battery")) stats.optDouble("battery").roundToInt() else -1
            var name = "PC battery"
            var charging = stats?.optBoolean("charging") == true
            if (!online) {
                val phone = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
                battery = phone.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
                charging = phone.isCharging
                name = "Phone"
            }
            line(R.id.w_bat_label, name, faint)
            line(R.id.w_bat, if (battery >= 0) "$battery%" + (if (charging) " ⚡" else "") else "Mains")
            views.setImageViewBitmap(R.id.w_bat_bar, bar(if (battery >= 0) battery else 100, accent, light))
            if (kind == "panel") {
                visible(R.id.w_keys, height >= 130)
                visible(R.id.w_bars, height >= 190)
            } else {
                val seen = saved.getLong("seen", 0)
                val clock = if (seen > 0) DateFormat.getTimeFormat(context).format(Date(seen)) else ""
                line(R.id.w_time, when { seen == 0L -> "Tap to check"; online -> "Updated $clock"; else -> "Last seen $clock" }, faint)
                visible(R.id.w_time, height >= 125)
            }
        }

        if (kind == "controls" || kind == "panel") {
            val key = when (look) { "glass" -> R.drawable.widget_key_glass; "light" -> R.drawable.widget_key_light; else -> R.drawable.widget_key_dark }
            val ink = if (light) accent else Color.WHITE
            for ((id, what) in listOf(R.id.w_play to "play", R.id.w_next_key to "next", R.id.w_lock to "lock", R.id.w_focus to "focus", R.id.w_talk to "talk")) {
                views.setInt(id, "setBackgroundResource", key)
                // focus lights up while it's on; what needs the PC fades while the PC is off
                val phoneFocus = what == "focus" && !online
                val fade = !online && what == "lock" || phoneFocus && !phoneFocusAllowed(context)
                val lit = what == "focus" && if (online) focused else phoneFocusOn(context)
                views.setInt(id, "setColorFilter", if (lit) accent else ink)
                views.setInt(id, "setImageAlpha", if (fade) 80 else 255)
                views.setOnClickPendingIntent(id, tap(context, if (phoneFocus && !phoneFocusAllowed(context)) "quiet" else what))
            }
        }
        // the rest of the widget: fresh news on Today and PC status, otherwise the app
        if (kind != "reactor" && kind != "controls") {
            views.setOnClickPendingIntent(android.R.id.background, tap(context, if (kind == "panel") "app" else "refresh"))
        }
        return views
    }

    /** Reminders and timers that haven't gone off yet, soonest first. */
    private fun coming(context: Context, state: JSONObject): List<JSONObject> {
        val all = state.optJSONArray("reminders") ?: JSONArray()
        val now = System.currentTimeMillis() / 1000.0
        val mine = Alarms.list(context).filter { it.optString("kind") !in listOf("pc", "habits") }.map { JSONObject().put("text", it.optString("text")).put("due", it.optLong("due") / 1000.0) }
        return (mine + (0 until all.length()).mapNotNull { all.optJSONObject(it) }).filter { it.optDouble("due", 0.0) > now }.sortedBy { it.optDouble("due") }
    }

    /** The colour chosen in the app, made light enough to read on dark and dark enough to read on light. */
    private fun accentOf(context: Context, light: Boolean): Int {
        val colour = try { Color.parseColor(store(context).getString("accent", "#ff3b30")) } catch (e: Exception) { Color.parseColor("#ff3b30") }
        val hsv = FloatArray(3)
        Color.colorToHSV(colour, hsv)
        if (light) { hsv[1] = (hsv[1] * 1.2f).coerceIn(0f, 1f); hsv[2] = min(hsv[2], 0.68f) }
        else { hsv[2] = 1f; hsv[1] = min(hsv[1], 0.78f) }
        return Color.HSVToColor(hsv)
    }

    private fun bar(percent: Int, accent: Int, light: Boolean): Bitmap {
        val picture = Bitmap.createBitmap(300, 10, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(picture)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.color = Color.parseColor(if (light) "#22000000" else "#33FFFFFF")
        canvas.drawRoundRect(0f, 0f, 300f, 10f, 5f, 5f, paint)
        paint.color = accent
        if (percent > 0) canvas.drawRoundRect(0f, 0f, 3f * percent.coerceIn(4, 100), 10f, 5f, 5f, paint)
        return picture
    }
}
