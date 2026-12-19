package com.example.cleantube

import org.junit.Assert.assertEquals
import org.junit.Test

class LeavePolicyTest {
    @Test
    fun closingTheFloatingWindowWithTheScreenOnPausesTheVideo() {
        assertEquals(
            StopAction.PAUSE_AND_RESET,
            LeavePolicy.onStop(pipUiActive = true, changingConfigurations = false, inPipWindow = true, screenOn = true)
        )
    }

    @Test
    fun theScreenTurningOffInTheFloatingWindowKeepsTheSoundGoing() {
        assertEquals(
            StopAction.NOTHING,
            LeavePolicy.onStop(pipUiActive = true, changingConfigurations = false, inPipWindow = true, screenOn = false)
        )
    }

    @Test
    fun aFloatingWindowThatNeverOpenedPutsTheScreenBackButDoesNotPause() {
        assertEquals(
            StopAction.RESET_ONLY,
            LeavePolicy.onStop(pipUiActive = true, changingConfigurations = false, inPipWindow = false, screenOn = true)
        )
        assertEquals(
            StopAction.RESET_ONLY,
            LeavePolicy.onStop(pipUiActive = true, changingConfigurations = false, inPipWindow = false, screenOn = false)
        )
    }

    @Test
    fun aConfigurationChangeOrNoFloatingWindowChangesNothing() {
        assertEquals(
            StopAction.NOTHING,
            LeavePolicy.onStop(pipUiActive = true, changingConfigurations = true, inPipWindow = true, screenOn = true)
        )
        assertEquals(
            StopAction.NOTHING,
            LeavePolicy.onStop(pipUiActive = false, changingConfigurations = false, inPipWindow = true, screenOn = true)
        )
        assertEquals(
            StopAction.NOTHING,
            LeavePolicy.onStop(pipUiActive = false, changingConfigurations = false, inPipWindow = false, screenOn = false)
        )
    }
}
