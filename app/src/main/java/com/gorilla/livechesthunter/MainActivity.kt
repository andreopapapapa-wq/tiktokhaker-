package com.gorilla.livechesthunter

import android.app.Activity
import android.content.Intent
import android.content.ClipData
import android.content.ClipboardManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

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
            setPadding(22, 24, 22, 24)
            setBackgroundColor(0xFF101218.toInt())
        }
        val scroll = ScrollView(this)
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val title = TextView(this).apply {
            text = "LIVE CHEST HUNTER"
            textSize = 25f
            setTextColor(0xFFFFFFFF.toInt())
            gravity = Gravity.CENTER
            setPadding(0, 14, 0, 8)
        }
        val subtitle = TextView(this).apply {
            text = "Умный поиск сундуков в TikTok LIVE"
            textSize = 15f
            setTextColor(0xFFB7BEC9.toInt())
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 22)
        }
        status = TextView(this).apply {
            textSize = 16f
            setTextColor(0xFF7CFFB2.toInt())
            gravity = Gravity.CENTER
            setPadding(14, 18, 14, 18)
            setBackgroundColor(0xFF202631.toInt())
        }
        val enable = makeButton("①  ВКЛЮЧИТЬ РАЗРЕШЕНИЕ") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        val start = makeButton("▶  НАЧАТЬ ФАРМ") {
            if (!ChestAccessibilityService.isEnabled(this)) {
                status.text = "Сначала включи LIVE Chest Hunter в специальных возможностях Android."
            } else {
                val launch = packageManager.getLaunchIntentForPackage(TIKTOK_PACKAGE)
                if (launch == null) {
                    status.text = "TikTok не найден. Установи официальное приложение."
                } else {
                    prefs.edit().putBoolean(KEY_RUNNING, true).apply()
                    startActivity(launch)
                }
                refreshStatus()
            }
        }
        val stop = makeButton("■  ОСТАНОВИТЬ ФАРМ") {
            prefs.edit().putBoolean(KEY_RUNNING, false).apply()
            refreshStatus()
        }
        val openTikTok = makeButton("ОТКРЫТЬ TIKTOK") {
            val launch = packageManager.getLaunchIntentForPackage(TIKTOK_PACKAGE)
            if (launch != null) startActivity(launch)
            else Toast.makeText(this, "TikTok не найден", Toast.LENGTH_SHORT).show()
        }
        val battery = makeButton("НАСТРОЙКИ БАТАРЕИ") {
            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.parse("package:$packageName")
            }
            startActivity(intent)
        }
        val copyDiagnostics = makeButton("СКОПИРОВАТЬ ДИАГНОСТИКУ") {
            val report = buildString {
                appendLine("LIVE CHEST HUNTER")
                appendLine("Фарм: " + if (prefs.getBoolean(KEY_RUNNING, false)) "включён" else "выключен")
                appendLine("Спец. возможности: " + if (ChestAccessibilityService.isEnabled(this@MainActivity)) "включены" else "выключены")
                appendLine("TikTok установлен: " + (packageManager.getLaunchIntentForPackage(TIKTOK_PACKAGE) != null))
                appendLine("Обнаружения сундуков: ${prefs.getInt(KEY_CLAIMS, 0)}")
                appendLine("Попытки открыть: ${prefs.getInt(KEY_STREAMS, 0)}")
                appendLine("Android: ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT})")
            }
            val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("Диагностика LIVE Chest Hunter", report))
            Toast.makeText(this, "Диагностика скопирована", Toast.LENGTH_SHORT).show()
        }
        val statsTitle = TextView(this).apply {
            text = "СТАТИСТИКА СЕССИИ"
            textSize = 17f
            setTextColor(0xFFFFFFFF.toInt())
            setPadding(4, 24, 4, 8)
        }
        stats = TextView(this).apply {
            textSize = 15f
            setTextColor(0xFFE2E6ED.toInt())
            setPadding(14, 16, 14, 16)
            setBackgroundColor(0xFF202631.toInt())
        }
        val reset = makeButton("СБРОСИТЬ СТАТИСТИКУ") {
            prefs.edit().putInt(KEY_CLAIMS, 0).putInt(KEY_STREAMS, 0).apply()
            refreshStatus()
        }
        val guide = TextView(this).apply {
            text = "КАК ПОЛЬЗОВАТЬСЯ\n1. Открой разрешения и включи LIVE Chest Hunter.\n2. Вернись сюда и нажми «НАЧАТЬ ФАРМ».\n3. Открой TikTok в плавающем окне или разделённом экране и оставь его видимым.\n4. Можешь открыть YouTube или другое приложение рядом/поверх. Не сворачивай и не скрывай окно TikTok; экран должен быть включён.\n5. Чтобы остановить поиск, вернись в приложение и нажми «ОСТАНОВИТЬ».\n\nПодсказка: отключи ограничение фоновой работы для приложения в настройках батареи телефона, если Android сам останавливает его."
            textSize = 14f
            setTextColor(0xFFB7BEC9.toInt())
            setPadding(8, 22, 8, 12)
        }
        val disclaimer = TextView(this).apply {
            text = "Счётчики показывают обнаружения и нажатия, а не гарантированное начисление монет. Награду проверяй в TikTok."
            textSize = 12f
            setTextColor(0xFFFFD18A.toInt())
            setPadding(8, 12, 8, 8)
        }
        content.addView(title)
        content.addView(subtitle)
        content.addView(status)
        content.addView(enable, lp())
        content.addView(start, lp())
        content.addView(stop, lp())
        content.addView(openTikTok, lp())
        content.addView(battery, lp())
        content.addView(copyDiagnostics, lp())
        content.addView(statsTitle)
        content.addView(stats)
        content.addView(reset, lp())
        content.addView(guide)
        content.addView(disclaimer)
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
    ).apply { topMargin = 10 }

    private fun refreshStatus() {
        val running = prefs.getBoolean(KEY_RUNNING, false)
        val serviceEnabled = ChestAccessibilityService.isEnabled(this)
        status.text = when {
            running && serviceEnabled -> "● ПОИСК ВКЛЮЧЁН"
            running -> "⚠ НУЖНО ВКЛЮЧИТЬ РАЗРЕШЕНИЕ"
            serviceEnabled -> "● ГОТОВО К ЗАПУСКУ"
            else -> "○ СНАЧАЛА ВКЛЮЧИ РАЗРЕШЕНИЕ"
        }
        status.setTextColor(if (running && serviceEnabled) 0xFF7CFFB2.toInt() else 0xFFFFD18A.toInt())
        if (::stats.isInitialized) {
            stats.text = "Найдено сундуков: ${prefs.getInt(KEY_CLAIMS, 0)}\nПопыток открыть: ${prefs.getInt(KEY_STREAMS, 0)}"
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
