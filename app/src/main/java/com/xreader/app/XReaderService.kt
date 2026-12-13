package com.xreader.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Color
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.*

class XReaderService : AccessibilityService() {

    private lateinit var windowManager: WindowManager
    private lateinit var ttsEngine: TtsEngine

    private var controlBar: LinearLayout? = null
    private var btnPrev: TextView? = null
    private var btnMain: TextView? = null
    private var btnNext: TextView? = null

    private var cardView: View? = null
    private var tvEnglish: TextView? = null
    private var tvChinese: TextView? = null

    private val serviceScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var autoScrollJob: Job? = null
    private var translateJob: Job? = null

    private val speeds = listOf(0.8f, 0.9f, 1.0f, 1.15f)
    private var speedIndex = 1

    private var autoPageEnabled = true
    private var isContinuousReading = false

    // 有序播放列表与当前索引（支持自由切上一条 / 下一条）
    private val playlist = mutableListOf<String>()
    private var currentIndex = -1

    override fun onServiceConnected() {
        super.onServiceConnected()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        ttsEngine = TtsEngine(this)

        showFloatingControls()
        initSubtitleCard()

        serviceScope.launch {
            btnMain?.text = "..."
            ttsEngine.init()
            updateMainButtonStyle()
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString() ?: return
        val inX = (pkg == "com.twitter.android")

        controlBar?.visibility = if (inX) View.VISIBLE else View.GONE
        if (!inX) {
            stopContinuousReading()
            cardView?.visibility = View.GONE
        }
    }

    /** 开始或继续逐条连读 */
    private fun startContinuousReading() {
        isContinuousReading = true
        enqueueScreenTweets()

        if (playlist.isEmpty()) {
            stopContinuousReading()
            Toast.makeText(this, "当前屏幕未检测到可朗读的推文", Toast.LENGTH_SHORT).show()
            return
        }

        // 如果还没读过，从第 0 条开始；如果刚停过，继续读下一条或当前条
        if (currentIndex < 0) {
            currentIndex = 0
            playAtIndex(currentIndex)
        } else if (currentIndex + 1 < playlist.size) {
            currentIndex++
            playAtIndex(currentIndex)
        } else {
            // 已经读到列表末尾，重读当前屏第一条
            playAtIndex(currentIndex)
        }
    }

    /** 读上一条 */
    private fun playPrevious() {
        autoScrollJob?.cancel()
        if (currentIndex > 0 && playlist.isNotEmpty()) {
            currentIndex--
            isContinuousReading = true
            playAtIndex(currentIndex)
        } else {
            Toast.makeText(this, "已经是第一条了", Toast.LENGTH_SHORT).show()
        }
    }

    /** 读下一条 */
    private fun playNext() {
        autoScrollJob?.cancel()
        isContinuousReading = true
        enqueueScreenTweets()

        if (currentIndex + 1 < playlist.size) {
            currentIndex++
            playAtIndex(currentIndex)
            return
        }

        // 列表已到底：如果开启自动翻页则自动上滑抓取新推文
        if (autoPageEnabled) {
            ttsEngine.stop()
            updateMainButtonStyle()
            autoScrollJob = serviceScope.launch {
                performAutoScrollUp()
                delay(1100)
                val beforeSize = playlist.size
                enqueueScreenTweets()
                if (playlist.size > beforeSize && currentIndex + 1 < playlist.size) {
                    currentIndex++
                    playAtIndex(currentIndex)
                } else {
                    stopContinuousReading()
                    Toast.makeText(this@XReaderService, "没有下一条推文了", Toast.LENGTH_SHORT).show()
                }
            }
        } else {
            stopContinuousReading()
            Toast.makeText(this, "当前屏已读完，请手动下滑", Toast.LENGTH_SHORT).show()
        }
    }

    private fun stopContinuousReading() {
        isContinuousReading = false
        autoScrollJob?.cancel()
        ttsEngine.stop()
        updateMainButtonStyle()
    }

    private fun playAtIndex(index: Int) {
        if (!isContinuousReading || index !in playlist.indices) {
            stopContinuousReading()
            return
        }
        val tweet = playlist[index]
        readTweetWithCard(tweet) {
            // 本条播完后停顿 400ms 自动播下一条
            autoScrollJob = serviceScope.launch {
                delay(400)
                if (isContinuousReading) {
                    playNext()
                }
            }
        }
    }

    private fun readTweetWithCard(tweet: String, onFinished: () -> Unit) {
        updateMainButtonStyle()

        tvEnglish?.text = tweet
        tvChinese?.text = "翻译中..."
        cardView?.visibility = View.VISIBLE

        translateJob?.cancel()
        translateJob = serviceScope.launch {
            val zh = Translator.enToZh(tweet)
            tvChinese?.text = zh
        }

        ttsEngine.speak(tweet) {
            onFinished()
        }
    }

    /** 扫描当前屏幕，将未收录的推文按从上到下顺序追加到播放列表 */
    private fun enqueueScreenTweets() {
        val tweets = extractAllTweetsSorted()
        for (t in tweets) {
            if (!playlist.contains(t)) {
                playlist.add(t)
            }
        }
        // 控制内存，最多保留最近 150 条
        while (playlist.size > 150) {
            playlist.removeAt(0)
            if (currentIndex > 0) currentIndex--
        }
    }

    private fun performAutoScrollUp() {
        val dm = resources.displayMetrics
        val x = dm.widthPixels * 0.55f
        val startY = dm.heightPixels * 0.72f
        val endY = dm.heightPixels * 0.22f

        val path = Path().apply {
            moveTo(x, startY)
            lineTo(x, endY)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 420))
            .build()
        dispatchGesture(gesture, null, null)
    }

