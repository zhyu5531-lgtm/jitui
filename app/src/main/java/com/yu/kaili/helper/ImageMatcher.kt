package com.yu.kaili.helper

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class MatchResult(val x: Int, val y: Int, val score: Double, val matched: Boolean = true)

class ImageMatcher(private val context: Context) {

    private val templateCache = mutableMapOf<String, Bitmap>()

    fun loadTemplate(fileName: String): Bitmap? {
        templateCache[fileName]?.let { return it }
        return try {
            context.assets.open("templates/$fileName").use { stream ->
                BitmapFactory.decodeStream(stream)?.also {
                    templateCache[fileName] = it
                }
            }
        } catch (e: Exception) {
            null
        }
    }

    fun findTemplate(
        screen: Bitmap,
        tplName: String,
        baseScreenW: Int = 1440,
        limitArea: String? = null,
        threshold: Double = 0.80,
        anchorH: AnchorH = AnchorH.CENTER,
        anchorV: AnchorV = AnchorV.CENTER,
        extraWideScales: Boolean = false
    ): MatchResult? {
        val detail = findTemplateDetailed(screen, tplName, baseScreenW, limitArea, threshold, anchorH, anchorV, extraWideScales)
        return if (detail != null && detail.matched) detail else null
    }

    fun findTemplateDetailed(
        screen: Bitmap,
        tplName: String,
        baseScreenW: Int = 1440,
        limitArea: String? = null,
        threshold: Double = 0.80,
        anchorH: AnchorH = AnchorH.CENTER,
        anchorV: AnchorV = AnchorV.CENTER,
        extraWideScales: Boolean = false
    ): MatchResult? {
        val rawTpl = loadTemplate(tplName) ?: return null
        val screenW = screen.width
        val screenH = screen.height
        val baseScale = ScreenAdapter.uiScale(screenW, screenH) * (1440.0 / baseScreenW.toDouble())

        val rect = ScreenAdapter.mapPercentRect(limitArea, screenW, screenH, anchorH, anchorV, baseExpandPercent = 1.5)
        val rx = rect[0]
        val ry = rect[1]
        val rw = rect[2]
        val rh = rect[3]

        val roiPixels = IntArray(rw * rh)
        screen.getPixels(roiPixels, 0, rw, rx, ry, rw, rh)

        val scales = if (extraWideScales) {
            listOf(baseScale, baseScale * 0.88, baseScale * 1.12, baseScale * 0.75, baseScale * 1.28, baseScale * 1.45, baseScale * 0.62)
        } else {
            listOf(baseScale, baseScale * 0.94, baseScale * 1.06, baseScale * 0.88, baseScale * 1.12)
        }
        val effectiveThreshold = if (min(screenW, screenH) <= 900) (threshold - 0.03).coerceAtLeast(0.65) else threshold
        val coarseStride = if (min(screenW, screenH) < 1000) 2 else 3
        var bestOverall: MatchResult? = null

        for (sc in scales) {
            val tplW = max(8, (rawTpl.width * sc).roundToInt())
            val tplH = max(8, (rawTpl.height * sc).roundToInt())
            if (rw < tplW || rh < tplH) continue

            val tpl = if (abs(sc - 1.0) > 0.02) {
                Bitmap.createScaledBitmap(rawTpl, tplW, tplH, true)
            } else {
                rawTpl
            }

            val res = matchSingleScaleZncc(roiPixels, rw, rh, rx, ry, tpl, effectiveThreshold, coarseStride)
            if (tpl !== rawTpl) tpl.recycle()

            if (res != null) {
                if (bestOverall == null || res.score > bestOverall.score) {
                    bestOverall = res
                }
                if (res.matched) return res
            }
        }
        return bestOverall
    }

