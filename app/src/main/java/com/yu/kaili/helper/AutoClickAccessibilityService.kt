package com.yu.kaili.helper

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.view.accessibility.AccessibilityEvent
import kotlin.random.Random

class AutoClickAccessibilityService : AccessibilityService() {

    companion object {
        var instance: AutoClickAccessibilityService? = null
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    override fun onDestroy() {
        super.onDestroy()
        if (instance == this) instance = null
    }

    fun performTap(x: Int, y: Int, randomOffset: Boolean = true) {
        val rt = RemoteConfigManager.getRuntimeSettings(this)
        val finalX = if (randomOffset) (x + Random.nextInt(-5, 6)).coerceAtLeast(1) else x
        val finalY = if (randomOffset) (y + Random.nextInt(-5, 6)).coerceAtLeast(1) else y
        val movePx = rt.tapMicroMovePx.coerceIn(0, 5)
        val path = Path().apply {
            moveTo(finalX.toFloat(), finalY.toFloat())
            if (movePx > 0) {
                lineTo((finalX + movePx).toFloat(), finalY.toFloat())
            }
        }
        val minMs = rt.tapDurationMinMs.coerceIn(30L, 1000L)
        val maxMs = rt.tapDurationMaxMs.coerceIn(minMs, 1500L)
        val fixedMs = rt.tapDurationFixedMs.coerceIn(30L, 1500L)
        val duration = if (randomOffset) {
            if (maxMs > minMs) Random.nextLong(minMs, maxMs + 1L) else minMs
        } else {
            fixedMs
        }
        val stroke = GestureDescription.StrokeDescription(path, 0L, duration)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        dispatchGesture(gesture, null, null)
    }

    fun performBack(): Boolean {
        return performGlobalAction(GLOBAL_ACTION_BACK)
    }
}
