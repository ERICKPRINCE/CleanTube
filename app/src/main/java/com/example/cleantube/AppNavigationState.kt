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
    /** Nothing to go back to, but a video page is open: show the start page instead of leaving the app. */
    LOAD_START_PAGE,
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

    /**
     * What the Back button does. It only ever goes back one step. It never starts picture-in-picture: leaving the app is the
     * Home button's job, and a video must not turn into a floating window because Back was pressed.
     */
    fun backAction(
        isFullscreen: Boolean,
        webCanGoBack: Boolean,
        onVideoPage: Boolean = false
    ): BackAction = when {
        isFullscreen -> BackAction.EXIT_FULLSCREEN
        destination == AppDestination.OFFLINE_PLAYER -> BackAction.CLOSE_OFFLINE_PLAYER
        destination == AppDestination.OFFLINE_LIBRARY -> BackAction.SHOW_BROWSER
        webCanGoBack -> BackAction.WEB_HISTORY
        onVideoPage -> BackAction.LOAD_START_PAGE
        else -> BackAction.FINISH
    }

    companion object {
        /** True for a page that plays a video or a short. */
        fun isVideoPage(url: String): Boolean = url.contains("/watch") || url.contains("/shorts/")

        fun shouldOpenOfflineLibraryOnNetworkLoss(
            destination: AppDestination,
            isVideoPlaying: Boolean,
            isFullscreen: Boolean,
            isInPictureInPicture: Boolean = false
        ): Boolean =
            destination == AppDestination.BROWSER && !isVideoPlaying && !isFullscreen && !isInPictureInPicture
    }
}
