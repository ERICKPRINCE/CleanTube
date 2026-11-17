package com.example.cleantube

enum class AppDestination {
    BROWSER,
    OFFLINE_LIBRARY,
    OFFLINE_PLAYER
}

enum class BackAction {
    EXIT_FULLSCREEN,
    CLOSE_OFFLINE_PLAYER,
    SHOW_BROWSER,
    WEB_HISTORY,
    FINISH
}

class AppNavigationState(initialDestination: AppDestination = AppDestination.BROWSER) {
    var destination: AppDestination = initialDestination
        private set

    fun navigateTo(destination: AppDestination): Boolean {
        if (this.destination == destination) return false
        this.destination = destination
        return true
    }

    fun backAction(isFullscreen: Boolean, webCanGoBack: Boolean): BackAction = when {
        isFullscreen -> BackAction.EXIT_FULLSCREEN
        destination == AppDestination.OFFLINE_PLAYER -> BackAction.CLOSE_OFFLINE_PLAYER
        destination == AppDestination.OFFLINE_LIBRARY -> BackAction.SHOW_BROWSER
        webCanGoBack -> BackAction.WEB_HISTORY
        else -> BackAction.FINISH
    }

    companion object {
        fun shouldOpenOfflineLibraryOnNetworkLoss(
            destination: AppDestination,
            isVideoPlaying: Boolean,
            isFullscreen: Boolean
        ): Boolean =
            destination == AppDestination.BROWSER && !isVideoPlaying && !isFullscreen
    }
}