package com.gymlock.ui.onboarding

import android.Manifest
import android.app.AppOpsManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.gymlock.R
import com.gymlock.ui.main.MainActivity

/**
 * OnboardingActivity — Step-by-step permission acquisition flow.
 *
 * Steps (in order):
 *  1. Usage Access (PACKAGE_USAGE_STATS) → Settings redirect
 *  2. Draw Over Other Apps (SYSTEM_ALERT_WINDOW) → Settings redirect
 *  3. Battery Optimization Ignore → direct intent
 *  4. Fine + Background Location → runtime request
 *  5. Notification permission (Android 13+)
 *
 * Only advances when the current step's permission is granted.
 * Cannot skip or reorder steps.
 */
class OnboardingActivity : AppCompatActivity() {

    private var currentStep = 0

    // ── Views ─────────────────────────────────────────────────────────────────
    private lateinit var tvStepTitle: TextView
    private lateinit var tvStepDesc: TextView
    private lateinit var tvStepCount: TextView
    private lateinit var btnGrant: Button
    private lateinit var progressBar: ProgressBar
    private lateinit var ivIcon: ImageView

    // ── Runtime permission launchers ──────────────────────────────────────────
    private val locationPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        if (results[Manifest.permission.ACCESS_FINE_LOCATION] == true) {
            // Check background location separately (Android 10+)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                ContextCompat.checkSelfPermission(
                    this, Manifest.permission.ACCESS_BACKGROUND_LOCATION
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                requestBackgroundLocation()
            } else {
                advanceStep()
            }
        }
    }

    private val bgLocationPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) advanceStep()
    }

    private val notifPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ -> advanceStep() }   // optional — proceed even if denied

    // ── Step definitions ──────────────────────────────────────────────────────
    private data class OnboardingStep(
        val title: String,
        val description: String,
        val buttonText: String,
        val isGranted: () -> Boolean,
        val doGrant: () -> Unit,
    )

    private val steps by lazy {
        listOf(
            OnboardingStep(
                title = "Usage Access",
                description = "GymLock needs to detect which app is on screen so it can enforce the block. Tap below, find GymLock in the list, and toggle it on.",
                buttonText = "Open Usage Access Settings",
                isGranted = ::hasUsageAccess,
                doGrant = ::requestUsageAccess,
            ),
            OnboardingStep(
                title = "Draw Over Apps",
                description = "The lock screen needs to draw over blocked apps. Tap below, find GymLock, and enable the permission.",
                buttonText = "Open Overlay Settings",
                isGranted = { Settings.canDrawOverlays(this) },
                doGrant = {
                    startActivity(
                        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:$packageName"))
                    )
                },
            ),
            OnboardingStep(
                title = "Battery Optimization",
                description = "OEM battery managers can kill GymLock in the background. Tap below to whitelist us — this ensures the block is never silently stopped.",
                buttonText = "Whitelist from Battery Manager",
                isGranted = ::isBatteryOptimizationIgnored,
                doGrant = ::requestBatteryOptimizationIgnore,
            ),
            OnboardingStep(
                title = "Location Access",
                description = "GymLock uses GPS to verify you're physically at your gym. Background location is required so we can track you during the workout window.",
                buttonText = "Grant Location",
                isGranted = ::hasLocationPermission,
                doGrant = {
                    locationPermLauncher.launch(
                        arrayOf(
                            Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_COARSE_LOCATION,
                        )
                    )
                },
            ),
            OnboardingStep(
                title = "Notifications",
                description = "Receive penalty and lockdown alerts even when the app is closed.",
                buttonText = "Allow Notifications",
                isGranted = ::hasNotificationPermission,
                doGrant = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    } else {
                        advanceStep()
                    }
                },
            ),
        )
    }

    // ── Lifecycle ─────────────────────────────────────────────────────────────

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_onboarding)

        tvStepTitle = findViewById(R.id.tvStepTitle)
        tvStepDesc = findViewById(R.id.tvStepDesc)
        tvStepCount = findViewById(R.id.tvStepCount)
        btnGrant = findViewById(R.id.btnGrant)
        progressBar = findViewById(R.id.progressBar)
        ivIcon = findViewById(R.id.ivStepIcon)

        progressBar.max = steps.size

        // If all permissions already satisfied, go straight to MainActivity
        if (allPermissionsGranted()) {
            goToMain()
            return
        }

        showCurrentStep()
    }

    override fun onResume() {
        super.onResume()
        // Re-check after returning from Settings
        if (steps.getOrNull(currentStep)?.isGranted?.invoke() == true) {
            advanceStep()
        }
    }

    // ── Step logic ────────────────────────────────────────────────────────────

    private fun showCurrentStep() {
        val step = steps[currentStep]
        tvStepTitle.text = step.title
        tvStepDesc.text = step.description
        btnGrant.text = step.buttonText
        tvStepCount.text = "Step ${currentStep + 1} of ${steps.size}"
        progressBar.progress = currentStep

        btnGrant.setOnClickListener { step.doGrant() }
    }

    private fun advanceStep() {
        currentStep++
        if (currentStep >= steps.size || allPermissionsGranted()) {
            goToMain()
        } else {
            showCurrentStep()
        }
    }

    private fun allPermissionsGranted() = steps.all { it.isGranted() }

    private fun goToMain() {
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }

    // ── Permission checks ─────────────────────────────────────────────────────

    private fun hasUsageAccess(): Boolean {
        val appOps = getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            appOps.unsafeCheckOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), packageName
            )
        } else {
            @Suppress("DEPRECATION")
            appOps.checkOpNoThrow(
                AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), packageName
            )
        }
        return mode == AppOpsManager.MODE_ALLOWED
    }

    private fun requestUsageAccess() {
        startActivity(Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
    }

    private fun isBatteryOptimizationIgnored(): Boolean {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        return pm.isIgnoringBatteryOptimizations(packageName)
    }

    private fun requestBatteryOptimizationIgnore() {
        val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = Uri.parse("package:$packageName")
        }
        startActivity(intent)
    }

    private fun hasLocationPermission(): Boolean {
        val fine = ContextCompat.checkSelfPermission(
            this, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED

        val background = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContextCompat.checkSelfPermission(
                this, Manifest.permission.ACCESS_BACKGROUND_LOCATION
            ) == PackageManager.PERMISSION_GRANTED
        } else true

        return fine && background
    }

    private fun requestBackgroundLocation() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            bgLocationPermLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        }
    }

    private fun hasNotificationPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                this, Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else true
    }
}
