package com.shawn.gameguard

/**
 * Pure Kotlin decision engine for the accessibility service.
 *
 * It has no Android dependencies, so it can be unit-tested on the JVM. The service feeds it
 * already-filtered events and executes whatever [Action] it returns. All times are in
 * milliseconds from a monotonic clock (the service uses SystemClock.uptimeMillis()).
 */
class GuardStateMachine(config: Config = Config()) {

    data class Config(
        val protectedGames: Set<String> = emptySet(),
        val launcherPackages: Set<String> = emptySet(),
        val bounceBackEnabled: Boolean = true,
        val adAutoXEnabled: Boolean = true,
        val youTubeSkipEnabled: Boolean = true,
        val adActivityPatterns: List<String> = DEFAULT_AD_ACTIVITY_PATTERNS,
    )

    enum class EventKind { WINDOW_STATE_CHANGED, WINDOW_CONTENT_CHANGED }

    /**
     * @param className the event's class name. For WINDOW_STATE_CHANGED this is usually the
     *   Activity class, but it can also be a dialog or a plain View.
     * @param isActivity true only when the service confirmed [className] is a real Activity
     *   of [packageName]. Non-activity windows (dialogs, popups) never change the tracked Activity.
     */
    data class Event(
        val packageName: String?,
        val className: String?,
        val kind: EventKind,
        val timeMs: Long,
        val isActivity: Boolean = false,
    )

    sealed class Action {
        object None : Action()
        object GlobalBack : Action()
        /** Look for ad close / skip nodes in the active window of [packageName]. */
        data class ScanAdClose(val packageName: String) : Action()
        object ScanYouTubeSkip : Action()
    }

    @Volatile
    var config: Config = config

    var lastProtectedGamePackage: String? = null
        private set
    var lastProtectedGameTimestamp: Long = 0L
        private set

    /** Last foreground package seen through a WINDOW_STATE_CHANGED event (filtered set only). */
    var lastForegroundPackage: String? = null
        private set

    /** Current Activity class per protected game package. */
    private val currentActivity = HashMap<String, String>()

    private var lastBackTime = NEVER
    private var lastClickTime = NEVER
    private var lastAdScanTime = NEVER
    private var lastYouTubeScanTime = NEVER

    fun currentActivityOf(pkg: String): String? = currentActivity[pkg]

    /** The only packages the service may react to. Everything else is dropped immediately. */
    fun isRelevantPackage(pkg: String?): Boolean {
        if (pkg == null) return false
        val c = config
        return pkg == PLAY_STORE || pkg == YOUTUBE || pkg in c.launcherPackages || pkg in c.protectedGames
    }

    fun onEvent(event: Event): Action {
        val pkg = event.packageName ?: return Action.None
        if (!isRelevantPackage(pkg)) return Action.None
        val c = config
        val now = event.timeMs
        val stateChange = event.kind == EventKind.WINDOW_STATE_CHANGED

        // 1. Launcher / home screen: user navigated manually, disarm the bounce-back.
        if (pkg in c.launcherPackages && pkg !in c.protectedGames) {
            if (stateChange) {
                lastProtectedGamePackage = null
                lastForegroundPackage = pkg
            }
            return Action.None
        }

        // 2. Play Store: bounce back only when it came straight from a protected game.
        if (pkg == PLAY_STORE) {
            if (!stateChange) return Action.None
            val previous = lastForegroundPackage
            lastForegroundPackage = pkg
            val game = lastProtectedGamePackage
            if (c.bounceBackEnabled &&
                game != null &&
                previous == game &&
                now - lastProtectedGameTimestamp in 0..BOUNCE_WINDOW_MS &&
                now - lastBackTime >= COOLDOWN_MS
            ) {
                lastBackTime = now
                // One game -> store switch yields at most one BACK. The game re-arms it.
                lastProtectedGamePackage = null
                return Action.GlobalBack
            }
            return Action.None
        }

        // 3. YouTube: auto-skip only.
        if (pkg == YOUTUBE) {
            if (stateChange) lastForegroundPackage = pkg
            if (!c.youTubeSkipEnabled || !clickCooldownOver(now)) return Action.None
            if (!stateChange && now - lastYouTubeScanTime < CONTENT_SCAN_THROTTLE_MS) return Action.None
            lastYouTubeScanTime = now
            return Action.ScanYouTubeSkip
        }

        // 4. Protected game.
        if (pkg in c.protectedGames) {
            lastProtectedGamePackage = pkg
            lastProtectedGameTimestamp = now
            if (stateChange) {
                lastForegroundPackage = pkg
                val cls = event.className
                if (event.isActivity && cls != null) currentActivity[pkg] = cls
            }
            if (!c.adAutoXEnabled || !clickCooldownOver(now)) return Action.None
            val activity = currentActivity[pkg] ?: return Action.None
            if (!isAdActivity(activity, c.adActivityPatterns)) return Action.None
            if (!stateChange && now - lastAdScanTime < CONTENT_SCAN_THROTTLE_MS) return Action.None
            lastAdScanTime = now
            return Action.ScanAdClose(pkg)
        }

        return Action.None
    }

