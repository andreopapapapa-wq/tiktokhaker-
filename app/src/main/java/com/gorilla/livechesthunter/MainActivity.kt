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
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    private val prefs by lazy { getSharedPreferences(PREFS, MODE_PRIVATE) }
    private lateinit var status: TextView
    private lateinit var stats: TextView
    private lateinit var coordinateStatus: TextView
    private lateinit var badgeXInput: EditText
    private lateinit var badgeYInput: EditText
    private lateinit var manualCoordinates: CheckBox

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
        val coordinatesTitle = TextView(this).apply {
            text = "КООРДИНАТЫ СУНДУКА"
            textSize = 17f
            setTextColor(0xFFFFFFFF.toInt())
            setPadding(4, 22, 4, 8)
        }
        coordinateStatus = TextView(this).apply {
            text = "Последнее обнаружение: пока нет данных"
            textSize = 14f
            setTextColor(0xFFB7BEC9.toInt())
            setPadding(12, 12, 12, 12)
            setBackgroundColor(0xFF202631.toInt())
        }
        val coordinateRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            val fieldWidth = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            badgeXInput = EditText(this@MainActivity).apply {
                hint = "X"
                inputType = android.text.InputType.TYPE_CLASS_NUMBER
                setSingleLine(true)
                setTextColor(0xFFFFFFFF.toInt())
                setHintTextColor(0xFF8993A3.toInt())
                setBackgroundColor(0xFF202631.toInt())
            }
            badgeYInput = EditText(this@MainActivity).apply {
                hint = "Y"
                inputType = android.text.InputType.TYPE_CLASS_NUMBER
                setSingleLine(true)
                setTextColor(0xFFFFFFFF.toInt())
                setHintTextColor(0xFF8993A3.toInt())
                setBackgroundColor(0xFF202631.toInt())
            }
            addView(badgeXInput, fieldWidth)
            addView(badgeYInput, fieldWidth)
        }
        manualCoordinates = CheckBox(this).apply {
            text = "Использовать мои координаты для нажатия"
            setTextColor(0xFFE2E6ED.toInt())
            isChecked = prefs.getBoolean(KEY_USE_MANUAL_BADGE, false)
        }
        val saveCoordinates = makeButton("СОХРАНИТЬ КООРДИНАТЫ") {
            val x = badgeXInput.text.toString().toIntOrNull()
            val y = badgeYInput.text.toString().toIntOrNull()
            if (x == null || y == null || x < 0 || y < 0) {
                Toast.makeText(this, "Введи целые координаты X и Y", Toast.LENGTH_SHORT).show()
            } else {
                prefs.edit().putInt(KEY_BADGE_X, x).putInt(KEY_BADGE_Y, y)
                    .putBoolean(KEY_USE_MANUAL_BADGE, manualCoordinates.isChecked).apply()
                Toast.makeText(this, "Координаты сохранены", Toast.LENGTH_SHORT).show()
            }
        }
        badgeXInput.setText(if (prefs.contains(KEY_BADGE_X)) prefs.getInt(KEY_BADGE_X, 0).toString() else "")
        badgeYInput.setText(if (prefs.contains(KEY_BADGE_Y)) prefs.getInt(KEY_BADGE_Y, 0).toString() else "")
        val coordinateHint = TextView(this).apply {
            text = "X и Y — пиксели внутри окна TikTok, от его левого верхнего угла. Запусти поиск: приложение покажет координаты найденного значка. При ручном режиме детектор всё равно должен увидеть сундук — координаты задают только точку нажатия."
            textSize = 12f
            setTextColor(0xFFB7BEC9.toInt())
            setPadding(8, 8, 8, 8)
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
                appendLine("Время анализа кадра: ${prefs.getLong("last_vision_processing_ms", 0L)} мс")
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
        content.addView(coordinatesTitle)
        content.addView(coordinateStatus)
        content.addView(coordinateRow, lp())
        content.addView(manualCoordinates)
        content.addView(saveCoordinates, lp())
        content.addView(coordinateHint)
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
            val visionConfidence = (prefs.getFloat("last_vision_confidence", 0f) * 100).toInt()
            val visionCandidate = prefs.getString("last_vision_candidate", null)
            stats.text = "Найдено сундуков: ${prefs.getInt(KEY_CLAIMS, 0)}\n" +
                "Попыток открыть: ${prefs.getInt(KEY_STREAMS, 0)}\n" +
                "Зрение: ${if (visionConfidence > 0) "$visionConfidence% уверенности" else "ожидает сундук"}\n" +
                "Кандидат кнопки: ${visionCandidate ?: "пока не найден"}\n" +
                "Сканирование кадра: ${prefs.getLong("last_vision_processing_ms", 0L)} мс"
        if (::coordinateStatus.isInitialized) {
            val x = prefs.getInt(KEY_LAST_BADGE_X, -1)
            val y = prefs.getInt(KEY_LAST_BADGE_Y, -1)
            coordinateStatus.text = if (x >= 0 && y >= 0) "Последний найденный сундук: X=$x, Y=$y"
                else "Последнее обнаружение: пока нет данных"
        }
        }
    }

    companion object {
        const val PREFS = "hunter_prefs"
        const val KEY_RUNNING = "running"
        const val KEY_CLAIMS = "claims"
        const val KEY_STREAMS = "streams"
        const val KEY_BADGE_X = "badge_x"
        const val KEY_BADGE_Y = "badge_y"
        const val KEY_USE_MANUAL_BADGE = "use_manual_badge"
        const val KEY_LAST_BADGE_X = "last_badge_x"
        const val KEY_LAST_BADGE_Y = "last_badge_y"
        const val TIKTOK_PACKAGE = "com.zhiliaoapp.musically"
    }
}
