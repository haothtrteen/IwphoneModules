package com.shellmgr.shell_manager.plugins

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import com.shellmgr.shell_manager.plugin.IPluginProvider
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 外部动作插件宿主（参考 vFlow 的 ExternalModuleManager 思路）。
 *
 * ## 协议
 *
 * - 插件 APK 声明一个 Service，intent-filter = [ACTION_PROVIDER]，
 *   meta-data [META_API_VERSION] = 1。
 * - 宿主 queryIntentServices 发现 → bindService → AIDL [IPluginProvider]：
 *     getProviderManifest() : Bundle{ "manifestJson": String }
 *     executeAction(Bundle) : Bundle{ "ok", "message", "outputsJson" }
 *
 * 插件清单 JSON：
 * ```json
 * {
 *   "apiVersion": 1,
 *   "providerPackage": "com.shellmgr.plugin.ocr",
 *   "providerName": "IWPhone OCR 插件",
 *   "providerVersion": "1.0.0",
 *   "actions": [
 *     { "id": "plugin.ocr.screen", "name": "识别屏幕文字", "description": "...",
 *       "category": "OCR 插件", "icon": "🔍",
 *       "params": [ { "id": "lang", "label": "语言", "type": "enum",
 *                     "options": ["zh","en"], "default": "zh" } ] }
 *   ]
 * }
 * ```
 *
 * ## 安全与隔离
 *
 * 插件在**自己的进程**里执行，用**自己的权限**，绝不在本进程加载插件代码。
 * 宿主只通过 Binder 传参、拿结果；插件崩溃/被杀不会拖垮本 App。
 * 因此主 App 仍保持零第三方依赖。
 *
 * ## 线程
 *
 * [listActions] / [executeAction] 会 bindService 并阻塞等待结果，**不能在主线程调用**。
 * 目前调用点都在后台线程（WorkflowStore 的工作线程 / PluginChannel 的 background）。
 */
object PluginManager {

    const val ACTION_PROVIDER = "com.shellmgr.shell_manager.action.PLUGIN_PROVIDER"
    const val META_API_VERSION = "com.shellmgr.shell_manager.plugin.API_VERSION"
    const val API_VERSION = 1

    const val KEY_MANIFEST = "manifestJson"
    const val KEY_REQUEST_ID = "requestId"
    const val KEY_ACTION_ID = "actionId"
    const val KEY_PARAMETERS = "parametersJson"
    const val KEY_TIMEOUT = "timeoutMs"
    const val KEY_OK = "ok"
    const val KEY_MESSAGE = "message"
    const val KEY_OUTPUTS = "outputsJson"

    private const val BIND_TIMEOUT_MS = 2500L
    private const val CACHE_TTL_MS = 30_000L
    private const val DEFAULT_EXEC_TIMEOUT_MS = 90_000L

    data class PluginEntry(
        val packageName: String,
        val component: ComponentName,
        val apiVersion: Int,
        val providerName: String,
        val providerVersion: String,
        val actions: JSONArray,
    )

    data class PluginResult(
        val ok: Boolean,
        val message: String,
        val outputsJson: String = "",
    )

    private val lock = Any()
    @Volatile
    private var cache: List<PluginEntry> = emptyList()
    @Volatile
    private var cacheAt = 0L

    /** 所有插件提供的动作（每个 JSON 已合并 pluginPackage / pluginName）。 */
    fun listActions(ctx: Context, refresh: Boolean = false): List<JSONObject> {
        val out = ArrayList<JSONObject>()
        for (e in providers(ctx, refresh)) {
            for (i in 0 until e.actions.length()) {
                val a = e.actions.optJSONObject(i) ?: continue
                val copy = JSONObject(a.toString())
                copy.put("pluginPackage", e.packageName)
                copy.put("pluginName", e.providerName)
                out.add(copy)
            }
        }
        return out
    }

    /** 已发现插件的摘要（给「插件管理」界面展示用）。 */
    fun listProviders(ctx: Context, refresh: Boolean = false): List<JSONObject> {
        val out = ArrayList<JSONObject>()
        for (e in providers(ctx, refresh)) {
            out.add(JSONObject()
                .put("package", e.packageName)
                .put("name", e.providerName)
                .put("version", e.providerVersion)
                .put("apiVersion", e.apiVersion)
                .put("actions", e.actions.length()))
        }
        return out
    }

