package com.gorilla.livechesthunter

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class MainActivity : Activity() {
    private val prefs by lazy { getSharedPreferences(PREFS, MODE_PRIVATE) }
    private lateinit var status: TextView
    private lateinit var stats: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        refreshStatus()
    }

    override fun onResume() {
        super.onResume()
        if (::status.isInitialized) refreshStatus()
    }

    private fun buildUi() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 28, 24, 24)
            setBackgroundColor(0xFF101218.toInt())
        }
        val scroll = ScrollView(this)
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val title = TextView(this).apply {
            text = "LIVE CHEST HUNTER"
            textSize = 25f
            setTextColor(0xFFFFFFFF.toInt())
            gravity = Gravity.CENTER
            setPadding(0, 12, 0, 8)
        }
        val subtitle = TextView(this).apply {
            text = "TikTok LIVE • автоматический поиск сундуков"
            textSize = 14f
            setTextColor(0xFFB7BEC9.toInt())
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 24)
        }
        status = TextView(this).apply {
            textSize = 16f
            setTextColor(0xFF7CFFB2.toInt())
            gravity = Gravity.CENTER
            setPadding(12, 18, 12, 18)
            setBackgroundColor(0xFF202631.toInt())
        }
        val enable = makeButton("1. Разрешить управление экраном") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        val start = makeButton("▶  ЗАПУСТИТЬ ФАРМ") {
            if (!ChestAccessibilityService.isEnabled(this)) {
                status.text = "Сначала включи LIVE Chest Hunter в специальных возможностях Android."
            } else {
                prefs.edit().putBoolean(KEY_RUNNING, true).apply()
                val launch = packageManager.getLaunchIntentForPackage(TIKTOK_PACKAGE)
                if (launch != null) startActivity(launch)
                else status.text = "TikTok не найден. Установи официальное приложение TikTok."
                refreshStatus()
            }
        }
        val stop = makeButton("■  ОСТАНОВИТЬ") {
            prefs.edit().putBoolean(KEY_RUNNING, false).apply()
            refreshStatus()
        }
        stats = TextView(this).apply {
            textSize = 15f
            setTextColor(0xFFE2E6ED.toInt())
            setPadding(12, 24, 12, 12)
        }
        val note = TextView(this).apply {
            text = "Важно: для распознавания экран должен быть включён, TikTok должен оставаться на экране. Android не гарантирует захват экрана при выключенном дисплее. Первичная версия использует визуальные эвристики по двум присланным скриншотам; перед длительной работой проверь её на нескольких эфирах."
            textSize = 13f
            setTextColor(0xFFFFD18A.toInt())
            setPadding(12, 20, 12, 8)
        }
        content.addView(title)
        content.addView(subtitle)
        content.addView(status)
        content.addView(enable, lp())
        content.addView(start, lp())
        content.addView(stop, lp())
        content.addView(stats)
        content.addView(note)
        scroll.addView(content)
        root.addView(scroll)
        setContentView(root)
    }

    private fun makeButton(label: String, action: () -> Unit) = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 15f
        setOnClickListener { action() }
    }

    private fun lp() = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT,
        LinearLayout.LayoutParams.WRAP_CONTENT
    ).apply { topMargin = 12 }

    private fun refreshStatus() {
        val running = prefs.getBoolean(KEY_RUNNING, false)
        status.text = if (running) "● АВТОМАТИЗАЦИЯ ВКЛЮЧЕНА" else "○ ОСТАНОВЛЕНО"
        status.setTextColor(if (running) 0xFF7CFFB2.toInt() else 0xFFFFA0A0.toInt())
        if (::stats.isInitialized) {
            stats.text = "Нажатий на доступные сундуки: ${prefs.getInt(KEY_CLAIMS, 0)}\nОткрытий значка сундука: ${prefs.getInt(KEY_STREAMS, 0)}\n\nСчётчики локальные и не подтверждают фактическое начисление монет."
        }
    }

    companion object {
        const val PREFS = "hunter_prefs"
        const val KEY_RUNNING = "running"
        const val KEY_CLAIMS = "claims"
        const val KEY_STREAMS = "streams"
        const val TIKTOK_PACKAGE = "com.zhiliaoapp.musically"
    }
}
