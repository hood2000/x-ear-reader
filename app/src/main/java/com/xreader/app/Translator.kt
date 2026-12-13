package com.xreader.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

object Translator {
    suspend fun enToZh(text: String): String = withContext(Dispatchers.IO) {
        runCatching {
            val encoded = URLEncoder.encode(text, "UTF-8")
            val url = URL("https://translate.googleapis.com/translate_a/single?client=gtx&sl=auto&tl=zh-CN&dt=t&q=$encoded")
            val conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 5000
                readTimeout = 5000
                setRequestProperty("User-Agent", "Mozilla/5.0")
            }
            val resp = conn.inputStream.bufferedReader().use { it.readText() }
            val json = JSONArray(resp).getJSONArray(0)
            buildString {
                for (i in 0 until json.length()) {
                    append(json.getJSONArray(i).getString(0))
                }
            }
        }.getOrElse { "（翻译请求失败，请检查网络）" }
    }
}
