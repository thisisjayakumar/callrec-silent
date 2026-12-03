package com.callrec.app

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.StatFs
import android.provider.CallLog
import android.provider.Settings
import android.telecom.TelecomManager
import android.util.Log
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import com.callrec.app.ui.MainActivity
import java.io.File
import java.security.MessageDigest
import java.util.Properties
import java.util.concurrent.Executors

class RecorderService : Service() {

    data class PendingMeta(
        val callId: String,
        val startedAtMs: Long,
        val inbound: Boolean,
        val number: String?,
        val multiParty: Boolean,
        val speakerUsed: Boolean
    )

    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val audioRecorder = AudioRecorder()

    private var activeCallId: String? = null
    private var activeFile: File? = null
    private var activePendingFile: File? = null
    private var activeStartedAtMs: Long = 0L
    private var activeInbound: Boolean = false
    private var activeNumber: String? = null
    private var activeMultiParty: Boolean = false
    private var activeHasGap: Boolean = false
    private var isRecording: Boolean = false

    @Volatile
    private var speakerEverOn: Boolean = false
    private var overlayDismissedForCall: Boolean = false
    private var overlayView: View? = null
    private var commDeviceListener: AudioManager.OnCommunicationDeviceChangedListener? = null
    private var pollTickCount = 0

