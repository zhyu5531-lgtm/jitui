package com.yu.kaili.helper

import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

enum class AnchorH { LEFT, CENTER, RIGHT }
enum class AnchorV { TOP, CENTER, BOTTOM }

object ScreenAdapter {
    const val BASE_W = 1440.0
    const val BASE_H = 2560.0

    fun uiScale(screenW: Int, screenH: Int): Double {
        return min(screenW.toDouble() / BASE_W, screenH.toDouble() / BASE_H)
    }

    fun mapPoint(
        baseX: Double,
        baseY: Double,
        screenW: Int,
        screenH: Int,
        anchorH: AnchorH = AnchorH.CENTER,
        anchorV: AnchorV = AnchorV.CENTER
    ): Pair<Int, Int> {
        val scale = uiScale(screenW, screenH)
        val refW = BASE_W * scale
        val refH = BASE_H * scale
        val extraX = (screenW - refW).coerceAtLeast(0.0)
        val extraY = (screenH - refH).coerceAtLeast(0.0)

        val offX = when (anchorH) {
            AnchorH.LEFT -> 0.0
            AnchorH.CENTER -> extraX / 2.0
            AnchorH.RIGHT -> extraX
        }
        val offY = when (anchorV) {
            AnchorV.TOP -> 0.0
            AnchorV.CENTER -> extraY / 2.0
            AnchorV.BOTTOM -> extraY
        }

        val x = (offX + baseX * scale).roundToInt().coerceIn(0, (screenW - 1).coerceAtLeast(0))
        val y = (offY + baseY * scale).roundToInt().coerceIn(0, (screenH - 1).coerceAtLeast(0))
        return Pair(x, y)
    }

    fun mapPercentRect(
        limitStr: String?,
        screenW: Int,
        screenH: Int,
        anchorH: AnchorH = AnchorH.CENTER,
        anchorV: AnchorV = AnchorV.CENTER,
        baseExpandPercent: Double = 1.5
    ): IntArray {
        if (limitStr.isNullOrBlank()) return intArrayOf(0, 0, screenW, screenH)
        val parts = limitStr.trim().split(Regex("\\s+"))
        if (parts.size < 4) return intArrayOf(0, 0, screenW, screenH)

        val p0 = parts[0].replace("%", "").toDoubleOrNull() ?: 0.0
        val p1 = parts[1].replace("%", "").toDoubleOrNull() ?: 0.0
        val p2 = parts[2].replace("%", "").toDoubleOrNull() ?: 100.0
        val p3 = parts[3].replace("%", "").toDoubleOrNull() ?: 100.0

        val scale = uiScale(screenW, screenH)
        val refW = BASE_W * scale
        val refH = BASE_H * scale
        val extraX = (screenW - refW).coerceAtLeast(0.0)
        val extraY = (screenH - refH).coerceAtLeast(0.0)

        val aspectRatio = screenH.toDouble() / screenW.toDouble().coerceAtLeast(1.0)
        val isNon16x9 = abs(aspectRatio - (16.0 / 9.0)) > 0.08
        val expand = if (isNon16x9) baseExpandPercent + 1.5 else baseExpandPercent

        val offX = when (anchorH) {
            AnchorH.LEFT -> 0.0
            AnchorH.CENTER -> extraX / 2.0
            AnchorH.RIGHT -> extraX
        }
        val offY = when (anchorV) {
            AnchorV.TOP -> 0.0
            AnchorV.CENTER -> extraY / 2.0
            AnchorV.BOTTOM -> extraY
        }

        val ep0 = (p0 - expand).coerceAtLeast(0.0)
        val ep1 = (p1 - expand).coerceAtLeast(0.0)
        val ep2 = (p2 + expand).coerceAtMost(100.0)
        val ep3 = (p3 + expand).coerceAtMost(100.0)

        val x1 = (offX + ep0 / 100.0 * refW).roundToInt().coerceIn(0, screenW - 1)
        val y1 = (offY + ep1 / 100.0 * refH).roundToInt().coerceIn(0, screenH - 1)
        val x2 = (offX + ep2 / 100.0 * refW).roundToInt().coerceIn(x1 + 1, screenW)
        val y2 = (offY + ep3 / 100.0 * refH).roundToInt().coerceIn(y1 + 1, screenH)
        return intArrayOf(x1, y1, x2 - x1, y2 - y1)
    }
}
