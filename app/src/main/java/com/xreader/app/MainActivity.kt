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
            text = "使用步骤：\n1. 授予悬浮窗权限\n2. 开启无障碍服务（X EarReader）\n3. 打开 X 即可使用右侧悬浮控制条\n\n按键说明：\n· [上]：重听 / 切回上一条推文\n· [连/停/读]：单击开始或停止 · 双击开关自动上滑翻页 · 长按切换语速（默认 1.15x，可选 1.0x–1.5x）· 拖动移动整组按键\n· [下]：跳过当前条，直接读下一条\n· 点击底部英汉对照卡片可关闭"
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
