package com.callrec.app

import android.Manifest
import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.telephony.TelephonyCallback
import android.telephony.TelephonyManager
import android.util.Log
import java.util.concurrent.atomic.AtomicInteger

enum class TelephonyState {
    IDLE,
    RINGING,
    OFFHOOK
}

enum class InCallState {
    RINGING,
    DIALING,
    ACTIVE,
    HOLDING,
    DISCONNECTED
}

sealed class CallTransition {
    data object None : CallTransition()

    data class StartRecording(
        val callId: String,
        val startedAtMs: Long,
        val inbound: Boolean,
        val number: String?,
        val multiParty: Boolean
    ) : CallTransition()

    data class RestartRecording(
        val callId: String,
        val startedAtMs: Long,
        val inbound: Boolean,
        val number: String?,
        val multiParty: Boolean,
        val hasGap: Boolean
    ) : CallTransition()

    data class StopAndFinalize(
        val callId: String,
        val startedAtMs: Long,
        val endedAtMs: Long,
        val inbound: Boolean,
        val number: String?,
        val multiParty: Boolean,
        val hasGap: Boolean
    ) : CallTransition()
}

class CallStateMachine(private val idGen: () -> String = { "c${seq.incrementAndGet()}" }) {

    private data class InCallEntry(
        val callId: String,
        val inbound: Boolean,
        var state: InCallState,
        var number: String?
    )

    private data class ActiveSession(
        val callId: String,
        val startedAtMs: Long,
        var inbound: Boolean,
        var number: String?,
        var multiParty: Boolean,
        var recorderRunning: Boolean,
        var hasGap: Boolean
    )

    private var telephonyState: TelephonyState = TelephonyState.IDLE
    private var pendingInbound: Boolean = false
    private var pendingNumber: String? = null
    private val inCalls = linkedMapOf<String, InCallEntry>()
    private var active: ActiveSession? = null

    fun currentNumber(): String? = active?.number ?: pendingNumber

    fun isRecordingExpected(): Boolean = active != null

    fun markRecorderStoppedUnexpectedly() {
        active?.recorderRunning = false
    }

    fun onTelephonyState(state: TelephonyState, nowMs: Long, numberHint: String? = null): CallTransition {
        telephonyState = state
        if (!numberHint.isNullOrBlank()) {
            pendingNumber = numberHint
            if (active?.number.isNullOrBlank()) {
                active?.number = numberHint
            }
        }
        return when (state) {
            TelephonyState.RINGING -> {
                if (active == null) {
                    pendingInbound = true
                }
                CallTransition.None
            }

            TelephonyState.OFFHOOK -> {
                val cur = active
                if (cur == null) {
                    val session = ActiveSession(
                        callId = idGen(),
                        startedAtMs = nowMs,
                        inbound = pendingInbound || inCalls.values.any { it.inbound },
                        number = pendingNumber ?: inCalls.values.firstOrNull { !it.number.isNullOrBlank() }?.number,
                        multiParty = inCalls.size > 1,
                        recorderRunning = true,
                        hasGap = false
                    )
                    active = session
                    CallTransition.StartRecording(
                        callId = session.callId,
                        startedAtMs = session.startedAtMs,
                        inbound = session.inbound,
                        number = session.number,
                        multiParty = session.multiParty
                    )
                } else if (!cur.recorderRunning) {
                    cur.recorderRunning = true
                    cur.hasGap = true
                    CallTransition.RestartRecording(
                        callId = cur.callId,
                        startedAtMs = cur.startedAtMs,
                        inbound = cur.inbound,
                        number = cur.number,
                        multiParty = cur.multiParty,
                        hasGap = true
                    )
                } else {
                    CallTransition.None
                }
            }

            TelephonyState.IDLE -> {
                pendingInbound = false
                pendingNumber = null
                maybeFinalize(nowMs)
            }
        }
    }

    fun onInCallAdded(
        callId: String,
        inbound: Boolean,
        state: InCallState,
        number: String?,
        nowMs: Long
    ): CallTransition {
        inCalls[callId] = InCallEntry(callId, inbound, state, number)
        if (!number.isNullOrBlank()) {
            pendingNumber = number
            if (active?.number.isNullOrBlank()) {
                active?.number = number
            }
        }
        if (inCalls.size > 1) {
            active?.multiParty = true
        }
        if (state == InCallState.RINGING && active == null) {
            pendingInbound = true
        }
        return if (state == InCallState.ACTIVE) {
            ensureActiveStarted(inbound, number, nowMs)
        } else {
            CallTransition.None
        }
    }

