package com.callrec.app

import android.content.Context
import android.media.MediaRecorder
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

class AudioRecorder {

    private var recorder: MediaRecorder? = null
    private var activeFile: File? = null
    private var started = false

    @Synchronized
    fun start(context: Context, outputFile: File) {
        stopInternal(deleteIfEmpty = false)
        outputFile.parentFile?.mkdirs()

        val mr = MediaRecorder(context).apply {
            setAudioSource(MediaRecorder.AudioSource.VOICE_COMMUNICATION)
            setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            setAudioEncodingBitRate(BITRATE_BPS)
            setAudioSamplingRate(SAMPLE_RATE_HZ)
            setAudioChannels(CHANNELS)
            setOutputFile(outputFile.absolutePath)
        }
        try {
            mr.prepare()
            mr.start()
            recorder = mr
            activeFile = outputFile
            started = true
        } catch (t: Throwable) {
            runCatching { mr.reset() }
            runCatching { mr.release() }
            runCatching { if (outputFile.exists() && outputFile.length() == 0L) outputFile.delete() }
            throw t
        }
    }

    @Synchronized
    fun stop(): File? {
        return stopInternal(deleteIfEmpty = true)
    }

    private fun stopInternal(deleteIfEmpty: Boolean): File? {
        val mr = recorder
        val file = activeFile
        val wasStarted = started
        recorder = null
        activeFile = null
        started = false

        if (mr != null) {
            if (wasStarted) {
                runCatching { mr.stop() }
            }
            runCatching { mr.reset() }
            runCatching { mr.release() }
        }

        if (file == null) return null
        if (!file.exists() || file.length() <= 0L) {
            if (deleteIfEmpty) runCatching { file.delete() }
            return null
        }
        return file
    }

    companion object {
        const val BITRATE_BPS = 64_000
        const val SAMPLE_RATE_HZ = 48_000
        const val CHANNELS = 1

        fun buildFilename(
            startedAtMs: Long,
            callId: String,
            number: String?,
            includeNumber: Boolean,
            encrypted: Boolean,
            timeZone: TimeZone = TimeZone.getDefault()
        ): String {
            val fmt = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).apply {
                this.timeZone = timeZone
            }
            val ts = fmt.format(Date(startedAtMs))
            val safeId = callId.replace(Regex("[^A-Za-z0-9_-]"), "").ifEmpty { "call" }
            val safeNum = if (includeNumber && !number.isNullOrBlank()) {
                number.replace(Regex("[^0-9+]"), "").take(20)
            } else {
                ""
            }
            val numPart = if (safeNum.isNotEmpty()) "-$safeNum" else ""
            val ext = if (encrypted) ".m4a.enc" else ".m4a"
            return "$ts$numPart-$safeId$ext"
        }
    }
}
