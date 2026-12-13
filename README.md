# X EarReader (Android)

刷 X (Twitter) 时自动朗读当前推文正文的安卓听力辅助工具，内置离线神经网络 TTS（Sherpa-ONNX + Kokoro-82M）与英汉对照卡片。

## 快速云端打包 APK（无需安装 Android Studio）

1. 解压本项目。
2. 在 GitHub 新建一个空仓库（例如 `x-ear-reader`）。
3. 将解压后的所有文件（**注意包含隐藏目录 `.github`**）推送或上传到仓库的 `main` 分支：
   ```bash
   git init
   git add .
   git commit -m "init"
   git branch -M main
   git remote add origin https://github.com/你的用户名/x-ear-reader.git
   git push -u origin main
   ```
4. 打开仓库的 **Actions** 页面，等待 `Build X EarReader APK` 运行完成（约 3–5 分钟）。
5. 进入运行记录底部 **Artifacts**，下载 `X-EarReader-APK` 并安装到手机。

## Android 13+ 开启无障碍服务提示

侧载安装后，如果系统无障碍列表里开关为灰色：
前往手机「设置 → 应用 → X EarReader → 右上角三点 → **允许受限设置**」，再返回无障碍列表开启即可。
