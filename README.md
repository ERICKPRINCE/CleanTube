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
`1.9.0-m08-debug`; Settings > Apps shows it, and so does the title of the Diagnostics screen.

**Install the debug build while testing milestones.** In Android Studio choose Build > Select Build Variant > `debug`
before Build > Build APK(s). The release build has the same app ID as an original CleanTube (so it cannot sit beside it),
and it has no Debug tools and no StrictMode. The Build type line at the top of a report says which one was running.

## Diagnostics (no adb, no developer options)

Every build records what happens inside the app and can export it as one text file. Tap **Logs** in the bottom bar.

- **Share report** builds the report and opens the share sheet, so the file can go to a chat or a cloud drive.
- **Save to Downloads** puts the same file in `Downloads/CleanTube/` (Android 10 and later). Attach it from the Files app.
- **Add a note** writes a sentence of yours into the report at that moment, for example "tapped Save, nothing happened".
- **Run checks** shows storage, network, an HTTPS connection to YouTube (TLS version, certificate issuer and expiry, the
  phone's clock against the server's), battery limits, notifications, WebView, the log store and the download engine
  (which yt-dlp is installed and which JavaScript engine it found; this one takes a few seconds), the two background
  services (running or stopped, why the download service last stopped, how long the audio wake lock was held), and logs
  the result.
- **Update yt-dlp** replaces the download engine on request. The line under the summary says which build is installed
  (read from the file, for example `nightly@2026.12.14.235905`). The app no longer updates it at launch. The button asks
  which build, Stable or Nightly, and asks again before it downloads about 3 MB from GitHub. It refuses while a download is
  queued or running, and the answer says which build it started from and which it ended on.
- **Debug tools** (debug build only) are a test crash, a six second freeze, a burst of 1,000 log lines, a process kill that
  imitates Android's low-memory kill, and a crash of the web page's own process (10 seconds after you tap it, so there is
  time to press Home), to prove the report catches them and that the app survives the last one. **Check the address on
  the clipboard** takes a link you copied and shows whether a download would accept it, the address yt-dlp would get and
  its options for 720p, without downloading anything. Three more exercise the download service: **Stop the download
  service now**, **Force a service exception** and **Fail the next download with an exception**. The app must survive
  each of them, and a download must end as Paused or Failed, never stuck as Downloading.
- A **failed download** shows one plain sentence on its card, for example "YouTube blocked this download. Update yt-dlp
  in Logs, then try again." yt-dlp's own text stays in Logs: a line `download: id=...: failed: kind=blocked, ...` names
  the category (`unclassified` when none fits) and gives the last error line, with signed addresses, e-mail and the
  video's title removed.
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

### GitHub Actions

`.github/workflows/build-apk.yml` runs the unit tests, lint and a debug build on every push and pull request, and uploads
the debug APK named after its version. A signed release APK is built only when a tag that starts with `v` is pushed (for
example `v1.9.0`). It needs four repository secrets (Settings > Secrets and variables > Actions): `KEYSTORE_BASE64` (the
key file, from `base64 -w0 cleantube-release.jks`), `KEYSTORE_PASSWORD`, `KEY_ALIAS` and `KEY_PASSWORD`. The key is never
uploaded or written into the workflow. The earlier workflow made a new throwaway key on every run, so two APKs from it
could not update each other.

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