    /** The service calls this after it actually clicked a node, which starts the click cooldown. */
    fun onClickPerformed(timeMs: Long) {
        lastClickTime = timeMs
    }

    private fun clickCooldownOver(now: Long) = now - lastClickTime >= COOLDOWN_MS

    companion object {
        const val PLAY_STORE = "com.android.vending"
        const val YOUTUBE = "com.google.android.youtube"

        const val BOUNCE_WINDOW_MS = 3_000L
        const val COOLDOWN_MS = 1_500L
        /** Content-changed events can fire many times per second; scan at most this often. */
        const val CONTENT_SCAN_THROTTLE_MS = 300L
        private const val NEVER = Long.MIN_VALUE / 2

        val DEFAULT_AD_ACTIVITY_PATTERNS = listOf(
            "AdActivity",
            "AppLovinFullscreenActivity",
            "UnityAdsFullscreenActivity",
            "InterstitialAdActivity",
            "AdUnitActivity",
            "AudienceNetworkActivity",
            "VungleActivity",
            "TTFullScreenVideoActivity",
            "MBRewardVideoActivity",
            "CBImpressionActivity",
        )

        /**
         * Matching rule (case-sensitive):
         * - a pattern with a dot must equal the full class name, or be a suffix of it;
         * - a pattern without a dot must equal the simple class name, or be a suffix of it.
         *   So "AdActivity" matches "com.google.android.gms.ads.AdActivity" and
         *   "InterstitialAdActivity", but never "MainGameActivity".
         */
        fun isAdActivity(className: String, patterns: List<String>): Boolean {
            val simple = className.substringAfterLast('.')
            return patterns.any { raw ->
                val p = raw.trim()
                when {
                    p.isEmpty() -> false
                    p.contains('.') -> className == p || className.endsWith(p)
                    else -> simple == p || simple.endsWith(p)
                }
            }
        }

        private val AD_CLOSE_LABELS = setOf("skip", "skip ad", "skip ads", "close", "close ad", "×", "x", "✕", "✖")
        private val YOUTUBE_SKIP_LABELS = setOf("skip", "skip ad", "skip ads")

        /** Exact (trimmed, case-insensitive) match on a node's text or content description. */
        fun isAdCloseLabel(label: CharSequence?): Boolean =
            label != null && label.toString().trim().lowercase() in AD_CLOSE_LABELS

        fun isYouTubeSkipLabel(label: CharSequence?): Boolean =
            label != null && label.toString().trim().lowercase() in YOUTUBE_SKIP_LABELS

        /** YouTube view id such as "...:id/skip_ad_button" or "...:id/modern_skip_ad_text". */
        fun isYouTubeSkipViewId(viewId: String?): Boolean =
            viewId != null && viewId.substringAfter(":id/").lowercase().contains("skip_ad")

        /** View id like "pkg:id/btn_close" or "pkg:id/skip_button": one of its '_' parts is close/skip. */
        fun isAdCloseViewId(viewId: String?): Boolean {
            if (viewId.isNullOrEmpty()) return false
            val entry = viewId.substringAfter(":id/").lowercase()
            return entry.split('_').any { it == "close" || it == "skip" }
        }
    }
}