    private fun matchSingleScaleZncc(
        roiPixels: IntArray, rw: Int, rh: Int, rx: Int, ry: Int,
        tpl: Bitmap, threshold: Double, coarseStride: Int = 3
    ): MatchResult? {
        val tw = tpl.width
        val th = tpl.height
        val tplPixels = IntArray(tw * th)
        tpl.getPixels(tplPixels, 0, tw, 0, 0, tw, th)

        val sampleStep = max(2, min(tw, th) / 10)
        var bestCoarseScore = -1.0
        var bestCoarseX = 0
        var bestCoarseY = 0

        val maxDx = rw - tw
        val maxDy = rh - th

        var dy = 0
        while (dy <= maxDy) {
            var dx = 0
            while (dx <= maxDx) {
                val score = computeZnccScore(roiPixels, rw, dx, dy, tplPixels, tw, th, sampleStep)
                if (score > bestCoarseScore) {
                    bestCoarseScore = score
                    bestCoarseX = dx
                    bestCoarseY = dy
                }
                dx += coarseStride
            }
            dy += coarseStride
        }

        var bestFineScore = bestCoarseScore
        var bestFineX = bestCoarseX
        var bestFineY = bestCoarseY
        val fineStep = max(1, sampleStep / 2)

        for (fy in max(0, bestCoarseY - 3)..min(maxDy, bestCoarseY + 3)) {
            for (fx in max(0, bestCoarseX - 3)..min(maxDx, bestCoarseX + 3)) {
                val score = computeZnccScore(roiPixels, rw, fx, fy, tplPixels, tw, th, fineStep)
                if (score > bestFineScore) {
                    bestFineScore = score
                    bestFineX = fx
                    bestFineY = fy
                }
            }
        }

        val cx = rx + bestFineX + tw / 2
        val cy = ry + bestFineY + th / 2
        return MatchResult(cx, cy, bestFineScore, bestFineScore >= threshold)
    }

    private fun computeZnccScore(
        roi: IntArray, roiStride: Int,
        startX: Int, startY: Int,
        tpl: IntArray, tw: Int, th: Int,
        step: Int
    ): Double {
        var sumR = 0.0
        var sumT = 0.0
        var sumRR = 0.0
        var sumTT = 0.0
        var sumRT = 0.0
        var colorDiffSum = 0L
        var n = 0

        var y = 0
        while (y < th) {
            val roiRow = (startY + y) * roiStride + startX
            val tplRow = y * tw
            var x = 0
            while (x < tw) {
                val c1 = roi[roiRow + x]
                val c2 = tpl[tplRow + x]

                val r1 = (c1 shr 16) and 0xFF
                val g1 = (c1 shr 8) and 0xFF
                val b1 = c1 and 0xFF

                val r2 = (c2 shr 16) and 0xFF
                val g2 = (c2 shr 8) and 0xFF
                val b2 = c2 and 0xFF

                val l1 = 0.299 * r1 + 0.587 * g1 + 0.114 * b1
                val l2 = 0.299 * r2 + 0.587 * g2 + 0.114 * b2

                sumR += l1
                sumT += l2
                sumRR += l1 * l1
                sumTT += l2 * l2
                sumRT += l1 * l2

                colorDiffSum += abs(r1 - r2) + abs(g1 - g2) + abs(b1 - b2)
                n++
                x += step
            }
            y += step
        }

        if (n < 4) return 0.0
        val meanR = sumR / n
        val meanT = sumT / n
        val varR = sumRR - n * meanR * meanR
        val varT = sumTT - n * meanT * meanT

        if (varR < 15.0 * n || varT < 15.0 * n) return 0.0

        val cov = sumRT - n * meanR * meanT
        val zncc = (cov / sqrt(varR * varT)).coerceIn(0.0, 1.0)
        val colorSim = (1.0 - colorDiffSum.toDouble() / (n * 765.0)).coerceIn(0.0, 1.0)
        return 0.70 * zncc + 0.30 * colorSim
    }

    fun checkColorInRegion(
        screen: Bitmap,
        limitArea: String,
        targetHex: String = "#5691cb",
        similarPercent: Int = 72,
        anchorH: AnchorH = AnchorH.CENTER,
        anchorV: AnchorV = AnchorV.CENTER
    ): Boolean {
        val targetColor = try { Color.parseColor(targetHex) } catch (_: Exception) { Color.parseColor("#5691cb") }
        val tr = Color.red(targetColor)
        val tg = Color.green(targetColor)
        val tb = Color.blue(targetColor)
        val maxAllowedDiff = ((100 - similarPercent) / 100.0 * 255.0).roundToInt()

        val rect = ScreenAdapter.mapPercentRect(limitArea, screen.width, screen.height, anchorH, anchorV, baseExpandPercent = 1.5)
        val pixels = IntArray(rect[2] * rect[3])
        screen.getPixels(pixels, 0, rect[2], rect[0], rect[1], rect[2], rect[3])
        for (i in pixels.indices step 2) {
            val c = pixels[i]
            if (abs(Color.red(c) - tr) <= maxAllowedDiff &&
                abs(Color.green(c) - tg) <= maxAllowedDiff &&
                abs(Color.blue(c) - tb) <= maxAllowedDiff
            ) {
                return true
            }
        }
        return false
    }

