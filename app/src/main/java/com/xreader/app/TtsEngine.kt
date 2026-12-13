package com.xreader.app

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import java.io.File

class TtsEngine(private val context: Context) {

    private var tts: OfflineTts? = null
    private var audioTrack: AudioTrack? = null
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private var playJob: Job? = null

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var focusRequest: AudioFocusRequest? = null

    @Volatile var isSpeaking: Boolean = false
        private set

    @Volatile var speed: Float = 1.15f
    @Volatile var speakerId: Int = 0

    var lastPlayedText: String = ""
        private set

    suspend fun init(modelDirName: String = "kokoro-en-v0_19") = withContext(Dispatchers.IO) {
        if (tts != null) return@withContext
        val dataDir = copyAssetDirToFiles("$modelDirName/espeak-ng-data")

        val config = OfflineTtsConfig(
            model = OfflineTtsModelConfig(
                kokoro = OfflineTtsKokoroModelConfig(
                    model = "$modelDirName/model.onnx",
                    voices = "$modelDirName/voices.bin",
                    tokens = "$modelDirName/tokens.txt",
                    dataDir = dataDir.absolutePath
                ),
                numThreads = 4,
                debug = false,
                provider = "cpu"
            )
        )
        tts = OfflineTts(assetManager = context.assets, config = config)
    }

    fun speak(fullText: String, onComplete: (() -> Unit)? = null) {
        val engine = tts ?: return
        val sentences = TextCleaner.splitSentences(fullText)
        if (sentences.isEmpty()) {
            onComplete?.invoke()
            return
        }

        stop()
        lastPlayedText = fullText
        requestAudioFocus()
        isSpeaking = true

        playJob = scope.launch {
            val sampleRate = engine.sampleRate()
            val track = createAudioTrack(sampleRate)
            audioTrack = track
            track.play()

            val audioQueue = Channel<FloatArray>(capacity = 2)
            var completedNormally = false

            val producer = launch(Dispatchers.Default) {
                for (sentence in sentences) {
                    if (!isActive) break
                    val generated = engine.generate(
                        text = sentence,
                        sid = speakerId,
                        speed = speed
                    )
                    if (generated.samples.isNotEmpty()) {
                        audioQueue.send(generated.samples)
                    }
                }
                audioQueue.close()
            }

            try {
                for (samples in audioQueue) {
                    if (!isActive) break
                    track.write(samples, 0, samples.size, AudioTrack.WRITE_BLOCKING)
                }
                if (isActive) {
                    completedNormally = true
                }
            } finally {
                producer.cancel()
                withContext(NonCancellable) {
                    isSpeaking = false
                    releaseTrack(track)
                    abandonAudioFocus()
                }
                if (completedNormally && onComplete != null) {
                    withContext(Dispatchers.Main) {
                        onComplete()
                    }
                }
            }
        }
    }

    fun stop() {
        playJob?.cancel()
        playJob = null
        isSpeaking = false
        audioTrack?.let { releaseTrack(it) }
        audioTrack = null
        abandonAudioFocus()
    }

    fun release() {
        stop()
        scope.cancel()
        tts?.release()
        tts = null
    }

    private fun createAudioTrack(sampleRate: Int): AudioTrack {
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_FLOAT
        )
        return AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(minBuf * 2)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
    }

    private fun releaseTrack(track: AudioTrack) {
        runCatching {
            if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                track.pause()
                track.flush()
            }
            track.release()
        }
    }

    private fun requestAudioFocus() {
        val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            .setOnAudioFocusChangeListener { change ->
                if (change == AudioManager.AUDIOFOCUS_LOSS || change == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) {
                    stop()
                }
            }
            .build()
        focusRequest = req
        audioManager.requestAudioFocus(req)
    }

    private fun abandonAudioFocus() {
        focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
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
