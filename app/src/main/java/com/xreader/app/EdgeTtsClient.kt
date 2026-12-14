package com.xreader.app

import android.content.Context
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.TimeUnit

class EdgeTtsClient(private val context: Context) {

    companion object {
        private const val TRUSTED_CLIENT_TOKEN = "6A5AA1D4EAFF4E9FB37E23D68491D6F4"
        private const val SEC_MS_GEC_VERSION = "1-130.0.2849.68"
        // AndrewMultilingual 英文极其地道，且遇到中英混杂推文也能自然过渡
        private const val DEFAULT_VOICE = "en-US-AndrewMultilingualNeural"
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .writeTimeout(6, TimeUnit.SECONDS)
        .build()

    /** 将文本合成为本地缓存 MP3 文件 */
    suspend fun synthesizeToFile(text: String, speed: Float): File = withContext(Dispatchers.IO) {
        val cacheKey = "${text.hashCode()}_${(speed * 100).toInt()}"
        val outFile = File(context.cacheDir, "edge_$cacheKey.mp3")
        if (outFile.exists() && outFile.length() > 512) {
            return@withContext outFile
        }

        val reqId = UUID.randomUUID().toString().replace("-", "")
        val secMsGec = generateSecMsGec()
        val url = "wss://speech.platform.bing.com/consumer/speech/synthesize/readaloud/edge/v1" +
            "?TrustedClientToken=$TRUSTED_CLIENT_TOKEN" +
            "&Sec-MS-GEC=$secMsGec" +
            "&Sec-MS-GEC-Version=$SEC_MS_GEC_VERSION" +
            "&ConnectionId=$reqId"

        val request = Request.Builder()
            .url(url)
            .header("Pragma", "no-cache")
            .header("Cache-Control", "no-cache")
            .header("Origin", "chrome-extension://jdiccldimpdaibmpdkjnbmckianbfold")
            .header(
                "User-Agent",
                "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36 Edg/130.0.0.0"
            )
            .build()

        val result = CompletableDeferred<ByteArray>()
        val audioBuf = ByteArrayOutputStream()

        val ws = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                val ts = rfc1123Timestamp()
                val configMsg = "X-Timestamp:$ts\r\n" +
                    "Content-Type:application/json; charset=utf-8\r\n" +
                    "Path:speech.config\r\n\r\n" +
                    "{\"context\":{\"synthesis\":{\"audio\":{\"metadataoptions\":{\"sentenceBoundaryEnabled\":\"false\",\"wordBoundaryEnabled\":\"false\"},\"outputFormat\":\"audio-24khz-48kbitrate-mono-mp3\"}}}}"
                webSocket.send(configMsg)

                val pct = ((speed - 1.0f) * 100).toInt().coerceIn(-50, 100)
                val rateStr = if (pct >= 0) "+${pct}%" else "${pct}%"
                val escapedText = escapeXml(text)
                val ssml = "<speak version='1.0' xmlns='http://www.w3.org/2001/10/synthesis' xml:lang='en-US'>" +
                    "<voice name='$DEFAULT_VOICE'>" +
                    "<prosody pitch='+0Hz' rate='$rateStr' volume='+0%'>$escapedText</prosody>" +
                    "</voice></speak>"

                val ssmlMsg = "X-RequestId:$reqId\r\n" +
                    "Content-Type:application/ssml+xml\r\n" +
                    "X-Timestamp:$ts\r\n" +
                    "Path:ssml\r\n\r\n$ssml"
                webSocket.send(ssmlMsg)
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                val arr = bytes.toByteArray()
                if (arr.size > 2) {
                    val headerLen = ((arr[0].toInt() and 0xFF) shl 8) or (arr[1].toInt() and 0xFF)
                    val audioStart = 2 + headerLen
                    if (audioStart < arr.size) {
                        val header = String(arr, 2, headerLen, Charsets.UTF_8)
                        if (header.contains("Path:audio")) {
                            audioBuf.write(arr, audioStart, arr.size - audioStart)
                        }
                    }
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (text.contains("Path:turn.end")) {
                    webSocket.close(1000, "done")
                    if (!result.isCompleted) {
                        result.complete(audioBuf.toByteArray())
                    }
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (!result.isCompleted) {
                    result.completeExceptionally(t)
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (!result.isCompleted) {
                    val data = audioBuf.toByteArray()
                    if (data.isNotEmpty()) result.complete(data)
                    else result.completeExceptionally(IllegalStateException("Edge TTS closed without audio: $code $reason"))
                }
            }
        })

        try {
            val mp3Bytes = withTimeout(12_000) { result.await() }
            if (mp3Bytes.size < 256) {
                throw IllegalStateException("Edge TTS returned empty audio")
            }
            outFile.writeBytes(mp3Bytes)
            pruneCache()
            outFile
        } catch (e: Exception) {
            ws.cancel()
            throw e
        }
    }

    private fun generateSecMsGec(): String {
        val unixSec = System.currentTimeMillis() / 1000L
        val winEpochSec = unixSec + 11644473600L
        val roundedSec = winEpochSec - (winEpochSec % 300L)
        val ticks = roundedSec * 10_000_000L
        val strToHash = "$ticks$TRUSTED_CLIENT_TOKEN"
        val digest = MessageDigest.getInstance("SHA-256").digest(strToHash.toByteArray(Charsets.US_ASCII))
        return digest.joinToString("") { "%02X".format(it) }
    }

    private fun rfc1123Timestamp(): String {
        val sdf = SimpleDateFormat("EEE MMM dd yyyy HH:mm:ss 'GMT'Z", Locale.US)
        sdf.timeZone = TimeZone.getTimeZone("UTC")
        return sdf.format(Date())
    }

    private fun escapeXml(input: String): String {
        return input
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&apos;")
    }

    private fun pruneCache() {
        val files = context.cacheDir.listFiles { f -> f.name.startsWith("edge_") && f.name.endsWith(".mp3") } ?: return
        if (files.size > 30) {
            files.sortedBy { it.lastModified() }.take(files.size - 20).forEach { it.delete() }
        }
    }
}
