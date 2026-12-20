package com.shellmgr.plugin.ocr

import org.json.JSONArray
import org.json.JSONObject

data class ActionResult(
    val ok: Boolean,
    val message: String,
    val outputs: String = "{}",
)

/**
 * 插件的动作实现。
 *
 * 三个动作：
 *   plugin.ocr.screen  识别当前屏幕文字
 *   plugin.ocr.find    找一段文字，可选点击它
 *   plugin.ocr.wait    轮询等待一段文字出现（可选点击）
 */
object Actions {

    fun execute(actionId: String, p: JSONObject): ActionResult = when (actionId) {
        "plugin.ocr.screen" -> screen(p)
        "plugin.ocr.find" -> find(p)
        "plugin.ocr.wait" -> wait(p)
        else -> ActionResult(false, "未知动作：$actionId")
    }

    // ------------------------------------------------------------------

    private fun notEnabled(): ActionResult = ActionResult(
        false,
        "OCR 插件的无障碍服务未开启：请打开「IWPhone OCR 插件」App 并开启无障碍服务",
    )

    private fun matches(text: String, pattern: String, mode: String): Boolean {
        if (pattern.isEmpty()) return false
        return when (mode) {
            "exact" -> text == pattern
            "starts_with" -> text.startsWith(pattern, ignoreCase = true)
            "regex" -> try {
                Regex(pattern).containsMatchIn(text)
            } catch (_: Exception) {
                false
            }
            else -> text.contains(pattern, ignoreCase = true)
        }
    }

    private fun captureLines(svc: OcrAccessibilityService, lang: String): Pair<List<OcrLine>?, String> {
        val bmp = svc.capture() ?: return null to "截图失败（无障碍服务未就绪）"
        return try {
            OcrEngine.recognize(bmp, lang) to ""
        } catch (e: Exception) {
            null to "OCR 识别失败：${e.message}"
        } finally {
            try {
                bmp.recycle()
            } catch (_: Exception) {
            }
        }
    }

    // ------------------------------------------------------------------

    private fun screen(p: JSONObject): ActionResult {
        val svc = OcrAccessibilityService.instance ?: return notEnabled()
        val lang = p.optString("lang", "zh")
        val (lines, err) = captureLines(svc, lang)
        if (lines == null) return ActionResult(false, err)
        if (lines.isEmpty()) {
            return ActionResult(true, "（未识别到文字）", JSONObject().put("count", 0).toString())
        }
        val max = p.optInt("maxLines", 60).coerceIn(1, 500)
        val shown = lines.take(max)
        val arr = JSONArray()
        for (l in shown) {
            arr.put(
                JSONObject()
                    .put("text", l.text)
                    .put("x", l.bounds.centerX())
                    .put("y", l.bounds.centerY())
            )
        }
        val outputs = JSONObject()
            .put("count", lines.size)
            .put("lines", arr)
            .toString()
        return ActionResult(true, shown.joinToString("\n") { it.text }, outputs)
    }

    private fun find(p: JSONObject): ActionResult {
        val svc = OcrAccessibilityService.instance ?: return notEnabled()
        val text = p.optString("text", "")
        if (text.isEmpty()) return ActionResult(false, "缺少 text 参数")
        val mode = p.optString("match", "contains")
        val lang = p.optString("lang", "zh")
        val click = p.optBoolean("click", true)

        val (lines, err) = captureLines(svc, lang)
        if (lines == null) return ActionResult(false, err)

        val hit = lines.firstOrNull { matches(it.text, text, mode) }
            ?: return ActionResult(false, "未找到文字：「$text」")

        val cx = hit.bounds.centerX()
        val cy = hit.bounds.centerY()
        var clicked = false
        if (click) clicked = svc.tap(cx.toFloat(), cy.toFloat())

        val msg = buildString {
            append("命中「").append(hit.text).append("」@(").append(cx).append(",").append(cy).append(")")
            if (click) append(if (clicked) "，已点击" else "，点击失败")
        }
        val outputs = JSONObject()
            .put("text", hit.text)
            .put("x", cx)
            .put("y", cy)
            .put("clicked", clicked)
            .toString()
        return ActionResult(true, msg, outputs)
    }

    private fun wait(p: JSONObject): ActionResult {
        val svc = OcrAccessibilityService.instance ?: return notEnabled()
        val text = p.optString("text", "")
        if (text.isEmpty()) return ActionResult(false, "缺少 text 参数")
        val mode = p.optString("match", "contains")
        val lang = p.optString("lang", "zh")
        val click = p.optBoolean("click", false)
        val timeoutMs = p.optInt("timeoutMs", 10000).coerceIn(500, 120000).toLong()
        val intervalMs = p.optInt("intervalMs", 800).coerceIn(200, 10000).toLong()

        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val (lines, _) = captureLines(svc, lang)
            if (lines != null) {
                val hit = lines.firstOrNull { matches(it.text, text, mode) }
                if (hit != null) {
                    val cx = hit.bounds.centerX()
                    val cy = hit.bounds.centerY()
                    var clicked = false
                    if (click) clicked = svc.tap(cx.toFloat(), cy.toFloat())
                    val msg = buildString {
                        append("出现「").append(hit.text).append("」@(").append(cx).append(",").append(cy).append(")")
                        if (click) append(if (clicked) "，已点击" else "，点击失败")
                    }
                    val outputs = JSONObject()
                        .put("text", hit.text)
                        .put("x", cx)
                        .put("y", cy)
                        .put("clicked", clicked)
                        .toString()
                    return ActionResult(true, msg, outputs)
                }
            }
            try {
                Thread.sleep(intervalMs)
            } catch (_: InterruptedException) {
                return ActionResult(false, "等待被中断")
            }
        }
        return ActionResult(false, "等待超时：未出现「$text」（${timeoutMs}ms）")
    }
}