    private val speakerPoll = object : Runnable {
        override fun run() {
            if (!isRecording) return
            updateSpeakerUi()
            pollTickCount++
            if (pollTickCount % 5 == 0) {
                val dir = CallRecApp.instance.store.recordingsDir()
                if (!checkStorageAvailable(dir)) {
                    postLowStorageNotification()
                    handleManualStop()
                    return
                }
            }
            mainHandler.postDelayed(this, 2000L)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> handleStart(intent)
            ACTION_STOP -> handleStop(intent)
            ACTION_MANUAL_STOP -> handleManualStop()
            ACTION_OPEN_DIALER -> openInCallScreen()
            else -> stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        stopSpeakerMonitoring()
        if (isRecording) {
            isRecording = false
            isRunning = false
            currentActiveFilePath = null
            CallTracker.onRecorderStoppedUnexpectedly()
            runCatching { audioRecorder.stop() }
        }
        ioExecutor.shutdown()
    }

    private fun handleStart(intent: Intent) {
        val callId = intent.getStringExtra(EXTRA_CALL_ID) ?: "c0"
        val startedAtMs = intent.getLongExtra(EXTRA_STARTED_AT, System.currentTimeMillis())
        val inbound = intent.getBooleanExtra(EXTRA_INBOUND, false)
        val number = intent.getStringExtra(EXTRA_NUMBER)
        val multiParty = intent.getBooleanExtra(EXTRA_MULTI_PARTY, false)
        val hasGap = intent.getBooleanExtra(EXTRA_HAS_GAP, false)

        val speakerNow = isSpeakerActive()
        startForeground(
            NOTIF_RECORDING_ID,
            buildRecordingNotification(speakerNow),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        )

        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            postPermissionRevokedNotification()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }

        val store = CallRecApp.instance.store
        if (!checkStorageAvailable(store.recordingsDir())) {
            postLowStorageNotification()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }

        if (isRecording) {
            if (!number.isNullOrBlank() && activeNumber.isNullOrBlank()) {
                activeNumber = number
            }
            if (multiParty) activeMultiParty = true
            return
        }

        maybePromptBatteryExemptionOnce()

        val prefs = CallRecApp.instance.prefs
        val fileName = AudioRecorder.buildFilename(
            startedAtMs = startedAtMs,
            callId = callId,
            number = number,
            includeNumber = prefs.numberInFilename,
            encrypted = false
        )
        val outFile = File(store.recordingsDir(), fileName)

        try {
            audioRecorder.start(this, outFile)
            activeCallId = callId
            activeFile = outFile
            currentActiveFilePath = outFile.absolutePath
            activeStartedAtMs = startedAtMs
            activeInbound = inbound
            activeNumber = number
            activeMultiParty = multiParty
            activeHasGap = hasGap
            speakerEverOn = speakerNow
            overlayDismissedForCall = false
            pollTickCount = 0
            isRecording = true
            isRunning = true

            activePendingFile = writePendingMeta(
                outFile,
                PendingMeta(
                    callId = callId,
                    startedAtMs = startedAtMs,
                    inbound = inbound,
                    number = number,
                    multiParty = multiParty,
                    speakerUsed = speakerNow
                )
            )
            startSpeakerMonitoring()
        } catch (t: Throwable) {
            Log.e(TAG, "Failed to start MediaRecorder", t)
            CallTracker.onRecorderStoppedUnexpectedly()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun handleManualStop() {
        val now = System.currentTimeMillis()
        finalizeAndStop(
            endedAtMs = now,
            inbound = activeInbound,
            number = activeNumber,
            multiParty = activeMultiParty
        )
    }

    private fun handleStop(intent: Intent) {
        val endedAtMs = intent.getLongExtra(EXTRA_ENDED_AT, System.currentTimeMillis())
        val inbound = intent.getBooleanExtra(EXTRA_INBOUND, activeInbound)
        val number = intent.getStringExtra(EXTRA_NUMBER) ?: activeNumber
        val multiParty = intent.getBooleanExtra(EXTRA_MULTI_PARTY, activeMultiParty)
        finalizeAndStop(endedAtMs, inbound, number, multiParty)
    }

    private fun finalizeAndStop(
        endedAtMs: Long,
        inbound: Boolean,
        number: String?,
        multiParty: Boolean
    ) {
        stopSpeakerMonitoring()
        if (!isRecording) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return
        }

        isRecording = false
        isRunning = false
        currentActiveFilePath = null
        val startedAtMs = activeStartedAtMs
        val resolvedNumberInitial = number ?: CallTracker.currentNumber()
        val hasGap = activeHasGap
        val usedSpeaker = speakerEverOn || isSpeakerActive()
        val pendingSidecar = activePendingFile
        activePendingFile = null

        ioExecutor.execute {
            val recordedFile = audioRecorder.stop()
            if (recordedFile != null) {
                persistRecording(
                    context = this,
                    plainFile = recordedFile,
                    pendingSidecar = pendingSidecar,
                    startedAtMs = startedAtMs,
                    endedAtMs = endedAtMs,
                    inbound = inbound,
                    initialNumber = resolvedNumberInitial,
                    speakerUsed = usedSpeaker,
                    multiParty = multiParty,
                    hasGap = hasGap,
                    recovered = false
                )
            } else {
                runCatching { pendingSidecar?.delete() }
            }
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun startSpeakerMonitoring() {
        val am = getSystemService(AudioManager::class.java)
        if (am != null && commDeviceListener == null) {
            val listener = AudioManager.OnCommunicationDeviceChangedListener {
                mainHandler.post { updateSpeakerUi() }
            }
            commDeviceListener = listener
            runCatching { am.addOnCommunicationDeviceChangedListener(mainExecutor, listener) }
        }
        mainHandler.removeCallbacks(speakerPoll)
        mainHandler.post(speakerPoll)
    }

    private fun stopSpeakerMonitoring() {
        mainHandler.removeCallbacks(speakerPoll)
        val am = getSystemService(AudioManager::class.java)
        commDeviceListener?.let { listener ->
            runCatching { am?.removeOnCommunicationDeviceChangedListener(listener) }
        }
        commDeviceListener = null
        removeOverlayChip()
    }

    private fun updateSpeakerUi() {
        if (!isRecording) return
        val speakerOn = isSpeakerActive()
        if (speakerOn && !speakerEverOn) {
            speakerEverOn = true
            val f = activeFile
            if (f != null) {
                writePendingMeta(
                    f,
                    PendingMeta(
                        callId = activeCallId ?: "c0",
                        startedAtMs = activeStartedAtMs,
                        inbound = activeInbound,
                        number = activeNumber,
                        multiParty = activeMultiParty,
                        speakerUsed = true
                    )
                )
            }
        }

        getSystemService(NotificationManager::class.java)
            ?.notify(NOTIF_RECORDING_ID, buildRecordingNotification(speakerOn))

        val prefs = CallRecApp.instance.prefs
        if (prefs.speakerPromptEnabled && !speakerOn && !overlayDismissedForCall && Settings.canDrawOverlays(this)) {
            showOverlayChip()
        } else {
            removeOverlayChip()
        }
    }

    private fun isSpeakerActive(): Boolean {
        val am = getSystemService(AudioManager::class.java) ?: return false
        val dev = runCatching { am.communicationDevice }.getOrNull()
        if (dev != null) {
            return dev.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        }
        @Suppress("DEPRECATION")
        return am.isSpeakerphoneOn
    }

    private fun showOverlayChip() {
        if (overlayView != null) return
        val wm = getSystemService(WindowManager::class.java) ?: return
        val view = LayoutInflater.from(this).inflate(R.layout.overlay_speaker_chip, null)
        view.findViewById<View>(R.id.overlayLabel).setOnClickListener {
            openInCallScreen()
        }
        view.findViewById<View>(R.id.overlayDismiss).setOnClickListener {
            overlayDismissedForCall = true
            removeOverlayChip()
        }
        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = 140
        }
        runCatching {
            wm.addView(view, params)
            overlayView = view
        }.onFailure {
            Log.w(TAG, "Unable to attach speaker overlay (OEM restriction)", it)
        }
    }

    private fun removeOverlayChip() {
        val view = overlayView ?: return
        overlayView = null
        val wm = getSystemService(WindowManager::class.java) ?: return
        runCatching { wm.removeViewImmediate(view) }
    }

    private fun openInCallScreen() {
        if (checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED) {
            val tm = getSystemService(TelecomManager::class.java)
            if (tm != null && runCatching { tm.showInCallScreen(false) }.isSuccess) {
                return
            }
        }
        val dial = Intent(Intent.ACTION_DIAL).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { startActivity(dial) }
    }

    private fun maybePromptBatteryExemptionOnce() {
        val prefs = CallRecApp.instance.prefs
        if (prefs.batteryPrompted) return
        val pm = getSystemService(PowerManager::class.java) ?: return
        if (pm.isIgnoringBatteryOptimizations(packageName)) {
            prefs.batteryPrompted = true
            return
        }
        prefs.batteryPrompted = true
        val intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        val pi = PendingIntent.getActivity(
            this,
            NOTIF_BATTERY_ID,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notif = Notification.Builder(this, CallRecApp.CHANNEL_ALERTS)
            .setSmallIcon(R.drawable.ic_rec_dot)
            .setContentTitle("Keep CallRec reliable in background")
            .setContentText("Tap to exempt CallRec from battery optimization so calls are never missed.")
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        getSystemService(NotificationManager::class.java)?.notify(NOTIF_BATTERY_ID, notif)
    }

    private fun buildRecordingNotification(speakerOn: Boolean): Notification {
        val openIntent = Intent(this, MainActivity::class.java)
        val openPi = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = Intent(this, RecorderService::class.java).apply { action = ACTION_MANUAL_STOP }
        val stopPi = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = Notification.Builder(this, CallRecApp.CHANNEL_RECORDING)
            .setSmallIcon(R.drawable.ic_rec_dot)
            .setContentTitle(getString(R.string.notif_recording_title))
            .setContentText(
                getString(
                    if (speakerOn) R.string.notif_recording_speaker_on else R.string.notif_recording_speaker_off
                )
            )
            .setContentIntent(openPi)
            .setOngoing(true)

        if (!speakerOn && CallRecApp.instance.prefs.speakerPromptEnabled) {
            val spkIntent = Intent(this, RecorderService::class.java).apply { action = ACTION_OPEN_DIALER }
            val spkPi = PendingIntent.getService(
                this,
                2,
                spkIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(
                Notification.Action.Builder(null, getString(R.string.notif_action_speaker), spkPi).build()
            )
        }

        builder.addAction(
            Notification.Action.Builder(null, getString(R.string.notif_action_stop), stopPi).build()
        )
        return builder.build()
    }

    private fun postPermissionRevokedNotification() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val notif = Notification.Builder(this, CallRecApp.CHANNEL_ALERTS)
            .setSmallIcon(R.drawable.ic_rec_dot)
            .setContentTitle(getString(R.string.notif_perm_revoked_title))
            .setContentText(getString(R.string.notif_perm_revoked_body))
            .setAutoCancel(true)
            .build()
        nm.notify(NOTIF_REVOKED_ID, notif)
    }

    private fun postLowStorageNotification() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val notif = Notification.Builder(this, CallRecApp.CHANNEL_ALERTS)
            .setSmallIcon(R.drawable.ic_rec_dot)
            .setContentTitle(getString(R.string.notif_low_storage_title))
            .setContentText(getString(R.string.notif_low_storage_body))
            .setAutoCancel(true)
            .build()
        nm.notify(NOTIF_LOW_STORAGE_ID, notif)
    }

    private data class CallLogEntry(val number: String?, val name: String?, val inbound: Boolean?)

    companion object {
        private const val TAG = "RecorderService"
        private const val NOTIF_RECORDING_ID = 1001
        private const val NOTIF_REVOKED_ID = 1003
        private const val NOTIF_LOW_STORAGE_ID = 1004
        private const val NOTIF_BATTERY_ID = 1005
        private const val LOW_STORAGE_BYTES = 50L * 1024L * 1024L
        private const val PENDING_SUFFIX = ".pending"

        const val ACTION_START = "com.callrec.app.action.START"
        const val ACTION_STOP = "com.callrec.app.action.STOP"
        const val ACTION_MANUAL_STOP = "com.callrec.app.action.MANUAL_STOP"
        const val ACTION_OPEN_DIALER = "com.callrec.app.action.OPEN_DIALER"
        const val ACTION_RECORDINGS_CHANGED = "com.callrec.app.action.RECORDINGS_CHANGED"

        private const val EXTRA_CALL_ID = "call_id"
        private const val EXTRA_STARTED_AT = "started_at"
        private const val EXTRA_ENDED_AT = "ended_at"
        private const val EXTRA_INBOUND = "inbound"
        private const val EXTRA_NUMBER = "number"
        private const val EXTRA_MULTI_PARTY = "multi_party"
        private const val EXTRA_HAS_GAP = "has_gap"

        @Volatile
        var isRunning: Boolean = false
            private set

        @Volatile
        private var currentActiveFilePath: String? = null

        fun hasEnoughStorage(availableBytes: Long): Boolean = availableBytes >= LOW_STORAGE_BYTES

        fun checkStorageAvailable(dir: File): Boolean {
            return runCatching {
                dir.mkdirs()
                hasEnoughStorage(StatFs(dir.absolutePath).availableBytes)
            }.getOrDefault(true)
        }

        fun writePendingMeta(audioFile: File, meta: PendingMeta): File {
            val sidecar = File(audioFile.parentFile, audioFile.name + PENDING_SUFFIX)
            val props = Properties().apply {
                setProperty("callId", meta.callId)
                setProperty("startedAtMs", meta.startedAtMs.toString())
                setProperty("inbound", meta.inbound.toString())
                if (!meta.number.isNullOrBlank()) setProperty("number", meta.number)
                setProperty("multiParty", meta.multiParty.toString())
                setProperty("speakerUsed", meta.speakerUsed.toString())
            }
            sidecar.outputStream().use { props.store(it, null) }
            return sidecar
        }

        fun readPendingMeta(sidecar: File): PendingMeta? {
            if (!sidecar.exists()) return null
            return runCatching {
                val props = Properties()
                sidecar.inputStream().use { props.load(it) }
                PendingMeta(
                    callId = props.getProperty("callId") ?: "c0",
                    startedAtMs = props.getProperty("startedAtMs")?.toLongOrNull() ?: sidecar.lastModified(),
                    inbound = props.getProperty("inbound")?.toBooleanStrictOrNull() ?: false,
                    number = props.getProperty("number"),
                    multiParty = props.getProperty("multiParty")?.toBooleanStrictOrNull() ?: false,
                    speakerUsed = props.getProperty("speakerUsed")?.toBooleanStrictOrNull() ?: false
                )
            }.getOrNull()
        }

        fun recoverOrphanedRecordings(context: Context): Int {
            val app = context.applicationContext as? CallRecApp
            val store = app?.store ?: Store(context.applicationContext)
            val dir = store.recordingsDir()
            val sidecars = dir.listFiles { _, name -> name.endsWith(PENDING_SUFFIX) } ?: return 0
            var recoveredCount = 0

            for (sidecar in sidecars) {
                val audioName = sidecar.name.removeSuffix(PENDING_SUFFIX)
                val audioFile = File(dir, audioName)
                if (audioFile.absolutePath == currentActiveFilePath) continue

                val meta = readPendingMeta(sidecar)
                if (meta != null && audioFile.exists() && audioFile.length() > 0L) {
                    val endedAt = audioFile.lastModified().coerceAtLeast(meta.startedAtMs + 1000L)
                    persistRecording(
                        context = context.applicationContext,
                        plainFile = audioFile,
                        pendingSidecar = sidecar,
                        startedAtMs = meta.startedAtMs,
                        endedAtMs = endedAt,
                        inbound = meta.inbound,
                        initialNumber = meta.number,
                        speakerUsed = meta.speakerUsed,
                        multiParty = meta.multiParty,
                        hasGap = false,
                        recovered = true
                    )
                    recoveredCount++
                } else {
                    runCatching { sidecar.delete() }
                    if (audioFile.exists() && audioFile.length() == 0L) {
                        runCatching { audioFile.delete() }
                    }
                }
            }
            return recoveredCount
        }

        private fun persistRecording(
            context: Context,
            plainFile: File,
            pendingSidecar: File?,
            startedAtMs: Long,
            endedAtMs: Long,
            inbound: Boolean,
            initialNumber: String?,
            speakerUsed: Boolean,
            multiParty: Boolean,
            hasGap: Boolean,
            recovered: Boolean
        ) {
            val app = context.applicationContext as? CallRecApp
            val prefs = app?.prefs ?: CallRecApp.Prefs(
                context.getSharedPreferences("callrec_prefs", Context.MODE_PRIVATE)
            )
            val store = app?.store ?: Store(context.applicationContext)
            val callLogInfo = resolveFromCallLog(context, startedAtMs, endedAtMs)
            val finalNumber = initialNumber?.takeIf { it.isNotBlank() } ?: callLogInfo?.number
            val finalName = buildList {
                if (!callLogInfo?.name.isNullOrBlank()) add(callLogInfo!!.name!!)
                if (hasGap) add("[gap]")
                if (recovered) add("[recovered]")
            }.joinToString(" ").ifEmpty { null }
            val finalInbound = callLogInfo?.inbound ?: inbound
            val durationS = ((endedAtMs - startedAtMs) / 1000L).coerceAtLeast(1L)

            var storedFile = plainFile
            var encrypted = false
            if (prefs.encryptionEnabled) {
                val encFile = File(plainFile.parentFile, "${plainFile.name}.enc")
                val encResult = runCatching {
                    Crypto.encryptFile(plainFile, encFile, context)
                }
                if (encResult.isSuccess && encFile.exists() && encFile.length() > 0L) {
                    runCatching { plainFile.delete() }
                    storedFile = encFile
                    encrypted = true
                } else {
                    Log.e(TAG, "Encryption failed; keeping plaintext file", encResult.exceptionOrNull())
                    runCatching { encFile.delete() }
                }
            }

            val sha256 = sha256Hex(storedFile)
            store.insert(
                Recording(
                    id = 0L,
                    startedAt = startedAtMs,
                    endedAt = endedAtMs,
                    durationS = durationS,
                    number = finalNumber,
                    name = finalName,
                    inbound = finalInbound,
                    speaker = speakerUsed,
                    multiParty = multiParty,
                    path = storedFile.absolutePath,
                    sizeBytes = storedFile.length(),
                    encrypted = encrypted,
                    sha256 = sha256,
                    createdAt = System.currentTimeMillis()
                )
            )
            runCatching { pendingSidecar?.delete() }
            context.sendBroadcast(Intent(ACTION_RECORDINGS_CHANGED).setPackage(context.packageName))
        }

        private fun resolveFromCallLog(context: Context, startedAtMs: Long, endedAtMs: Long): CallLogEntry? {
            if (context.checkSelfPermission(Manifest.permission.READ_CALL_LOG) != PackageManager.PERMISSION_GRANTED) {
                return null
            }
            repeat(2) { attempt ->
                val found = queryCallLogOnce(context, startedAtMs, endedAtMs)
                if (found != null) return found
                if (attempt == 0) runCatching { Thread.sleep(500) }
            }
            return null
        }

        private fun queryCallLogOnce(context: Context, startedAtMs: Long, endedAtMs: Long): CallLogEntry? {
            val minDate = startedAtMs - 15_000L
            val maxDate = endedAtMs + 10_000L
            val projection = arrayOf(
                CallLog.Calls.NUMBER,
                CallLog.Calls.CACHED_NAME,
                CallLog.Calls.TYPE,
                CallLog.Calls.DATE
            )
            return runCatching {
                context.contentResolver.query(
                    CallLog.Calls.CONTENT_URI,
                    projection,
                    "${CallLog.Calls.DATE} BETWEEN ? AND ?",
                    arrayOf(minDate.toString(), maxDate.toString()),
                    "${CallLog.Calls.DATE} DESC"
                )?.use { c ->
                    if (!c.moveToFirst()) return@use null
                    val number = c.getString(0)
                    val name = c.getString(1)
                    val type = c.getInt(2)
                    val inbound = when (type) {
                        CallLog.Calls.INCOMING_TYPE -> true
                        CallLog.Calls.OUTGOING_TYPE -> false
                        else -> null
                    }
                    CallLogEntry(number, name, inbound)
                }
            }.getOrNull()
        }

        fun buildStartIntent(
            context: Context,
            callId: String,
            startedAtMs: Long,
            inbound: Boolean,
            number: String?,
            multiParty: Boolean,
            hasGap: Boolean
        ): Intent = Intent(context, RecorderService::class.java).apply {
            action = ACTION_START
            putExtra(EXTRA_CALL_ID, callId)
            putExtra(EXTRA_STARTED_AT, startedAtMs)
            putExtra(EXTRA_INBOUND, inbound)
            putExtra(EXTRA_NUMBER, number)
            putExtra(EXTRA_MULTI_PARTY, multiParty)
            putExtra(EXTRA_HAS_GAP, hasGap)
        }

        fun buildStopIntent(
            context: Context,
            callId: String,
            startedAtMs: Long,
            endedAtMs: Long,
            inbound: Boolean,
            number: String?,
            multiParty: Boolean
        ): Intent = Intent(context, RecorderService::class.java).apply {
            action = ACTION_STOP
            putExtra(EXTRA_CALL_ID, callId)
            putExtra(EXTRA_STARTED_AT, startedAtMs)
            putExtra(EXTRA_ENDED_AT, endedAtMs)
            putExtra(EXTRA_INBOUND, inbound)
            putExtra(EXTRA_NUMBER, number)
            putExtra(EXTRA_MULTI_PARTY, multiParty)
        }

        fun sha256Hex(file: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            file.inputStream().use { input ->
                val buf = ByteArray(8192)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    md.update(buf, 0, n)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
