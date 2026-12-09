package com.shawn.gameguard

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Path
import android.graphics.Rect
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale

class GuardAccessibilityService : AccessibilityService() {

    private lateinit var prefs: GuardPrefs
    private val machine = GuardStateMachine()

    private var launchers: Set<String> = emptySet()
    private var launchersResolvedAt = 0L

    /** ComponentName -> "is this a real Activity?" so PackageManager is asked once per class. */
    private val activityCache = HashMap<ComponentName, Boolean>()

    private var lastYouTubeDeepScan = Long.MIN_VALUE / 2

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key != GuardPrefs.KEY_LOG) reloadConfig()
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        prefs = GuardPrefs(this)
        prefs.prefs.registerOnSharedPreferenceChangeListener(prefListener)
        refreshLaunchers(force = true)
        reloadConfig()
    }

    override fun onDestroy() {
        if (::prefs.isInitialized) prefs.prefs.unregisterOnSharedPreferenceChangeListener(prefListener)
        super.onDestroy()
    }

    override fun onInterrupt() = Unit

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null || !::prefs.isInitialized) return
        val pkg = event.packageName?.toString() ?: return
        // Hard filter first: nothing below runs for Chrome or any other unrelated app.
        if (!machine.isRelevantPackage(pkg)) return

        val kind = when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> GuardStateMachine.EventKind.WINDOW_STATE_CHANGED
            AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED -> GuardStateMachine.EventKind.WINDOW_CONTENT_CHANGED
            else -> return
        }
        val now = SystemClock.uptimeMillis()
        refreshLaunchers(force = false, now = now)

        val cls = event.className?.toString()
        var isActivity = false
        if (kind == GuardStateMachine.EventKind.WINDOW_STATE_CHANGED && cls != null) {
            isActivity = isRealActivity(pkg, cls)
            if (prefs.debugLogger) logActivity(pkg, cls, isActivity)
        }

        when (val action = machine.onEvent(GuardStateMachine.Event(pkg, cls, kind, now, isActivity))) {
            GuardStateMachine.Action.None -> Unit
            GuardStateMachine.Action.GlobalBack -> performGlobalAction(GLOBAL_ACTION_BACK)
            is GuardStateMachine.Action.ScanAdClose -> {
                val roots = rootsOf(action.packageName)
                if (roots.any { clickAdClose(it) }) machine.onClickPerformed(SystemClock.uptimeMillis())
            }
            GuardStateMachine.Action.ScanYouTubeSkip -> {
                val roots = rootsOf(GuardStateMachine.YOUTUBE)
                if (clickYouTubeSkip(roots, now)) machine.onClickPerformed(SystemClock.uptimeMillis())
            }
        }
    }

    // ---- config ------------------------------------------------------------------------------

    private fun reloadConfig() {
        machine.config = prefs.toConfig(launchers)
        // Ask the system to only deliver events from the packages we care about.
        val info = serviceInfo ?: return
        info.packageNames = (machine.config.protectedGames + launchers +
            GuardStateMachine.PLAY_STORE + GuardStateMachine.YOUTUBE).toTypedArray()
        serviceInfo = info
    }

    private fun refreshLaunchers(force: Boolean, now: Long = SystemClock.uptimeMillis()) {
        if (!force && now - launchersResolvedAt < LAUNCHER_TTL_MS) return
        launchersResolvedAt = now
        val resolved = resolveLaunchers()
        if (resolved != launchers) {
            launchers = resolved
            if (!force) reloadConfig()
        }
    }

    private fun resolveLaunchers(): Set<String> {
        val home = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val default = packageManager.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY)
            ?.activityInfo?.packageName
        // "android" means the chooser: no default picked yet, so treat every home app as a launcher.
        if (default != null && default != "android") return setOf(default)
        return packageManager.queryIntentActivities(home, 0)
            .mapNotNull { it.activityInfo?.packageName }
            .filter { it != "android" }
            .toSet()
    }

    private fun isRealActivity(pkg: String, cls: String): Boolean {
        val cn = ComponentName(pkg, cls)
        return activityCache.getOrPut(cn) {
            try {
                packageManager.getActivityInfo(cn, 0)
                true
            } catch (e: PackageManager.NameNotFoundException) {
                false
            }
        }
    }

    // ---- node search (only ever runs on filtered packages) -----------------------------------

    /**
     * Roots of every on-screen window that belongs to [pkg]. Looking only at rootInActiveWindow
     * misses the player when another part of the app (e.g. YouTube's "Sponsored" side panel on
     * tablets) or an overlay holds focus.
     */
    private fun rootsOf(pkg: String): List<AccessibilityNodeInfo> {
        val roots = ArrayList<AccessibilityNodeInfo>()
        try {
            for (w in windows) {
                val r = w.root ?: continue
                if (r.packageName?.toString() == pkg) roots.add(r)
            }
        } catch (e: RuntimeException) {
            // Window list unavailable; fall back to the active window below.
        }
        if (roots.isEmpty()) {
            rootInActiveWindow?.takeIf { it.packageName?.toString() == pkg }?.let(roots::add)
        }
        return roots
    }

    private fun clickAdClose(root: AccessibilityNodeInfo): Boolean {
        val match = bfs(root) {
            GuardStateMachine.isAdCloseLabel(it.text) ||
                GuardStateMachine.isAdCloseLabel(it.contentDescription) ||
                GuardStateMachine.isAdCloseViewId(it.viewIdResourceName)
        }
        return match.any { tap(it) != null }
    }

    private fun clickYouTubeSkip(roots: List<AccessibilityNodeInfo>, now: Long): Boolean {
        val candidates = LinkedHashSet<AccessibilityNodeInfo>()
        for (root in roots) {
            for (id in YT_SKIP_IDS) candidates += root.findAccessibilityNodeInfosByViewId(id).orEmpty()
            for (label in listOf("Skip ad", "Skip")) {
                candidates += root.findAccessibilityNodeInfosByText(label).orEmpty().filter(::isYouTubeSkipNode)
            }
        }
        // Slow path: YouTube renames its views now and then. Walk the tree, at most once a second.
        if (candidates.isEmpty() && now - lastYouTubeDeepScan >= YT_DEEP_SCAN_INTERVAL_MS) {
            lastYouTubeDeepScan = now
            for (root in roots) candidates += bfs(root, ::isYouTubeSkipNode)
        }
        val visible = candidates.filter { it.isVisibleToUser }
        for (node in visible) {
            val how = tap(node) ?: continue
            if (prefs.debugLogger) logLine("YouTube skip tapped ($how)")
            return true
        }
        if (visible.isNotEmpty() && prefs.debugLogger) {
            logLine("YouTube skip seen ${visible.size}x but could not tap")
        }
        return false
    }

    private fun isYouTubeSkipNode(n: AccessibilityNodeInfo) =
        GuardStateMachine.isYouTubeSkipLabel(n.text) ||
            GuardStateMachine.isYouTubeSkipLabel(n.contentDescription) ||
            GuardStateMachine.isYouTubeSkipViewId(n.viewIdResourceName)

    private fun bfs(root: AccessibilityNodeInfo, match: (AccessibilityNodeInfo) -> Boolean): List<AccessibilityNodeInfo> {
        val found = ArrayList<AccessibilityNodeInfo>()
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < MAX_NODES) {
            val node = queue.removeFirst()
            visited++
            if (node.isVisibleToUser && match(node)) found += node
            for (i in 0 until node.childCount) node.getChild(i)?.let(queue::add)
        }
        return found
    }

    /**
     * Presses [start]: ACTION_CLICK on it or its nearest clickable ancestor, and if the app ignores
     * that, a real tap gesture on the middle of the node. Returns how it was pressed, or null.
     */
    private fun tap(start: AccessibilityNodeInfo): String? {
        var node: AccessibilityNodeInfo? = start
        var depth = 0
        while (node != null && depth <= MAX_ANCESTOR_DEPTH) {
            if (node.isClickable && node.isEnabled) {
                if (node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return "click"
                break
            }
            node = node.parent
            depth++
        }
        val r = Rect()
        start.getBoundsInScreen(r)
        if (r.isEmpty) return null
        val path = Path().apply { moveTo(r.exactCenterX(), r.exactCenterY()) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, TAP_DURATION_MS))
            .build()
        return if (dispatchGesture(gesture, null, null)) "tap" else null
    }

    // ---- debug logger ------------------------------------------------------------------------

    private fun logActivity(pkg: String, cls: String, isActivity: Boolean) {
        val tag = if (isActivity) "activity" else "window"
        logLine("$pkg/$cls ($tag)")
    }

    private fun logLine(body: String) {
        val log = prefs.activityLog
        if (log.firstOrNull()?.endsWith(body) == true) return
        val time = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        prefs.activityLog = listOf("$time  $body") + log
    }

    companion object {
        private const val LAUNCHER_TTL_MS = 60_000L
        private const val MAX_NODES = 600
        private const val MAX_ANCESTOR_DEPTH = 4
        private const val TAP_DURATION_MS = 50L
        private const val YT_DEEP_SCAN_INTERVAL_MS = 1_000L
        private val YT_SKIP_IDS = listOf(
            "com.google.android.youtube:id/skip_ad_button",
            "com.google.android.youtube:id/skip_ad_button_container",
            "com.google.android.youtube:id/modern_skip_ad_text",
            "com.google.android.youtube:id/skip_ad_button_text",
        )
    }
}
