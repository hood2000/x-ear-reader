package com.xreader.app

object TextCleaner {

    private val urlRegex = Regex("""https?://\S+|t\.co/\S+""")
    private val mentionRegex = Regex("""@\w+""")
    private val hashtagSymbolRegex = Regex("""#""")
    private val emojiAndSymbolRegex = Regex("""[\p{So}\p{Cn}]+""")
    private val multiSpaceRegex = Regex("""\s+""")

    // 匹配详情页时间戳与浏览量行，例如 "11:16 PM · 12 Dec 26 · 199 Views" 或 "23:16 · 2026年12月12日 · 199 次观看"
    private val detailTimestampRegex = Regex(
        """^\d{1,2}:\d{2}\s*(AM|PM)?\s*[·•\-].*""",
        RegexOption.IGNORE_CASE
    )
    private val viewsOrStatsRegex = Regex(
        """^.*([·•]\s*\d+(\.\d+)?[KMB]?\s*(Views?|次观看|Reposts?|Quotes?|Likes?|Bookmarks?)).*$""",
        RegexOption.IGNORE_CASE
    )
    private val dateOnlyRegex = Regex(
        """^(\d{1,2}\s+(Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)(\s+\d{2,4})?|(Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)\s+\d{1,2}(,\s*\d{4})?)$""",
        RegexOption.IGNORE_CASE
    )
    private val headerMetaRegex = Regex("""\b\d+[smhd]\b|Views|AM|PM""", RegexOption.IGNORE_CASE)

    // 常见 X 界面杂音与按钮文案
    private val uiNoiseRegex = Regex(
        """^(\d+[smhd]|\d+(\.\d+)?[KMB]|Post|Ad|Promoted|Show more|Show this thread|Translate post|Translated from.*|Reposted|Follow|Following|Subscribe|View quotes|Post your reply|Who can reply\??|Replying to .*|Discover more|Relevant people|What's happening|Search X|Posts|Replies|Highlights|Media|Likes|For you|Following)$""",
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
        if (text.contains("·") && text.length < 45 && headerMetaRegex.containsMatchIn(text)) {
            return true
        }
        val letterCount = text.count { it.isLetter() }
        if (letterCount < 4) return true
        return false
    }

    fun clean(raw: String): String {
        return raw
            .replace(urlRegex, "")
            .replace(mentionRegex, "")
            .replace(hashtagSymbolRegex, "")
            .replace(emojiAndSymbolRegex, " ")
            .replace(multiSpaceRegex, " ")
            .trim()
    }

    fun splitSentences(text: String): List<String> {
        return text.split(Regex("""(?<=[.!?。！？\n])\s+"""))
            .map { it.trim() }
            .filter { it.length >= 2 }
    }
}
