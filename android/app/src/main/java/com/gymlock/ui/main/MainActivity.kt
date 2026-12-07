package com.gymlock.ui.main

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.gymlock.R
import com.gymlock.ui.blacklist.AppBlacklistFragment
import com.gymlock.ui.map.GymSetupMapFragment

/**
 * MainActivity — Primary navigation host for GymLock.
 *
 * Hosts three tabs:
 *  - Dashboard (account, streak/wallet, schedule creation, lockdown control)
 *  - Gym Map (interactive 100m geofence pin placement)
 *  - Blacklist (select apps blocked during lockdown)
 */
class MainActivity : AppCompatActivity() {

    private lateinit var bottomNav: BottomNavigationView

    var activeScheduleId: Int = -1
    var selectedGymLat: Double? = null
    var selectedGymLng: Double? = null
    var activeBlockedPackages: List<String> = emptyList()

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
}
