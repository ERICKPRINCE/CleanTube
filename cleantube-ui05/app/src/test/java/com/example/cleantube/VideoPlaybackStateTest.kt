package com.example.cleantube

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoPlaybackStateTest {
    @Test
    fun lateBrowserPauseCannotDisableOfflinePip() {
        val playback = VideoPlaybackState().apply {
            browserPlaying = true
            offlinePlaying = true
        }

        playback.browserPlaying = false

        assertTrue(playback.isVideoPlaying(AppDestination.OFFLINE_PLAYER))
        assertFalse(playback.isVideoPlaying(AppDestination.BROWSER))
    }

    @Test
    fun inactivePlayersAndAudioDoNotEnablePip() {
        val playback = VideoPlaybackState().apply {
            browserPlaying = true
            offlinePlaying = true
            offlineAudioOnly = true
        }

        assertFalse(playback.isVideoPlaying(AppDestination.OFFLINE_LIBRARY))
        assertFalse(playback.isVideoPlaying(AppDestination.OFFLINE_PLAYER))
        assertTrue(playback.isVideoPlaying(AppDestination.BROWSER))
        playback.browserPlaying = false
        assertFalse(playback.isVideoPlaying(AppDestination.BROWSER))
    }

    @Test
    fun aBrowserVideoDoesNotEnterPictureInPictureUnlessAllowed() {
        val playback = VideoPlaybackState().apply { browserPlaying = true }

        assertFalse(playback.canEnterPictureInPicture(AppDestination.BROWSER))
        assertTrue(playback.canEnterPictureInPicture(AppDestination.BROWSER, allowBrowser = true))
        playback.browserPlaying = false
        assertFalse(playback.canEnterPictureInPicture(AppDestination.BROWSER, allowBrowser = true))
    }

    @Test
    fun anOfflineVideoEntersPictureInPictureButAudioAndTheLibraryDoNot() {
        val playback = VideoPlaybackState().apply { offlinePlaying = true }

        assertTrue(playback.canEnterPictureInPicture(AppDestination.OFFLINE_PLAYER))
        assertFalse(playback.canEnterPictureInPicture(AppDestination.OFFLINE_LIBRARY))
        playback.offlineAudioOnly = true
        assertFalse(playback.canEnterPictureInPicture(AppDestination.OFFLINE_PLAYER))
        playback.offlineAudioOnly = false
        playback.offlinePlaying = false
        assertFalse(playback.canEnterPictureInPicture(AppDestination.OFFLINE_PLAYER))
    }
}
