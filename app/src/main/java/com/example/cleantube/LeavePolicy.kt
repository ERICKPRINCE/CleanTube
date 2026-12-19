package com.example.cleantube

/** What to do with playback when the screen stops while the picture-in-picture window may be on. */
enum class StopAction {
    /** Leave playback and the window state alone. */
    NOTHING,

    /** The person closed the floating window: pause the video and put the normal screen back. */
    PAUSE_AND_RESET,

    /** The window never opened: put the normal screen back, but the video goes on. */
    RESET_ONLY
}

/**
 * Leaving the app must not silence it. The screen stops with the floating window "on" for three different reasons, and only
 * one of them means "stop this video": the person closed the window (the screen is on), the screen turned off (Android hides
 * the window with it and brings it back with the screen), or the window never opened. Before this rule all three paused the
 * video, which is why locking the phone or pressing Home cut the sound. No Android classes, so the rule is unit-tested.
 */
object LeavePolicy {
    fun onStop(
        pipUiActive: Boolean,
        changingConfigurations: Boolean,
        inPipWindow: Boolean,
        screenOn: Boolean
    ): StopAction = when {
        !pipUiActive || changingConfigurations -> StopAction.NOTHING
        !inPipWindow -> StopAction.RESET_ONLY
        screenOn -> StopAction.PAUSE_AND_RESET
        else -> StopAction.NOTHING
    }
}
