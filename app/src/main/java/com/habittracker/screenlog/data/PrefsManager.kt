package com.habittracker.screenlog.data

import android.content.Context

class PrefsManager(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var rhythmMode: RhythmMode
        get() {
            val raw = prefs.getString(KEY_RHYTHM_MODE, RhythmMode.MODERN.name)
            return try {
                RhythmMode.valueOf(raw ?: RhythmMode.MODERN.name)
            } catch (e: Exception) {
                RhythmMode.MODERN
            }
        }
        set(value) {
            prefs.edit().putString(KEY_RHYTHM_MODE, value.name).apply()
        }

    /**
     * Relative minutes from midnight (00:00 = 0, 23:30 = -30, 23:00 = -60, 00:30 = +30).
     */
    var modernTargetBedtimeMinutes: Int
        get() = prefs.getInt(KEY_TARGET_BEDTIME_MIN, 0)
        set(value) {
            prefs.edit().putInt(KEY_TARGET_BEDTIME_MIN, value).apply()
        }

    companion object {
        private const val PREFS_NAME = "screen_rhythm_prefs"
        private const val KEY_RHYTHM_MODE = "rhythm_mode"
        private const val KEY_TARGET_BEDTIME_MIN = "modern_target_bedtime_min"
    }
}