    fun findColorCenterInRegion(
        screen: Bitmap,
        limitArea: String,
        targetHex: String = "#5691cb",
        similarPercent: Int = 65,
        anchorH: AnchorH = AnchorH.CENTER,
        anchorV: AnchorV = AnchorV.CENTER,
        strictBlueGuard: Boolean = true,
        minAreaRatio: Double = 0.012
    ): MatchResult? {
        val targetColor = try { Color.parseColor(targetHex) } catch (_: Exception) { Color.parseColor("#5691cb") }
        val tr = Color.red(targetColor)
        val tg = Color.green(targetColor)
        val tb = Color.blue(targetColor)
        val maxAllowedDiff = ((100 - similarPercent.coerceIn(45, 95)) / 100.0 * 255.0).roundToInt()
        val enforceBlue = strictBlueGuard && (tb > tr + 25)

        val rect = ScreenAdapter.mapPercentRect(limitArea, screen.width, screen.height, anchorH, anchorV, baseExpandPercent = 1.0)
        val rx = rect[0]
        val ry = rect[1]
        val rw = rect[2]
        val rh = rect[3]
        if (rw < 8 || rh < 8) return null

        val pixels = IntArray(rw * rh)
        screen.getPixels(pixels, 0, rw, rx, ry, rw, rh)

        var matchCount = 0L
        var totalSamples = 0L
        var sumX = 0L
        var sumY = 0L

        var y = 0
        while (y < rh) {
            val rowOffset = y * rw
            var x = 0
            while (x < rw) {
                totalSamples++
                val c = pixels[rowOffset + x]
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                val nearTarget = abs(r - tr) <= maxAllowedDiff &&
                    abs(g - tg) <= maxAllowedDiff &&
                    abs(b - tb) <= maxAllowedDiff
                val passBlueGuard = !enforceBlue || (b - r >= 35 && b - g >= 15 && b >= 140)
                if (nearTarget && passBlueGuard) {
                    matchCount++
                    sumX += (rx + x)
                    sumY += (ry + y)
                }
                x += 2
            }
            y += 2
        }

        val ratio = matchCount.toDouble() / max(1L, totalSamples).toDouble()
        val matched = ratio >= minAreaRatio && matchCount >= 40L
        return if (matchCount > 0L) {
            MatchResult((sumX / matchCount).toInt(), (sumY / matchCount).toInt(), ratio, matched)
        } else {
            MatchResult(rx + rw / 2, ry + rh / 2, 0.0, false)
        }
    }

    fun blueRatioAroundPoint(
        screen: Bitmap,
        cx: Int,
        cy: Int,
        targetHex: String = "#5691cb",
        similarPercent: Int = 65,
        strictBlueGuard: Boolean = true
    ): Double {
        val targetColor = try { Color.parseColor(targetHex) } catch (_: Exception) { Color.parseColor("#5691cb") }
        val tr = Color.red(targetColor)
        val tg = Color.green(targetColor)
        val tb = Color.blue(targetColor)
        val maxAllowedDiff = ((100 - similarPercent.coerceIn(45, 95)) / 100.0 * 255.0).roundToInt()
        val enforceBlue = strictBlueGuard && (tb > tr + 25)

        val scale = ScreenAdapter.uiScale(screen.width, screen.height)
        val radX = max(28, (120.0 * scale).roundToInt())
        val radY = max(16, (45.0 * scale).roundToInt())
        val rx = (cx - radX).coerceIn(0, screen.width - 1)
        val ry = (cy - radY).coerceIn(0, screen.height - 1)
        val rw = ((cx + radX).coerceIn(0, screen.width) - rx).coerceAtLeast(1)
        val rh = ((cy + radY).coerceIn(0, screen.height) - ry).coerceAtLeast(1)

        val pixels = IntArray(rw * rh)
        screen.getPixels(pixels, 0, rw, rx, ry, rw, rh)
        var matchCount = 0
        var total = 0
        var i = 0
        while (i < pixels.size) {
            total++
            val c = pixels[i]
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            val nearTarget = abs(r - tr) <= maxAllowedDiff &&
                abs(g - tg) <= maxAllowedDiff &&
                abs(b - tb) <= maxAllowedDiff
            val passBlueGuard = !enforceBlue || (b - r >= 35 && b - g >= 15 && b >= 140)
            if (nearTarget && passBlueGuard) matchCount++
            i += 2
        }
        return if (total > 0) matchCount.toDouble() / total.toDouble() else 0.0
    }
}
