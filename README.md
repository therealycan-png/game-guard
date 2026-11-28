# Game Guard

[![Build](https://github.com/therealycan-png/game-guard/actions/workflows/build.yml/badge.svg)](https://github.com/therealycan-png/game-guard/actions/workflows/build.yml)
![Android 8.0+](https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white)
![Offline](https://img.shields.io/badge/internet-none-blue)
[![License: MIT](https://img.shields.io/badge/license-MIT-lightgrey)](LICENSE)

A small Android app that fights the worst parts of mobile game ads.

- **Play Store Bounce-Back.** A game ad throws you into the Play Store? Game Guard presses Back for you.
- **Ad Auto-X.** Taps Skip / Close / X on full-screen ad screens. Only on ad screens, never on the game's own menus.
- **YouTube Auto-Skip.** Taps "Skip ad" in the YouTube app as soon as it shows up.

It has **no internet permission**. Nothing leaves your phone.

## Download

Get the latest APK from [Releases](https://github.com/therealycan-png/game-guard/releases), then:

1. Open the APK on your phone and install it (allow "Install unknown apps" if asked).
2. Open Game Guard and tick your games in the list.
3. Tap **Open Accessibility Settings** and turn on Game Guard.

**"App was denied access" / restricted setting?** Android blocks this for apps installed from a file. Go to
**Settings → Apps → Game Guard → ⋮ → Allow restricted settings**, then turn it on again.

**OnePlus, Xiaomi, Samsung and others:** set Game Guard's battery use to **Unrestricted**, or the phone may stop it in the background.

## How it decides

| Feature | Fires when | Never fires when |
|---|---|---|
| Bounce-Back | The Play Store opens straight from a ticked game, within 3 s | You went through the home screen first |
| Ad Auto-X | The current screen is a known ad Activity (`AdActivity`, `AppLovinFullscreenActivity`, `UnityAdsFullscreenActivity`, ...) | The game's own screens, so in-game menus are safe |
| YouTube Auto-Skip | The YouTube app shows its skip button | Any other app |

Every action has a 1.5 s cooldown, so it can't get stuck in a loop.

Game Guard only listens to your ticked games, the Play Store, YouTube and your home screen.
Events from every other app (your browser, chats, banking) are dropped before anything is read.

### Finding a game's ad screen name

Ad networks name their screens differently. If a game's ads are not closed:

1. Turn on **Debug Activity Logger** in Game Guard.
2. Open the game and wait for an ad.
3. Come back to Game Guard and read the log. Copy the ad's class name into **Ad Activities** and tap Save.

## Build it yourself

Needs JDK 17+ and the Android SDK (platform 35).

```bash
./gradlew testDebugUnitTest assembleDebug
# APK: app/build/outputs/apk/debug/app-debug.apk
```

All decision logic lives in [`GuardStateMachine.kt`](app/src/main/java/com/shawn/gameguard/GuardStateMachine.kt),
a pure Kotlin class with no Android imports, covered by plain JUnit tests in
[`GuardStateMachineTest.kt`](app/src/test/java/com/shawn/gameguard/GuardStateMachineTest.kt).
A Robolectric smoke test checks that the main screen and the service start without crashing.

| | |
|---|---|
| minSdk / targetSdk | 26 / 35 |
| Language | Kotlin |
| UI | Material 3 (Views) |
| Build | AGP 8.9, Gradle 8.11 |

### Releases

Every push to `main` is built and tested by GitHub Actions. When `versionName` in
[`app/build.gradle.kts`](app/build.gradle.kts) changes to a version that has no release yet,
the workflow publishes a new release with the APK attached.

## License

[MIT](LICENSE)
