package com.xreader.app

object TextCleaner {

    private val urlRegex = Regex("""https?://\S+|t\.co/\S+""")
    private val mentionRegex = Regex("""@\w+""")
    private val hashtagSymbolRegex = Regex("""#""")
    private val emojiAndSymbolRegex = Regex("""[\p{So}\p{Cn}]+""")
    private val multiSpaceRegex = Regex("""\s+""")

    private val uiNoiseRegex = Regex(
        """^(\d+[smhd]|\d+(\.\d+)?[KMB]|Ad|Promoted|Show more|Translate post|Reposted|Follow|Subscribe|View quotes)$""",
        RegexOption.IGNORE_CASE
    )

    fun isNoiseNode(raw: String): Boolean {
        val text = raw.trim()
        if (text.length < 15) return true
        if (uiNoiseRegex.matches(text)) return true
        if (text.startsWith("@") && !text.contains(" ")) return true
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
