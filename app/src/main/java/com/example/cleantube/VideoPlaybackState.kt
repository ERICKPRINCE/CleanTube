package com.example.cleantube

class VideoPlaybackState {
    var browserPlaying = false
    var offlinePlaying = false
    var offlineAudioOnly = false

    fun isVideoPlaying(destination: AppDestination): Boolean = when (destination) {
        AppDestination.BROWSER -> browserPlaying
        AppDestination.OFFLINE_PLAYER -> offlinePlaying && !offlineAudioOnly
        AppDestination.OFFLINE_LIBRARY -> false
    }

    /**
     * Picture-in-picture is for a video the app draws itself: the offline player's picture is a plain surface that the floating
     * window shows as it is. A video inside the YouTube page is not that. The window would show the whole page, and the layout
     * tricks that cut the page down to the video did not work on the phone (reported on 12 Dec). So a browser video keeps
     * playing as sound when the app is left, and [allowBrowser] is the switch for trying the floating window again.
     */
    fun canEnterPictureInPicture(destination: AppDestination, allowBrowser: Boolean = false): Boolean = when (destination) {
        AppDestination.BROWSER -> allowBrowser && browserPlaying
        AppDestination.OFFLINE_PLAYER -> offlinePlaying && !offlineAudioOnly
        AppDestination.OFFLINE_LIBRARY -> false
    }
}
