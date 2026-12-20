package com.shellmgr.shell_manager

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.shellmgr.shell_manager.plugins.PluginManager
import io.flutter.plugin.common.BinaryMessenger
import io.flutter.plugin.common.MethodChannel
import org.json.JSONArray
import org.json.JSONObject

/**
 * 「外部动作插件」的 Flutter ↔ 原生桥。
 *
 * 通道名 `shellmgr/plugin`：
 *   - `list`      → 返回插件动作清单（JSON 数组字符串）
 *   - `providers` → 已发现插件的摘要列表（JSON 数组字符串）
 *   - `refresh`   → 清缓存重新发现（返回动作清单）
 *   - `execute`   → 执行一个插件动作（args: actionId, paramsJson, timeoutMs）
 *
 * 所有方法都走后台线程：发现插件要 bindService 等回调，执行插件要等 Binder 返回，
 * 直接在 MethodChannel 的主线程 handler 里跑会卡 UI，甚至死锁（绑定回调也在主线程）。
 */
class PluginChannel(private val activity: Context) {

    companion object {
        const val CHANNEL = "shellmgr/plugin"
    }

    private val main = Handler(Looper.getMainLooper())

    private fun background(result: MethodChannel.Result, block: () -> Any?) {
        Thread {
            val value = try {
                block()
            } catch (_: Exception) {
                null
            }
            main.post { result.success(value) }
        }.apply { isDaemon = true }.start()
    }

    fun register(messenger: BinaryMessenger) {
        MethodChannel(messenger, CHANNEL).setMethodCallHandler { call, result ->
            when (call.method) {
                "list" -> background(result) {
                    JSONArray(PluginManager.listActions(activity)).toString()
                }
                "refresh" -> background(result) {
                    JSONArray(PluginManager.listActions(activity, refresh = true)).toString()
                }
                "providers" -> background(result) {
                    JSONArray(PluginManager.listProviders(activity)).toString()
                }
                "execute" -> {
                    val actionId = call.argument<String>("actionId") ?: ""
                    val paramsRaw = call.argument<String>("paramsJson") ?: "{}"
                    val timeoutMs = (call.argument<Int>("timeoutMs") ?: 90_000).toLong()
                    background(result) {
                        val params = try {
                            JSONObject(paramsRaw)
                        } catch (_: Exception) {
                            JSONObject()
                        }
                        val r = PluginManager.executeAction(activity, actionId, params, timeoutMs)
                        if (r == null) {
                            mapOf("ok" to false, "message" to "未找到提供该动作的插件：$actionId")
                        } else {
                            mapOf("ok" to r.ok, "message" to r.message)
                        }
                    }
                }
                else -> result.notImplemented()
            }
        }
    }
}
