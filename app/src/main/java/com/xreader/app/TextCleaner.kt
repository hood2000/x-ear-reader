package com.xreader.app

object TextCleaner {

    private val urlRegex = Regex("""https?://\S+|t\.co/\S+""")
    private val mentionRegex = Regex("""@\w+""")
    private val hashtagSymbolRegex = Regex("""#""")
    private val emojiAndSymbolRegex = Regex("""[\p{So}\p{Cn}]+""")
    private val multiSpaceRegex = Regex("""\s+""")

    // 整行就是时间戳/浏览量的杂音节点
    private val detailTimestampRegex = Regex(
        """^\d{1,2}:\d{2}\s*(AM|PM)?\s*[·•\-].*""",
        RegexOption.IGNORE_CASE
    )
    private val viewsOrStatsRegex = Regex(
        """^\s*(\d+(\.\d+)?[KMB]?\s*(Views?|次观看|Reposts?|Quotes?|Likes?|Bookmarks?|Replies?)\s*[·•]?\s*)+$""",
        RegexOption.IGNORE_CASE
    )
    private val dateOnlyRegex = Regex(
        """^(\d{1,2}\s+(Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)(\s+\d{2,4})?|(Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)\s+\d{1,2}(,\s*\d{4})?)$""",
        RegexOption.IGNORE_CASE
    )
    private val headerMetaRegex = Regex("""\b\d+[smhd]\b|Views|AM|PM""", RegexOption.IGNORE_CASE)

    // 混合文本中末尾附带的时间戳/浏览量/互动统计（只剥离尾部，保留正文）
    private val trailingTimestampRegex = Regex(
        """[\s·•\-]*\d{1,2}:\d{2}\s*(AM|PM)?\s*[·•\-].*$""",
        RegexOption.IGNORE_CASE
    )
    private val trailingViewsRegex = Regex(
        """[\s·•\-]*\d+(\.\d+)?[KMB]?\s*(Views?|次观看).*$""",
        RegexOption.IGNORE_CASE
    )
    private val leadingReplyingToRegex = Regex(
        """^Replying to\s+(@\w+[\s,and]*)+""",
        RegexOption.IGNORE_CASE
    )

    // 常见 X 界面按钮与导航杂音
    private val uiNoiseRegex = Regex(
        """^(\d+[smhd]|\d+(\.\d+)?[KMB]|Post|Ad|Promoted|Show more|Show this thread|Translate post|Translated from.*|Reposted|Follow|Following|Subscribe|View quotes|Post your reply|Who can reply\??|Replying to .*|Discover more|Relevant people|What's happening|Search X|Posts|Replies|Highlights|Media|Likes|For you|Home|Explore|Notifications|Messages|Grok|Bookmarks|Profile|More|Verified account)$""",
        RegexOption.IGNORE_CASE
    )

    fun isNoiseNode(raw: String): Boolean {
        val text = raw.trim()
        if (text.length < 6) return true
        if (uiNoiseRegex.matches(text)) return true
        if (detailTimestampRegex.matches(text)) return true
        if (viewsOrStatsRegex.matches(text)) return true
        if (dateOnlyRegex.matches(text)) return true
        if (text.startsWith("@") && !text.contains(" ")) return true
        // 仅当整段较短且像头部元数据（如 "John Doe · 2h"）时判定为杂音，避免误杀带时间戳的完整推文
        if (text.contains("·") && text.length < 40 && headerMetaRegex.containsMatchIn(text)) {
            return true
        }
        val letterCount = text.count { it.isLetter() }
        if (letterCount < 4) return true
        return false
    }

    fun clean(raw: String): String {
        return raw
            .replace(leadingReplyingToRegex, "")
            .replace(trailingTimestampRegex, "")
            .replace(trailingViewsRegex, "")
            .replace(urlRegex, "")
            .replace(mentionRegex, "")
            .replace(hashtagSymbolRegex, "")
            .replace(emojiAndSymbolRegex, " ")
            .replace(multiSpaceRegex, " ")
            .trim()
    }

    /** 将短句合并为 180-240 字符的较长文本块，大幅减少推理调用次数与句间停顿 */
    fun chunkText(text: String, maxChars: Int = 220): List<String> {
        val sentences = text.split(Regex("""(?<=[.!?。！？\n])\s+"""))
            .map { it.trim() }
            .filter { it.length >= 2 }

        if (sentences.isEmpty()) return emptyList()

        val chunks = mutableListOf<String>()
        val buf = StringBuilder()

        for (s in sentences) {
            if (buf.isEmpty()) {
                buf.append(s)
            } else if (buf.length + 1 + s.length <= maxChars) {
                buf.append(' ').append(s)
            } else {
                chunks.add(buf.toString())
                buf.clear()
                buf.append(s)
            }
        }
        if (buf.isNotEmpty()) {
            chunks.add(buf.toString())
        }
        return chunks
    }
}
