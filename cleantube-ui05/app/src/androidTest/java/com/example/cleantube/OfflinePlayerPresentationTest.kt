package com.example.cleantube

import android.view.View
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflinePlayerPresentationTest {
    @Test
    fun zoomScalesMediaContainerWithoutScalingControls() = onMainThread {
        val screen = playerScreen()
        screen.setFullscreen(true)
        screen.toggleZoom()

        val content = screen.findViewById<AspectRatioFrameLayout>(androidx.media3.ui.R.id.exo_content_frame)
        assertEquals(1.5f, content.scaleX, 0f)
        assertEquals(1.5f, content.scaleY, 0f)
        assertEquals(1f, screen.playerView.scaleX, 0f)
        assertEquals(1f, screen.playerView.videoSurfaceView!!.scaleX, 0f)
        assertEquals(1f, screen.findViewById<View>(R.id.offline_player_toolbar).scaleX, 0f)

        screen.resetZoom()
        assertEquals(1f, content.scaleX, 0f)
        assertEquals(1f, content.scaleY, 0f)
    }

    @Test
    fun pipHidesTransportControlsAndRestoresThemOnReturn() = onMainThread {
        val screen = playerScreen()
        screen.playerView.showController()
        screen.setInPictureInPicture(true)

        assertFalse(screen.playerView.useController)
        assertEquals(View.GONE, screen.findViewById<View>(R.id.offline_player_toolbar).visibility)

        screen.setInPictureInPicture(false)
        assertTrue(screen.playerView.useController)
        assertEquals(View.VISIBLE, screen.findViewById<View>(R.id.offline_player_toolbar).visibility)
    }

    private fun playerScreen() = OfflinePlayerScreen(
        InstrumentationRegistry.getInstrumentation().targetContext,
        title = "Video",
        isAudioOnly = false,
        onBack = {},
        onFullscreen = {},
        onZoom = {}
    )

    private fun onMainThread(block: () -> Unit) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(block)
    }
}