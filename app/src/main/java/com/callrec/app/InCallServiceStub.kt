package com.callrec.app

import android.telecom.Call
import android.telecom.InCallService

class InCallServiceStub : InCallService() {

    private val callbacks = mutableMapOf<Call, Call.Callback>()
    private val callIds = mutableMapOf<Call, String>()
    private var seq = 0

    override fun onCallAdded(call: Call) {
        super.onCallAdded(call)
        val id = "ic${++seq}"
        callIds[call] = id

        val cb = object : Call.Callback() {
            override fun onStateChanged(call: Call, state: Int) {
                val mapped = mapState(state) ?: return
                CallTracker.onInCallStateChanged(this@InCallServiceStub, id, mapped)
            }
        }
        callbacks[call] = cb
        call.registerCallback(cb)

        val details = call.details
        val inbound = details?.callDirection == Call.Details.DIRECTION_INCOMING
        val number = details?.handle?.schemeSpecificPart
        val mapped = mapState(details?.state ?: Call.STATE_NEW) ?: InCallState.DIALING
        CallTracker.onInCallAdded(this, id, inbound, mapped, number)
    }

    override fun onCallRemoved(call: Call) {
        super.onCallRemoved(call)
        callbacks.remove(call)?.let { call.unregisterCallback(it) }
        val id = callIds.remove(call) ?: return
        CallTracker.onInCallRemoved(this, id)
    }

    private fun mapState(state: Int): InCallState? = when (state) {
        Call.STATE_RINGING -> InCallState.RINGING
        Call.STATE_DIALING, Call.STATE_CONNECTING -> InCallState.DIALING
        Call.STATE_ACTIVE -> InCallState.ACTIVE
        Call.STATE_HOLDING -> InCallState.HOLDING
        Call.STATE_DISCONNECTED, Call.STATE_DISCONNECTING -> InCallState.DISCONNECTED
        else -> null
    }
}
