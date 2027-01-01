package io.github.joel2312code.joel

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView

/** A widget's own settings: its look, what a tap on the galaxy does, and the city for the weather. */
class WidgetConfigActivity : Activity() {
    private var id = AppWidgetManager.INVALID_APPWIDGET_ID
    private var kind = "panel"
    private var look = "dark"
    private var tap = "app"
    private lateinit var preview: FrameLayout

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(RESULT_CANCELED)
        id = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        if (id == AppWidgetManager.INVALID_APPWIDGET_ID) { finish(); return }
        kind = Widgets.kindOf(AppWidgetManager.getInstance(this), id)
        val saved = Widgets.store(this)
        look = savedInstanceState?.getString("look") ?: saved.getString("look$id", "dark")!!
        tap = savedInstanceState?.getString("tap") ?: saved.getString("tap$id", "app")!!

        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(24))
        }
        preview = FrameLayout(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.parseColor("#2B3A55"), Color.parseColor("#5A3A4A"), Color.parseColor("#B5624F"))).apply { cornerRadius = dp(24).toFloat() }
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        page.addView(preview, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(262)))

        page.addView(heading("Look"))
        page.addView(choices(listOf("dark" to "Dark", "glass" to "See-through", "light" to "Light"), look) { look = it; draw() })
        if (kind == "reactor" || kind == "panel") {
            page.addView(heading("When I tap the galaxy"))
            page.addView(choices(listOf("app" to "Open the JOEL app", "talk" to "Open the app and start listening",
                "listen" to "Make a connected PC listen", "refresh" to "Refresh the widget"), tap) { tap = it })
        }
        var city: EditText? = null
        if (kind == "today" || kind == "panel") {
            page.addView(heading("City for the weather"))
            city = EditText(this).apply {
                setText(Widgets.city(this@WidgetConfigActivity))
                hint = "Dubai"
                setSingleLine()
                setTextColor(Color.WHITE)
                setHintTextColor(Color.parseColor("#77FFFFFF"))
            }
            page.addView(city)
        }
        page.addView(Button(this).apply {
            text = "Save"
            isAllCaps = false
            textSize = 16f
            setTextColor(Color.parseColor("#140808"))
            background = GradientDrawable().apply { setColor(Color.parseColor("#FF3B30")); cornerRadius = dp(24).toFloat() }
            setOnClickListener { save(city?.text?.toString()?.trim()) }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(50)).apply { topMargin = dp(24) })

        setContentView(ScrollView(this).apply {
            fitsSystemWindows = true
            addView(page)
        })
        draw()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("look", look)
        outState.putString("tap", tap)
    }

    /** The real widget, drawn the same way the home screen does it. */
    private fun draw() {
        val (width, height) = when (kind) { "reactor", "today", "pc" -> 170 to 170; "controls" -> 300 to 68; else -> 320 to 228 }
        preview.removeAllViews()
        val widget: View = Widgets.build(applicationContext, kind, look, tap, width, height).apply(applicationContext, preview)
        preview.addView(widget, FrameLayout.LayoutParams(if (width > 200) ViewGroup.LayoutParams.MATCH_PARENT else dp(width), dp(height), Gravity.CENTER))
    }

    private fun save(city: String?) {
        val saved = Widgets.store(this)
        val edit = saved.edit().putString("look$id", look).putString("tap$id", tap)
        if (!city.isNullOrEmpty() && city != saved.getString("city", "")) {
            edit.putString("city", city).putBoolean("ownCity", true).putLong("weatherAt", 0)
        }
        edit.apply()
        val app = applicationContext
        Widgets.show(app, AppWidgetManager.getInstance(app), id)
        Widgets.background { Widgets.refresh(app) }
        setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id))
        finish()
    }

    private fun heading(words: String) = TextView(this).apply {
        text = words
        textSize = 14f
        setTextColor(Color.parseColor("#FF3B30"))
        setPadding(0, dp(20), 0, dp(4))
    }

    private fun choices(options: List<Pair<String, String>>, chosen: String, pick: (String) -> Unit) = RadioGroup(this).apply {
        for ((value, label) in options) {
            val button = RadioButton(this@WidgetConfigActivity).apply {
                id = View.generateViewId()
                text = label
                textSize = 16f
                minHeight = dp(44)
                setTextColor(Color.WHITE)
                buttonTintList = ColorStateList.valueOf(Color.parseColor("#FF3B30"))
                setOnClickListener { pick(value) }
            }
            addView(button)
            if (value == chosen) check(button.id)
        }
    }
}