    fun onInCallStateChanged(callId: String, state: InCallState, nowMs: Long): CallTransition {
        val entry = inCalls[callId] ?: return CallTransition.None
        entry.state = state
        return when (state) {
            InCallState.ACTIVE -> ensureActiveStarted(entry.inbound, entry.number, nowMs)
            InCallState.DISCONNECTED -> maybeFinalize(nowMs)
            else -> CallTransition.None
        }
    }

    fun onInCallRemoved(callId: String, nowMs: Long): CallTransition {
        inCalls.remove(callId)
        return maybeFinalize(nowMs)
    }

    private fun ensureActiveStarted(inbound: Boolean, number: String?, nowMs: Long): CallTransition {
        val cur = active
        if (cur == null) {
            val session = ActiveSession(
                callId = idGen(),
                startedAtMs = nowMs,
                inbound = inbound || pendingInbound,
                number = number ?: pendingNumber,
                multiParty = inCalls.size > 1,
                recorderRunning = true,
                hasGap = false
            )
            active = session
            return CallTransition.StartRecording(
                callId = session.callId,
                startedAtMs = session.startedAtMs,
                inbound = session.inbound,
                number = session.number,
                multiParty = session.multiParty
            )
        }
        if (!number.isNullOrBlank() && cur.number.isNullOrBlank()) {
            cur.number = number
        }
        if (inCalls.size > 1) {
            cur.multiParty = true
        }
        if (!cur.recorderRunning) {
            cur.recorderRunning = true
            cur.hasGap = true
            return CallTransition.RestartRecording(
                callId = cur.callId,
                startedAtMs = cur.startedAtMs,
                inbound = cur.inbound,
                number = cur.number,
                multiParty = cur.multiParty,
                hasGap = true
            )
        }
        return CallTransition.None
    }

    private fun maybeFinalize(nowMs: Long): CallTransition {
        val cur = active ?: return CallTransition.None
        val anyOpenInCall = inCalls.values.any { it.state != InCallState.DISCONNECTED }
        if (anyOpenInCall || telephonyState != TelephonyState.IDLE) {
            return CallTransition.None
        }
        active = null
        return CallTransition.StopAndFinalize(
            callId = cur.callId,
            startedAtMs = cur.startedAtMs,
            endedAtMs = nowMs.coerceAtLeast(cur.startedAtMs),
            inbound = cur.inbound,
            number = cur.number,
            multiParty = cur.multiParty,
            hasGap = cur.hasGap
        )
    }

    companion object {
        private val seq = AtomicInteger(0)
    }
}

object CallTracker {
    private const val TAG = "CallTracker"
    private const val NOTIF_START_FALLBACK_ID = 1002

    private val machine = CallStateMachine()
    private var appContext: Context? = null
    private var callbackRegistered = false
    private var telephonyCallback: TelephonyCallback? = null

    @Synchronized
    fun init(context: Context) {
        if (appContext == null) {
            appContext = context.applicationContext
        }
        ensureRegistered(context.applicationContext)
    }

    @Synchronized
    fun ensureRegistered(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        if (callbackRegistered) return
        if (ctx.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
            return
        }
        val tm = ctx.getSystemService(TelephonyManager::class.java) ?: return
        val cb = object : TelephonyCallback(), TelephonyCallback.CallStateListener {
            override fun onCallStateChanged(state: Int) {
                val mapped = when (state) {
                    TelephonyManager.CALL_STATE_RINGING -> TelephonyState.RINGING
                    TelephonyManager.CALL_STATE_OFFHOOK -> TelephonyState.OFFHOOK
                    else -> TelephonyState.IDLE
                }
                handleTelephony(ctx, mapped, null)
            }
        }
        runCatching {
            tm.registerTelephonyCallback(ctx.mainExecutor, cb)
            telephonyCallback = cb
            callbackRegistered = true
        }.onFailure {
            Log.w(TAG, "Failed to register TelephonyCallback", it)
        }
    }

    @Synchronized
    fun onTelephonyBroadcast(context: Context, state: TelephonyState, numberHint: String?) {
        ensureRegistered(context)
        handleTelephony(context.applicationContext, state, numberHint)
    }

    @Synchronized
    fun onInCallAdded(
        context: Context,
        callId: String,
        inbound: Boolean,
        state: InCallState,
        number: String?
    ) {
        ensureRegistered(context)
        val transition = machine.onInCallAdded(callId, inbound, state, number, System.currentTimeMillis())
        dispatch(context.applicationContext, transition)
    }

