package com.gymlock.ui.map

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.google.android.gms.maps.CameraUpdateFactory
import com.google.android.gms.maps.GoogleMap
import com.google.android.gms.maps.OnMapReadyCallback
import com.google.android.gms.maps.SupportMapFragment
import com.google.android.gms.maps.model.BitmapDescriptorFactory
import com.google.android.gms.maps.model.Circle
import com.google.android.gms.maps.model.CircleOptions
import com.google.android.gms.maps.model.LatLng
import com.google.android.gms.maps.model.MapStyleOptions
import com.google.android.gms.maps.model.Marker
import com.google.android.gms.maps.model.MarkerOptions
import com.gymlock.R

/**
 * GymSetupMapFragment — Interactive map to set the gym location.
 *
 * - Dark-themed Google Maps
 * - Long-press anywhere to drop a pin (replaces any previous pin)
 * - Renders a glowing 100m geofence circle in cyan
 * - "Confirm" button saves the selected [LatLng] via the callback
 */
class GymSetupMapFragment : Fragment(), OnMapReadyCallback {

    private var googleMap: GoogleMap? = null
    private var gymMarker: Marker? = null
    private var geofenceCircle: Circle? = null

    /** Callback to parent (ScheduleFragment / ViewModel) with the confirmed coordinates */
    var onGymConfirmed: ((lat: Double, lng: Double) -> Unit)? = null

    private var selectedLat: Double? = null
    private var selectedLng: Double? = null

    // Default center: India
    private val defaultCenter = LatLng(20.5937, 78.9629)

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View? = inflater.inflate(R.layout.fragment_gym_setup_map, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val mapFragment = childFragmentManager
            .findFragmentById(R.id.gymMapFragment) as? SupportMapFragment
        mapFragment?.getMapAsync(this)

        view.findViewById<Button>(R.id.btnConfirmGym).setOnClickListener {
            val lat = selectedLat
            val lng = selectedLng
            if (lat != null && lng != null) {
                onGymConfirmed?.invoke(lat, lng)
            } else {
                Toast.makeText(
                    requireContext(),
                    "Long-press on the map to select your gym location",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    override fun onMapReady(map: GoogleMap) {
        googleMap = map

        // Dark map style
        try {
            map.setMapStyle(
                MapStyleOptions.loadRawResourceStyle(requireContext(), R.raw.map_style_dark)
            )
        } catch (e: Exception) { /* use default */ }

        map.uiSettings.apply {
            isZoomControlsEnabled = true
            isMyLocationButtonEnabled = false
        }

        map.moveCamera(CameraUpdateFactory.newLatLngZoom(defaultCenter, 5f))

        // Long-press to set gym location
        map.setOnMapLongClickListener { latLng ->
            placeGymPin(latLng)
        }
    }

    private fun placeGymPin(latLng: LatLng) {
        selectedLat = latLng.latitude
        selectedLng = latLng.longitude

        // Clear previous pin + circle
        gymMarker?.remove()
        geofenceCircle?.remove()

        // Drop pin
        gymMarker = googleMap?.addMarker(
            MarkerOptions()
                .position(latLng)
                .title("Gym")
                .icon(BitmapDescriptorFactory.defaultMarker(BitmapDescriptorFactory.HUE_CYAN))
        )

        // Draw glowing 100m geofence circle
        geofenceCircle = googleMap?.addCircle(
            CircleOptions()
                .center(latLng)
                .radius(100.0)            // 100 metres
                .strokeColor(0xFF00E5FF.toInt())   // cyan stroke
                .strokeWidth(4f)
                .fillColor(0x2200E5FF.toInt())      // translucent cyan fill
        )

        // Zoom in to gym
        googleMap?.animateCamera(
            CameraUpdateFactory.newLatLngZoom(latLng, 17f)
        )
    }
}
