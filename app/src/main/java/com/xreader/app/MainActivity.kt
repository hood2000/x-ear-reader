package com.xreader.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(56, 80, 56, 56)
        }

        val titleEngine = TextView(this).apply {
            text = "语音引擎选择（实时生效）："
            textSize = 16f
            setPadding(0, 0, 0, 16)
        }

        val radioGroup = RadioGroup(this)
        val rbEdge = RadioButton(this).apply {
            id = 1001
            text = "在线 Edge-TTS（极速 / 母语拟真，断网自动回退离线）"
            textSize = 14f
        }
        val rbKokoro = RadioButton(this).apply {
            id = 1002
            text = "离线 Kokoro int8（纯本地，无需网络）"
            textSize = 14f
        }
        radioGroup.addView(rbEdge)
        radioGroup.addView(rbKokoro)

        when (Prefs.getTtsMode(this)) {
            TtsMode.EDGE_ONLINE -> radioGroup.check(rbEdge.id)
            TtsMode.KOKORO_OFFLINE -> radioGroup.check(rbKokoro.id)
        }

        radioGroup.setOnCheckedChangeListener { _, checkedId ->
            val mode = if (checkedId == rbEdge.id) TtsMode.EDGE_ONLINE else TtsMode.KOKORO_OFFLINE
            Prefs.setTtsMode(this, mode)
            Toast.makeText(this, "已切换：${mode.label}", Toast.LENGTH_SHORT).show()
        }

        val info = TextView(this).apply {
            text = "\n使用说明：\n1. 授予悬浮窗与无障碍权限（仅在 X 页面显示，切出自动停止）\n2. [上] 回听上一条 · [下] 跳过读下一条\n3. [连/停/读] 单击启停 · 双击开关自动翻页 · 长按切语速（默认 1.15x）\n4. 切换推文页面会自动清空旧缓存，直接聚焦当前屏"
            textSize = 14f
            setPadding(0, 24, 0, 36)
        }

        val btnOverlay = Button(this).apply {
            text = "1. 开启悬浮窗权限"
            setOnClickListener {
                if (!Settings.canDrawOverlays(this@MainActivity)) {
                    startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:$packageName")
                        )
                    )
                } else {
                    Toast.makeText(this@MainActivity, "悬浮窗权限已开启", Toast.LENGTH_SHORT).show()
                }
            }
        }

        val btnAccessibility = Button(this).apply {
            text = "2. 前往开启无障碍服务"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }

        layout.addView(titleEngine)
        layout.addView(radioGroup)
        layout.addView(info)
        layout.addView(btnOverlay)
        layout.addView(btnAccessibility)
        setContentView(layout)
    }
}
