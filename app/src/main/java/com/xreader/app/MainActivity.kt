package com.xreader.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(64, 120, 64, 64)
        }

        val info = TextView(this).apply {
            text = "使用步骤：\n1. 授予悬浮窗权限\n2. 开启无障碍服务（X EarReader）\n3. 打开 X 即可用悬浮球听推文\n\n手势：\n· 单击：手动朗读 / 停止\n· 双击：开关划屏自动连读（绿=自动 / 蓝=手动）\n· 长按：切换语速（0.8x / 0.9x / 1.0x / 1.15x）\n· 点击底部英汉对照卡片可关闭"
            textSize = 15f
            setPadding(0, 0, 0, 48)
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
                }
            }
        }

        val btnAccessibility = Button(this).apply {
            text = "2. 前往开启无障碍服务"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }

        layout.addView(info)
        layout.addView(btnOverlay)
        layout.addView(btnAccessibility)
        setContentView(layout)
    }
}
