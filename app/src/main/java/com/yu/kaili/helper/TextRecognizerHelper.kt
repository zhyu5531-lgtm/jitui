package com.yu.kaili.helper

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.math.roundToInt

data class TextMatch(val x: Int, val y: Int, val matchedText: String)

class TextRecognizerHelper {

    private val recognizer = TextRecognition.getClient(
        ChineseTextRecognizerOptions.Builder().build()
    )

    suspend fun findTextInRegion(
        screen: Bitmap,
        targetText: String,
        limitArea: String?,
        anchorH: AnchorH = AnchorH.CENTER,
        anchorV: AnchorV = AnchorV.CENTER
    ): TextMatch? {
        val screenW = screen.width
        val screenH = screen.height
        val rect = ScreenAdapter.mapPercentRect(limitArea, screenW, screenH, anchorH, anchorV, baseExpandPercent = 1.5)
        val rx = rect[0]
        val ry = rect[1]
        val rw = rect[2]
        val rh = rect[3]
        if (rw < 10 || rh < 10) return null

        val cropped = Bitmap.createBitmap(screen, rx, ry, rw, rh)
        // 低分辨率（720P/1080P）自动放大到 2K 等效清晰度再识别，大幅提升小字/描边字识别率
        val uiScale = ScreenAdapter.uiScale(screenW, screenH).toFloat()
        val upscale = if (uiScale < 0.95f) (1.0f / uiScale).coerceAtMost(2.5f) else 1.0f
        val ocrBitmap = if (upscale > 1.05f) {
            Bitmap.createScaledBitmap(
                cropped,
                (rw * upscale).roundToInt().coerceAtLeast(16),
                (rh * upscale).roundToInt().coerceAtLeast(16),
                true
            )
        } else {
            cropped
        }

        val inputImage = InputImage.fromBitmap(ocrBitmap, 0)

        return try {
            suspendCancellableCoroutine { cont ->
                recognizer.process(inputImage)
                    .addOnSuccessListener { visionText ->
                        var found: TextMatch? = null
                        for (block in visionText.textBlocks) {
                            for (line in block.lines) {
                                val normalized = line.text.replace(" ", "")
                                if (normalized.contains(targetText)) {
                                    val box = line.boundingBox
                                    if (box != null) {
                                        found = TextMatch(
                                            x = rx + (box.centerX() / upscale).roundToInt(),
                                            y = ry + (box.centerY() / upscale).roundToInt(),
                                            matchedText = line.text
                                        )
                                        break
                                    }
                                }
                            }
                            if (found != null) break
                        }
                        if (cont.isActive) cont.resume(found)
                    }
                    .addOnFailureListener {
                        if (cont.isActive) cont.resume(null)
                    }
            }
        } finally {
            if (ocrBitmap !== cropped) ocrBitmap.recycle()
            cropped.recycle()
        }
    }

