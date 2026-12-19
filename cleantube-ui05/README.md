# CleanTube

An Android app for personal use: a YouTube browser that skips ads, an offline downloader (yt-dlp through
youtubedl-android) and an offline player.

## Build

You need JDK 17 or 21 (Android Studio's bundled JDK works; Gradle 8.10.2 cannot run on JDK 24 or newer) and the
Android SDK with platform 35. Android Studio installs both. For a command-line build, put the SDK location in `local.properties`:

```
sdk.dir=/path/to/Android/sdk
```

Then, from this folder (`gradlew.bat` instead of `./gradlew` on Windows):

```
./gradlew testDebugUnitTest assembleDebug
```

The APK is `app/build/outputs/apk/debug/app-debug.apk`. To install it, copy it to the phone (USB cable in file-transfer
mode, a cloud drive, or a chat with yourself), open it from the Files app and allow **Install unknown apps** for that app
when Android asks. A newer build installs over an older one and keeps its data. Developer options and adb are not needed.

The first run downloads Gradle 8.10.2 and the dependencies, so it needs the network. In Android Studio, open this
folder, wait for the sync, and press Run.

The debug build installs as **CleanTube debug** (`com.example.cleantube.debug`). It sits beside a release build or any
older installed copy and has its own sign-in, library and downloads. Its version name carries the milestone, for example
`1.9.0-m21-debug`; Settings > Apps shows it, and so does the title of the Diagnostics screen.

**Install the debug build while testing milestones.** In Android Studio choose Build > Select Build Variant > `debug`
before Build > Build APK(s). The release build has the same app ID as an original CleanTube (so it cannot sit beside it),
and it has no Debug tools and no StrictMode. The Build type line at the top of a report says which one was running.

## Diagnostics (no adb, no developer options)

Every build records what happens inside the app and can export it as one text file. Tap **Activity** in the bottom bar (the tab was called Logs before the UI zips).

- **Share report** builds the report and opens the share sheet, so the file can go to a chat or a cloud drive.
- **Save to Downloads** puts the same file in `Downloads/CleanTube/` (Android 10 and later). Attach it from the Files app.
- **Add a note** writes a sentence of yours into the report at that moment, for example "tapped Save, nothing happened".
- **Run checks** shows storage, network, battery limits, notifications, WebView, the log store and the download engine
  (which yt-dlp is installed and which JavaScript engine it found; this one takes a few seconds), and logs the result.
- **Debug tools** (debug build only) are a test crash, a six second freeze, a burst of 1,000 log lines, a process kill that
  imitates Android's low-memory kill, and a crash of the web page's own process (10 seconds after you tap it, so there is
  time to press Home), to prove the report catches them and that the app survives the last one.
- The text area shows the newest events; **Copy text** copies what it shows.

The report has the build and device, crashes, freezes of the main thread, why earlier runs of the app ended (Android's
own exit records), StrictMode warnings (debug build), the checks, the system log lines of this app where the phone allows
them (repeated lines are collapsed), and the event log, which includes a memory line every minute and whenever the
app comes to or leaves the screen, and `playback` lines: what Back and Home did, and what the video and the phone's
sound were doing 2 and 12 seconds after you left the app. Cookies, tokens, signed URL parameters, e-mail and IP addresses
are removed; video IDs stay.

## Release build and signing key

A release APK needs a signing key. Create one once and keep it outside this folder:

```
keytool -genkeypair -v -keystore cleantube-release.jks -alias cleantube -keyalg RSA -keysize 2048 -validity 10000
```

Then create `keystore.properties` next to this README (it is git-ignored):

```
storeFile=/absolute/path/to/cleantube-release.jks
storePassword=the-store-password
keyAlias=cleantube
keyPassword=the-key-password
```

and build:

```
./gradlew assembleRelease
```

The APK is `app/build/outputs/apk/release/app-release.apk`. Without `keystore.properties`, and without the environment
variables `KEYSTORE_PATH`, `KEYSTORE_PASSWORD`, `KEY_ALIAS` and `KEY_PASSWORD` (which CI uses), the release build stops
with a message that says so.

Back the key file and its passwords up somewhere safe. Android installs an update only when it is signed with the same
key as the installed app. If the key is lost, the installed copy can never be updated: it has to be uninstalled first,
and that erases its data and its downloaded videos.

## Tests

```
./gradlew testDebugUnitTest          # JVM unit tests
./gradlew connectedDebugAndroidTest  # instrumented tests: needs a device or emulator
```

## Milestones

This tree is built up in small numbered steps. `docs/milestones/` has one note per step (what changed, how to test it
on the phone, how to revert it) and the exact patch for it.