    /**
     * 执行一个插件动作。
     *
     * @return null 表示没有任何插件提供 [actionId]（交给调用方报「未知模块」）；
     *         否则返回执行结果（可能失败）。
     */
    fun executeAction(
        ctx: Context,
        actionId: String,
        params: JSONObject,
        timeoutMs: Long = DEFAULT_EXEC_TIMEOUT_MS,
    ): PluginResult? {
        val entry = findEntry(ctx, actionId, refresh = false)
            ?: findEntry(ctx, actionId, refresh = true)
            ?: return null

        return runWithTimeout(timeoutMs) {
            val bound = bind(ctx, entry.component, BIND_TIMEOUT_MS)
                ?: return@runWithTimeout PluginResult(
                    false, "插件「${entry.providerName}」未响应（绑定失败）")
            try {
                val req = Bundle().apply {
                    putString(KEY_REQUEST_ID, UUID.randomUUID().toString())
                    putString(KEY_ACTION_ID, actionId)
                    putString(KEY_PARAMETERS, params.toString())
                    putLong(KEY_TIMEOUT, timeoutMs)
                }
                val resp = bound.provider.executeAction(req)
                PluginResult(
                    ok = resp?.getBoolean(KEY_OK, false) ?: false,
                    message = resp?.getString(KEY_MESSAGE) ?: "",
                    outputsJson = resp?.getString(KEY_OUTPUTS) ?: "",
                )
            } catch (e: Exception) {
                PluginResult(false, "插件执行异常：${e.message}")
            } finally {
                try {
                    ctx.applicationContext.unbindService(bound.conn)
                } catch (_: Exception) {
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // 内部
    // ------------------------------------------------------------------

    private fun providers(ctx: Context, refresh: Boolean): List<PluginEntry> {
        val now = System.currentTimeMillis()
        if (!refresh) {
            val c = cache
            if (c.isNotEmpty() && now - cacheAt < CACHE_TTL_MS) return c
        }
        val entries = discover(ctx)
        synchronized(lock) {
            cache = entries
            cacheAt = System.currentTimeMillis()
        }
        return entries
    }

    private fun findEntry(ctx: Context, actionId: String, refresh: Boolean): PluginEntry? {
        for (e in providers(ctx, refresh)) {
            val actions = e.actions
            for (i in 0 until actions.length()) {
                if (actions.optJSONObject(i)?.optString("id") == actionId) return e
            }
        }
        return null
    }

    private fun discover(ctx: Context): List<PluginEntry> {
        val pm = ctx.packageManager
        val intent = Intent(ACTION_PROVIDER)
        val resolved = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentServices(
                    intent,
                    PackageManager.ResolveInfoFlags.of(PackageManager.GET_META_DATA.toLong()),
                )
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentServices(intent, PackageManager.GET_META_DATA)
            }
        } catch (_: Exception) {
            emptyList()
        }
        val out = ArrayList<PluginEntry>()
        for (ri in resolved) {
            val si = ri.serviceInfo ?: continue
            val pkg = si.packageName ?: continue
            if (pkg == ctx.packageName) continue
            val api = try {
                si.metaData?.getInt(META_API_VERSION, 0) ?: 0
            } catch (_: Exception) {
                0
            }
            if (api < 1) continue
            val comp = ComponentName(pkg, si.name)
            val manifest = fetchManifest(ctx, comp) ?: continue
            out.add(
                PluginEntry(
                    packageName = pkg,
                    component = comp,
                    apiVersion = api,
                    providerName = manifest.optString("providerName", pkg),
                    providerVersion = manifest.optString("providerVersion", ""),
                    actions = manifest.optJSONArray("actions") ?: JSONArray(),
                )
            )
        }
        android.util.Log.d(
            "IWPhonePlugin",
            "discovered providers=" + out.size + " " +
                out.joinToString(",") { it.packageName + "(" + it.actions.length() + ")" },
        )
        return out
    }

    private fun fetchManifest(ctx: Context, comp: ComponentName): JSONObject? {
        val b = bind(ctx, comp, BIND_TIMEOUT_MS)
        if (b == null) {
            android.util.Log.w("IWPhonePlugin", "bind timeout/fail: $comp")
            return null
        }
        return try {
            val bundle = b.provider.providerManifest
            val json = bundle?.getString(KEY_MANIFEST) ?: return null
            JSONObject(json)
        } catch (e: Exception) {
            android.util.Log.w("IWPhonePlugin", "manifest failed: ${e.message}")
            null
        } finally {
            try {
                ctx.applicationContext.unbindService(b.conn)
            } catch (_: Exception) {
            }
        }
    }

    private class Bound(val provider: IPluginProvider, val conn: ServiceConnection)

    private fun bind(ctx: Context, comp: ComponentName, timeoutMs: Long): Bound? {
        val app = ctx.applicationContext
        val latch = CountDownLatch(1)
        // ★ 不能用局部 @Volatile（Kotlin 不允许）；跨线程（主线程回调 / 后台等待）
        //   用 AtomicReference 保证可见性。
        val holder = java.util.concurrent.atomic.AtomicReference<IPluginProvider?>(null)
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                holder.set(
                    try {
                        IPluginProvider.Stub.asInterface(binder)
                    } catch (_: Exception) {
                        null
                    }
                )
                latch.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName) {}

            override fun onBindingDied(name: ComponentName) {
                latch.countDown()
            }

            override fun onNullBinding(name: ComponentName) {
                latch.countDown()
            }
        }
        val bound = try {
            app.bindService(
                Intent(ACTION_PROVIDER).setComponent(comp),
                conn,
                Context.BIND_AUTO_CREATE,
            )
        } catch (_: Exception) {
            false
        }
        if (!bound) return null
        val got = try {
            latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            false
        }
        val p = holder.get()
        if (!got || p == null) {
            try {
                app.unbindService(conn)
            } catch (_: Exception) {
            }
            return null
        }
        return Bound(p, conn)
    }

    /** 在外层再套一层超时，防止插件 Binder 调用卡死工作线程。 */
    private fun runWithTimeout(timeoutMs: Long, block: () -> PluginResult): PluginResult {
        val latch = CountDownLatch(1)
        var result: PluginResult? = null
        Thread {
            try {
                result = block()
            } catch (e: Exception) {
                result = PluginResult(false, "插件执行异常：${e.message}")
            } finally {
                latch.countDown()
            }
        }.apply { isDaemon = true }.start()
        return if (latch.await(timeoutMs, TimeUnit.MILLISECONDS)) {
            result ?: PluginResult(false, "插件无返回")
        } else {
            PluginResult(false, "插件执行超时（${timeoutMs / 1000}s）")
        }
    }
}
