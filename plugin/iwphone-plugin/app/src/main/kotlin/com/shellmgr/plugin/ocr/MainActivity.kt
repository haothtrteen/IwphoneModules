package com.shellmgr.plugin.ocr

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONObject

/**
 * 插件自己的引导页：开启无障碍服务 + 测试 OCR。
 *
 * 无障碍服务必须在系统设置里手动开启（无法代码授予），所以提供一个入口
 * 和状态提示；"测试识别"用来自检 ML Kit 模型和截图链路是否正常。
 */
class MainActivity : Activity() {

    private lateinit var statusText: TextView
    private lateinit var resultText: TextView
    private lateinit var testBtn: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dp = { v: Int -> (v * resources.displayMetrics.density).toInt() }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(20))
        }

        root.addView(TextView(this).apply {
            text = "IWPhone OCR 插件"
            textSize = 22f
        })
        root.addView(TextView(this).apply {
            text = "为 IWPhone 工作流提供离线 OCR（ML Kit）与按文字点击。\n无需 root，需要开启下面的无障碍服务。"
            textSize = 13f
            setPadding(0, dp(8), 0, dp(16))
        })

        statusText = TextView(this).apply { textSize = 15f }
        root.addView(statusText)

        val openBtn = Button(this).apply {
            text = "打开无障碍设置"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }
        root.addView(openBtn)

        testBtn = Button(this).apply {
            text = "测试识别当前屏幕"
            setOnClickListener { runTest() }
        }
        root.addView(testBtn)

        resultText = TextView(this).apply {
            textSize = 13f
            setPadding(0, dp(12), 0, 0)
        }
        val scroll = ScrollView(this).apply { addView(resultText) }
        root.addView(
            scroll,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )

        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    private fun refreshStatus() {
        val enabled = OcrAccessibilityService.isEnabledInSettings(this)
        val running = OcrAccessibilityService.isRunning()
        statusText.text = when {
            running -> "✅ 无障碍服务：已连接"
            enabled -> "⏳ 无障碍服务：已勾选，等待连接（未连接请重新开关一次）"
            else -> "❌ 无障碍服务：未开启"
        }
        testBtn.isEnabled = running
    }

    private fun runTest() {
        testBtn.isEnabled = false
        resultText.text = "正在截图识别…"
        Thread {
            val r = Actions.execute("plugin.ocr.screen", JSONObject().put("maxLines", 30))
            runOnUiThread {
                resultText.text = if (r.ok) "识别结果：\n${r.message}" else "失败：${r.message}"
                testBtn.isEnabled = true
            }
        }.apply { isDaemon = true }.start()
    }
}
