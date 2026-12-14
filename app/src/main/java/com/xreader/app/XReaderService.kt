package com.xreader.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.SharedPreferences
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
import java.util.ArrayDeque

class XReaderService : AccessibilityService() {

    companion object {
        private const val X_PACKAGE = "com.twitter.android"
    }

    private lateinit var windowManager: WindowManager
    private lateinit var ttsManager: TtsManager
    private lateinit var sharedPrefs: SharedPreferences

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

    private val speeds = listOf(1.0f, 1.15f, 1.3f, 1.5f, 0.85f)
    private var speedIndex = 1

    private var autoPageEnabled = true
    private var isContinuousReading = false
    private var isInX = false
    private var isAutoScrolling = false

    // 当前页待读队列（切换页面立即清空，保证所见即所读）
    private val pendingQueue = ArrayDeque<String>()
    // 当前页已读去重集合（切换页面清空）
    private val seenOnCurrentPage = LinkedHashSet<String>()
    // 历史回放栈（专供 [上] 键回听）
    private val historyStack = mutableListOf<String>()
    private var historyCursor = -1

    private var lastXWindowClass: String = ""

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == Prefs.KEY_TTS_MODE) {
            ttsManager.mode = Prefs.getTtsMode(this)
            ttsManager.warmupIfNeeded()
        } else if (key == Prefs.KEY_SPEED) {
            ttsManager.speed = Prefs.getSpeed(this)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        sharedPrefs = getSharedPreferences(Prefs.PREFS_NAME, MODE_PRIVATE)
        sharedPrefs.registerOnSharedPreferenceChangeListener(prefListener)

        ttsManager = TtsManager(this)
        val savedSpeed = Prefs.getSpeed(this)
        speedIndex = speeds.indexOfFirst { it == savedSpeed }.takeIf { it >= 0 } ?: 1
        ttsManager.speed = speeds[speedIndex]
        ttsManager.warmupIfNeeded()

        showFloatingControls()
        initSubtitleCard()
        setOverlayVisible(false)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        val pkg = event.packageName?.toString() ?: return

        // 1. 严格前台检测：离开 X 立即隐藏并停止朗读
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            if (isTransientSystemPackage(pkg)) return

            if (pkg != X_PACKAGE) {
                if (isInX) {
                    isInX = false
                    stopAndClearFocus()
                    setOverlayVisible(false)
                }
                return
            }

            // 进入 X 或在 X 内切换页面（如点进某条推文详情页 / 返回信息流）
            if (!isInX) {
                isInX = true
                setOverlayVisible(true)
            }

            val cls = event.className?.toString() ?: ""
            if (cls.isNotEmpty() && cls != lastXWindowClass && !cls.contains("Toast") && !cls.contains("Popup")) {
                lastXWindowClass = cls
                // 页面跳转：立刻打断旧音频并清空旧页面待读缓存
                stopAndClearFocus()
            }
            return
        }

        // 2. 用户手动滚动页面时，清空尚未播放的旧队列，避免切到新位置还读旧缓存
        if (event.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED && pkg == X_PACKAGE) {
            if (!isInX) {
                isInX = true
                setOverlayVisible(true)
            }
            if (!isAutoScrolling) {
                pendingQueue.clear()
            }
        }
    }

    private fun isTransientSystemPackage(pkg: String): Boolean {
        if (pkg == packageName) return true
        if (pkg == "com.android.systemui") return true
        val lower = pkg.lowercase()
        return lower.contains("inputmethod") || lower.contains("gboard") ||
            lower.contains("ime") || lower.contains("sogou") || lower.contains("baidu.input")
    }

    private fun setOverlayVisible(visible: Boolean) {
        val v = if (visible) View.VISIBLE else View.GONE
        controlBar?.visibility = v
        if (!visible) {
            cardView?.visibility = View.GONE
        }
    }

    private fun stopAndClearFocus() {
        isContinuousReading = false
        autoScrollJob?.cancel()
        pendingQueue.clear()
        seenOnCurrentPage.clear()
        ttsManager.stop()
        cardView?.visibility = View.GONE
        updateMainButtonStyle()
    }

    /** 开始逐条连读（所见即所读：总是从当前屏幕最顶部的新推文开始） */
    private fun startContinuousReading() {
        isContinuousReading = true
        pendingQueue.clear()
        enqueueVisibleTweets()

        // 如果当前屏全部都读过，允许从当前屏第一条重读
        if (pendingQueue.isEmpty()) {
            seenOnCurrentPage.clear()
            enqueueVisibleTweets()
        }

        if (pendingQueue.isEmpty()) {
            isContinuousReading = false
            updateMainButtonStyle()
            Toast.makeText(this, "当前屏幕未检测到可朗读的推文", Toast.LENGTH_SHORT).show()
            return
        }

        playNextFromQueue()
    }

    /** [上] 键：从历史栈回放上一条 */
    private fun playPrevious() {
        autoScrollJob?.cancel()
        if (historyCursor > 0 && historyStack.isNotEmpty()) {
            historyCursor--
            val prevTweet = historyStack[historyCursor]
            isContinuousReading = true
            playTweet(prevTweet)
        } else {
            Toast.makeText(this, "已经是第一条了", Toast.LENGTH_SHORT).show()
        }
    }

    /** [下] 键：直接跳到下一条 */
    private fun playNextManual() {
        autoScrollJob?.cancel()
        isContinuousReading = true

        // 如果之前按过 [上] 在回看历史，先顺着历史往前走
        if (historyCursor >= 0 && historyCursor + 1 < historyStack.size) {
            historyCursor++
            playTweet(historyStack[historyCursor])
            return
        }

        playNextFromQueue()
    }

    private fun playNextFromQueue() {
        if (!isContinuousReading || !isInX) {
            stopContinuousReadingOnly()
            return
        }

        if (pendingQueue.isEmpty()) {
            enqueueVisibleTweets()
        }

        val nextTweet = pendingQueue.pollFirst()
        if (nextTweet != null) {
            seenOnCurrentPage.add(nextTweet)
            recordToHistory(nextTweet)
            playTweet(nextTweet)
            return
        }

        // 当前屏已读完：若开启自动翻页则上滑抓新推文
        if (autoPageEnabled) {
            ttsManager.stop()
            updateMainButtonStyle()
            autoScrollJob = serviceScope.launch {
                performAutoScrollUp()
                delay(900)
                if (!isContinuousReading || !isInX) return@launch
                enqueueVisibleTweets()
                if (pendingQueue.isNotEmpty()) {
                    playNextFromQueue()
                } else {
                    stopContinuousReadingOnly()
                    Toast.makeText(this@XReaderService, "当前页面已全部读完", Toast.LENGTH_SHORT).show()
                }
            }
        } else {
            stopContinuousReadingOnly()
            Toast.makeText(this, "当前屏已读完，请手动下滑", Toast.LENGTH_SHORT).show()
        }
    }

    private fun playTweet(tweet: String) {
        updateMainButtonStyle()

        tvEnglish?.text = tweet
        tvChinese?.text = "翻译中..."
        cardView?.visibility = View.VISIBLE

        translateJob?.cancel()
        translateJob = serviceScope.launch {
            val zh = Translator.enToZh(tweet)
            tvChinese?.text = zh
        }

        // 后台提前预合成队列里的下一条，做到切条零延迟
        pendingQueue.peekFirst()?.let { upcoming ->
            ttsManager.prefetch(upcoming)
        }

        ttsManager.speak(
            text = tweet,
            onFallbackToOffline = {
                Toast.makeText(this, "在线语音暂不可用，已切换离线语音", Toast.LENGTH_SHORT).show()
            },
            onComplete = {
                if (isContinuousReading && isInX) {
                    autoScrollJob = serviceScope.launch {
                        delay(120)
                        playNextFromQueue()
                    }
                } else {
                    updateMainButtonStyle()
                }
            }
        )
    }

    private fun stopContinuousReadingOnly() {
        isContinuousReading = false
        autoScrollJob?.cancel()
        ttsManager.stop()
        updateMainButtonStyle()
    }

    private fun recordToHistory(tweet: String) {
        if (historyStack.lastOrNull() != tweet) {
            historyStack.add(tweet)
            if (historyStack.size > 80) {
                historyStack.removeAt(0)
            }
        }
        historyCursor = historyStack.lastIndex
    }

    private fun enqueueVisibleTweets() {
        val tweets = extractAllTweetsSorted()
        for (t in tweets) {
            if (!seenOnCurrentPage.contains(t) && !pendingQueue.contains(t)) {
                pendingQueue.addLast(t)
            }
        }
    }

    private fun performAutoScrollUp() {
        isAutoScrolling = true
        val dm = resources.displayMetrics
        val x = dm.widthPixels * 0.55f
        val startY = dm.heightPixels * 0.72f
        val endY = dm.heightPixels * 0.22f

        val path = Path().apply {
            moveTo(x, startY)
            lineTo(x, endY)
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, 360))
            .build()
        dispatchGesture(gesture, object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription?) {
                serviceScope.launch {
                    delay(250)
                    isAutoScrolling = false
                }
            }
            override fun onCancelled(gestureDescription: GestureDescription?) {
                isAutoScrolling = false
            }
        }, null)
    }

    override fun onInterrupt() {
        stopContinuousReadingOnly()
    }

    override fun onDestroy() {
        super.onDestroy()
        sharedPrefs.unregisterOnSharedPreferenceChangeListener(prefListener)
        serviceScope.cancel()
        ttsManager.release()
        controlBar?.let { runCatching { windowManager.removeView(it) } }
        cardView?.let { runCatching { windowManager.removeView(it) } }
    }

    private data class CandidateNode(val top: Int, val isDirectText: Boolean, val text: String)

    /** 全面抓取当前屏幕的推文（兼容传统 TextView 与 Jetpack Compose 主推文 View），并去重 */
    private fun extractAllTweetsSorted(): List<String> {
        val root = rootInActiveWindow ?: return emptyList()
        if (root.packageName?.toString() != X_PACKAGE) return emptyList()

        val dm = resources.displayMetrics
        val rawCandidates = mutableListOf<CandidateNode>()
        traverseNodes(root, dm.widthPixels, dm.heightPixels, rawCandidates)

        val sorted = rawCandidates.sortedBy { it.top }

        // 智能去重：如果父容器 contentDescription 与子 TextView 重叠，优先保留更干净的直接文本
        val result = mutableListOf<CandidateNode>()
        for (cand in sorted) {
            val existingIdx = result.indexOfFirst { prev ->
                prev.text == cand.text ||
                    prev.text.contains(cand.text, ignoreCase = true) ||
                    cand.text.contains(prev.text, ignoreCase = true)
            }
            if (existingIdx < 0) {
                result.add(cand)
            } else {
                val prev = result[existingIdx]
                // 优先保留 isDirectText；同类型保留信息更完整的
                if (!prev.isDirectText && cand.isDirectText) {
                    result[existingIdx] = cand
                } else if (prev.isDirectText == cand.isDirectText && cand.text.length > prev.text.length) {
                    result[existingIdx] = cand
                }
            }
        }
        return result.map { it.text }
    }

    private fun traverseNodes(
        node: AccessibilityNodeInfo?,
        screenWidth: Int,
        screenHeight: Int,
        out: MutableList<CandidateNode>
    ) {
        if (node == null || !node.isVisibleToUser) return

        val cls = node.className?.toString() ?: ""
        if (cls.contains("EditText", ignoreCase = true) ||
            cls.contains("Button", ignoreCase = true) ||
            cls.contains("ImageView", ignoreCase = true)
        ) {
            return
        }

        val directText = node.text?.toString()?.takeIf { it.isNotBlank() }
        val descText = if (directText == null) node.contentDescription?.toString()?.takeIf { it.isNotBlank() } else null
        val chosen = directText ?: descText

        if (chosen != null && !TextCleaner.isNoiseNode(chosen)) {
            val rect = Rect()
            node.getBoundsInScreen(rect)
            // 放宽顶部与宽度限制，确保第一级主推文和短推文都能被捕获
            val inVerticalRange = rect.bottom > screenHeight * 0.07 && rect.top < screenHeight * 0.89
            val notLeftNav = rect.left >= screenWidth * 0.08 || rect.width() > screenWidth * 0.22
            if (inVerticalRange && notLeftNav && rect.width() > 36) {
                val cleaned = TextCleaner.clean(chosen)
                if (cleaned.length >= 6 && !TextCleaner.isNoiseNode(cleaned)) {
                    out.add(CandidateNode(rect.top, directText != null, cleaned))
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
            visibility = View.GONE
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
        next.setOnClickListener { playNextManual() }

        val gestureDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (isContinuousReading || ttsManager.isSpeaking) {
                    stopContinuousReadingOnly()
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
                val newSpeed = speeds[speedIndex]
                ttsManager.speed = newSpeed
                Prefs.setSpeed(this@XReaderService, newSpeed)
                Toast.makeText(this@XReaderService, "语速：${newSpeed}x", Toast.LENGTH_SHORT).show()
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
