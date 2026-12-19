package com.gorilla.livechesthunter

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityService.TakeScreenshotCallback
import android.accessibilityservice.AccessibilityService.ScreenshotResult
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Path
import android.hardware.HardwareBuffer
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.accessibilityservice.GestureDescription
import java.util.concurrent.Executor
import kotlin.math.max

class ChestAccessibilityService : AccessibilityService() {
    private val handler = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences(MainActivity.PREFS, MODE_PRIVATE) }
    private var loopActive = false
    private var lastActionAt = 0L
    private var lastChestSeenAt = 0L
    private var lastChestTapAt = 0L
    private var lastSwipeAt = 0L
    private val executor = Executor { command -> handler.post(command) }

    override fun onServiceConnected() {
        super.onServiceConnected()
        startLoop()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (prefs.getBoolean(MainActivity.KEY_RUNNING, false)) startLoop()
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        loopActive = false
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private fun startLoop() {
        if (loopActive) return
        loopActive = true
        handler.post(loopRunnable)
    }

    private val loopRunnable = object : Runnable {
        override fun run() {
            if (!prefs.getBoolean(MainActivity.KEY_RUNNING, false)) {
                loopActive = false
                return
            }
            val activePackage = rootInActiveWindow?.packageName?.toString()
            if (activePackage != MainActivity.TIKTOK_PACKAGE) {
                handler.postDelayed(this, 1800)
                return
            }
            if (android.os.Build.VERSION.SDK_INT < 30) {
                handler.postDelayed(this, 3000)
                return
            }
            takeScreenshot(Display.DEFAULT_DISPLAY, executor, object : TakeScreenshotCallback {
                override fun onSuccess(screenshot: ScreenshotResult) {
                    val buffer: HardwareBuffer = screenshot.hardwareBuffer
                    val bitmap = try {
                        Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace)?.copy(Bitmap.Config.ARGB_8888, false)
                    } finally {
                        buffer.close()
                    }
                    if (bitmap != null) {
                        try { processFrame(bitmap) } finally { bitmap.recycle() }
                    }
                    scheduleNext()
                }
                override fun onFailure(errorCode: Int) { scheduleNext(2500) }
            })
        }
    }

    private fun scheduleNext(delay: Long = 1200) {
        if (prefs.getBoolean(MainActivity.KEY_RUNNING, false)) handler.postDelayed(loopRunnable, delay)
        else loopActive = false
    }

    private fun processFrame(bitmap: Bitmap) {
        val now = System.currentTimeMillis()
        if (now - lastActionAt < 1800) return
        val w = bitmap.width
        val h = bitmap.height
        val modal = looksLikeChestModal(bitmap)
        if (modal) {
            val activeButton = findActiveOpenButton(bitmap)
            if (activeButton != null) {
                tap(activeButton.first, activeButton.second, w, h)
                lastActionAt = now
                prefs.edit().putInt(MainActivity.KEY_CLAIMS, prefs.getInt(MainActivity.KEY_CLAIMS, 0) + 1).apply()
                handler.postDelayed({
                    if (prefs.getBoolean(MainActivity.KEY_RUNNING, false)) swipeToNextLive()
                }, 2600)
                return
            }
            // Modal is visible, but its countdown button is not in the active bright-red state.
            return
        }

        if (hasChestBadge(bitmap)) {
            if (lastChestTapAt > lastSwipeAt && now - lastChestTapAt > 12_000) {
                swipeToNextLive()
                return
            }
            if (now - lastChestTapAt > 10_000) {
                lastChestSeenAt = now
                tap((w * 0.082f).toInt(), (h * 0.158f).toInt(), w, h)
                lastChestTapAt = now
                lastActionAt = now
            }
            return
        }

        if (now - lastSwipeAt > 5500 && now - lastChestSeenAt > 4500) swipeToNextLive()
    }

    private fun looksLikeChestModal(b: Bitmap): Boolean {
        val w = b.width; val h = b.height
        val x0 = (w * 0.28f).toInt(); val x1 = (w * 0.72f).toInt()
        val y0 = (h * 0.43f).toInt(); val y1 = (h * 0.64f).toInt()
        var pink = 0; var gold = 0; var total = 0
        val stepX = max(1, (x1 - x0) / 90); val stepY = max(1, (y1 - y0) / 70)
        val hsv = FloatArray(3)
        for (y in y0 until y1 step stepY) for (x in x0 until x1 step stepX) {
            Color.colorToHSV(b.getPixel(x, y), hsv); total++
            if (hsv[1] > 0.48f && hsv[2] > 0.55f && (hsv[0] in 330f..359f || hsv[0] in 0f..12f)) pink++
            if (hsv[1] > 0.35f && hsv[2] > 0.65f && hsv[0] in 32f..58f) gold++
        }
        return total > 0 && pink.toFloat() / total > 0.055f && gold.toFloat() / total > 0.035f
    }

    private fun findActiveOpenButton(b: Bitmap): Pair<Int, Int>? {
        val w = b.width; val h = b.height
        val x0 = (w * 0.04f).toInt(); val x1 = (w * 0.96f).toInt()
        val y0 = (h * 0.84f).toInt(); val y1 = (h * 0.98f).toInt()
        val hsv = FloatArray(3)
        var bestY = -1; var bestCount = 0
        val stride = max(1, w / 240)
        for (y in y0 until y1 step max(1, h / 420)) {
            var count = 0
            for (x in x0 until x1 step stride) {
                Color.colorToHSV(b.getPixel(x, y), hsv)
                if (hsv[1] > 0.68f && hsv[2] > 0.72f && hsv[0] in 332f..358f) count++
            }
            if (count > bestCount) { bestCount = count; bestY = y }
        }
        val sampled = ((x1 - x0) / stride).coerceAtLeast(1)
        if (bestY < 0 || bestCount.toFloat() / sampled < 0.58f) return null
        // Only accept a bright, wide red-pink CTA near the bottom of the chest dialog.
        return Pair(w / 2, bestY)
    }

    private fun hasChestBadge(b: Bitmap): Boolean {
        val w = b.width; val h = b.height
        val x0 = (w * 0.025f).toInt(); val x1 = (w * 0.155f).toInt()
        val y0 = (h * 0.125f).toInt(); val y1 = (h * 0.205f).toInt()
        val hsv = FloatArray(3)
        var red = 0; var gold = 0; var total = 0
        val sx = max(1, (x1 - x0) / 48); val sy = max(1, (y1 - y0) / 36)
        for (y in y0 until y1 step sy) for (x in x0 until x1 step sx) {
            Color.colorToHSV(b.getPixel(x, y), hsv); total++
            if (hsv[1] > 0.48f && hsv[2] > 0.48f && (hsv[0] in 330f..359f || hsv[0] in 0f..12f)) red++
            if (hsv[1] > 0.35f && hsv[2] > 0.62f && hsv[0] in 30f..62f) gold++
        }
        return total > 0 && red.toFloat() / total > 0.075f && gold.toFloat() / total > 0.06f
    }

    private fun tap(x: Int, y: Int, w: Int, h: Int) {
        val px = x.coerceIn(1, w - 2).toFloat(); val py = y.coerceIn(1, h - 2).toFloat()
        val path = Path().apply { moveTo(px, py) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 90))
            .build()
        dispatchGesture(gesture, null, null)
    }

    private fun swipeToNextLive() {
        val dm = resources.displayMetrics
        val x = dm.widthPixels * 0.5f
        val path = Path().apply {
            moveTo(x, dm.heightPixels * 0.82f)
            lineTo(x, dm.heightPixels * 0.24f)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 420))
            .build()
        dispatchGesture(gesture, null, null)
        lastSwipeAt = System.currentTimeMillis()
        lastActionAt = lastSwipeAt
        lastChestSeenAt = lastSwipeAt
    }

    companion object {
        fun isEnabled(context: android.content.Context): Boolean {
            val expected = "${context.packageName}/${ChestAccessibilityService::class.java.name}"
            val enabled = android.provider.Settings.Secure.getString(
                context.contentResolver,
                android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false
            return enabled.split(':').any { it.equals(expected, ignoreCase = true) }
        }
    }
}
