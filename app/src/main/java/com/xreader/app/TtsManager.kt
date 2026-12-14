package com.xreader.app

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaPlayer
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import java.io.File

class TtsManager(private val context: Context) {

    private val edgeClient = EdgeTtsClient(context)
    private val kokoroClient = KokoroTtsClient(context)

    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private var playJob: Job? = null
    private var prefetchJob: Job? = null

    private var mediaPlayer: MediaPlayer? = null
    private var audioTrack: AudioTrack? = null

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var focusRequest: AudioFocusRequest? = null

    @Volatile var mode: TtsMode = Prefs.getTtsMode(context)
    @Volatile var speed: Float = Prefs.getSpeed(context)
    @Volatile var isSpeaking: Boolean = false
        private set

    /** 仅在用户选择离线模式时预加载 Kokoro，在线模式实现零等待秒开 */
    fun warmupIfNeeded() {
        if (mode == TtsMode.KOKORO_OFFLINE) {
            scope.launch { runCatching { kokoroClient.ensureInitialized() } }
        }
    }

    /** 后台提前预合成下一条推文，实现切条 0 延迟 */
    fun prefetch(nextText: String) {
        if (nextText.isBlank()) return
        prefetchJob?.cancel()
        val currentMode = mode
        val currentSpeed = speed
        prefetchJob = scope.launch {
            runCatching {
                when (currentMode) {
                    TtsMode.EDGE_ONLINE -> edgeClient.synthesizeToFile(nextText, currentSpeed)
                    TtsMode.KOKORO_OFFLINE -> {
                        val firstChunk = TextCleaner.chunkText(nextText).firstOrNull()
                        if (firstChunk != null) {
                            kokoroClient.synthesizeChunk(firstChunk, currentSpeed)
                        }
                    }
                }
                        Unit
            }
        }
    }

    fun speak(
        text: String,
        onFallbackToOffline: (() -> Unit)? = null,
        onComplete: (() -> Unit)? = null
    ) {
        if (text.isBlank()) {
            onComplete?.invoke()
            return
        }

        stop()
        requestAudioFocus()
        isSpeaking = true

        val currentMode = mode
        val currentSpeed = speed

        playJob = scope.launch {
            var completedNormally = false
            try {
                if (currentMode == TtsMode.EDGE_ONLINE) {
                    val mp3File = runCatching {
                        edgeClient.synthesizeToFile(text, currentSpeed)
                    }.getOrNull()

                    if (mp3File != null && isActive) {
                        playMp3File(mp3File)
                        if (isActive) completedNormally = true
                    } else if (isActive) {
                        // 在线失败时自动无感回退到离线 Kokoro
                        withContext(Dispatchers.Main) { onFallbackToOffline?.invoke() }
                        playWithKokoro(text, currentSpeed)
                        if (isActive) completedNormally = true
                    }
                } else {
                    playWithKokoro(text, currentSpeed)
                    if (isActive) completedNormally = true
                }
            } finally {
                withContext(NonCancellable) {
                    isSpeaking = false
                    releaseMediaPlayer()
                    releaseAudioTrack()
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

    private suspend fun playMp3File(file: File) {
        val done = CompletableDeferred<Unit>()
        val mp = MediaPlayer().apply {
            setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            setDataSource(file.absolutePath)
            setOnCompletionListener {
                if (!done.isCompleted) done.complete(Unit)
            }
            setOnErrorListener { _, _, _ ->
                if (!done.isCompleted) done.complete(Unit)
                true
            }
            prepare()
            start()
        }
        mediaPlayer = mp
        try {
            done.await()
        } finally {
            releaseMediaPlayer()
        }
    }

    private suspend fun playWithKokoro(fullText: String, currentSpeed: Float) = coroutineScope {
        val chunks = TextCleaner.chunkText(fullText, maxChars = 220)
        if (chunks.isEmpty()) return@coroutineScope

        val sampleRate = kokoroClient.sampleRate()
        val track = createAudioTrack(sampleRate)
        audioTrack = track
        track.play()

        val audioQueue = Channel<FloatArray>(capacity = 2)
        val producer = launch(Dispatchers.Default) {
            for (chunk in chunks) {
                if (!isActive) break
                val samples = kokoroClient.synthesizeChunk(chunk, currentSpeed)
                if (samples.isNotEmpty()) {
                    audioQueue.send(samples)
                }
            }
            audioQueue.close()
        }

        try {
            for (samples in audioQueue) {
                if (!isActive) break
                track.write(samples, 0, samples.size, AudioTrack.WRITE_BLOCKING)
            }
        } finally {
            producer.cancel()
            releaseAudioTrack()
        }
    }

    fun stop() {
        playJob?.cancel()
        playJob = null
        isSpeaking = false
        releaseMediaPlayer()
        releaseAudioTrack()
        abandonAudioFocus()
    }

    fun release() {
        stop()
        prefetchJob?.cancel()
        scope.cancel()
        kokoroClient.release()
    }

    private fun releaseMediaPlayer() {
        mediaPlayer?.let { mp ->
            runCatching {
                if (mp.isPlaying) mp.stop()
                mp.release()
            }
        }
        mediaPlayer = null
    }

    private fun releaseAudioTrack() {
        audioTrack?.let { track ->
            runCatching {
                if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                    track.pause()
                    track.flush()
                }
                track.release()
            }
        }
        audioTrack = null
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
}
