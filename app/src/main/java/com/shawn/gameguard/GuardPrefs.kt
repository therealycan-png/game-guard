package com.shawn.gameguard

import android.content.Context
import android.content.SharedPreferences

/** Thin SharedPreferences wrapper shared by MainActivity and the service (same process). */
class GuardPrefs(context: Context) {

    val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    var bounceBack: Boolean
        get() = prefs.getBoolean(KEY_BOUNCE, true)
        set(v) = prefs.edit().putBoolean(KEY_BOUNCE, v).apply()

    var adAutoX: Boolean
        get() = prefs.getBoolean(KEY_AD_X, true)
        set(v) = prefs.edit().putBoolean(KEY_AD_X, v).apply()

    var youTubeSkip: Boolean
        get() = prefs.getBoolean(KEY_YT, true)
        set(v) = prefs.edit().putBoolean(KEY_YT, v).apply()

    var debugLogger: Boolean
        get() = prefs.getBoolean(KEY_DEBUG, false)
        set(v) = prefs.edit().putBoolean(KEY_DEBUG, v).apply()

    var protectedGames: Set<String>
        get() = prefs.getStringSet(KEY_GAMES, emptySet())?.toSet() ?: emptySet()
        set(v) = prefs.edit().putStringSet(KEY_GAMES, HashSet(v)).apply()

    var adActivityPatterns: List<String>
        get() = prefs.getString(KEY_AD_PATTERNS, null)
            ?.lines()?.map { it.trim() }?.filter { it.isNotEmpty() }
            ?: GuardStateMachine.DEFAULT_AD_ACTIVITY_PATTERNS
        set(v) = prefs.edit().putString(KEY_AD_PATTERNS, v.joinToString("\n")).apply()

    /** Newest first, one "time  package/class  (activity|window)" entry per line. */
    var activityLog: List<String>
        get() = prefs.getString(KEY_LOG, "")!!.lines().filter { it.isNotEmpty() }
        set(v) = prefs.edit().putString(KEY_LOG, v.take(MAX_LOG).joinToString("\n")).apply()

    fun toConfig(launchers: Set<String>) = GuardStateMachine.Config(
        protectedGames = protectedGames,
        launcherPackages = launchers,
        bounceBackEnabled = bounceBack,
        adAutoXEnabled = adAutoX,
        youTubeSkipEnabled = youTubeSkip,
        adActivityPatterns = adActivityPatterns,
    )

    companion object {
        const val NAME = "guard_prefs"
        const val KEY_BOUNCE = "bounce_back"
        const val KEY_AD_X = "ad_auto_x"
        const val KEY_YT = "youtube_skip"
        const val KEY_DEBUG = "debug_logger"
        const val KEY_GAMES = "protected_games"
        const val KEY_AD_PATTERNS = "ad_activity_patterns"
        const val KEY_LOG = "activity_log"
        const val MAX_LOG = 15
    }
}
