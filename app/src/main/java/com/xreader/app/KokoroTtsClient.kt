package com.xreader.app

import android.content.Context
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap

class KokoroTtsClient(private val context: Context) {

    private var tts: OfflineTts? = null
    private val initMutex = Mutex()
    private val synthMutex = Mutex()

    // 预合成音频缓存（key -> PCM FloatArray）
    private val pcmCache = ConcurrentHashMap<String, FloatArray>()

    @Volatile var speakerId: Int = 0

    suspend fun ensureInitialized(): OfflineTts = initMutex.withLock {
        tts?.let { return it }
        withContext(Dispatchers.IO) {
            val modelDirName = "kokoro"
            val assetFiles = context.assets.list(modelDirName)?.toSet() ?: emptySet()
            val modelFile = if (assetFiles.contains("model.int8.onnx")) {
                "$modelDirName/model.int8.onnx"
            } else {
                "$modelDirName/model.onnx"
            }
            val dataDir = copyAssetDirToFiles("$modelDirName/espeak-ng-data")

            val config = OfflineTtsConfig(
                model = OfflineTtsModelConfig(
                    kokoro = OfflineTtsKokoroModelConfig(
                        model = modelFile,
                        voices = "$modelDirName/voices.bin",
                        tokens = "$modelDirName/tokens.txt",
                        dataDir = dataDir.absolutePath
                    ),
                    numThreads = 4,
                    debug = false,
                    provider = "cpu"
                )
            )
            OfflineTts(assetManager = context.assets, config = config).also {
                tts = it
            }
        }
    }

    suspend fun sampleRate(): Int = ensureInitialized().sampleRate()

    /** 合成单块文本（带缓存） */
    suspend fun synthesizeChunk(chunk: String, speed: Float): FloatArray = withContext(Dispatchers.Default) {
        val key = "${chunk.hashCode()}_${(speed * 100).toInt()}"
        pcmCache[key]?.let { return@withContext it }

        val engine = ensureInitialized()
        val samples = synthMutex.withLock {
            engine.generate(text = chunk, sid = speakerId, speed = speed).samples
        }

        if (samples.isNotEmpty()) {
            if (pcmCache.size > 16) pcmCache.clear()
            pcmCache[key] = samples
        }
        samples
    }

    fun release() {
        pcmCache.clear()
        tts?.release()
        tts = null
    }

    private fun copyAssetDirToFiles(assetPath: String): File {
        val outDir = File(context.filesDir, assetPath)
        if (outDir.exists() && outDir.list()?.isNotEmpty() == true) return outDir
        copyRecursive(assetPath, outDir)
        return outDir
    }

    private fun copyRecursive(assetPath: String, target: File) {
        val list = context.assets.list(assetPath) ?: return
        if (list.isEmpty()) {
            target.parentFile?.mkdirs()
            context.assets.open(assetPath).use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            }
        } else {
            target.mkdirs()
            for (child in list) {
                copyRecursive("$assetPath/$child", File(target, child))
            }
        }
    }
}
