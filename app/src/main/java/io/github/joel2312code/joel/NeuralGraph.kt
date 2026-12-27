package io.github.joel2312code.joel

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import org.json.JSONArray
import org.json.JSONObject
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The Neural widget's pictures: the same graph as drawNeural() in assets/index.html and in the PC's HUD, with the same
 * look (layout, colours, sizes, hidden and own nodes, places). Nodes JOEL used lately glow, and sparks run to them.
 */
class NeuralGraph(look: String, state: JSONObject, private val accent: Int, private val light: Boolean, private val online: Boolean) {
    private val look = try { JSONObject(look) } catch (e: Exception) { JSONObject() }
    private val layout = this.look.optString("layout", "ring")
    private val own: List<Pair<String, List<String>>> = objects(this.look.optJSONArray("custom")).map { node ->
        node.optString("name") to node.optString("words").lowercase().split(' ', ',').filter { it.isNotBlank() }
    }.filter { it.first.isNotBlank() }
    private val all = NODES + own.map { it.first }
    private val shown: List<String>
    private val glow = HashMap<String, Float>()

    /** The node JOEL used last, and when. */
    var last: Pair<String, Long>? = null
        private set

    init {
        val hidden = this.look.optJSONArray("hidden") ?: JSONArray()
        val off = (0 until hidden.length()).map { hidden.optString(it) }
        shown = all.filter { it !in off }
        val tools = state.optJSONArray("tools") ?: JSONArray()
        for (i in 0 until tools.length()) {
            val tool = tools.optJSONArray(i) ?: continue
            val node = nodeFor(tool.optString(1).lowercase()) ?: continue
            val at = (tool.optDouble(0, 0.0) * 1000).toLong()
            val age = System.currentTimeMillis() - at
            val strength = if (age < 10 * 60_000L) 1f else if (age < 3 * 3600_000L) 0.6f else if (age < 24 * 3600_000L) 0.3f else 0f
            glow[node] = max(glow[node] ?: 0f, strength)
            if (at > (last?.second ?: 0L)) last = node to at
        }
    }

    private fun objects(list: JSONArray?) = (0 until (list?.length() ?: 0)).mapNotNull { list!!.optJSONObject(it) }

    private fun nodeFor(tool: String): String? =
        own.firstOrNull { (_, words) -> words.any { it in tool } }?.first ?: TOOLS.firstOrNull { it.first.containsMatchIn(tool) }?.second

    private fun flag(name: String, normal: Boolean) = look.optBoolean(name, normal)
    private fun number(name: String, low: Double, high: Double): Float {
        val value = look.optDouble(name, 1.0)
        return (if (value.isNaN()) 1.0 else value.coerceIn(low, high)).toFloat()
    }

    private fun colour(node: String?): Int {
        if (node == null || look.optString("colours") != "spectrum") return accent
        val hsv = FloatArray(3)
        Color.colorToHSV(accent, hsv)
        return Color.HSVToColor(floatArrayOf((hsv[0] + all.indexOf(node) * 360f / all.size) % 360f, 0.62f, if (light) 0.72f else 1f))
    }

    private fun fade(colour: Int, alpha: Float) =
        Color.argb((255 * alpha * if (online) 1f else 0.6f).roundToInt().coerceIn(0, 255), Color.red(colour), Color.green(colour), Color.blue(colour))

    /** Where everything goes on a picture of this many pixels. unit = pixels per dp. */
    private inner class Places(val width: Int, val height: Int, val unit: Float) {
        val cx = width / 2f
        val cy = height / 2f
        // a small widget has no room for sixteen names: a medium one names only what's glowing, a tiny one nothing
        val names = if (!flag("labels", true) || width / unit < 170) 0 else if (height / unit < 165) 1 else 2
        val radius = if (names == 2) min(width / 2f - 46 * unit, height / 2f - 17 * unit).coerceAtLeast(min(width, height) * 0.24f)
            else min(width, height) * if (names == 1) 0.36f else 0.42f
        val at = HashMap<String, FloatArray>()

        init {
            val pos = look.optJSONObject("pos")
            shown.forEachIndexed { i, node ->
                val place = pos?.optJSONArray(node)
                val (x, y) = if (place != null && place.length() == 2) place.optDouble(0, 0.0) to place.optDouble(1, 0.0)
                else if (layout == "stars") {
                    val r = 0.3 + 0.72 * sqrt((i + 0.5) / shown.size)
                    val a = i * 2.39996 - PI / 2
                    cos(a) * r to sin(a) * r
                } else { val a = -PI / 2 + i * 2 * PI / shown.size; cos(a) to sin(a) }
                at[node] = floatArrayOf(cx + x.coerceIn(-1.3, 1.3).toFloat() * radius, cy + y.coerceIn(-1.3, 1.3).toFloat() * radius)
            }
        }
    }

