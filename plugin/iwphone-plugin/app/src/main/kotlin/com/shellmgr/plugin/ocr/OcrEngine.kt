package com.shellmgr.plugin.ocr

import android.graphics.Bitmap
import android.graphics.Rect
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** 一行识别结果。坐标为屏幕像素坐标。 */
data class OcrLine(val text: String, val bounds: Rect)

/**
 * ML Kit 离线文字识别（bundled 模型，不依赖 Google Play 服务）。
 *
 * 中文模型同时能认英文；`lang=en` 时换拉丁模型（纯英文场景更准）。
 */
object OcrEngine {

    fun recognize(bitmap: Bitmap, lang: String): List<OcrLine> {
        val recognizer = if (lang.startsWith("en", ignoreCase = true)) {
            TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        } else {
            TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
        }
        try {
            val image = InputImage.fromBitmap(bitmap, 0)
            val latch = CountDownLatch(1)
            var lines: List<OcrLine> = emptyList()
            var error: Exception? = null

            recognizer.process(image)
                .addOnSuccessListener { result ->
                    val out = ArrayList<OcrLine>()
                    for (block in result.textBlocks) {
                        for (line in block.lines) {
                            val t = line.text.trim()
                            val b = line.boundingBox
                            if (t.isNotEmpty() && b != null) out.add(OcrLine(t, b))
                        }
                    }
                    lines = out
                    latch.countDown()
                }
                .addOnFailureListener { e ->
                    error = e
                    latch.countDown()
                }

            if (!latch.await(25, TimeUnit.SECONDS)) {
                throw IllegalStateException("OCR 超时")
            }
            error?.let { throw it }
            return lines
        } finally {
            try {
                recognizer.close()
            } catch (_: Exception) {
            }
        }
    }
}