    override fun onInterrupt() {
        stopContinuousReading()
    }

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
        ttsEngine.release()
        controlBar?.let { runCatching { windowManager.removeView(it) } }
        cardView?.let { runCatching { windowManager.removeView(it) } }
    }

    private fun extractAllTweetsSorted(): List<String> {
        val root = rootInActiveWindow ?: return emptyList()
        val dm = resources.displayMetrics
        val found = mutableListOf<Pair<Int, String>>()
        traverseNodes(root, dm.widthPixels, dm.heightPixels, found)

        return found
            .sortedBy { it.first }
            .map { it.second }
            .distinct()
    }

    private fun traverseNodes(
        node: AccessibilityNodeInfo?,
        screenWidth: Int,
        screenHeight: Int,
        out: MutableList<Pair<Int, String>>
    ) {
        if (node == null || !node.isVisibleToUser) return

        val cls = node.className?.toString() ?: ""
        if (cls.contains("EditText", ignoreCase = true)) return

        val rawText = node.text?.toString()
        if (!rawText.isNullOrBlank() && !TextCleaner.isNoiseNode(rawText)) {
            val rect = Rect()
            node.getBoundsInScreen(rect)
            if (rect.top > screenHeight * 0.09 &&
                rect.bottom < screenHeight * 0.88 &&
                rect.width() > screenWidth * 0.28
            ) {
                val cleaned = TextCleaner.clean(rawText)
                if (cleaned.length >= 12) {
                    out.add(rect.top to cleaned)
                }
            }
        }

        for (i in 0 until node.childCount) {
            traverseNodes(node.getChild(i), screenWidth, screenHeight, out)
        }
    }

    private fun updateMainButtonStyle() {
        btnMain?.apply {
            text = when {
                isContinuousReading -> "停"
                autoPageEnabled -> "连"
                else -> "读"
            }
            background = makeCircleBg(
                when {
                    isContinuousReading -> "#CCF4212E"
                    autoPageEnabled -> "#CC00BA7C"
                    else -> "#CC1D9BF0"
                }
            )
        }
    }

    private fun makeCircleBg(hexColor: String): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.parseColor(hexColor))
        }
    }

    private fun initSubtitleCard() {
        val dm = resources.displayMetrics
        val pad = (14 * dm.density).toInt()

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#E615202B"))
                cornerRadius = 16 * dm.density
            }
            setOnClickListener { visibility = View.GONE }
        }

        tvEnglish = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 14f
        }
        tvChinese = TextView(this).apply {
            setTextColor(Color.parseColor("#A8DADC"))
            textSize = 13f
            setPadding(0, (6 * dm.density).toInt(), 0, 0)
        }

        container.addView(tvEnglish)
        container.addView(tvChinese)

        val scroll = ScrollView(this).apply {
            addView(container)
            visibility = View.GONE
        }

        val params = WindowManager.LayoutParams(
            (dm.widthPixels * 0.92).toInt(),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            y = (72 * dm.density).toInt()
        }

        cardView = scroll
        windowManager.addView(scroll, params)
    }

    /** 竖排三键悬浮控制条：上一条 / 朗读停止 / 下一条 */
    private fun showFloatingControls() {
        val density = resources.displayMetrics.density
        val mainSize = (50 * density).toInt()
        val subSize = (42 * density).toInt()
        val gap = (8 * density).toInt()

        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }

        val prev = TextView(this).apply {
            text = "上"
            textSize = 14f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = makeCircleBg("#CC38444D")
            layoutParams = LinearLayout.LayoutParams(subSize, subSize).apply {
                bottomMargin = gap
            }
        }

        val main = TextView(this).apply {
            text = "连"
            textSize = 16f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(mainSize, mainSize).apply {
                bottomMargin = gap
            }
        }

        val next = TextView(this).apply {
            text = "下"
            textSize = 14f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = makeCircleBg("#CC38444D")
            layoutParams = LinearLayout.LayoutParams(subSize, subSize)
        }

        bar.addView(prev)
        bar.addView(main)
        bar.addView(next)

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = resources.displayMetrics.widthPixels - mainSize - (12 * density).toInt()
            y = (resources.displayMetrics.heightPixels * 0.42f).toInt()
        }

        // 上一条按键点击
        prev.setOnClickListener { playPrevious() }

        // 下一条按键点击
        next.setOnClickListener { playNext() }

        // 主按钮支持单击、双击、长按 + 拖动整组悬浮条
        val gestureDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (isContinuousReading || ttsEngine.isSpeaking) {
                    stopContinuousReading()
                } else {
                    startContinuousReading()
                }
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                autoPageEnabled = !autoPageEnabled
                updateMainButtonStyle()
                Toast.makeText(
                    this@XReaderService,
                    if (autoPageEnabled) "已开启：读完自动上滑翻页连读" else "已切换：仅连续读完当前屏",
                    Toast.LENGTH_SHORT
                ).show()
                return true
            }

            override fun onLongPress(e: MotionEvent) {
                speedIndex = (speedIndex + 1) % speeds.size
                ttsEngine.speed = speeds[speedIndex]
                Toast.makeText(this@XReaderService, "语速：${ttsEngine.speed}x", Toast.LENGTH_SHORT).show()
            }
        })

        var initX = 0; var initY = 0
        var touchX = 0f; var touchY = 0f

        main.setOnTouchListener { _, event ->
            gestureDetector.onTouchEvent(event)
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initX = params.x; initY = params.y
                    touchX = event.rawX; touchY = event.rawY
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = initX + (event.rawX - touchX).toInt()
                    params.y = initY + (event.rawY - touchY).toInt()
                    windowManager.updateViewLayout(bar, params)
                }
            }
            true
        }

        controlBar = bar
        btnPrev = prev
        btnMain = main
        btnNext = next
        updateMainButtonStyle()
        windowManager.addView(bar, params)
    }
}
