package com.gymlock.ui.main

import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.gymlock.R
import com.gymlock.data.api.RetrofitClient
import com.gymlock.data.models.VerifyPaymentRequest
import com.gymlock.ui.blacklist.AppBlacklistFragment
import com.gymlock.ui.map.GymSetupMapFragment
import com.razorpay.PaymentData
import com.razorpay.PaymentResultWithDataListener
import kotlinx.coroutines.launch

/**
 * MainActivity — Primary navigation host for GymLock.
 *
 * Hosts three tabs:
 *  - Dashboard (account, streak/wallet, schedule creation, lockdown control)
 *  - Gym Map (interactive 100m geofence pin placement)
 *  - Blacklist (select apps blocked during lockdown)
 */
class MainActivity : AppCompatActivity(), PaymentResultWithDataListener {

    private lateinit var bottomNav: BottomNavigationView

    var activeScheduleId: Int = -1
    var selectedGymLat: Double? = null
    var selectedGymLng: Double? = null
    var activeBlockedPackages: List<String> = emptyList()
    var pendingTopUpAmountInr: Double = 0.0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        bottomNav = findViewById(R.id.bottomNav)
        bottomNav.setOnItemSelectedListener { item ->
            when (item.itemId) {
                R.id.nav_dashboard -> {
                    showFragment(DashboardFragment())
                    true
                }
                R.id.nav_map -> {
                    val frag = GymSetupMapFragment().apply {
                        onGymConfirmed = { lat, lng ->
                            selectedGymLat = lat
                            selectedGymLng = lng
                            bottomNav.selectedItemId = R.id.nav_dashboard
                        }
                    }
                    showFragment(frag)
                    true
                }
                R.id.nav_blacklist -> {
                    val frag = AppBlacklistFragment().apply {
                        scheduleId = activeScheduleId
                        onBlacklistSaved = { pkgs ->
                            activeBlockedPackages = pkgs
                        }
                    }
                    showFragment(frag)
                    true
                }
                else -> false
            }
        }

        if (savedInstanceState == null) {
            showFragment(DashboardFragment())
        }
    }

    fun navigateToMap() {
        bottomNav.selectedItemId = R.id.nav_map
    }

    private fun showFragment(fragment: Fragment) {
        supportFragmentManager.beginTransaction()
            .replace(R.id.mainFragmentContainer, fragment)
            .commit()
    }

    override fun onPaymentSuccess(razorpayPaymentId: String?, paymentData: PaymentData?) {
        val orderId = paymentData?.orderId
        val paymentId = paymentData?.paymentId ?: razorpayPaymentId
        val signature = paymentData?.signature
        if (orderId.isNullOrBlank() || paymentId.isNullOrBlank() || signature.isNullOrBlank()) {
            Toast.makeText(this, "Incomplete Razorpay payment response", Toast.LENGTH_SHORT).show()
            return
        }

        lifecycleScope.launch {
            try {
                val resp = RetrofitClient.create(this@MainActivity).verifyPayment(
                    VerifyPaymentRequest(
                        razorpayOrderId = orderId,
                        razorpayPaymentId = paymentId,
                        razorpaySignature = signature,
                        amountInr = pendingTopUpAmountInr,
                    )
                )
                if (resp.isSuccessful) {
                    Toast.makeText(this@MainActivity, "Wallet credited!", Toast.LENGTH_SHORT).show()
                    val current = supportFragmentManager.findFragmentById(R.id.mainFragmentContainer)
                    if (current is DashboardFragment) {
                        current.reloadDashboard()
                    }
                } else {
                    Toast.makeText(
                        this@MainActivity,
                        "Payment verification failed (${resp.code()})",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            } catch (e: Exception) {
                Toast.makeText(this@MainActivity, "Error: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onPaymentError(code: Int, response: String?, paymentData: PaymentData?) {
        Toast.makeText(this, "Payment canceled or failed ($code)", Toast.LENGTH_SHORT).show()
    }
}
