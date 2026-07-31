package com.musicvideo.recorder

import android.content.Context

/**
 * Small SharedPreferences wrapper used to pass setup choices
 * (resolution, stabilization, audio track) from SetupActivity
 * into RecordActivity.
 */
object Prefs {
    private const val FILE = "music_video_recorder_prefs"
    private const val KEY_RESOLUTION = "resolution"
    private const val KEY_STABILIZATION = "stabilization"
    private const val KEY_AUDIO_URI = "audio_uri"

    // Resolution keys map to CameraX Quality constants (resolved in RecordActivity)
    const val RES_4K = "4K"
    const val RES_1080P = "1080P"
    const val RES_720P = "720P"

    fun save(context: Context, resolution: String, stabilization: Boolean, audioUri: String) {
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
            .putString(KEY_RESOLUTION, resolution)
            .putBoolean(KEY_STABILIZATION, stabilization)
            .putString(KEY_AUDIO_URI, audioUri)
            .apply()
    }

    fun getResolution(context: Context): String =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getString(KEY_RESOLUTION, RES_1080P) ?: RES_1080P

    fun getStabilization(context: Context): Boolean =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getBoolean(KEY_STABILIZATION, true)

    fun getAudioUri(context: Context): String? =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
            .getString(KEY_AUDIO_URI, null)
}
