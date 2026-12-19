package com.gorilla.livechesthunter

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityService.TakeScreenshotCallback
import android.accessibilityservice.AccessibilityService.ScreenshotResult
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Path
import android.hardware.HardwareBuffer
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import java.util.concurrent.Executor
import kotlin.math.max

/**
 * Visible-screen automation only. Each LIVE gets at least 60 seconds of observation.
 * A detected chest/modal keeps the service on that LIVE while it waits and re-checks.
 */
class ChestAccessibilityService : AccessibilityService() {
    private val handler = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences(MainActivity.PREFS, MODE_PRIVATE) }
    private var loopActive = false
    private var lastActionAt = 0L
    private var liveEnteredAt = 0L
    private var lastChestSeenAt = 0L
    private var lastChestTapAt = 0L
    private var lastModalSeenAt = 0L
    private var lastOpenTapAt = 0L
    private var modalOpenTapCount = 0
    private var chestBadgeTapped = false
    private val executor = Executor { command -> handler.post(command) }

    private val liveDwellMs = 60_000L
    private val chestGraceMs = 18_000L
    private val modalWaitMs = 90_000L
    private val actionCooldownMs = 2_000L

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
            if (rootInActiveWindow?.packageName?.toString() != MainActivity.TIKTOK_PACKAGE) {
                handler.postDelayed(this, 1800)
                return
            }
            if (Build.VERSION.SDK_INT < 30) {
                handler.postDelayed(this, 3000)
                return
            }
            takeScreenshot(Display.DEFAULT_DISPLAY, executor, object : TakeScreenshotCallback {
                override fun onSuccess(screenshot: ScreenshotResult) {
                    val buffer: HardwareBuffer = screenshot.hardwareBuffer
                    val bitmap = try {
                        Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace)
                            ?.copy(Bitmap.Config.ARGB_8888, false)
                    } finally {
                        buffer.close()
                    }
                    if (bitmap != null) {
                        try { processFrame(bitmap) } finally { bitmap.recycle() }
                    }
                    scheduleNext()
                }

                override fun onFailure(errorCode: Int) {
                    scheduleNext(2500)
                }
            })
        }
    }

    private fun scheduleNext(delay: Long = 1100) {
        if (prefs.getBoolean(MainActivity.KEY_RUNNING, false)) {
            handler.postDelayed(loopRunnable, delay)
        } else {
            loopActive = false
        }
    }

    private fun processFrame(bitmap: Bitmap) {
        val now = System.currentTimeMillis()
        if (liveEnteredAt == 0L) liveEnteredAt = now
        if (now - lastActionAt < actionCooldownMs) return

        val modalVisible = looksLikeChestModal(bitmap)
        val badgeVisible = hasChestBadge(bitmap)

        // A modal means the chest flow is still active. Never swipe while it is on screen.
        if (modalVisible) {
            lastModalSeenAt = now
            lastChestSeenAt = now
            val openButton = findActiveOpenButton(bitmap)
            if (openButton != null && now - lastOpenTapAt >= 8_000L && modalOpenTapCount < 2) {
                tap(openButton.first, openButton.second, bitmap.width, bitmap.height)
                lastOpenTapAt = now
                lastActionAt = now
                modalOpenTapCount++
                prefs.edit().putInt(
                    MainActivity.KEY_CLAIMS,
                    prefs.getInt(MainActivity.KEY_CLAIMS, 0) + 1
                ).apply()
            }
            // Give countdowns, opening animations and delayed UI responses time to finish.
            return
        }

        // If a modal was just closed, allow its animation/result panel to settle.
        if (lastModalSeenAt > 0L && now - lastModalSeenAt < 5_000L) return

        if (badgeVisible) {
            lastChestSeenAt = now
            if (!chestBadgeTapped || now - lastChestTapAt > 25_000L) {
                tap(
                    (bitmap.width * 0.082f).toInt(),
                    (bitmap.height * 0.158f).toInt(),
                    bitmap.width,
                    bitmap.height
                )
                lastChestTapAt = now
                lastActionAt = now
                chestBadgeTapped = true
                prefs.edit().putInt(
                    MainActivity.KEY_STREAMS,
                    prefs.getInt(MainActivity.KEY_STREAMS, 0) + 1
                ).apply()
            }
            return
        }

        // Do not skip a LIVE just because the chest icon has not appeared yet.
        val dwellComplete = now - liveEnteredAt >= liveDwellMs
        val chestRecentlySeen = lastChestSeenAt > 0L && now - lastChestSeenAt < chestGraceMs
        val modalRecentlySeen = lastModalSeenAt > 0L && now - lastModalSeenAt < modalWaitMs
        if (dwellComplete && !chestRecentlySeen && !modalRecentlySeen) {
            swipeToNextLive()
        }
    }

    private fun looksLikeChestModal(b: Bitmap): Boolean {
        val w = b.width
        val h = b.height
        val x0 = (w * 0.28f).toInt()
        val x1 = (w * 0.72f).toInt()
        val y0 = (h * 0.43f).toInt()
        val y1 = (h * 0.64f).toInt()
        var pink = 0
        var gold = 0
        var total = 0
        val stepX = max(1, (x1 - x0) / 90)
        val stepY = max(1, (y1 - y0) / 70)
        val hsv = FloatArray(3)
        for (y in y0 until y1 step stepY) for (x in x0 until x1 step stepX) {
            Color.colorToHSV(b.getPixel(x, y), hsv)
            total++
            if (hsv[1] > 0.48f && hsv[2] > 0.55f &&
                (hsv[0] in 330f..359f || hsv[0] in 0f..12f)) pink++
            if (hsv[1] > 0.35f && hsv[2] > 0.65f && hsv[0] in 32f..58f) gold++
        }
        return total > 0 &&
            pink.toFloat() / total > 0.055f &&
            gold.toFloat() / total > 0.035f
    }

    private fun findActiveOpenButton(b: Bitmap): Pair<Int, Int>? {
        val w = b.width
        val h = b.height
        val x0 = (w * 0.04f).toInt()
        val x1 = (w * 0.96f).toInt()
        val y0 = (h * 0.84f).toInt()
        val y1 = (h * 0.98f).toInt()
        val hsv = FloatArray(3)
        var bestY = -1
        var bestCount = 0
        val stride = max(1, w / 240)
        for (y in y0 until y1 step max(1, h / 420)) {
            var count = 0
            for (x in x0 until x1 step stride) {
                Color.colorToHSV(b.getPixel(x, y), hsv)
                if (hsv[1] > 0.68f && hsv[2] > 0.72f && hsv[0] in 332f..358f) count++
            }
            if (count > bestCount) {
                bestCount = count
                bestY = y
            }
        }
        val sampled = ((x1 - x0) / stride).coerceAtLeast(1)
        if (bestY < 0 || bestCount.toFloat() / sampled < 0.58f) return null
        return Pair(w / 2, bestY)
    }

    private fun hasChestBadge(b: Bitmap): Boolean {
        val w = b.width
        val h = b.height
        val x0 = (w * 0.025f).toInt()
        val x1 = (w * 0.155f).toInt()
        val y0 = (h * 0.125f).toInt()
        val y1 = (h * 0.205f).toInt()
        val hsv = FloatArray(3)
        var red = 0
        var gold = 0
        var total = 0
        val sx = max(1, (x1 - x0) / 48)
        val sy = max(1, (y1 - y0) / 36)
        for (y in y0 until y1 step sy) for (x in x0 until x1 step sx) {
            Color.colorToHSV(b.getPixel(x, y), hsv)
            total++
            if (hsv[1] > 0.48f && hsv[2] > 0.48f &&
                (hsv[0] in 330f..359f || hsv[0] in 0f..12f)) red++
            if (hsv[1] > 0.35f && hsv[2] > 0.62f && hsv[0] in 30f..62f) gold++
        }
        return total > 0 &&
            red.toFloat() / total > 0.075f &&
            gold.toFloat() / total > 0.06f
    }

    private fun tap(x: Int, y: Int, w: Int, h: Int) {
        val px = x.coerceIn(1, w - 2).toFloat()
        val py = y.coerceIn(1, h - 2).toFloat()
        val path = Path().apply { moveTo(px, py) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 100))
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
            .addStroke(GestureDescription.StrokeDescription(path, 0, 500))
            .build()
        dispatchGesture(gesture, null, null)
        val now = System.currentTimeMillis()
        lastActionAt = now
        liveEnteredAt = now
        lastChestSeenAt = 0L
        lastChestTapAt = 0L
        lastModalSeenAt = 0L
        lastOpenTapAt = 0L
        modalOpenTapCount = 0
        chestBadgeTapped = false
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
