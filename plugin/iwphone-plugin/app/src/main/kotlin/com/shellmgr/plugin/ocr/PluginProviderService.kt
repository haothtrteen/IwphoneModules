package com.shellmgr.plugin.ocr

import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.IBinder
import com.shellmgr.shell_manager.plugin.IPluginProvider
import org.json.JSONArray
import org.json.JSONObject

/**
 * 插件宿主绑定入口（AIDL `IPluginProvider`）。
 *
 * 宿主在 IWPhoneSettings → 插件里发现本 Service，取清单并把动作并入工作流编辑器；
 * 执行时宿主传 `actionId` + `parametersJson`，这里调用 [Actions] 并回传结果。
 */
class PluginProviderService : Service() {

    private val stub = object : IPluginProvider.Stub() {
        override fun getProviderManifest(): Bundle =
            Bundle().apply { putString("manifestJson", manifestJson()) }

        override fun executeAction(request: Bundle?): Bundle {
            val actionId = request?.getString("actionId") ?: ""
            val raw = request?.getString("parametersJson") ?: "{}"
            val params = try {
                JSONObject(raw)
            } catch (_: Exception) {
                JSONObject()
            }
            return try {
                val r = Actions.execute(actionId, params)
                Bundle().apply {
                    putBoolean("ok", r.ok)
                    putString("message", r.message)
                    putString("outputsJson", r.outputs)
                }
            } catch (e: Exception) {
                Bundle().apply {
                    putBoolean("ok", false)
                    putString("message", "插件内部错误：${e.message}")
                    putString("outputsJson", "{}")
                }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder = stub

    private fun manifestJson(): String {
        val actions = JSONArray()

        actions.put(
            JSONObject()
                .put("id", "plugin.ocr.screen")
                .put("name", "识别屏幕文字(OCR)")
                .put("description", "截取当前屏幕并用 ML Kit 离线识别文字，返回逐行文本与坐标。")
                .put("category", "OCR 插件")
                .put("icon", "🔍")
                .put(
                    "params",
                    JSONArray()
                        .put(enumParam("lang", "识别语言", listOf("zh", "en"), "zh"))
                        .put(numParam("maxLines", "最多返回行数", 60, 1, 500)),
                ),
        )

        actions.put(
            JSONObject()
                .put("id", "plugin.ocr.find")
                .put("name", "查找屏幕文字")
                .put("description", "OCR 识别后按文字查找，命中可自动点击（无障碍手势，不依赖 adb）。")
                .put("category", "OCR 插件")
                .put("icon", "🎯")
                .put(
                    "params",
                    JSONArray()
                        .put(textParam("text", "要找的文字", ""))
                        .put(enumParam("match", "匹配方式",
                            listOf("contains", "exact", "starts_with", "regex"), "contains"))
                        .put(boolParam("click", "找到后点击", true))
                        .put(enumParam("lang", "识别语言", listOf("zh", "en"), "zh")),
                ),
        )

        actions.put(
            JSONObject()
                .put("id", "plugin.ocr.wait")
                .put("name", "等待屏幕文字")
                .put("description", "轮询 OCR 直到出现指定文字（可自动点击），超时报失败。")
                .put("category", "OCR 插件")
                .put("icon", "⏳")
                .put(
                    "params",
                    JSONArray()
                        .put(textParam("text", "等待的文字", ""))
                        .put(enumParam("match", "匹配方式",
                            listOf("contains", "exact", "starts_with", "regex"), "contains"))
                        .put(boolParam("click", "出现后点击", false))
                        .put(numParam("timeoutMs", "超时(ms)", 10000, 500, 120000))
                        .put(numParam("intervalMs", "轮询间隔(ms)", 800, 200, 10000))
                        .put(enumParam("lang", "识别语言", listOf("zh", "en"), "zh")),
                ),
        )

        return JSONObject()
            .put("apiVersion", 1)
            .put("providerPackage", packageName)
            .put("providerName", "IWPhone OCR 插件")
            .put("providerVersion", "1.0.0")
            .put("actions", actions)
            .toString()
    }

    private fun textParam(id: String, label: String, default: String) =
        JSONObject().put("id", id).put("label", label).put("type", "text").put("default", default)

    private fun numParam(id: String, label: String, default: Int, min: Int, max: Int) =
        JSONObject().put("id", id).put("label", label).put("type", "number")
            .put("default", default).put("min", min).put("max", max)

    private fun boolParam(id: String, label: String, default: Boolean) =
        JSONObject().put("id", id).put("label", label).put("type", "boolean")
            .put("default", default)

    private fun enumParam(id: String, label: String, options: List<String>, default: String) =
        JSONObject().put("id", id).put("label", label).put("type", "enum")
            .put("options", JSONArray(options)).put("default", default)
}
