package com.example.cleantube

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppNavigationStateTest {
    @Test
    fun backNeverStartsPictureInPictureAndGoesBackOneStep() {
        // a playing video no longer changes what Back does: it exits fullscreen, then goes back, then leaves
        val browser = AppNavigationState(AppDestination.BROWSER)
        assertEquals(BackAction.EXIT_FULLSCREEN, browser.backAction(isFullscreen = true, webCanGoBack = true, onVideoPage = true))
        assertEquals(BackAction.WEB_HISTORY, browser.backAction(isFullscreen = false, webCanGoBack = true, onVideoPage = true))
        val player = AppNavigationState(AppDestination.OFFLINE_PLAYER)
        assertEquals(BackAction.EXIT_FULLSCREEN, player.backAction(isFullscreen = true, webCanGoBack = true, onVideoPage = true))
        assertEquals(BackAction.CLOSE_OFFLINE_PLAYER, player.backAction(isFullscreen = false, webCanGoBack = true, onVideoPage = true))
    }

    @Test
    fun backFromAVideoPageWithNoHistoryShowsTheStartPageInsteadOfLeaving() {
        val browser = AppNavigationState(AppDestination.BROWSER)

        assertEquals(BackAction.LOAD_START_PAGE, browser.backAction(isFullscreen = false, webCanGoBack = false, onVideoPage = true))
        assertEquals(BackAction.FINISH, browser.backAction(isFullscreen = false, webCanGoBack = false, onVideoPage = false))
    }

    @Test
    fun aVideoPageIsAWatchPageOrAShort() {
        assertTrue(AppNavigationState.isVideoPage("https://m.youtube.com/watch?v=abc"))
        assertTrue(AppNavigationState.isVideoPage("https://m.youtube.com/shorts/abc"))
        assertFalse(AppNavigationState.isVideoPage("https://m.youtube.com/"))
        assertFalse(AppNavigationState.isVideoPage("https://m.youtube.com/results?search_query=a"))
        assertFalse(AppNavigationState.isVideoPage(""))
    }

    @Test
    fun libraryBackDoesNotMinimizeStalePlayback() {
        val navigation = AppNavigationState(AppDestination.OFFLINE_LIBRARY)

        assertEquals(BackAction.SHOW_BROWSER, navigation.backAction(false, true, true))
    }

    @Test
    fun networkLossCannotReplacePipEvenIfPlaybackTemporarilyStops() {
        assertFalse(
            AppNavigationState.shouldOpenOfflineLibraryOnNetworkLoss(
                AppDestination.BROWSER,
                isVideoPlaying = false,
                isFullscreen = false,
                isInPictureInPicture = true
            )
        )
    }

    @Test
    fun repeatedDestinationDoesNotCreateAnotherTransition() {
        val navigation = AppNavigationState()

        assertTrue(navigation.navigateTo(AppDestination.OFFLINE_LIBRARY))
        assertFalse(navigation.navigateTo(AppDestination.OFFLINE_LIBRARY))
        assertEquals(AppDestination.OFFLINE_LIBRARY, navigation.destination)
    }

    @Test
    fun backExitsFullscreenBeforeClosingPlayer() {
        val navigation = AppNavigationState(AppDestination.OFFLINE_PLAYER)

        assertEquals(BackAction.EXIT_FULLSCREEN, navigation.backAction(true, true))
        assertEquals(BackAction.CLOSE_OFFLINE_PLAYER, navigation.backAction(false, true))
    }

    @Test
    fun backReturnsFromLibraryToBrowserBeforeWebHistory() {
        val navigation = AppNavigationState(AppDestination.OFFLINE_LIBRARY)

        assertEquals(BackAction.SHOW_BROWSER, navigation.backAction(false, true))
    }

    @Test
    fun browserBackUsesHistoryThenFinishes() {
        val navigation = AppNavigationState()

        assertEquals(BackAction.WEB_HISTORY, navigation.backAction(false, true))
        assertEquals(BackAction.FINISH, navigation.backAction(false, false))
    }

    @Test
    fun networkLossOnlyOpensLibraryFromIdleBrowser() {
        assertTrue(
            AppNavigationState.shouldOpenOfflineLibraryOnNetworkLoss(
                AppDestination.BROWSER,
                isVideoPlaying = false,
                isFullscreen = false
            )
        )
        assertFalse(
            AppNavigationState.shouldOpenOfflineLibraryOnNetworkLoss(
                AppDestination.OFFLINE_PLAYER,
                isVideoPlaying = false,
                isFullscreen = false
            )
        )
        assertFalse(
            AppNavigationState.shouldOpenOfflineLibraryOnNetworkLoss(
                AppDestination.BROWSER,
                isVideoPlaying = true,
                isFullscreen = false
            )
        )
        assertFalse(
            AppNavigationState.shouldOpenOfflineLibraryOnNetworkLoss(
                AppDestination.BROWSER,
                isVideoPlaying = false,
                isFullscreen = true
            )
        )
    }
}