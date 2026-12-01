package com.commander.aimascot

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.os.Build
import android.util.Base64
import android.view.Display
import android.view.accessibility.AccessibilityEvent
import java.io.ByteArrayOutputStream

class MascotAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
    }

    override fun onInterrupt() {
    }

    override fun onDestroy() {
        if (instance === this) {
            instance = null
        }
        super.onDestroy()
    }

    fun captureScreenBase64(callback: (base64Jpeg: String?, errorMessage: String?) -> Unit) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            callback(null, "画面読み取りはAndroid 11以降でご利用いただけます。")
            return
        }

        takeScreenshot(
            Display.DEFAULT_DISPLAY,
            mainExecutor,
            object : TakeScreenshotCallback {
                override fun onSuccess(screenshot: ScreenshotResult) {
                    try {
                        val buffer = screenshot.hardwareBuffer
                        val colorSpace = screenshot.colorSpace
                        val wrapped = Bitmap.wrapHardwareBuffer(buffer, colorSpace)
                        val soft = wrapped?.copy(Bitmap.Config.ARGB_8888, false)
                        buffer.close()
                        wrapped?.recycle()

                        if (soft == null) {
                            callback(null, "画面画像の変換に失敗しました。")
                            return
                        }

                        val maxSide = 1080
                        val scaled = if (soft.width > maxSide || soft.height > maxSide) {
                            val ratio = maxSide.toFloat() / maxOf(soft.width, soft.height).toFloat()
                            val w = (soft.width * ratio).toInt().coerceAtLeast(1)
                            val h = (soft.height * ratio).toInt().coerceAtLeast(1)
                            Bitmap.createScaledBitmap(soft, w, h, true).also {
                                if (it !== soft) soft.recycle()
                            }
                        } else {
                            soft
                        }

                        val out = ByteArrayOutputStream()
                        scaled.compress(Bitmap.CompressFormat.JPEG, 76, out)
                        scaled.recycle()
                        val b64 = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
                        callback(b64, null)
                    } catch (e: Exception) {
                        callback(null, "画面取得エラー: ${e.localizedMessage}")
                    }
                }

                override fun onFailure(errorCode: Int) {
                    val msg = when (errorCode) {
                        ERROR_TAKE_SCREENSHOT_SECURE_WINDOW ->
                            "この画面はセキュリティ保護されているため読み取れませんでした。"
                        ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT ->
                            "少しだけ間を空けてからもう一度お試しください。"
                        else ->
                            "画面を読み取れませんでした (コード: $errorCode)"
                    }
                    callback(null, msg)
                }
            }
        )
    }

    companion object {
        @Volatile
        var instance: MascotAccessibilityService? = null

        fun isEnabled(): Boolean = instance != null
    }
}
