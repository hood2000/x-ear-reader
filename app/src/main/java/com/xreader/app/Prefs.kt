package com.xreader.app

import android.content.Context

enum class TtsMode(val key: String, val label: String) {
    EDGE_ONLINE("edge", "在线 Edge-TTS（极速）"),
    KOKORO_OFFLINE("kokoro", "离线 Kokoro（本地）");

    companion object {
        fun fromKey(key: String?): TtsMode =
            entries.firstOrNull { it.key == key } ?: EDGE_ONLINE
    }
}

object Prefs {
    const val PREFS_NAME = "x_ear_reader_prefs"
    const val KEY_TTS_MODE = "tts_mode"
    const val KEY_SPEED = "tts_speed"

    fun getTtsMode(context: Context): TtsMode {
        val sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return TtsMode.fromKey(sp.getString(KEY_TTS_MODE, TtsMode.EDGE_ONLINE.key))
    }

    fun setTtsMode(context: Context, mode: TtsMode) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_TTS_MODE, mode.key)
            .apply()
    }

    fun getSpeed(context: Context): Float {
        val sp = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return sp.getFloat(KEY_SPEED, 1.15f)
    }

    fun setSpeed(context: Context, speed: Float) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putFloat(KEY_SPEED, speed)
            .apply()
    }
}
