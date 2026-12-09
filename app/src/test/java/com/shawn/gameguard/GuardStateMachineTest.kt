package com.shawn.gameguard

import com.shawn.gameguard.GuardStateMachine.Action
import com.shawn.gameguard.GuardStateMachine.Event
import com.shawn.gameguard.GuardStateMachine.EventKind.WINDOW_CONTENT_CHANGED
import com.shawn.gameguard.GuardStateMachine.EventKind.WINDOW_STATE_CHANGED
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class GuardStateMachineTest {

    private val game = "com.example.game"
    private val launcher = "com.google.android.apps.nexuslauncher"
    private val store = GuardStateMachine.PLAY_STORE
    private val youtube = GuardStateMachine.YOUTUBE

    private lateinit var sm: GuardStateMachine

    @Before
    fun setUp() {
        sm = GuardStateMachine(
            GuardStateMachine.Config(
                protectedGames = setOf(game),
                launcherPackages = setOf(launcher),
            )
        )
    }

    private fun state(pkg: String?, t: Long, cls: String? = null, isActivity: Boolean = cls != null) =
        sm.onEvent(Event(pkg, cls, WINDOW_STATE_CHANGED, t, isActivity))

    private fun content(pkg: String?, t: Long) =
        sm.onEvent(Event(pkg, null, WINDOW_CONTENT_CHANGED, t))

    // ---- Play Store bounce-back -------------------------------------------------------------

    @Test
    fun gameToPlayStoreWithin2s_triggersBack() {
        state(game, 10_000, "$game.MainGameActivity")
        assertEquals(Action.GlobalBack, state(store, 12_000, "com.google.android.finsky.activities.MainActivity"))
    }

    @Test
    fun gameToLauncherToPlayStoreWithin2s_doesNotTriggerBack() {
        state(game, 10_000, "$game.MainGameActivity")
        state(launcher, 10_800, "$launcher.NexusLauncherActivity")
        assertNull(sm.lastProtectedGamePackage)
        assertEquals(Action.None, state(store, 12_000, "com.google.android.finsky.activities.MainActivity"))
    }

    @Test
    fun gameToPlayStoreAfter5s_doesNotTriggerBack() {
        state(game, 10_000, "$game.MainGameActivity")
        assertEquals(Action.None, state(store, 15_000, "com.google.android.finsky.activities.MainActivity"))
    }

    @Test
    fun cooldownPreventsBackToBackLoops() {
        state(game, 10_000, "$game.MainGameActivity")
        assertEquals(Action.GlobalBack, state(store, 11_000))
        // Ad immediately reopens the store after BACK returned us to the game.
        state(game, 11_300, "$game.MainGameActivity")
        assertEquals(Action.None, state(store, 11_600))
        // The store keeps emitting window events: still no second BACK.
        assertEquals(Action.None, state(store, 11_900))
        assertEquals(Action.None, state(store, 12_400))
    }

    @Test
    fun backIsAllowedAgainAfterCooldownExpires() {
        state(game, 10_000, "$game.MainGameActivity")
        assertEquals(Action.GlobalBack, state(store, 11_000))
        state(game, 12_000, "$game.MainGameActivity")
        assertEquals(Action.GlobalBack, state(store, 12_600))
    }

    @Test
    fun manualPlayStoreOpenWithoutGame_doesNotTriggerBack() {
        state(launcher, 1_000, "$launcher.NexusLauncherActivity")
        assertEquals(Action.None, state(store, 1_500))
    }

    @Test
    fun bounceBackDisabled_doesNotTriggerBack() {
        sm.config = sm.config.copy(bounceBackEnabled = false)
        state(game, 10_000, "$game.MainGameActivity")
        assertEquals(Action.None, state(store, 11_000))
    }

    @Test
    fun recentGameContentEventKeepsBounceArmed() {
        state(game, 0, "$game.MainGameActivity")
        content(game, 60_000) // game is still on screen a minute later
        assertEquals(Action.GlobalBack, state(store, 61_000))
    }

    // ---- Ad Auto-X ---------------------------------------------------------------------------

    @Test
    fun adAutoX_triggersOnAppLovinFullscreenActivity() {
        val action = state(game, 1_000, "com.applovin.adview.AppLovinFullscreenActivity")
        assertEquals(Action.ScanAdClose(game), action)
    }

    @Test
    fun adAutoX_doesNotTriggerOnMainGameActivity() {
        assertEquals(Action.None, state(game, 1_000, "$game.MainGameActivity"))
        assertEquals(Action.None, content(game, 2_000))
        assertEquals(Action.None, content(game, 3_000))
    }

    @Test
    fun adAutoX_dialogOverGameDoesNotCountAsAdActivity() {
        state(game, 1_000, "$game.MainGameActivity")
        // A non-activity window whose name looks like an ad must not change the tracked Activity.
        assertEquals(Action.None, state(game, 1_500, "android.app.AdActivity", isActivity = false))
        assertEquals("$game.MainGameActivity", sm.currentActivityOf(game))
    }

    @Test
    fun adAutoX_stopsScanningWhenBackInGame() {
        assertEquals(Action.ScanAdClose(game), state(game, 1_000, "com.applovin.adview.AppLovinFullscreenActivity"))
        assertEquals(Action.None, state(game, 2_000, "$game.MainGameActivity"))
        assertEquals(Action.None, content(game, 3_000))
    }

    @Test
    fun adAutoX_clickCooldown() {
        state(game, 1_000, "com.applovin.adview.AppLovinFullscreenActivity")
        sm.onClickPerformed(1_000)
        assertEquals(Action.None, content(game, 1_400))
        assertEquals(Action.None, content(game, 2_400))
        assertEquals(Action.ScanAdClose(game), content(game, 2_600))
    }

    @Test
    fun adAutoX_contentScansAreThrottled() {
        state(game, 1_000, "com.unity3d.services.ads.adunit.AdUnitActivity")
        assertEquals(Action.None, content(game, 1_100))
        assertEquals(Action.ScanAdClose(game), content(game, 1_400))
    }

    @Test
    fun adAutoX_disabled() {
        sm.config = sm.config.copy(adAutoXEnabled = false)
        assertEquals(Action.None, state(game, 1_000, "com.applovin.adview.AppLovinFullscreenActivity"))
    }

    @Test
    fun adActivityPatternMatching() {
        val p = GuardStateMachine.DEFAULT_AD_ACTIVITY_PATTERNS
        assertTrue(GuardStateMachine.isAdActivity("com.google.android.gms.ads.AdActivity", p))
        assertTrue(GuardStateMachine.isAdActivity("com.applovin.adview.AppLovinFullscreenActivity", p))
        assertTrue(GuardStateMachine.isAdActivity("com.foo.InterstitialAdActivity", p))
        assertFalse(GuardStateMachine.isAdActivity("com.example.game.MainGameActivity", p))
        assertFalse(GuardStateMachine.isAdActivity("com.example.game.DownloadActivity", p))
        assertTrue(GuardStateMachine.isAdActivity("com.x.Custom", listOf("com.x.Custom")))
        assertFalse(GuardStateMachine.isAdActivity("com.x.Custom", listOf("", "  ")))
    }

    @Test
    fun labelMatching() {
        assertTrue(GuardStateMachine.isAdCloseLabel("X"))
        assertTrue(GuardStateMachine.isAdCloseLabel(" Skip Ad "))
        assertTrue(GuardStateMachine.isAdCloseLabel("×"))
        assertFalse(GuardStateMachine.isAdCloseLabel("Exit game"))
        assertFalse(GuardStateMachine.isAdCloseLabel(null))
        assertTrue(GuardStateMachine.isYouTubeSkipLabel("Skip"))
        assertTrue(GuardStateMachine.isYouTubeSkipLabel("Skip ad"))
        assertFalse(GuardStateMachine.isYouTubeSkipLabel("Close"))
        assertFalse(GuardStateMachine.isYouTubeSkipLabel("Skip intro"))
        assertTrue(GuardStateMachine.isAdCloseViewId("com.game:id/btn_close"))
        assertTrue(GuardStateMachine.isAdCloseViewId("com.game:id/skip_button"))
        assertFalse(GuardStateMachine.isAdCloseViewId("com.game:id/closet"))
        assertTrue(GuardStateMachine.isYouTubeSkipViewId("com.google.android.youtube:id/skip_ad_button"))
        assertTrue(GuardStateMachine.isYouTubeSkipViewId("com.google.android.youtube:id/modern_skip_ad_text"))
        assertFalse(GuardStateMachine.isYouTubeSkipViewId("com.google.android.youtube:id/skip_intro"))
        assertFalse(GuardStateMachine.isYouTubeSkipViewId(null))
    }

    // ---- YouTube -----------------------------------------------------------------------------

    @Test
    fun youTube_scansAndRespectsCooldown() {
        assertEquals(Action.ScanYouTubeSkip, state(youtube, 1_000, "com.google.android.apps.youtube.app.WatchWhileActivity"))
        sm.onClickPerformed(1_000)
        assertEquals(Action.None, content(youtube, 2_000))
        assertEquals(Action.ScanYouTubeSkip, content(youtube, 2_600))
    }

    @Test
    fun youTube_disabled() {
        sm.config = sm.config.copy(youTubeSkipEnabled = false)
        assertEquals(Action.None, state(youtube, 1_000))
    }

    // ---- Filtering ---------------------------------------------------------------------------

    @Test
    fun unrelatedAndNullPackagesAreIgnored() {
        assertFalse(sm.isRelevantPackage(null))
        assertFalse(sm.isRelevantPackage("com.android.chrome"))
        assertTrue(sm.isRelevantPackage(store))
        assertTrue(sm.isRelevantPackage(youtube))
        assertTrue(sm.isRelevantPackage(launcher))
        assertTrue(sm.isRelevantPackage(game))
        assertEquals(Action.None, state(null, 1_000))
        assertEquals(Action.None, state("com.android.chrome", 1_000, "Main"))
    }

    @Test
    fun unrelatedAppBetweenGameAndStoreDoesNotDisarm() {
        // Ad redirect through a browser: Chrome is filtered out, so it changes nothing.
        state(game, 1_000, "$game.MainGameActivity")
        state("com.android.chrome", 1_500, "org.chromium.chrome.browser.ChromeTabbedActivity")
        assertEquals(Action.GlobalBack, state(store, 2_000))
    }
}
