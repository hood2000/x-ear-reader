package com.xreader.app

import android.accessibilityservice.AccessibilityService
import android.graphics.Color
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
import kotlin.math.abs

class XReaderService : AccessibilityService() {

    private lateinit var windowManager: WindowManager
    private lateinit var ttsEngine: TtsEngine
    private var bubbleView: TextView? = null
    private var cardView: View? = null
    private var tvEnglish: TextView? = null
    private var tvChinese: TextView? = null

    private val serviceScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var scrollDebounceJob: Job? = null
    private var translateJob: Job? = null

    private val speeds = listOf(0.8f, 0.9f, 1.0f, 1.15f)
    private var speedIndex = 1

    private var autoReadEnabled = true
    private var lastReadText = ""

    override fun onServiceConnected() {
        super.onServiceConnected()
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        ttsEngine = TtsEngine(this)

        showFloatingBubble()
        initSubtitleCard()

        serviceScope.launch {
            bubbleView?.text = "..."
            ttsEngine.init()
            updateBubbleStyle()
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString() ?: return
        val inX = (pkg == "com.twitter.android")

        bubbleView?.visibility = if (inX) View.VISIBLE else View.GONE
        if (!inX) {
            cardView?.visibility = View.GONE
            return
        }

        if (autoReadEnabled && event.eventType == AccessibilityEvent.TYPE_VIEW_SCROLLED) {
            scrollDebounceJob?.cancel()
            scrollDebounceJob = serviceScope.launch {
                delay(900)
                val tweet = extractCenterTweet()
                if (!tweet.isNullOrBlank() && tweet != lastReadText) {
                    readTweetWithCard(tweet)
                }
            }
        }
    }

    private fun readTweetWithCard(tweet: String) {
        lastReadText = tweet
        ttsEngine.speak(tweet)
        bubbleView?.text = "停"

        tvEnglish?.text = tweet
        tvChinese?.text = "翻译中..."
        cardView?.visibility = View.VISIBLE

        translateJob?.cancel()
        translateJob = serviceScope.launch {
            val zh = Translator.enToZh(tweet)
            tvChinese?.text = zh
        }
    }

    override fun onInterrupt() {
        ttsEngine.stop()
    }

    override fun onDestroy() {
        super.onDestroy()
        serviceScope.cancel()
        ttsEngine.release()
        bubbleView?.let { runCatching { windowManager.removeView(it) } }
        cardView?.let { runCatching { windowManager.removeView(it) } }
    }

    private fun extractCenterTweet(): String? {
        val root = rootInActiveWindow ?: return null
        val dm = resources.displayMetrics
        val centerY = dm.heightPixels * 0.45f
        val centerX = dm.widthPixels * 0.5f

        val candidates = mutableListOf<Pair<Float, String>>()
        traverseNodes(root, centerX, centerY, dm.heightPixels, candidates)
        return candidates.minByOrNull { it.first }?.second
    }

    private fun traverseNodes(
        node: AccessibilityNodeInfo?,
        centerX: Float,
        centerY: Float,
        screenHeight: Int,
        out: MutableList<Pair<Float, String>>
    ) {
        if (node == null || !node.isVisibleToUser) return

        val rawText = node.text?.toString()
        if (!rawText.isNullOrBlank() && !TextCleaner.isNoiseNode(rawText)) {
            val rect = Rect()
            node.getBoundsInScreen(rect)
            if (rect.top > screenHeight * 0.12 && rect.bottom < screenHeight * 0.88 && rect.width() > 200) {
                val cleaned = TextCleaner.clean(rawText)
                if (cleaned.length >= 15) {
                    val dist = abs(rect.centerY() - centerY) + abs(rect.centerX() - centerX) * 0.5f
                    out.add(dist to cleaned)
                }
            }
        }

        for (i in 0 until node.childCount) {
            traverseNodes(node.getChild(i), centerX, centerY, screenHeight, out)
        }
    }

    private fun updateBubbleStyle() {
        bubbleView?.apply {
            text = if (autoReadEnabled) "自" else "读"
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor(if (autoReadEnabled) "#CC00BA7C" else "#CC1D9BF0"))
            }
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

    private fun showFloatingBubble() {
        val sizePx = (52 * resources.displayMetrics.density).toInt()
        val bubble = TextView(this).apply {
            text = "自"
            textSize = 16f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
        }

        val params = WindowManager.LayoutParams(
            sizePx,
            sizePx,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = resources.displayMetrics.widthPixels - sizePx - 24
            y = resources.displayMetrics.heightPixels / 2
        }

        val gestureDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (ttsEngine.isSpeaking) {
                    ttsEngine.stop()
                    updateBubbleStyle()
                } else {
                    val tweet = extractCenterTweet()
                    if (tweet != null) readTweetWithCard(tweet)
                    else Toast.makeText(this@XReaderService, "未检测到推文", Toast.LENGTH_SHORT).show()
                }
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                autoReadEnabled = !autoReadEnabled
                updateBubbleStyle()
                Toast.makeText(
                    this@XReaderService,
                    if (autoReadEnabled) "已开启：划屏自动连读" else "已切换：手动点击朗读",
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

        bubble.setOnTouchListener { _, event ->
            gestureDetector.onTouchEvent(event)
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initX = params.x; initY = params.y
                    touchX = event.rawX; touchY = event.rawY
                }
                MotionEvent.ACTION_MOVE -> {
                    params.x = initX + (event.rawX - touchX).toInt()
                    params.y = initY + (event.rawY - touchY).toInt()
                    windowManager.updateViewLayout(bubble, params)
                }
            }
            true
        }

        bubbleView = bubble
        updateBubbleStyle()
        windowManager.addView(bubble, params)
    }
}
