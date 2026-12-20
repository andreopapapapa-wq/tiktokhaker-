package com.gorilla.livechesthunter

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityService.TakeScreenshotCallback
import android.accessibilityservice.AccessibilityService.ScreenshotResult
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Path
import android.graphics.Rect
import android.hardware.HardwareBuffer
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import kotlin.math.max

/**
 * Visible-screen automation only. It uses adaptive screenshot polling: a normal
 * scan interval when idle and a faster interval around visible chest UI.
 */
class ChestAccessibilityService : AccessibilityService() {
    private val handler = Handler(Looper.getMainLooper())
    private val prefs by lazy { getSharedPreferences(MainActivity.PREFS, MODE_PRIVATE) }
    private var loopActive = false
    private var screenshotInFlight = false
    private var swipeInProgress = false
    private var lastSwipeAt = 0L
    private var lastAnyTapAt = 0L
    private var nextScanDelayMs = 450L
    private var frameOffsetX = 0
    private var frameOffsetY = 0
    private var activeTikTokBounds = Rect()
    // Reuse one pixel buffer per frame to avoid thousands of JNI getPixel calls.
    private var framePixels = IntArray(0)

    private var liveEnteredAt = 0L
    private var lastActionAt = 0L
    private var lastChestSeenAt = 0L
    private var lastBadgeTapAt = 0L
    private var firstModalSeenAt = 0L
    private var lastModalSeenAt = 0L
    private var lastOpenTapAt = 0L
    private var badgeTapAttempts = 0
    private var openTapAttempts = 0
    private var modalTapUsed = false
    private var modalBackAttempts = 0
    private var lastBackAt = 0L
    private var chestDetectedThisLive = false
    private var modalSeenThisLive = false
    private var chestFlowFinished = false
    private var modalDismissedThisLive = false
    private var postRewardStayUntil = 0L

