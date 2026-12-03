package com.callrec.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.SharedPreferences

class CallRecApp : Application() {

    lateinit var prefs: Prefs
        private set
    lateinit var store: Store
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        prefs = Prefs(getSharedPreferences("callrec_prefs", Context.MODE_PRIVATE))
        store = Store(this)
        createNotificationChannels()
        Crypto.ensureKeyExists(this)
        CallTracker.init(this)
        AutoDelete.syncSchedule(this)
    }

    private fun createNotificationChannels() {
        val nm = getSystemService(NotificationManager::class.java) ?: return
        val recChannel = NotificationChannel(
            CHANNEL_RECORDING,
            getString(R.string.notif_channel_recording),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            setShowBadge(false)
            setSound(null, null)
            enableVibration(false)
        }
        val alertChannel = NotificationChannel(
            CHANNEL_ALERTS,
            getString(R.string.notif_channel_alerts),
            NotificationManager.IMPORTANCE_DEFAULT
        )
        nm.createNotificationChannel(recChannel)
        nm.createNotificationChannel(alertChannel)
    }

    class Prefs(private val sp: SharedPreferences) {
        var onboardingDone: Boolean
            get() = sp.getBoolean(KEY_ONBOARDING_DONE, false)
            set(value) = sp.edit().putBoolean(KEY_ONBOARDING_DONE, value).apply()

        var encryptionEnabled: Boolean
            get() = sp.getBoolean(KEY_ENCRYPTION, true)
            set(value) = sp.edit().putBoolean(KEY_ENCRYPTION, value).apply()

        var speakerPromptEnabled: Boolean
            get() = sp.getBoolean(KEY_SPEAKER_PROMPT, true)
            set(value) = sp.edit().putBoolean(KEY_SPEAKER_PROMPT, value).apply()

        var numberInFilename: Boolean
            get() = sp.getBoolean(KEY_NUMBER_IN_FILENAME, false)
            set(value) = sp.edit().putBoolean(KEY_NUMBER_IN_FILENAME, value).apply()

        var autoDeleteDays: Int
            get() = sp.getInt(KEY_AUTO_DELETE_DAYS, 0)
            set(value) = sp.edit().putInt(KEY_AUTO_DELETE_DAYS, value).apply()

        var batteryPrompted: Boolean
            get() = sp.getBoolean(KEY_BATTERY_PROMPTED, false)
            set(value) = sp.edit().putBoolean(KEY_BATTERY_PROMPTED, value).apply()

        var uninstallWarned: Boolean
            get() = sp.getBoolean(KEY_UNINSTALL_WARNED, false)
            set(value) = sp.edit().putBoolean(KEY_UNINSTALL_WARNED, value).apply()

        companion object {
            private const val KEY_ONBOARDING_DONE = "onboarding_done"
            private const val KEY_ENCRYPTION = "encryption_enabled"
            private const val KEY_SPEAKER_PROMPT = "speaker_prompt_enabled"
            private const val KEY_NUMBER_IN_FILENAME = "number_in_filename"
            private const val KEY_AUTO_DELETE_DAYS = "auto_delete_days"
            private const val KEY_BATTERY_PROMPTED = "battery_prompted"
            private const val KEY_UNINSTALL_WARNED = "uninstall_warned"
        }
    }

    companion object {
        const val CHANNEL_RECORDING = "callrec_recording"
        const val CHANNEL_ALERTS = "callrec_alerts"

        @Volatile
        lateinit var instance: CallRecApp
            private set
    }
}