    @Synchronized
    fun onInCallStateChanged(context: Context, callId: String, state: InCallState) {
        val transition = machine.onInCallStateChanged(callId, state, System.currentTimeMillis())
        dispatch(context.applicationContext, transition)
    }

    @Synchronized
    fun onInCallRemoved(context: Context, callId: String) {
        val transition = machine.onInCallRemoved(callId, System.currentTimeMillis())
        dispatch(context.applicationContext, transition)
    }

    @Synchronized
    fun onRecorderStoppedUnexpectedly() {
        machine.markRecorderStoppedUnexpectedly()
    }

    @Synchronized
    fun currentNumber(): String? = machine.currentNumber()

    @Synchronized
    private fun handleTelephony(context: Context, state: TelephonyState, numberHint: String?) {
        val transition = machine.onTelephonyState(state, System.currentTimeMillis(), numberHint)
        dispatch(context, transition)
    }

    private fun dispatch(context: Context, transition: CallTransition) {
        when (transition) {
            CallTransition.None -> Unit
            is CallTransition.StartRecording -> startRecorderService(
                context = context,
                callId = transition.callId,
                startedAtMs = transition.startedAtMs,
                inbound = transition.inbound,
                number = transition.number,
                multiParty = transition.multiParty,
                hasGap = false
            )
            is CallTransition.RestartRecording -> startRecorderService(
                context = context,
                callId = transition.callId,
                startedAtMs = transition.startedAtMs,
                inbound = transition.inbound,
                number = transition.number,
                multiParty = transition.multiParty,
                hasGap = transition.hasGap
            )
            is CallTransition.StopAndFinalize -> stopRecorderService(context, transition)
        }
    }

    private fun startRecorderService(
        context: Context,
        callId: String,
        startedAtMs: Long,
        inbound: Boolean,
        number: String?,
        multiParty: Boolean,
        hasGap: Boolean
    ) {
        val intent = RecorderService.buildStartIntent(
            context = context,
            callId = callId,
            startedAtMs = startedAtMs,
            inbound = inbound,
            number = number,
            multiParty = multiParty,
            hasGap = hasGap
        )
        try {
            context.startForegroundService(intent)
        } catch (e: ForegroundServiceStartNotAllowedException) {
            Log.w(TAG, "Background FGS start blocked; posting fallback notification", e)
            machine.markRecorderStoppedUnexpectedly()
            postManualStartFallback(context, intent)
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to start RecorderService", t)
            machine.markRecorderStoppedUnexpectedly()
        }
    }

    private fun stopRecorderService(context: Context, stop: CallTransition.StopAndFinalize) {
        context.getSystemService(NotificationManager::class.java)?.cancel(NOTIF_START_FALLBACK_ID)
        val intent = RecorderService.buildStopIntent(
            context = context,
            callId = stop.callId,
            startedAtMs = stop.startedAtMs,
            endedAtMs = stop.endedAtMs,
            inbound = stop.inbound,
            number = stop.number,
            multiParty = stop.multiParty
        )
        runCatching { context.startService(intent) }
    }

    private fun postManualStartFallback(context: Context, serviceIntent: Intent) {
        val nm = context.getSystemService(NotificationManager::class.java) ?: return
        val pi = PendingIntent.getForegroundService(
            context,
            NOTIF_START_FALLBACK_ID,
            serviceIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notif = Notification.Builder(context, CallRecApp.CHANNEL_ALERTS)
            .setSmallIcon(R.drawable.ic_rec_dot)
            .setContentTitle(context.getString(R.string.notif_tap_to_record_title))
            .setContentText(context.getString(R.string.notif_tap_to_record_body))
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        nm.notify(NOTIF_START_FALLBACK_ID, notif)
    }
}

class CallStateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != TelephonyManager.ACTION_PHONE_STATE_CHANGED) return
        val rawState = intent.getStringExtra(TelephonyManager.EXTRA_STATE) ?: return
        val mapped = when (rawState) {
            TelephonyManager.EXTRA_STATE_RINGING -> TelephonyState.RINGING
            TelephonyManager.EXTRA_STATE_OFFHOOK -> TelephonyState.OFFHOOK
            else -> TelephonyState.IDLE
        }
        @Suppress("DEPRECATION")
        val number = intent.getStringExtra(TelephonyManager.EXTRA_INCOMING_NUMBER)
        CallTracker.onTelephonyBroadcast(context, mapped, number)
    }
}
