package com.shawn.gameguard

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.ResolveInfo
import android.os.Looper
import android.view.accessibility.AccessibilityEvent
import android.widget.EditText
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Smoke tests: the Android-facing classes must start and run without crashing. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class MainActivityLaunchTest {

    private fun installLaunchableApp(pkg: String, label: String, game: Boolean) {
        val app = ApplicationInfo().apply {
            packageName = pkg
            nonLocalizedLabel = label
            category = if (game) ApplicationInfo.CATEGORY_GAME else ApplicationInfo.CATEGORY_UNDEFINED
        }
        val ri = ResolveInfo().apply {
            activityInfo = ActivityInfo().apply {
                packageName = pkg
                name = "$pkg.Main"
                applicationInfo = app
            }
        }
        val pm = shadowOf(ApplicationProvider.getApplicationContext<android.app.Application>().packageManager)
        pm.addResolveInfoForIntent(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), ri)
    }

    @Test
    fun mainActivityLaunchesFiltersAndScrolls() {
        repeat(40) { installLaunchableApp("com.example.app$it", "App $it", game = it % 3 == 0) }

        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val activity = controller.get()
        // Let the background app loader post its result.
        Thread.sleep(500)
        shadowOf(Looper.getMainLooper()).idle()

        val list = activity.findViewById<RecyclerView>(R.id.list)
        assertNotNull(list)
        list.measure(
            android.view.View.MeasureSpec.makeMeasureSpec(1080, android.view.View.MeasureSpec.EXACTLY),
            android.view.View.MeasureSpec.makeMeasureSpec(2400, android.view.View.MeasureSpec.EXACTLY),
        )
        list.layout(0, 0, 1080, 2400)
        assertEquals(41, list.adapter!!.itemCount) // header + 40 apps

        // Scroll to the end and back: the header must survive leaving the screen.
        list.scrollToPosition(40); list.layout(0, 0, 1080, 2400)
        list.scrollToPosition(0); list.layout(0, 0, 1080, 2400)

        activity.findViewById<EditText>(R.id.search).setText("App 1")
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1 + 11, list.adapter!!.itemCount) // "App 1" and "App 10".."App 19"

        controller.pause().stop().destroy()
    }

    @Test
    fun serviceConnectsAndHandlesEvents() {
        GuardPrefs(ApplicationProvider.getApplicationContext()).protectedGames = setOf("com.example.game")
        val service = Robolectric.buildService(GuardAccessibilityService::class.java).create().get()
        val connect = android.accessibilityservice.AccessibilityService::class.java
            .getDeclaredMethod("onServiceConnected").apply { isAccessible = true }
        connect.invoke(service)

        fun event(pkg: String?, cls: String, type: Int) = AccessibilityEvent.obtain(type).apply {
            packageName = pkg
            className = cls
        }
        service.onAccessibilityEvent(event(null, "x", AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED))
        service.onAccessibilityEvent(event("com.android.chrome", "Main", AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED))
        service.onAccessibilityEvent(event("com.example.game", "com.applovin.adview.AppLovinFullscreenActivity", AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED))
        service.onAccessibilityEvent(event("com.example.game", "x", AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED))
        service.onAccessibilityEvent(event(GuardStateMachine.YOUTUBE, "x", AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED))
        service.onAccessibilityEvent(event(GuardStateMachine.PLAY_STORE, "x", AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED))
        service.onDestroy()
    }
}