    private val liveDwellMs = 10_000L
    private val badgeRetryMs = 8_000L
    private val badgeGiveUpMs = 10_000L
    private val modalMaxWaitMs = 150_000L
    private val modalSettleMs = 4_000L
    private val actionCooldownMs = 120L
    private val globalTapCooldownMs = 700L
    private val swipeCooldownMs = 12_000L
    private val executor = Executor { command -> handler.post(command) }
    // Pixel-heavy recognition stays off the main thread; accessibility actions return to main.
    private val visionExecutor = Executors.newSingleThreadExecutor()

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
        visionExecutor.shutdownNow()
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
                // Keep a lightweight watcher alive: the user can enable farming
                // from MainActivity without generating a new accessibility event.
                handler.postDelayed(this, 1000L)
                return
            }
            val tikTokWindow = findTikTokWindow()
            if (tikTokWindow == null) {
                // Keep scanning while TikTok is visible in a floating or split-screen window,
                // even when another app (for example YouTube) has keyboard focus.
                handler.postDelayed(this, 1800)
                return
            }
            if (Build.VERSION.SDK_INT < 30) {
                handler.postDelayed(this, 3000)
                return
            }
            if (screenshotInFlight) return
            screenshotInFlight = true
            takeScreenshot(Display.DEFAULT_DISPLAY, executor, object : TakeScreenshotCallback {
                override fun onSuccess(screenshot: ScreenshotResult) {
                    val buffer: HardwareBuffer = screenshot.hardwareBuffer
                    val bitmap = try {
                        Bitmap.wrapHardwareBuffer(buffer, screenshot.colorSpace)
                            ?.copy(Bitmap.Config.ARGB_8888, false)
                    } finally {
                        buffer.close()
                    }
                    if (bitmap == null) {
                        screenshotInFlight = false
                        scheduleNext()
                        return
                    }
                    val bounds = Rect()
                    tikTokWindow.getBoundsInScreen(bounds)
                    val left = bounds.left.coerceIn(0, bitmap.width - 1)
                    val top = bounds.top.coerceIn(0, bitmap.height - 1)
                    val right = bounds.right.coerceIn(left + 1, bitmap.width)
                    val bottom = bounds.bottom.coerceIn(top + 1, bitmap.height)
                    activeTikTokBounds = Rect(left, top, right, bottom)
                    frameOffsetX = left
                    frameOffsetY = top
                    val frame = Bitmap.createBitmap(bitmap, left, top, right - left, bottom - top)
                    // One frame at a time: analyze off-main, then act on the accessibility thread.
                    visionExecutor.execute {
                        val analysis = try {
                            analyzeFrame(frame)
                        } catch (error: Exception) {
                            android.util.Log.e("ChestVision", "Frame analysis failed", error)
                            null
                        }
                        handler.post {
                            screenshotInFlight = false
                            try {
                                if (loopActive && analysis != null &&
                                    prefs.getBoolean(MainActivity.KEY_RUNNING, false)) {
                                    processFrame(frame, analysis)
                                }
                            } finally {
                                frame.recycle()
                                bitmap.recycle()
                                scheduleNext()
                            }
                        }
                    }
                }

                override fun onFailure(errorCode: Int) {
                    screenshotInFlight = false
                    scheduleNext(2500)
                }
            })
        }
    }

    private fun scheduleNext(delay: Long = nextScanDelayMs) {
        if (prefs.getBoolean(MainActivity.KEY_RUNNING, false)) {
            handler.removeCallbacks(loopRunnable)
            handler.postDelayed(loopRunnable, delay)
        } else {
            // Keep the service watcher alive after Stop as well. A later Start
            // tap must resume scanning even if TikTok emits no new event.
            handler.removeCallbacks(loopRunnable)
            handler.postDelayed(loopRunnable, 1000L)
        }
    }

    private fun findTikTokWindow(): android.view.accessibility.AccessibilityWindowInfo? {
        return windows.firstOrNull { window ->
            window.root?.packageName?.toString() == MainActivity.TIKTOK_PACKAGE
        }
    }

    private fun findTikTokRoot(): AccessibilityNodeInfo? {
        return findTikTokWindow()?.root
    }

    private data class FrameAnalysis(
        val modalVisible: Boolean,
        val badgePosition: Pair<Int, Int>?,
        val visualButton: Pair<Int, Int>?,
        val processingMs: Long
    )

    private fun analyzeFrame(bitmap: Bitmap): FrameAnalysis {
        val startedAt = android.os.SystemClock.elapsedRealtime()
        val pixelCount = bitmap.width * bitmap.height
        if (framePixels.size != pixelCount) framePixels = IntArray(pixelCount)
        bitmap.getPixels(framePixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        val modalVisible = looksLikeChestModal(bitmap)
        val badgePosition = findChestBadge(bitmap)
        // The expensive multi-scale button scan is only needed inside a detected dialog.
        val visualButton = if (modalVisible) findActiveOpenButton(bitmap) else null
        val processingMs = android.os.SystemClock.elapsedRealtime() - startedAt
        prefs.edit().putLong("last_vision_processing_ms", processingMs).apply()
        return FrameAnalysis(modalVisible, badgePosition, visualButton, processingMs)
    }

    private fun processFrame(bitmap: Bitmap, analysis: FrameAnalysis) {
        val now = System.currentTimeMillis()
        if (liveEnteredAt == 0L) liveEnteredAt = now
        if (swipeInProgress) return
        if (now - lastActionAt < actionCooldownMs) return

        val modalVisible = analysis.modalVisible
        val badgePosition = analysis.badgePosition
        val visualButton = analysis.visualButton
        val badgeVisible = badgePosition != null
        val semanticChestVisible = accessibilityTextContains(
            listOf("chest", "treasure", "сундук", "сокров")
        )
        // Poll quickly only while chest-related UI is present. 180 ms is an
        // aggressive ~5.5 FPS screenshot cadence without attempting impossible
        // 2 ms polling that would overload the device and screenshot pipeline.
        nextScanDelayMs = if (modalVisible || badgeVisible || semanticChestVisible) 180L else 450L

        if (modalVisible) {
            markChestDetected()
            handleChestModal(bitmap, now, visualButton)
            return
        }

        // A chest dialog that disappears is considered handled/dismissed.
        // Never tap its badge again on this LIVE: that would reopen a dialog the
        // user intentionally minimized or closed.
        if (modalSeenThisLive && !modalDismissedThisLive) {
            if (now - lastModalSeenAt < 1_800L) return
            modalDismissedThisLive = true
            chestFlowFinished = true
        }

        // Stay on this LIVE after a reward, but if another chest badge appears,
        // start a fresh chest cycle here instead of swiping to another stream.
        if (postRewardStayUntil > now) {
            if (badgeVisible) {
                resetChestCycleOnCurrentLive()
            } else {
                return
            }
        }
        if (postRewardStayUntil != 0L && now >= postRewardStayUntil) {
            postRewardStayUntil = 0L
        }

        if (badgeVisible) {
            markChestDetected()
            lastChestSeenAt = now

            // A badge tap that did not open the dialog gets one measured retry.
            if (!modalSeenThisLive && !modalDismissedThisLive && !chestFlowFinished && badgeTapAttempts < 2 &&
                (lastBadgeTapAt == 0L || now - lastBadgeTapAt >= badgeRetryMs)) {
                val tapAccepted = tap(
                    badgePosition!!.first,
                    badgePosition.second,
                    bitmap.width,
                    bitmap.height
                )
                if (tapAccepted) {
                    badgeTapAttempts++
                    lastBadgeTapAt = now
                    lastActionAt = now
                }
                return
            }

            // Do not get stuck on a badge that is not actionable.
            if (!modalSeenThisLive && !modalDismissedThisLive && now - lastBadgeTapAt < badgeGiveUpMs) return
        }

        val dwellComplete = now - liveEnteredAt >= liveDwellMs
        val chestStillInProgress = chestDetectedThisLive &&
            !modalSeenThisLive &&
            !chestFlowFinished &&
            (lastBadgeTapAt == 0L || now - lastBadgeTapAt < badgeGiveUpMs)
        val modalStillInProgress = modalSeenThisLive &&
            !chestFlowFinished &&
            now - lastModalSeenAt < modalMaxWaitMs

        if (dwellComplete && !chestStillInProgress && !modalStillInProgress) {
            swipeToNextLive()
        }
    }

    private fun handleChestModal(bitmap: Bitmap, now: Long, visualButton: Pair<Int, Int>?) {
        chestDetectedThisLive = true
        modalSeenThisLive = true
        lastChestSeenAt = now
        lastModalSeenAt = now
        if (firstModalSeenAt == 0L) firstModalSeenAt = now

        // Dismiss the chest overlay after the reward animation has finished.
        if (modalTapUsed && !chestFlowFinished && now - lastOpenTapAt >= modalSettleMs) {
            if (!clickAccessibleDismissButton()) performGlobalAction(GLOBAL_ACTION_BACK)
            chestFlowFinished = true
            modalDismissedThisLive = true
            postRewardStayUntil = now + 30_000L
            lastActionAt = now
            return
        }

        // Do not apply the badge's six-second anti-repeat cooldown to Open/Claim.
        // Attempt the action on the first frame where TikTok exposes it as ready.
        if (!modalTapUsed) {
            val clickedSemanticButton = clickAccessibleOpenButton()
            if (clickedSemanticButton) {
                modalTapUsed = true
                openTapAttempts = 1
                prefs.edit().putInt(MainActivity.KEY_STREAMS,
                    prefs.getInt(MainActivity.KEY_STREAMS, 0) + 1).apply()
                lastOpenTapAt = now
                lastAnyTapAt = now
                lastActionAt = now
                return
            }

            // Visual fallback also has no artificial seven-second waiting period.
            if (visualButton != null) {
                val tapAccepted = tapImmediately(
                    visualButton.first, visualButton.second, bitmap.width, bitmap.height
                )
                if (tapAccepted) {
                    modalTapUsed = true
                    openTapAttempts = 1
                    prefs.edit().putInt(MainActivity.KEY_STREAMS,
                        prefs.getInt(MainActivity.KEY_STREAMS, 0) + 1).apply()
                    lastOpenTapAt = now
                    lastActionAt = now
                }
                return
            }
        }

        // A slow countdown or animation is normal. After 150 seconds, try leaving
        // the stalled dialog cleanly instead of waiting forever on the same overlay.
        if (now - firstModalSeenAt >= modalMaxWaitMs) {
            if (modalBackAttempts < 2 &&
                (lastBackAt == 0L || now - lastBackAt >= 12_000L)) {
                performGlobalAction(GLOBAL_ACTION_BACK)
                modalBackAttempts++
                lastBackAt = now
                lastActionAt = now
                return
            }
            if (modalBackAttempts >= 2 && now - lastBackAt >= 12_000L) {
                swipeToNextLive()
            }
        }
    }

    private fun clickAccessibleDismissButton(): Boolean {
        val root = findTikTokRoot() ?: return false
        return clickDismissNode(root, 0)
    }

    private fun clickDismissNode(node: AccessibilityNodeInfo, depth: Int): Boolean {
        if (depth > 12) return false
        val label = (node.text?.toString().orEmpty() + " " +
            node.contentDescription?.toString().orEmpty()).lowercase()
        val isDismiss = listOf("close", "done", "got it", "закрыть", "готово", "понятно")
            .any { label.contains(it) }
        if (isDismiss && node.isEnabled) {
            if (node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            val parent = node.parent
            if (parent != null && parent.isClickable &&
                parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            if (clickDismissNode(child, depth + 1)) return true
        }
        return false
    }

    private fun tapImmediately(x: Int, y: Int, w: Int, h: Int): Boolean {
        val now = System.currentTimeMillis()
        if (now - lastAnyTapAt < globalTapCooldownMs) return false
        val px = (x + frameOffsetX).coerceIn(1, resources.displayMetrics.widthPixels - 2).toFloat()
        val py = (y + frameOffsetY).coerceIn(1, resources.displayMetrics.heightPixels - 2).toFloat()
        val path = Path().apply { moveTo(px, py) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 65))
            .build()
        val accepted = dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                android.util.Log.d("ChestVision", "Open-button gesture completed")
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                android.util.Log.w("ChestVision", "Open-button gesture cancelled; allowing a retry")
                // A gesture can be accepted by Android and still be cancelled before completion.
                handler.post {
                    if (loopActive && modalTapUsed && !chestFlowFinished) {
                        modalTapUsed = false
                        lastOpenTapAt = 0L
                        lastActionAt = System.currentTimeMillis()
                    }
                }
            }
        }, handler)
        if (accepted) lastAnyTapAt = now
        return accepted
    }

    private fun markChestDetected() {
        if (chestDetectedThisLive) return
        chestDetectedThisLive = true
        prefs.edit().putInt(MainActivity.KEY_CLAIMS,
            prefs.getInt(MainActivity.KEY_CLAIMS, 0) + 1).apply()
    }

    private fun accessibilityTextContains(terms: List<String>): Boolean {
        val root = findTikTokRoot() ?: return false
        return nodeTreeContains(root, terms, 0)
    }

    private fun nodeTreeContains(
        node: AccessibilityNodeInfo,
        terms: List<String>,
        depth: Int
    ): Boolean {
        if (depth > 12) return false
        val text = (node.text?.toString().orEmpty() + " " +
            node.contentDescription?.toString().orEmpty()).lowercase()
        if (terms.any { text.contains(it) }) return true
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            if (nodeTreeContains(child, terms, depth + 1)) return true
        }
        return false
    }

    private fun clickAccessibleOpenButton(): Boolean {
        val root = findTikTokRoot() ?: return false
        return clickOpenNode(root, 0)
    }

    private fun clickOpenNode(node: AccessibilityNodeInfo, depth: Int): Boolean {
        if (depth > 12) return false
        val label = (node.text?.toString().orEmpty() + " " +
            node.contentDescription?.toString().orEmpty()).lowercase()
        val isOpenAction = listOf("open", "claim", "collect", "открыть", "забрать", "получить")
            .any { label.contains(it) }
        val looksLikeCountdown = Regex("""\d""").containsMatchIn(label) ||
            listOf(" in ", "через", "секунд", "seconds", "loading", "ожидан")
                .any { label.contains(it) }
        val nodeBounds = Rect()
        node.getBoundsInScreen(nodeBounds)
        val window = activeTikTokBounds
        val centerX = nodeBounds.centerX()
        val centerY = nodeBounds.centerY()
        val insideChestDialog = nodeBounds.width() > 0 && nodeBounds.height() > 0 &&
            centerX in (window.left + window.width() * 0.12f).toInt()..
                (window.left + window.width() * 0.88f).toInt() &&
            centerY in (window.top + window.height() * 0.38f).toInt()..
                (window.top + window.height() * 0.92f).toInt()
        if (isOpenAction && !looksLikeCountdown && node.isEnabled && insideChestDialog) {
            if (node.isClickable && node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            val parent = node.parent
            if (parent != null && parent.isClickable) {
                val parentBounds = Rect()
                parent.getBoundsInScreen(parentBounds)
                val parentInsideDialog = parentBounds.width() > 0 &&
                    parentBounds.centerX() in (window.left + window.width() * 0.12f).toInt()..
                        (window.left + window.width() * 0.88f).toInt() &&
                    parentBounds.centerY() in (window.top + window.height() * 0.38f).toInt()..
                        (window.top + window.height() * 0.92f).toInt()
                if (parentInsideDialog &&
                    parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            }
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            if (clickOpenNode(child, depth + 1)) return true
        }
        return false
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
            Color.colorToHSV(framePixels[y * w + x], hsv)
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
        val detection = ChestVisionEngine.detectReadyButton(b, framePixels)
        if (detection != null) {
            android.util.Log.i(
                "ChestVision",
                "Ready-button candidate confidence=${"%.2f".format(detection.confidence)} " +
                    "color=${"%.2f".format(detection.colorRatio)} " +
                    "box=${detection.width}x${detection.height} at ${detection.centerX},${detection.centerY}"
            )
            prefs.edit()
                .putFloat("last_vision_confidence", detection.confidence)
                .putString("last_vision_candidate", "${detection.centerX},${detection.centerY}")
                .apply()
            return Pair(detection.centerX, detection.centerY)
        }
        prefs.edit().putFloat("last_vision_confidence", 0f).apply()
        return null
    }

    private fun findChestBadge(b: Bitmap): Pair<Int, Int>? {
        val w = b.width
        val h = b.height
        // Search the whole upper overlay band because event banners shift the badge.
        val boxW = (w * 0.13f).toInt().coerceAtLeast(24)
        val boxH = (h * 0.08f).toInt().coerceAtLeast(24)
        val hsv = FloatArray(3)
        var best: Pair<Int, Int>? = null
        var bestScore = 0f
        // Coarse full-band sweep: fewer overlapping windows keep CPU use low on entry phones.
        // The badge is still searched across the whole upper overlay band.
        val stepX = (w * 0.035f).toInt().coerceAtLeast(8)
        val stepY = (h * 0.03f).toInt().coerceAtLeast(8)
        var x = (w * 0.01f).toInt()
        while (x + boxW < w) {
            var y = (h * 0.08f).toInt()
            while (y + boxH < (h * 0.32f).toInt()) {
                var red = 0
                var gold = 0
                var total = 0
                val sx = (boxW / 20).coerceAtLeast(2)
                val sy = (boxH / 14).coerceAtLeast(2)
                var py = y
                while (py < y + boxH) {
                    var px = x
                    while (px < x + boxW) {
                        Color.colorToHSV(framePixels[py * w + px], hsv)
                        total++
                        if (hsv[1] > 0.48f && hsv[2] > 0.48f &&
                            (hsv[0] in 330f..359f || hsv[0] in 0f..12f)) red++
                        if (hsv[1] > 0.35f && hsv[2] > 0.62f &&
                            hsv[0] in 30f..62f) gold++
                        px += sx
                    }
                    py += sy
                }
                val rr = red.toFloat() / total
                val gr = gold.toFloat() / total
                if (rr > 0.075f && gr > 0.06f && rr + gr > bestScore) {
                    bestScore = rr + gr
                    best = Pair(x + boxW / 2, y + boxH / 2)
                }
                y += stepY
            }
            x += stepX
        }
        return best
    }

    private fun tap(x: Int, y: Int, w: Int, h: Int): Boolean {
        val now = System.currentTimeMillis()
        if (now - lastAnyTapAt < globalTapCooldownMs) return false
        val px = (x + frameOffsetX).coerceIn(1, resources.displayMetrics.widthPixels - 2).toFloat()
        val py = (y + frameOffsetY).coerceIn(1, resources.displayMetrics.heightPixels - 2).toFloat()
        val path = Path().apply { moveTo(px, py) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 75))
            .build()
        val accepted = dispatchGesture(gesture, null, null)
        if (accepted) lastAnyTapAt = now
        return accepted
    }

    private fun swipeToNextLive() {
        val now = System.currentTimeMillis()
        if (swipeInProgress || now - lastSwipeAt < swipeCooldownMs) return
        val bounds = activeTikTokBounds
        if (bounds.width() < 100 || bounds.height() < 100) return
        val x = bounds.left + bounds.width() * 0.5f
        val path = Path().apply {
            moveTo(x, bounds.top + bounds.height() * 0.82f)
            lineTo(x, bounds.top + bounds.height() * 0.24f)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 420))
            .build()
        swipeInProgress = true
        lastSwipeAt = now
        lastActionAt = now
        val accepted = dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                resetLiveState()
                swipeInProgress = false
            }

            override fun onCancelled(gestureDescription: GestureDescription?) {
                lastActionAt = System.currentTimeMillis()
                swipeInProgress = false
            }
        }, null)
        if (!accepted) swipeInProgress = false
    }

    private fun resetChestCycleOnCurrentLive() {
        // Preserve liveEnteredAt: this is another chest on the same stream.
        postRewardStayUntil = 0L
        lastChestSeenAt = 0L
        lastBadgeTapAt = 0L
        firstModalSeenAt = 0L
        lastModalSeenAt = 0L
        lastOpenTapAt = 0L
        badgeTapAttempts = 0
        openTapAttempts = 0
        modalTapUsed = false
        modalBackAttempts = 0
        lastBackAt = 0L
        chestDetectedThisLive = false
        modalSeenThisLive = false
        chestFlowFinished = false
        modalDismissedThisLive = false
    }

    private fun resetLiveState() {
        val now = System.currentTimeMillis()
        swipeInProgress = false
        liveEnteredAt = now
        lastActionAt = now
        lastChestSeenAt = 0L
        lastBadgeTapAt = 0L
        firstModalSeenAt = 0L
        lastModalSeenAt = 0L
        lastOpenTapAt = 0L
        badgeTapAttempts = 0
        openTapAttempts = 0
        modalTapUsed = false
        modalBackAttempts = 0
        lastBackAt = 0L
        chestDetectedThisLive = false
        modalSeenThisLive = false
        chestFlowFinished = false
        modalDismissedThisLive = false
        postRewardStayUntil = 0L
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
