package com.callrec.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CallStateMachineTest {

    @Test
    fun outgoingCallViaTelephonyStartsAndStopsRecording() {
        val sm = CallStateMachine()
        val t1 = sm.onTelephonyState(TelephonyState.OFFHOOK, 1_000L)
        assertTrue(t1 is CallTransition.StartRecording)
        val start = t1 as CallTransition.StartRecording
        assertFalse(start.inbound)
        assertEquals(1_000L, start.startedAtMs)

        val t2 = sm.onTelephonyState(TelephonyState.IDLE, 16_000L)
        assertTrue(t2 is CallTransition.StopAndFinalize)
        val stop = t2 as CallTransition.StopAndFinalize
        assertFalse(stop.inbound)
        assertFalse(stop.multiParty)
        assertEquals(1_000L, stop.startedAtMs)
        assertEquals(16_000L, stop.endedAtMs)
    }

    @Test
    fun incomingCallViaTelephonyStartsAndStopsRecording() {
        val sm = CallStateMachine()
        assertEquals(CallTransition.None, sm.onTelephonyState(TelephonyState.RINGING, 1_000L))

        val t2 = sm.onTelephonyState(TelephonyState.OFFHOOK, 3_000L)
        assertTrue(t2 is CallTransition.StartRecording)
        assertTrue((t2 as CallTransition.StartRecording).inbound)

        val t3 = sm.onTelephonyState(TelephonyState.IDLE, 13_000L)
        assertTrue(t3 is CallTransition.StopAndFinalize)
        assertTrue((t3 as CallTransition.StopAndFinalize).inbound)
    }

    @Test
    fun missedCallNeverStartsRecording() {
        val sm = CallStateMachine()
        assertEquals(CallTransition.None, sm.onTelephonyState(TelephonyState.RINGING, 1_000L))
        assertEquals(CallTransition.None, sm.onTelephonyState(TelephonyState.IDLE, 5_000L))
    }

    @Test
    fun orEdSignalsStartOnceIdempotently() {
        val sm = CallStateMachine()
        val t1 = sm.onInCallAdded("c1", inbound = true, state = InCallState.ACTIVE, number = "+919876543210", nowMs = 2_000L)
        assertTrue(t1 is CallTransition.StartRecording)
        assertEquals("+919876543210", sm.currentNumber())

        // Second signal arrives from TelephonyCallback — must be ignored
        val t2 = sm.onTelephonyState(TelephonyState.OFFHOOK, 2_100L)
        assertEquals(CallTransition.None, t2)

        // First IDLE from InCallService while Telephony still OFFHOOK waits until all idle
        val t3 = sm.onInCallStateChanged("c1", InCallState.DISCONNECTED, 12_000L)
        assertEquals(CallTransition.None, t3)
        val t4 = sm.onInCallRemoved("c1", 12_050L)
        assertEquals(CallTransition.None, t4)

        val t5 = sm.onTelephonyState(TelephonyState.IDLE, 12_100L)
        assertTrue(t5 is CallTransition.StopAndFinalize)
        val stop = t5 as CallTransition.StopAndFinalize
        assertEquals("+919876543210", stop.number)
    }

    @Test
    fun threeWayCallContinuesAndMarksMultiParty() {
        val sm = CallStateMachine()
        assertTrue(sm.onTelephonyState(TelephonyState.OFFHOOK, 1_000L) is CallTransition.StartRecording)
        assertEquals(CallTransition.None, sm.onInCallAdded("c1", false, InCallState.ACTIVE, "111", 1_100L))
        assertEquals(CallTransition.None, sm.onInCallAdded("c2", true, InCallState.HOLDING, "222", 5_000L))

        // Removing second call does not stop recording
        assertEquals(CallTransition.None, sm.onInCallRemoved("c2", 8_000L))
        assertEquals(CallTransition.None, sm.onInCallRemoved("c1", 10_000L))

        val stop = sm.onTelephonyState(TelephonyState.IDLE, 10_100L) as CallTransition.StopAndFinalize
        assertTrue(stop.multiParty)
    }

    @Test
    fun inCallActiveAfterRecorderDeathRestartsRecording() {
        val sm = CallStateMachine()
        assertTrue(sm.onInCallAdded("c1", false, InCallState.ACTIVE, "111", 1_000L) is CallTransition.StartRecording)
        sm.markRecorderStoppedUnexpectedly()

        val restart = sm.onInCallStateChanged("c1", InCallState.ACTIVE, 4_000L)
        assertTrue(restart is CallTransition.RestartRecording)
        assertTrue((restart as CallTransition.RestartRecording).hasGap)
    }
}