    suspend fun findMultiplierTextInRegion(
        screen: Bitmap,
        keyword: String,
        limitArea: String?,
        anchorH: AnchorH = AnchorH.CENTER,
        anchorV: AnchorV = AnchorV.CENTER
    ): TextMatch? {
        val screenW = screen.width
        val screenH = screen.height
        val rect = ScreenAdapter.mapPercentRect(limitArea, screenW, screenH, anchorH, anchorV, baseExpandPercent = 1.5)
        val rx = rect[0]
        val ry = rect[1]
        val rw = rect[2]
        val rh = rect[3]
        if (rw < 10 || rh < 10) return null

        val cropped = Bitmap.createBitmap(screen, rx, ry, rw, rh)
        val uiScale = ScreenAdapter.uiScale(screenW, screenH).toFloat()
        val upscale = if (uiScale < 0.95f) (1.0f / uiScale).coerceAtMost(2.5f) else 1.0f
        val ocrBitmap = if (upscale > 1.05f) {
            Bitmap.createScaledBitmap(
                cropped,
                (rw * upscale).roundToInt().coerceAtLeast(16),
                (rh * upscale).roundToInt().coerceAtLeast(16),
                true
            )
        } else {
            cropped
        }

        val inputImage = InputImage.fromBitmap(ocrBitmap, 0)
        val kw = keyword.trim().lowercase()
        val multRegex = Regex("[x×*]\\d+")

        return try {
            suspendCancellableCoroutine { cont ->
                recognizer.process(inputImage)
                    .addOnSuccessListener { visionText ->
                        var found: TextMatch? = null
                        for (block in visionText.textBlocks) {
                            for (line in block.lines) {
                                val normalized = line.text.replace(" ", "").lowercase()
                                val isMatch = if (kw.isEmpty() || kw == "x" || kw == "x1" || kw == "×") {
                                    multRegex.containsMatchIn(normalized)
                                } else {
                                    normalized.contains(kw) || (kw.startsWith("x") && multRegex.containsMatchIn(normalized))
                                }
                                if (isMatch) {
                                    val box = line.boundingBox
                                    if (box != null) {
                                        found = TextMatch(
                                            x = rx + (box.centerX() / upscale).roundToInt(),
                                            y = ry + (box.centerY() / upscale).roundToInt(),
                                            matchedText = line.text
                                        )
                                        break
                                    }
                                }
                            }
                            if (found != null) break
                        }
                        if (cont.isActive) cont.resume(found)
                    }
                    .addOnFailureListener {
                        if (cont.isActive) cont.resume(null)
                    }
            }
        } finally {
            if (ocrBitmap !== cropped) ocrBitmap.recycle()
            cropped.recycle()
        }
    }

    suspend fun findAllTextMatchesInRegion(
        screen: Bitmap,
        targetText: String,
        excludeText: String? = null,
        limitArea: String?,
        anchorH: AnchorH = AnchorH.CENTER,
        anchorV: AnchorV = AnchorV.CENTER
    ): List<TextMatch> {
        val screenW = screen.width
        val screenH = screen.height
        val rect = ScreenAdapter.mapPercentRect(limitArea, screenW, screenH, anchorH, anchorV, baseExpandPercent = 1.5)
        val rx = rect[0]
        val ry = rect[1]
        val rw = rect[2]
        val rh = rect[3]
        if (rw < 10 || rh < 10) return emptyList()

        val cropped = Bitmap.createBitmap(screen, rx, ry, rw, rh)
        val uiScale = ScreenAdapter.uiScale(screenW, screenH).toFloat()
        val upscale = if (uiScale < 0.95f) (1.0f / uiScale).coerceAtMost(2.5f) else 1.0f
        val ocrBitmap = if (upscale > 1.05f) {
            Bitmap.createScaledBitmap(
                cropped,
                (rw * upscale).roundToInt().coerceAtLeast(16),
                (rh * upscale).roundToInt().coerceAtLeast(16),
                true
            )
        } else {
            cropped
        }

        val inputImage = InputImage.fromBitmap(ocrBitmap, 0)
        return try {
            suspendCancellableCoroutine { cont ->
                recognizer.process(inputImage)
                    .addOnSuccessListener { visionText ->
                        val results = mutableListOf<TextMatch>()
                        for (block in visionText.textBlocks) {
                            for (line in block.lines) {
                                val normalized = line.text.replace(" ", "")
                                val hasTarget = normalized.contains(targetText)
                                val hasExclude = !excludeText.isNullOrEmpty() && normalized.contains(excludeText)
                                if (hasTarget && !hasExclude) {
                                    val box = line.boundingBox
                                    if (box != null) {
                                        results.add(
                                            TextMatch(
                                                x = rx + (box.centerX() / upscale).roundToInt(),
                                                y = ry + (box.centerY() / upscale).roundToInt(),
                                                matchedText = line.text
                                            )
                                        )
                                    }
                                }
                            }
                        }
                        if (cont.isActive) cont.resume(results)
                    }
                    .addOnFailureListener {
                        if (cont.isActive) cont.resume(emptyList())
                    }
            }
        } finally {
            if (ocrBitmap !== cropped) ocrBitmap.recycle()
            cropped.recycle()
        }
    }
}
