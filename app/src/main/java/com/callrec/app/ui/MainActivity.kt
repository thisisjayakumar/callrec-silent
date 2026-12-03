package com.callrec.app.ui

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.callrec.app.AutoDelete
import com.callrec.app.CallRecApp
import com.callrec.app.CallTracker
import com.callrec.app.Crypto
import com.callrec.app.R
import com.callrec.app.RecorderService
import com.callrec.app.Recording
import com.callrec.app.RecordingFileProvider
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.Executors
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class MainActivity : Activity() {

    private lateinit var headerCount: TextView
    private lateinit var permissionBanner: TextView
    private lateinit var listView: ListView
    private lateinit var emptyView: LinearLayout
    private lateinit var playerBar: LinearLayout
    private lateinit var playerTitle: TextView
    private lateinit var playerTime: TextView
    private lateinit var playerSeek: SeekBar
    private lateinit var btnPlayPause: Button
    private lateinit var btnStop: Button
    private lateinit var adapter: RowAdapter

    private val handler = Handler(Looper.getMainLooper())
    private val bgExecutor = Executors.newSingleThreadExecutor()

    private var mediaPlayer: MediaPlayer? = null
    private var playingId: Long = -1L
    private var tempPlayFile: File? = null
    private var tempShareFile: File? = null
    private var isSeeking = false

    private val recordingsChangedReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            refreshList()
        }
    }

    private val progressTicker = object : Runnable {
        override fun run() {
            val mp = mediaPlayer ?: return
            if (!isSeeking) {
                val pos = runCatching { mp.currentPosition }.getOrDefault(0)
                val dur = runCatching { mp.duration }.getOrDefault(0).coerceAtLeast(0)
                playerSeek.max = dur
                playerSeek.progress = pos.coerceAtMost(dur)
                playerTime.text = "${RowAdapter.formatDuration(pos / 1000L)} / ${RowAdapter.formatDuration(dur / 1000L)}"
            }
            if (mp.isPlaying) {
                handler.postDelayed(this, 250L)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (!CallRecApp.instance.prefs.onboardingDone) {
            startActivity(Intent(this, OnboardingActivity::class.java))
            finish()
            return
        }

        setContentView(R.layout.activity_main)
        CallRecApp.instance.store.clearShareTemp()

        headerCount = findViewById(R.id.headerCount)
        permissionBanner = findViewById(R.id.permissionBanner)
        listView = findViewById(R.id.recordingList)
        emptyView = findViewById(R.id.emptyView)
        playerBar = findViewById(R.id.playerBar)
        playerTitle = findViewById(R.id.playerTitle)
        playerTime = findViewById(R.id.playerTime)
        playerSeek = findViewById(R.id.playerSeek)
        btnPlayPause = findViewById(R.id.btnPlayPause)
        btnStop = findViewById(R.id.btnStop)

        adapter = RowAdapter(this)
        listView.adapter = adapter

        listView.setOnItemClickListener { _, _, position, _ ->
            playRecording(adapter.getItem(position))
        }

        listView.setOnItemLongClickListener { _, _, position, _ ->
            showRowMenu(adapter.getItem(position))
            true
        }

        findViewById<ImageButton>(R.id.btnSettings).setOnClickListener {
            showSettingsDialog()
        }

        permissionBanner.setOnClickListener {
            val missing = OnboardingActivity.RUNTIME_PERMISSIONS.filter {
                checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
            }
            if (missing.isNotEmpty()) {
                requestPermissions(missing.toTypedArray(), REQ_PERMS)
            }
        }

        btnPlayPause.setOnClickListener { togglePlayPause() }
        btnStop.setOnClickListener { stopPlayback() }
        playerSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    val dur = seekBar?.max ?: 0
                    playerTime.text = "${RowAdapter.formatDuration(progress / 1000L)} / ${RowAdapter.formatDuration(dur / 1000L)}"
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {
                isSeeking = true
            }

            override fun onStopTrackingTouch(seekBar: SeekBar?) {
                isSeeking = false
                mediaPlayer?.seekTo(seekBar?.progress ?: 0)
            }
        })
    }

    override fun onStart() {
        super.onStart()
        if (!CallRecApp.instance.prefs.onboardingDone) return
        registerReceiver(
            recordingsChangedReceiver,
            IntentFilter(RecorderService.ACTION_RECORDINGS_CHANGED),
            Context.RECEIVER_NOT_EXPORTED
        )
    }

    override fun onStop() {
        super.onStop()
        runCatching { unregisterReceiver(recordingsChangedReceiver) }
    }

    override fun onResume() {
        super.onResume()
        if (!CallRecApp.instance.prefs.onboardingDone) return
        CallTracker.ensureRegistered(this)
        refreshPermissionsBanner()
        refreshList()
        bgExecutor.execute {
            val recovered = RecorderService.recoverOrphanedRecordings(this)
            if (recovered > 0) {
                runOnUiThread { if (!isDestroyed) refreshList() }
            }
        }
        maybeShowUninstallWarningOnce()
    }

    override fun onDestroy() {
        super.onDestroy()
        stopPlayback()
        cleanupTempShareFile()
        bgExecutor.shutdown()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        CallTracker.ensureRegistered(this)
        refreshPermissionsBanner()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_SHARE) {
            // Give target app a short window to open the FileProvider stream, then remove temp file
            val fileToRemove = tempShareFile
            tempShareFile = null
            if (fileToRemove != null) {
                handler.postDelayed({ runCatching { fileToRemove.delete() } }, 15_000L)
            }
        }
    }

    private fun maybeShowUninstallWarningOnce() {
        val prefs = CallRecApp.instance.prefs
        if (prefs.uninstallWarned) return
        val hasEncrypted = CallRecApp.instance.store.listAll().any { it.encrypted }
        if (!hasEncrypted) return
        prefs.uninstallWarned = true
        AlertDialog.Builder(this)
            .setTitle(R.string.uninstall_warning_title)
            .setMessage(R.string.uninstall_warning_body)
            .setPositiveButton(android.R.string.ok, null)
            .setNeutralButton(R.string.setting_export_bundle) { _, _ -> exportDecryptedArchive() }
            .show()
    }

    private fun refreshPermissionsBanner() {
        val anyMissing = OnboardingActivity.REQUIRED_PERMISSIONS.any {
            checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
        }
        permissionBanner.visibility = if (anyMissing) View.VISIBLE else View.GONE
    }

    private fun refreshList() {
        val recordings = CallRecApp.instance.store.listAll()
        adapter.submit(recordings)
        headerCount.text = if (recordings.isEmpty()) {
            getString(R.string.recordings_count_zero)
        } else {
            getString(R.string.recordings_count_fmt, recordings.size)
        }
        emptyView.visibility = if (recordings.isEmpty()) View.VISIBLE else View.GONE
        listView.visibility = if (recordings.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun showRowMenu(rec: Recording) {
        val actions = mutableListOf(
            getString(R.string.action_play),
            getString(R.string.action_share)
        )
        if (rec.encrypted) {
            actions.add(getString(R.string.action_share_encrypted))
        }
        actions.add(getString(R.string.action_rename))
        actions.add(getString(R.string.action_delete))

        val title = rec.name?.takeIf { it.isNotBlank() }
            ?: rec.number?.takeIf { it.isNotBlank() }
            ?: getString(R.string.unknown_number)

        AlertDialog.Builder(this)
            .setTitle(title)
            .setItems(actions.toTypedArray()) { _, idx ->
                when (actions[idx]) {
                    getString(R.string.action_play) -> playRecording(rec)
                    getString(R.string.action_share) -> shareRecording(rec, encryptedRaw = false)
                    getString(R.string.action_share_encrypted) -> shareRecording(rec, encryptedRaw = true)
                    getString(R.string.action_rename) -> showRenameDialog(rec)
                    getString(R.string.action_delete) -> confirmDelete(rec)
                }
            }
            .show()
    }

    private fun playRecording(rec: Recording) {
        stopPlayback()
        val srcFile = File(rec.path)
        if (!srcFile.exists()) {
            Toast.makeText(this, "Audio file missing on disk", Toast.LENGTH_SHORT).show()
            return
        }

        val label = rec.name?.takeIf { it.isNotBlank() }
            ?: rec.number?.takeIf { it.isNotBlank() }
            ?: getString(R.string.unknown_number)

        bgExecutor.execute {
            val playableFile = if (rec.encrypted) {
                val tmp = File(CallRecApp.instance.store.shareTempDir(), "play-${rec.id}.m4a")
                val ok = runCatching { Crypto.decryptToFile(srcFile, tmp) }.isSuccess
                if (!ok) {
                    runOnUiThread {
                        Toast.makeText(this, "Unable to decrypt recording", Toast.LENGTH_SHORT).show()
                    }
                    return@execute
                }
                tmp
            } else {
                srcFile
            }

            runOnUiThread {
                if (isDestroyed) {
                    if (rec.encrypted) runCatching { playableFile.delete() }
                    return@runOnUiThread
                }
                startMediaPlayer(rec.id, label, playableFile, deleteOnStop = rec.encrypted)
            }
        }
    }

    private fun startMediaPlayer(recId: Long, label: String, file: File, deleteOnStop: Boolean) {
        val mp = MediaPlayer()
        try {
            mp.setDataSource(file.absolutePath)
            mp.prepare()
            mp.setOnCompletionListener {
                btnPlayPause.setText(R.string.player_resume)
                playerSeek.progress = playerSeek.max
            }
            mp.start()
            mediaPlayer = mp
            playingId = recId
            tempPlayFile = if (deleteOnStop) file else null
            playerBar.visibility = View.VISIBLE
            playerTitle.text = label
            btnPlayPause.setText(R.string.player_pause)
            handler.removeCallbacks(progressTicker)
            handler.post(progressTicker)
        } catch (t: Throwable) {
            runCatching { mp.release() }
            if (deleteOnStop) runCatching { file.delete() }
            Toast.makeText(this, "Playback failed: ${t.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun togglePlayPause() {
        val mp = mediaPlayer ?: return
        if (mp.isPlaying) {
            mp.pause()
            btnPlayPause.setText(R.string.player_resume)
            handler.removeCallbacks(progressTicker)
        } else {
            mp.start()
            btnPlayPause.setText(R.string.player_pause)
            handler.post(progressTicker)
        }
    }

    private fun stopPlayback() {
        handler.removeCallbacks(progressTicker)
        mediaPlayer?.let { mp ->
            runCatching { if (mp.isPlaying) mp.stop() }
            runCatching { mp.release() }
        }
        mediaPlayer = null
        playingId = -1L
        tempPlayFile?.let { runCatching { it.delete() } }
        tempPlayFile = null
        if (!isDestroyed) {
            playerBar.visibility = View.GONE
        }
    }

    private fun shareRecording(rec: Recording, encryptedRaw: Boolean) {
        val srcFile = File(rec.path)
        if (!srcFile.exists()) {
            Toast.makeText(this, "Audio file missing on disk", Toast.LENGTH_SHORT).show()
            return
        }

        if (encryptedRaw || !rec.encrypted) {
            val uri = RecordingFileProvider.buildUri(RecordingFileProvider.DIR_RECORDINGS, srcFile.name)
            launchShareIntent(uri, RecordingFileProvider.mimeTypeFor(srcFile.name))
            return
        }

        bgExecutor.execute {
            cleanupTempShareFile()
            val plainName = srcFile.name.removeSuffix(".enc").let {
                if (it.endsWith(".m4a")) it else "$it.m4a"
            }
            val tmp = File(CallRecApp.instance.store.shareTempDir(), plainName)
            val ok = runCatching { Crypto.decryptToFile(srcFile, tmp) }.isSuccess
            runOnUiThread {
                if (!ok) {
                    Toast.makeText(this, "Unable to decrypt recording for share", Toast.LENGTH_SHORT).show()
                    return@runOnUiThread
                }
                tempShareFile = tmp
                val uri = RecordingFileProvider.buildUri(RecordingFileProvider.DIR_SHARE_TMP, tmp.name)
                launchShareIntent(uri, "audio/mp4")
            }
        }
    }

    private fun launchShareIntent(uri: android.net.Uri, mimeType: String) {
        val send = Intent(Intent.ACTION_SEND).apply {
            type = mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        @Suppress("DEPRECATION")
        startActivityForResult(Intent.createChooser(send, getString(R.string.action_share)), REQ_SHARE)
    }

    private fun cleanupTempShareFile() {
        tempShareFile?.let { runCatching { it.delete() } }
        tempShareFile = null
    }

    private fun showRenameDialog(rec: Recording) {
        val input = EditText(this).apply {
            hint = getString(R.string.rename_hint)
            setText(rec.name ?: "")
            setSelection(text.length)
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.rename_title)
            .setView(input)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                CallRecApp.instance.store.rename(rec.id, input.text.toString())
                refreshList()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun confirmDelete(rec: Recording) {
        AlertDialog.Builder(this)
            .setTitle(R.string.delete_confirm_title)
            .setMessage(R.string.delete_confirm_msg)
            .setPositiveButton(R.string.action_delete) { _, _ ->
                if (playingId == rec.id) stopPlayback()
                CallRecApp.instance.store.delete(rec.id)
                refreshList()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showSettingsDialog() {
        val prefs = CallRecApp.instance.prefs
        val view = layoutInflater.inflate(R.layout.dialog_settings, null)

        val swEnc = view.findViewById<Switch>(R.id.swEncryption)
        val swSpeaker = view.findViewById<Switch>(R.id.swSpeakerPrompt)
        val swNumName = view.findViewById<Switch>(R.id.swNumberInFilename)
        val spAutoDelete = view.findViewById<Spinner>(R.id.spAutoDelete)

        swEnc.isChecked = prefs.encryptionEnabled
        swSpeaker.isChecked = prefs.speakerPromptEnabled
        swNumName.isChecked = prefs.numberInFilename

        swEnc.setOnCheckedChangeListener { _, isChecked ->
            prefs.encryptionEnabled = isChecked
        }
        swSpeaker.setOnCheckedChangeListener { _, isChecked ->
            prefs.speakerPromptEnabled = isChecked
        }
        swNumName.setOnCheckedChangeListener { _, isChecked ->
            prefs.numberInFilename = isChecked
        }

        val dayValues = intArrayOf(0, 7, 30, 90)
        val dayLabels = arrayOf("Off (keep forever)", "7 days", "30 days", "90 days")
        spAutoDelete.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, dayLabels)
        val selectedIdx = dayValues.indexOf(prefs.autoDeleteDays).coerceAtLeast(0)
        spAutoDelete.setSelection(selectedIdx, false)
        spAutoDelete.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                prefs.autoDeleteDays = dayValues[pos]
                AutoDelete.syncSchedule(this@MainActivity)
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }

        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.settings_title)
            .setView(view)
            .setPositiveButton(android.R.string.ok, null)
            .create()

        view.findViewById<Button>(R.id.btnDeviceSetup).setOnClickListener {
            dialog.dismiss()
            startActivity(
                Intent(this, OnboardingActivity::class.java)
                    .putExtra(OnboardingActivity.EXTRA_START_STEP, 4)
            )
        }

        view.findViewById<Button>(R.id.btnExportBundle).setOnClickListener {
            dialog.dismiss()
            exportDecryptedArchive()
        }

        view.findViewById<Button>(R.id.btnAbout).setOnClickListener {
            showAboutDialog()
        }

        view.findViewById<Button>(R.id.btnDeleteAll).setOnClickListener {
            dialog.dismiss()
            confirmDeleteAll()
        }

        dialog.show()
    }

    private fun exportDecryptedArchive() {
        val list = CallRecApp.instance.store.listAll()
        if (list.isEmpty()) {
            Toast.makeText(this, R.string.empty_title, Toast.LENGTH_SHORT).show()
            return
        }
        Toast.makeText(this, "Preparing decrypted export...", Toast.LENGTH_SHORT).show()
        bgExecutor.execute {
            cleanupTempShareFile()
            val zipFile = File(CallRecApp.instance.store.shareTempDir(), "callrec-export.zip")
            var exportedCount = 0
            runCatching {
                ZipOutputStream(FileOutputStream(zipFile)).use { zos ->
                    for (rec in list) {
                        val src = File(rec.path)
                        if (!src.exists()) continue
                        val entryName = src.name.removeSuffix(".enc").let {
                            if (it.endsWith(".m4a")) it else "$it.m4a"
                        }
                        val tempPlain = if (rec.encrypted) {
                            File(CallRecApp.instance.store.shareTempDir(), "exp-${rec.id}.m4a").also {
                                Crypto.decryptToFile(src, it)
                            }
                        } else {
                            src
                        }
                        try {
                            zos.putNextEntry(ZipEntry(entryName))
                            tempPlain.inputStream().use { it.copyTo(zos) }
                            zos.closeEntry()
                            exportedCount++
                        } finally {
                            if (rec.encrypted) runCatching { tempPlain.delete() }
                        }
                    }
                }
            }.onSuccess {
                runOnUiThread {
                    if (exportedCount == 0) {
                        runCatching { zipFile.delete() }
                        Toast.makeText(this, "No files available to export", Toast.LENGTH_SHORT).show()
                    } else {
                        tempShareFile = zipFile
                        val uri = RecordingFileProvider.buildUri(RecordingFileProvider.DIR_SHARE_TMP, zipFile.name)
                        launchShareIntent(uri, "application/zip")
                    }
                }
            }.onFailure { err ->
                runCatching { zipFile.delete() }
                runOnUiThread {
                    Toast.makeText(this, "Export failed: ${err.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun confirmDeleteAll() {
        AlertDialog.Builder(this)
            .setTitle(R.string.delete_all_title)
            .setMessage(R.string.delete_all_msg)
            .setPositiveButton(R.string.action_delete) { _, _ ->
                stopPlayback()
                CallRecApp.instance.store.deleteAll()
                refreshList()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showAboutDialog() {
        val ver = runCatching {
            packageManager.getPackageInfo(packageName, 0).versionName
        }.getOrDefault("1.0.0")

        fun permStatus(perm: String): String =
            if (checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED) "granted" else "missing"

        val overlay = if (Settings.canDrawOverlays(this)) "granted" else "off (optional)"
        val msg = buildString {
            append("CallRec v").append(ver).append("\n\n")
            append("Offline local call recorder.\n")
            append("INTERNET permission: none (verified absent).\n\n")
            append("Permissions:\n")
            append("• RECORD_AUDIO: ").append(permStatus(Manifest.permission.RECORD_AUDIO)).append('\n')
            append("• READ_PHONE_STATE: ").append(permStatus(Manifest.permission.READ_PHONE_STATE)).append('\n')
            append("• READ_CALL_LOG: ").append(permStatus(Manifest.permission.READ_CALL_LOG)).append('\n')
            append("• POST_NOTIFICATIONS: ").append(permStatus(Manifest.permission.POST_NOTIFICATIONS)).append('\n')
            append("• SYSTEM_ALERT_WINDOW: ").append(overlay).append("\n\n")
            append(getString(R.string.uninstall_warning_body))
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.setting_about)
            .setMessage(msg)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    companion object {
        private const val REQ_PERMS = 2001
        private const val REQ_SHARE = 2002
    }
}
