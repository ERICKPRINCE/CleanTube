package com.example.cleantube

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppNavigationStateTest {
    @Test
    fun backMinimizesPlayingVideoBeforeFullscreenOrNavigation() {
        for (destination in listOf(AppDestination.BROWSER, AppDestination.OFFLINE_PLAYER)) {
            val navigation = AppNavigationState(destination)
            assertEquals(BackAction.ENTER_PICTURE_IN_PICTURE, navigation.backAction(true, true, true))
            assertEquals(BackAction.ENTER_PICTURE_IN_PICTURE, navigation.backAction(false, true, true))
        }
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