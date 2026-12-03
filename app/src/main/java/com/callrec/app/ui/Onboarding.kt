package com.callrec.app.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.TextView
import com.callrec.app.CallRecApp
import com.callrec.app.R

class OnboardingActivity : Activity() {

    private var step = 1

    private lateinit var tvStep: TextView
    private lateinit var tvTitle: TextView
    private lateinit var tvBody: TextView
    private lateinit var tvStatus: TextView
    private lateinit var btnAction1: Button
    private lateinit var btnAction2: Button
    private lateinit var btnBack: Button
    private lateinit var btnNext: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        step = intent.getIntExtra(EXTRA_START_STEP, 1).coerceIn(1, 4)
        setContentView(R.layout.activity_onboarding)

        tvStep = findViewById(R.id.onboardStep)
        tvTitle = findViewById(R.id.onboardTitle)
        tvBody = findViewById(R.id.onboardBody)
        tvStatus = findViewById(R.id.onboardStatus)
        btnAction1 = findViewById(R.id.btnOnboardAction1)
        btnAction2 = findViewById(R.id.btnOnboardAction2)
        btnBack = findViewById(R.id.btnOnboardBack)
        btnNext = findViewById(R.id.btnOnboardNext)

        btnBack.setOnClickListener {
            if (step > 1) {
                step--
                render()
            }
        }

        btnNext.setOnClickListener {
            if (step < 4) {
                step++
                render()
            } else {
                CallRecApp.instance.prefs.onboardingDone = true
                startActivity(Intent(this, MainActivity::class.java))
                finish()
            }
        }

        render()
    }

    override fun onResume() {
        super.onResume()
        render()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        render()
    }

    private fun render() {
        tvStep.text = getString(R.string.onboard_step_fmt, step)
        btnBack.visibility = if (step == 1) View.INVISIBLE else View.VISIBLE
        btnNext.text = getString(if (step == 4) R.string.onboard_finish else R.string.onboard_next)

        when (step) {
            1 -> {
                tvTitle.setText(R.string.onboard_1_title)
                tvBody.setText(R.string.onboard_1_body)
                btnAction1.visibility = View.GONE
                btnAction2.visibility = View.GONE
                tvStatus.visibility = View.GONE
            }
            2 -> {
                tvTitle.setText(R.string.onboard_2_title)
                tvBody.setText(R.string.onboard_2_body)
                btnAction1.visibility = View.GONE
                btnAction2.visibility = View.GONE
                tvStatus.visibility = View.GONE
            }
            3 -> {
                tvTitle.setText(R.string.onboard_3_title)
                tvBody.setText(R.string.onboard_3_body)
                btnAction1.visibility = View.VISIBLE
                btnAction1.setText(R.string.onboard_3_grant)
                btnAction1.setOnClickListener { requestRuntimePermissions() }

                btnAction2.visibility = View.VISIBLE
                btnAction2.setText(R.string.onboard_3_overlay)
                btnAction2.setOnClickListener { openOverlaySettings() }

                tvStatus.visibility = View.VISIBLE
                tvStatus.text = buildPermissionSummary()
            }
            4 -> {
                tvTitle.setText(R.string.onboard_4_title)
                tvBody.setText(R.string.onboard_4_body)
                btnAction1.visibility = View.VISIBLE
                btnAction1.setText(R.string.onboard_4_battery)
                btnAction1.setOnClickListener { openBatteryOptimizationSettings() }

                btnAction2.visibility = View.VISIBLE
                btnAction2.setText(R.string.onboard_4_appinfo)
                btnAction2.setOnClickListener { openAppInfo() }

                val pm = getSystemService(PowerManager::class.java)
                val ignoring = pm?.isIgnoringBatteryOptimizations(packageName) == true
                tvStatus.visibility = View.VISIBLE
                tvStatus.text = if (ignoring) {
                    "Battery optimization: Exempted"
                } else {
                    "Battery optimization: Not yet exempted"
                }
            }
        }
    }

    private fun requestRuntimePermissions() {
        val missing = RUNTIME_PERMISSIONS.filter {
            checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            requestPermissions(missing.toTypedArray(), REQ_PERMISSIONS)
        }
    }

    private fun openOverlaySettings() {
        val intent = Intent(
            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
            Uri.parse("package:$packageName")
        )
        runCatching { startActivity(intent) }
    }

    private fun openBatteryOptimizationSettings() {
        val intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        runCatching { startActivity(intent) }.onFailure { openAppInfo() }
    }

    private fun openAppInfo() {
        val intent = Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:$packageName")
        )
        runCatching { startActivity(intent) }
    }

    private fun buildPermissionSummary(): String {
        fun mark(perm: String): String =
            if (checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED) "OK" else "Missing"
        val overlay = if (Settings.canDrawOverlays(this)) "OK" else "Optional (off)"
        return buildString {
            append("Microphone: ").append(mark(Manifest.permission.RECORD_AUDIO)).append('\n')
            append("Phone state: ").append(mark(Manifest.permission.READ_PHONE_STATE)).append('\n')
            append("Call log: ").append(mark(Manifest.permission.READ_CALL_LOG)).append('\n')
            append("Notifications: ").append(mark(Manifest.permission.POST_NOTIFICATIONS)).append('\n')
            append("Speaker overlay: ").append(overlay)
        }
    }

    companion object {
        const val EXTRA_START_STEP = "start_step"
        private const val REQ_PERMISSIONS = 1001

        val RUNTIME_PERMISSIONS = arrayOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.READ_CALL_LOG,
            Manifest.permission.POST_NOTIFICATIONS
        )

        val REQUIRED_PERMISSIONS = arrayOf(
            Manifest.permission.RECORD_AUDIO,
            Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.POST_NOTIFICATIONS
        )
    }
}
