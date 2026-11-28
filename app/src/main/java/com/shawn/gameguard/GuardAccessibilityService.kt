package com.shawn.gameguard

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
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
                val root = rootInActiveWindow ?: return
                if (root.packageName?.toString() != action.packageName) return
                if (clickAdClose(root)) machine.onClickPerformed(SystemClock.uptimeMillis())
            }
            GuardStateMachine.Action.ScanYouTubeSkip -> {
                val root = rootInActiveWindow ?: return
                if (root.packageName?.toString() != GuardStateMachine.YOUTUBE) return
                if (clickYouTubeSkip(root)) machine.onClickPerformed(SystemClock.uptimeMillis())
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

    private fun clickAdClose(root: AccessibilityNodeInfo): Boolean {
        val queue = ArrayDeque<AccessibilityNodeInfo>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited < MAX_NODES) {
            val node = queue.removeFirst()
            visited++
            if (node.isVisibleToUser && (
                    GuardStateMachine.isAdCloseLabel(node.text) ||
                        GuardStateMachine.isAdCloseLabel(node.contentDescription) ||
                        GuardStateMachine.isAdCloseViewId(node.viewIdResourceName))
            ) {
                if (clickNodeOrAncestor(node)) return true
            }
            for (i in 0 until node.childCount) node.getChild(i)?.let(queue::add)
        }
        return false
    }

    private fun clickYouTubeSkip(root: AccessibilityNodeInfo): Boolean {
        for (id in YT_SKIP_IDS) {
            root.findAccessibilityNodeInfosByViewId(id).orEmpty().forEach { node ->
                if (node.isVisibleToUser && clickNodeOrAncestor(node)) return true
            }
        }
        for (label in listOf("Skip ad", "Skip")) {
            root.findAccessibilityNodeInfosByText(label).orEmpty().forEach { node ->
                val exact = GuardStateMachine.isYouTubeSkipLabel(node.text) ||
                    GuardStateMachine.isYouTubeSkipLabel(node.contentDescription)
                if (exact && node.isVisibleToUser && clickNodeOrAncestor(node)) return true
            }
        }
        return false
    }

    private fun clickNodeOrAncestor(start: AccessibilityNodeInfo): Boolean {
        var node: AccessibilityNodeInfo? = start
        var depth = 0
        while (node != null && depth <= MAX_ANCESTOR_DEPTH) {
            if (node.isClickable && node.isEnabled) {
                return node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            node = node.parent
            depth++
        }
        return false
    }

    // ---- debug logger ------------------------------------------------------------------------

    private fun logActivity(pkg: String, cls: String, isActivity: Boolean) {
        val tag = if (isActivity) "activity" else "window"
        val body = "$pkg/$cls ($tag)"
        val log = prefs.activityLog
        if (log.firstOrNull()?.endsWith(body) == true) return
        val time = SimpleDateFormat("HH:mm:ss", Locale.US).format(Date())
        prefs.activityLog = listOf("$time  $body") + log
    }

    companion object {
        private const val LAUNCHER_TTL_MS = 60_000L
        private const val MAX_NODES = 600
        private const val MAX_ANCESTOR_DEPTH = 4
        private val YT_SKIP_IDS = listOf(
            "com.google.android.youtube:id/skip_ad_button",
            "com.google.android.youtube:id/skip_ad_button_container",
        )
    }
}