    private fun places(wide: Int, tall: Int, longest: Int): Places {
        val unit = longest / max(wide, tall).toFloat()
        return Places((wide * unit).roundToInt().coerceAtLeast(1), (tall * unit).roundToInt().coerceAtLeast(1), unit)
    }

    fun picture(wide: Int, tall: Int): Bitmap {
        val p = places(wide, tall, 640)
        val picture = Bitmap.createBitmap(p.width, p.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(picture)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val u = p.unit
        fun link(a: FloatArray, b: FloatArray, alpha: Float) {
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = u
            paint.color = fade(accent, alpha)
            canvas.drawLine(a[0], a[1], b[0], b[1], paint)
        }
        val middle = floatArrayOf(p.cx, p.cy)
        if (flag("links", true)) {
            for (node in shown) link(middle, p.at[node]!!, 0.12f + 0.3f * (glow[node] ?: 0f))
            if (layout == "web" && shown.size > 1) shown.indices.forEach { i ->
                link(p.at[shown[i]]!!, p.at[shown[(i + 1) % shown.size]]!!, 0.16f)
                if (shown.size > 4) link(p.at[shown[i]]!!, p.at[shown[(i + 2) % shown.size]]!!, 0.13f)
            }
            if (layout == "stars") for (a in shown) shown.filter { it != a }
                .sortedBy { b -> hypot(p.at[a]!![0] - p.at[b]!![0], p.at[a]!![1] - p.at[b]!![1]) }.take(2).forEach { link(p.at[a]!!, p.at[it]!!, 0.12f) }
        }
        paint.style = Paint.Style.FILL
        if (flag("dust", true)) {
            val dice = Random(7)
            repeat(46) {
                val a = dice.nextDouble() * 2 * PI
                val r = (0.18 + dice.nextDouble() * 0.6) * p.radius
                paint.color = fade(accent, 0.12f + dice.nextFloat() * 0.16f)
                canvas.drawCircle(p.cx + (cos(a) * r).toFloat(), p.cy + (sin(a) * r).toFloat(), 0.9f * u, paint)
            }
        }
        fun halo(x: Float, y: Float, r: Float, colour: Int, alpha: Float) {
            paint.color = Color.BLACK
            paint.shader = RadialGradient(x, y, r, fade(colour, alpha), fade(colour, 0f), Shader.TileMode.CLAMP)
            canvas.drawCircle(x, y, r, paint)
            paint.shader = null
        }
        val size = number("size", 0.6, 2.0)
        val quiet = Color.parseColor(if (light) "#8A2B1512" else "#B08F8BB0")
        paint.textSize = 7.6f * u
        paint.isFakeBoldText = true
        for (node in shown) {
            val (x, y) = p.at[node]!!
            val lit = glow[node] ?: 0f
            val r = (3.6f + lit * 2f) * size * u
            val c = colour(node)
            if (lit > 0) halo(x, y, r * 3, c, 0.55f * lit)
            paint.color = fade(c, 0.35f + lit * 0.6f)
            canvas.drawCircle(x, y, r, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 1.1f * u
            paint.color = fade(c, 0.6f + lit * 0.4f)
            canvas.drawCircle(x, y, r, paint)
            paint.style = Paint.Style.FILL
            if (p.names == 0 || p.names == 1 && lit < 0.6f) continue
            val away = hypot(x - p.cx, y - p.cy).coerceAtLeast(1f)
            val side = (x - p.cx) / away
            paint.textAlign = if (side > 0.35f) Paint.Align.LEFT else if (side < -0.35f) Paint.Align.RIGHT else Paint.Align.CENTER
            paint.color = if (lit > 0.4f) fade(c, 1f) else quiet
            val off = r + if (abs(side) > 0.35f) 4.5f * u else 7.5f * u
            canvas.drawText(node, x + side * off, y + (y - p.cy) / away * off + 2.7f * u, paint)
        }
        val core = 5.4f * size * u
        halo(p.cx, p.cy, core * 3, accent, 0.6f)
        paint.color = fade(accent, 0.95f)
        canvas.drawCircle(p.cx, p.cy, core, paint)
        if (p.names == 2) {
            paint.textAlign = Paint.Align.CENTER
            paint.color = quiet
            canvas.drawText("CORE", p.cx, p.cy + core + 9.5f * u, paint)
        }
        return picture
    }

    /** How fast the sparks go: "slow", "normal" or "fast" (there's a layout with its own animation for each). */
    val pace: String = number("speed", 0.3, 3.0).let { if (it < 0.75f) "slow" else if (it > 1.5f) "fast" else "normal" }

    /**
     * Pictures of sparks that have just reached their nodes, in groups that run at slightly different speeds. The home
     * screen grows each picture from the middle, which carries its sparks from the core to their nodes as smoothly as
     * the screen can draw. Nodes JOEL used lately get a spark in every picture, the others now and then.
     */
    fun sparks(wide: Int, tall: Int): List<List<Bitmap>> {
        val p = places(wide, tall, 440)
        val dice = Random(System.currentTimeMillis() / 60_000)
        val busy = shown.filter { (glow[it] ?: 0f) >= 0.6f }.take(6)
        val idle = shown - busy.toSet()
        val extra = (number("ambient", 0.0, 3.0) * if (online) 1.4f else 0.8f).roundToInt()
        return (0 until GROUPS).mapNotNull { group ->
            val always = busy.filterIndexed { i, _ -> i % GROUPS == group }
            if (always.isEmpty() && extra == 0) null
            else (0 until 2).map { sparkPicture(p, always + idle.shuffled(dice).take(extra)) }
        }
    }

    private fun sparkPicture(p: Places, nodes: List<String>): Bitmap {
        val picture = Bitmap.createBitmap(p.width, p.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(picture)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val u = p.unit
        val trails = flag("trails", false)
        for (node in nodes) {
            val (x, y) = p.at[node]!!
            val c = colour(node)
            val strong = if ((glow[node] ?: 0f) >= 0.6f) 1f else 0.7f
            val from = if (trails) 0.55f else 0f                 // a comet's tail, or a thin line from the core
            paint.style = Paint.Style.STROKE
            paint.strokeCap = Paint.Cap.ROUND
            paint.strokeWidth = (if (trails) 2.4f else 1.1f) * u
            val x0 = p.cx + (x - p.cx) * from
            val y0 = p.cy + (y - p.cy) * from
            paint.color = Color.BLACK
            paint.shader = LinearGradient(x0, y0, x, y, fade(c, 0f), fade(c, (if (trails) 0.8f else 0.45f) * strong), Shader.TileMode.CLAMP)
            canvas.drawLine(x0, y0, x, y, paint)
            paint.style = Paint.Style.FILL
            val r = 6.5f * u * strong
            paint.shader = RadialGradient(x, y, r, intArrayOf(Color.argb(if (online) 235 else 150, 255, 255, 255), fade(c, 1f), fade(c, 0f)),
                floatArrayOf(0f, 0.3f, 1f), Shader.TileMode.CLAMP)
            if (light) paint.shader = RadialGradient(x, y, r, fade(c, 1f), fade(c, 0f), Shader.TileMode.CLAMP)
            canvas.drawCircle(x, y, r, paint)
            paint.shader = null
        }
        return picture
    }

    private companion object {
        const val GROUPS = 3
        val NODES = listOf("WEATHER", "SEARCH", "READ", "BROWSER", "VISION", "APPS", "SYSTEM", "MUSIC",
            "CALENDAR", "MAIL", "VOICE", "TIME", "MEMORY", "WAKE", "KEYS", "EARS")
        // which node a tool belongs to: the same list as TOOL_NODES in assets/index.html
        val TOOLS = listOf(
            "weather" to "WEATHER", "web_answer|search_web|news|headline|search_conversations" to "SEARCH",
            "look_at_screen|screenshot" to "VISION", "webpage|website|browser|youtube" to "BROWSER",
            "read_|selected_text|search_documents|clipboard|excel|word_|find_files" to "READ",
            "apple_reminder" to "TIME", "send_text" to "MAIL", "vault|apple_note|notes_read" to "MEMORY",
            "app_look|app_click|app_menu" to "KEYS", "dark_mode" to "SYSTEM",
            "open_app|open_file|open_folder|latest_file|window|routine|_file|watch" to "APPS",
            "spotify|media|volume" to "MUSIC", "calendar|briefing" to "CALENDAR", "email|whatsapp|contact" to "MAIL",
            "voice|translation|speaker" to "VOICE", "timer|reminder|stopwatch|focus" to "TIME",
            "remember|forget|memor|note|history|backup|restore" to "MEMORY", "type_text|press_keys|copy_to" to "KEYS",
            "status|brightness|radio|power|sleep|lock|diagnos|tidy|disturb|theme|hud_mode" to "SYSTEM"
        ).map { Regex(it.first) to it.second }
    }
}
