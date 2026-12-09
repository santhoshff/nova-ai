package com.nova.agent

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo

/**
 * The "hands" of Nova. All coordinates exchanged with Gemini are NORMALIZED 0..1000
 * (x right, y down) so they match what the model sees in screen-share frames.
 */
class NovaAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile var instance: NovaAccessibilityService? = null
    }

    override fun onServiceConnected() { instance = this }
    override fun onUnbind(intent: Intent?): Boolean { instance = null; return super.onUnbind(intent) }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    /** Takes a screenshot (Android 11+) without any extra prompt. Secure screens come back empty or fail. */
    fun screenshot(cb: (Bitmap?) -> Unit) {
        if (Build.VERSION.SDK_INT < 30) { cb(null); return }
        takeScreenshot(Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
            override fun onSuccess(result: ScreenshotResult) {
                val hw = Bitmap.wrapHardwareBuffer(result.hardwareBuffer, result.colorSpace)
                val bmp = hw?.copy(Bitmap.Config.ARGB_8888, false)
                result.hardwareBuffer.close()
                cb(bmp)
            }
            override fun onFailure(errorCode: Int) { cb(null) }
        })
    }

    fun currentPackage(): String? = rootInActiveWindow?.packageName?.toString()

    private fun w() = resources.displayMetrics.widthPixels
    private fun h() = resources.displayMetrics.heightPixels
    fun toPx(nx: Float, ny: Float) = Pair(nx / 1000f * w(), ny / 1000f * h())

    fun labelOf(n: AccessibilityNodeInfo): String =
        listOfNotNull(n.text, n.contentDescription).joinToString(" ").trim()

    fun readScreen(): String {
        val root = rootInActiveWindow ?: return "No screen content available (secure screen or nothing open)."
        val sb = StringBuilder("app=${root.packageName}  (coordinates are 0-1000, x right, y down)\n")
        var count = 0
        fun walk(n: AccessibilityNodeInfo?) {
            if (n == null || count > 150) return
            val label = if (n.isPassword) "[password field hidden]" else Safety.redact(labelOf(n))
            if (label.isNotBlank() || n.isEditable) {
                val r = Rect(); n.getBoundsInScreen(r)
                sb.append("- ").append(label.ifBlank { "(input)" })
                if (n.isClickable) sb.append(" [clickable]")
                if (n.isEditable) sb.append(" [input]")
                sb.append(" @(${r.centerX() * 1000 / w()},${r.centerY() * 1000 / h()})\n")
                count++
            }
            for (i in 0 until n.childCount) walk(n.getChild(i))
        }
        walk(root)
        return sb.toString()
    }

    fun findTarget(text: String): AccessibilityNodeInfo? {
        val nodes = rootInActiveWindow?.findAccessibilityNodeInfosByText(text) ?: return null
        return nodes.firstOrNull { it.isVisibleToUser } ?: nodes.firstOrNull()
    }

    /** Smallest labelled/clickable node under a pixel point (used to vet taps by coordinates). */
    fun nodeAt(x: Float, y: Float): AccessibilityNodeInfo? {
        var best: AccessibilityNodeInfo? = null
        var bestArea = Long.MAX_VALUE
        fun walk(n: AccessibilityNodeInfo?) {
            if (n == null) return
            val r = Rect(); n.getBoundsInScreen(r)
            if (r.contains(x.toInt(), y.toInt()) && (n.isClickable || labelOf(n).isNotBlank())) {
                val a = r.width().toLong() * r.height()
                if (a < bestArea) { best = n; bestArea = a }
            }
            for (i in 0 until n.childCount) walk(n.getChild(i))
        }
        walk(rootInActiveWindow)
        return best
    }

    fun clickNode(n: AccessibilityNodeInfo): Boolean {
        var c: AccessibilityNodeInfo? = n
        while (c != null && !c.isClickable) c = c.parent
        if (c != null && c.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
        val r = Rect(); n.getBoundsInScreen(r)
        return tap(r.centerX().toFloat(), r.centerY().toFloat())
    }

    fun tap(x: Float, y: Float): Boolean = gesture(Path().apply { moveTo(x, y) }, 60)

    fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, ms: Long = 300): Boolean =
        gesture(Path().apply { moveTo(x1, y1); lineTo(x2, y2) }, ms)

    fun scroll(direction: String): Boolean {
        val w = w().toFloat(); val h = h().toFloat()
        return when (direction.lowercase()) {
            "down" -> swipe(w / 2, h * 0.7f, w / 2, h * 0.3f)
            "up" -> swipe(w / 2, h * 0.3f, w / 2, h * 0.7f)
            "left" -> swipe(w * 0.8f, h / 2, w * 0.2f, h / 2)
            "right" -> swipe(w * 0.2f, h / 2, w * 0.8f, h / 2)
            else -> false
        }
    }

    fun focusedIsPassword(): Boolean =
        rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.isPassword == true

    fun typeText(text: String): Boolean {
        val node = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
    }

    fun press(button: String): Boolean {
        val action = when (button.lowercase()) {
            "back" -> GLOBAL_ACTION_BACK
            "home" -> GLOBAL_ACTION_HOME
            "recents" -> GLOBAL_ACTION_RECENTS
            "notifications" -> GLOBAL_ACTION_NOTIFICATIONS
            "quick_settings" -> GLOBAL_ACTION_QUICK_SETTINGS
            "lock" -> if (Build.VERSION.SDK_INT >= 28) GLOBAL_ACTION_LOCK_SCREEN else return false
            "screenshot" -> if (Build.VERSION.SDK_INT >= 28) GLOBAL_ACTION_TAKE_SCREENSHOT else return false
            else -> return false
        }
        return performGlobalAction(action)
    }

    private fun gesture(path: Path, ms: Long): Boolean = dispatchGesture(
        GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, ms)).build(),
        null, null
    )
}
