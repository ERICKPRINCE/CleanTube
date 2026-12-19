package com.example.cleantube

import android.content.Intent
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class PictureInPictureTransitionTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private var activity: MainActivity? = null

    @After
    fun closePlayer() {
        onMain { activity?.finishAndRemoveTask() }
    }

    // A video inside the YouTube page has no floating window (MainActivity.WEB_PICTURE_IN_PICTURE is false), and Back
    // only ever goes back a step or leaves; neither one may start picture-in-picture.
    @Test
    fun backNeverStartsPictureInPicture() {
        val player = startVideo()

        onMain { player.onBackPressedDispatcher.onBackPressed() }
        SystemClock.sleep(SETTLE_MS)

        assertFalse("Back must not start picture-in-picture", onMain { player.isInPictureInPictureMode })
    }

    @Test
    fun homeLeavesAWebVideoPlayingWithoutAFloatingWindow() {
        val player = startVideo()
        val browser = onMain { findWebView(player.window.decorView)!! }

        ParcelFileDescriptor.AutoCloseInputStream(
            instrumentation.uiAutomation.executeShellCommand("input keyevent KEYCODE_HOME")
        ).use { it.readBytes() }
        SystemClock.sleep(SETTLE_MS)

        assertFalse("A video in the page must not float", onMain { player.isInPictureInPictureMode })
        assertFalse(onMain { player.isFinishing || player.isDestroyed })
        assertEquals("false", evaluate(browser, "document.querySelector('video').paused"))
    }

    private fun startVideo(): MainActivity {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ParcelFileDescriptor.AutoCloseInputStream(
                instrumentation.uiAutomation.executeShellCommand(
                    "pm grant ${instrumentation.targetContext.packageName} android.permission.POST_NOTIFICATIONS"
                )
            ).use { it.readBytes() }
        }
        val player = instrumentation.startActivitySync(playerIntent()) as MainActivity
        activity = player
        onMain {
            findWebView(player.window.decorView)!!.loadDataWithBaseURL(
                "https://cleantube.test/", VIDEO_PAGE, "text/html", "UTF-8", null
            )
        }
        val playback = MainActivity::class.java.getDeclaredField("playbackState").apply {
            isAccessible = true
        }.get(player) as VideoPlaybackState
        waitUntil("The local video did not start playing") {
            playback.isVideoPlaying(AppDestination.BROWSER)
        }
        return player
    }

    private fun playerIntent() = Intent(instrumentation.targetContext, MainActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    private fun findWebView(view: View): WebView? {
        if (view is WebView) return view
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) {
                findWebView(view.getChildAt(index))?.let { return it }
            }
        }
        return null
    }

    private fun evaluate(browser: WebView, script: String): String {
        val result = AtomicReference<String>()
        val completed = CountDownLatch(1)
        onMain {
            browser.evaluateJavascript(script) {
                result.set(it)
                completed.countDown()
            }
        }
        assertTrue("WebView evaluation timed out", completed.await(10, TimeUnit.SECONDS))
        return result.get()
    }

    private fun waitUntil(message: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 20_000
        while (SystemClock.uptimeMillis() < deadline) {
            if (onMain(condition)) return
            SystemClock.sleep(100)
        }
        assertTrue(message, onMain(condition))
    }

    private fun <T> onMain(block: () -> T): T {
        val result = AtomicReference<T>()
        instrumentation.runOnMainSync { result.set(block()) }
        return result.get()
    }

    companion object {
        private const val SETTLE_MS = 2_500L

        private val VIDEO_PAGE = """
            <!doctype html><meta name="viewport" content="width=device-width, initial-scale=1">
            <body style="margin:0;background:black">
            <video autoplay muted playsinline style="width:100%;aspect-ratio:16/9"></video>
            <script>
              const canvas = document.createElement('canvas');
              canvas.width = 320; canvas.height = 180;
              const context = canvas.getContext('2d');
              let frame = 0;
              setInterval(() => {
                context.fillStyle = frame++ % 2 ? '#123456' : '#654321';
                context.fillRect(0, 0, canvas.width, canvas.height);
              }, 100);
              const video = document.querySelector('video');
              video.srcObject = canvas.captureStream(10);
              video.play();
            </script>
        """.trimIndent()
    }
}