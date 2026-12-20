package com.gorilla.livechesthunter

import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * On-device adaptive visual detector for the ready chest action.
 *
 * This is deterministic computer vision, not a trained neural network.
 * It scores multi-scale candidate button regions using color density,
 * horizontal coverage, size and expected dialog position.
 */
internal object ChestVisionEngine {
    data class Detection(
        val centerX: Int,
        val centerY: Int,
        val confidence: Float,
        val colorRatio: Float,
        val width: Int,
        val height: Int
    )

    fun detectReadyButton(bitmap: Bitmap, pixelBuffer: IntArray? = null): Detection? {
        val width = bitmap.width
        val height = bitmap.height
        if (width < 120 || height < 240) return null

        // Reuse the service's frame buffer when available to avoid a second full-size copy.
        val expectedPixels = width * height
        val pixels = pixelBuffer?.takeIf { it.size == expectedPixels } ?: IntArray(expectedPixels)
        if (pixelBuffer !== pixels) {
            bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        }
        // Downsample into a compact binary mask to keep inference inexpensive.
        val sampleStep = max(3, min(width, height) / 320)
        val gridW = (width + sampleStep - 1) / sampleStep
        val gridH = (height + sampleStep - 1) / sampleStep
        val prefixStride = gridW + 1
        val prefix = IntArray((gridW + 1) * (gridH + 1))
        val hsv = FloatArray(3)

        for (gy in 0 until gridH) {
            var rowCount = 0
            val py = min(height - 1, gy * sampleStep + sampleStep / 2)
            for (gx in 0 until gridW) {
                val px = min(width - 1, gx * sampleStep + sampleStep / 2)
                Color.colorToHSV(pixels[py * width + px], hsv)
                val readyColor = hsv[1] >= 0.48f && hsv[2] >= 0.48f &&
                    (hsv[0] in 0f..24f || hsv[0] in 320f..360f)
                if (readyColor) rowCount++
                prefix[(gy + 1) * prefixStride + gx + 1] =
                    prefix[gy * prefixStride + gx + 1] + rowCount
            }
        }

        fun area(x0: Int, y0: Int, x1: Int, y1: Int): Int {
            val a = prefix[y0 * prefixStride + x0]
            val b = prefix[y0 * prefixStride + x1]
            val c = prefix[y1 * prefixStride + x0]
            val d = prefix[y1 * prefixStride + x1]
            return d - b - c + a
        }

        val minX = (gridW * 0.08f).toInt().coerceAtLeast(0)
        val maxX = (gridW * 0.92f).toInt().coerceAtMost(gridW)
        val minY = (gridH * 0.48f).toInt().coerceAtLeast(0)
        val maxY = (gridH * 0.92f).toInt().coerceAtMost(gridH)

        val widthScales = floatArrayOf(0.22f, 0.30f, 0.40f, 0.50f, 0.60f, 0.70f)
        val heightScales = floatArrayOf(0.035f, 0.05f, 0.065f, 0.08f, 0.095f)
        var best: Detection? = null
        var bestScore = 0f

        for (widthScale in widthScales) {
            val boxW = (gridW * widthScale).toInt().coerceAtLeast(8)
            if (boxW > maxX - minX) continue
            for (heightScale in heightScales) {
                val boxH = (gridH * heightScale).toInt().coerceAtLeast(4)
                if (boxH > maxY - minY) continue
                val stepX = max(2, boxW / 4)
                val stepY = max(1, boxH / 2)
                var y = minY
                while (y + boxH <= maxY) {
                    var x = minX
                    while (x + boxW <= maxX) {
                        val total = boxW * boxH
                        val redCount = area(x, y, x + boxW, y + boxH)
                        val ratio = redCount.toFloat() / total

                        // Require color across multiple horizontal bands, not a tiny red icon.
                        val bandH = max(1, boxH / 3)
                        var coveredBands = 0
                        for (band in 0..2) {
                            val by0 = y + band * bandH
                            val by1 = if (band == 2) y + boxH else min(y + boxH, by0 + bandH)
                            if (area(x, by0, x + boxW, by1).toFloat() /
                                (boxW * (by1 - by0)) >= 0.22f) {
                                coveredBands++
                            }
                        }

                        if (ratio >= 0.43f && coveredBands >= 2) {
                            val centerY = (y + boxH / 2f) / gridH
                            val verticalFit = (1f - abs(centerY - 0.70f) * 0.45f)
                                .coerceIn(0.65f, 1f)
                            val sizeFit = (0.82f + 0.18f *
                                (widthScale / 0.50f).coerceIn(0f, 1f))
                            val bandFit = 0.88f + coveredBands * 0.04f
                            val confidence = (ratio * verticalFit * sizeFit * bandFit)
                                .coerceIn(0f, 1f)

                            if (confidence > bestScore) {
                                bestScore = confidence
                                val centerGridX = x + boxW / 2
                                val centerGridY = y + boxH / 2
                                best = Detection(
                                    centerX = min(width - 1, centerGridX * sampleStep + sampleStep / 2),
                                    centerY = min(height - 1, centerGridY * sampleStep + sampleStep / 2),
                                    confidence = confidence,
                                    colorRatio = ratio,
                                    width = boxW * sampleStep,
                                    height = boxH * sampleStep
                                )
                            }
                        }
                        x += stepX
                    }
                    y += stepY
                }
            }
        }

        return best?.takeIf { it.confidence >= 0.40f }
    }
}
