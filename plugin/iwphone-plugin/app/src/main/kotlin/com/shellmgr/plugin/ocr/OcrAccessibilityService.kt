package com.shellmgr.plugin.ocr

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Path
import android.os.Build
import android.provider.Settings
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

/**
 * OCR 插件自带的无障碍服务：只做两件事 —— 截图、手势点击。
 *
 * 为什么用无障碍而不是 MediaProjection：
 *   - `takeScreenshot()`（Android 11+）不需要每次弹授权，开了无障碍就能用；
 *   - `dispatchGesture()` 做点击，不需要 adb / shell，也不依赖主 App。
 *
 * 用户必须在系统设置里手动开启本服务，否则 OCR 动作会返回明确的"未开启"提示。
 */
class OcrAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    /** 截取当前屏幕（Android 11+）。失败返回 null。 */
    @Suppress("NewApi")
    fun capture(): Bitmap? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val latch = CountDownLatch(1)
        var bmp: Bitmap? = null
        val executor = Executor { it.run() }
        try {
            takeScreenshot(
                Display.DEFAULT_DISPLAY,
                executor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(screenshot: ScreenshotResult) {
                        try {
                            val hb = screenshot.hardwareBuffer
                            val wrapped = Bitmap.wrapHardwareBuffer(hb, screenshot.colorSpace)
                            bmp = wrapped?.copy(Bitmap.Config.ARGB_8888, false)
                            hb.close()
                        } catch (_: Exception) {
                        } finally {
                            latch.countDown()
                        }
                    }

                    override fun onFailure(errorCode: Int) {
                        latch.countDown()
                    }
                },
            )
        } catch (_: Exception) {
            return null
        }
        val ok = try {
            latch.await(3, TimeUnit.SECONDS)
        } catch (_: InterruptedException) {
            false
        }
        return if (ok) bmp else null
    }

    /** 在坐标处点击（手势注入，要求 XML 里 canPerformGestures=true）。 */
    fun tap(x: Float, y: Float): Boolean {
        val path = Path().apply {
            moveTo(x, y)
            // 单点路径：有的系统要求线段才能构成合法手势
            lineTo(x + 0.5f, y + 0.5f)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 80))
            .build()
        return try {
            dispatchGesture(gesture, null, null)
        } catch (_: Exception) {
            false
        }
    }

    companion object {
        @Volatile
        var instance: OcrAccessibilityService? = null

        fun isRunning(): Boolean = instance != null

        /** 系统设置里是否勾选了本服务（不要求已连接）。 */
        fun isEnabledInSettings(ctx: Context): Boolean {
            val expected = ctx.packageName + "/" + OcrAccessibilityService::class.java.name
            val raw = try {
                Settings.Secure.getString(
                    ctx.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            } catch (_: Exception) {
                null
            } ?: return false
            return raw.split(':').any { it.equals(expected, ignoreCase = true) }
        }
    }
}
