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
}