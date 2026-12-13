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

    // 默认 1.15x，提供更流畅的语速档位
    private val speeds = listOf(1.0f, 1.15f, 1.3f, 1.5f, 0.85f)
    private var speedIndex = 1

    private var autoPageEnabled = true
    private var isContinuousReading = false

    private val playlist = mutableListOf<String>()
    private var currentIndex = -1

    override fun onServiceConnected() {
        super.onServiceConnected()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        ttsEngine = TtsEngine(this)
        ttsEngine.speed = speeds[speedIndex]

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

    private fun startContinuousReading() {
        isContinuousReading = true
        enqueueScreenTweets()

        if (playlist.isEmpty()) {
            stopContinuousReading()
            Toast.makeText(this, "当前屏幕未检测到可朗读的推文", Toast.LENGTH_SHORT).show()
            return
        }

        if (currentIndex < 0) {
            currentIndex = 0
            playAtIndex(currentIndex)
        } else if (currentIndex + 1 < playlist.size) {
            currentIndex++
            playAtIndex(currentIndex)
        } else {
            playAtIndex(currentIndex)
        }
    }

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

    private fun playNext() {
        autoScrollJob?.cancel()
        isContinuousReading = true
        enqueueScreenTweets()

        if (currentIndex + 1 < playlist.size) {
            currentIndex++
            playAtIndex(currentIndex)
            return
        }

        if (autoPageEnabled) {
            ttsEngine.stop()
            updateMainButtonStyle()
            autoScrollJob = serviceScope.launch {
                performAutoScrollUp()
                delay(900)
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
            // 缩短条间停顿至 150ms，连读更紧凑
            autoScrollJob = serviceScope.launch {
                delay(150)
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

    private fun enqueueScreenTweets() {
        val tweets = extractAllTweetsSorted()
        for (t in tweets) {
            if (!playlist.contains(t)) {
                playlist.add(t)
            }
        }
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
            .addStroke(GestureDescription.StrokeDescription(path, 0, 380))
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
        if (cls.contains("EditText", ignoreCase = true) || cls.contains("Button", ignoreCase = true)) return

        // 优先取 text；部分详情页主推文节点文本可能在 contentDescription 中
        val rawText = node.text?.toString()?.takeIf { it.isNotBlank() }
            ?: if (cls.contains("TextView", ignoreCase = true)) node.contentDescription?.toString() else null

        if (!rawText.isNullOrBlank() && !TextCleaner.isNoiseNode(rawText)) {
            val rect = Rect()
            node.getBoundsInScreen(rect)
            // 放宽顶部与宽度限制：只要底部在标题栏之下、顶部在底栏之上，且不在最左侧导航栏即可（修复顶部主推文与短推文被过滤）
            val inVerticalRange = rect.bottom > screenHeight * 0.08 && rect.top < screenHeight * 0.88
            val notInLeftNav = rect.left >= screenWidth * 0.08 || rect.width() > screenWidth * 0.25
            if (inVerticalRange && notInLeftNav && rect.width() > 40) {
                val cleaned = TextCleaner.clean(rawText)
                if (cleaned.length >= 6) {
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

        prev.setOnClickListener { playPrevious() }
        next.setOnClickListener { playNext() }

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
