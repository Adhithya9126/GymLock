package com.gymlock.ui.blacklist

import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.TextView
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.gymlock.R
import com.gymlock.data.api.RetrofitClient
import com.gymlock.data.models.BlacklistAppInput
import com.gymlock.data.models.SetBlacklistRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * AppBlacklistFragment — Multi-select list of all installed third-party apps.
 *
 * - Fetches installed apps via PackageManager (excludes system apps)
 * - Displays icon, name, and package name
 * - User taps to toggle selection
 * - "Save" bulk-replaces the blacklist on the backend
 */
class AppBlacklistFragment : Fragment() {

    var scheduleId: Int = -1

    private lateinit var rv: RecyclerView
    private lateinit var btnSave: Button
    private lateinit var tvLoading: TextView

    private var adapter: AppAdapter? = null
    private val selectedPackages = mutableSetOf<String>()
    private val labelByPackage = mutableMapOf<String, String>()
    var onBlacklistSaved: ((List<String>) -> Unit)? = null

    override fun onCreateView(
        inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?
    ): View? = inflater.inflate(R.layout.fragment_app_blacklist, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        rv = view.findViewById(R.id.rvApps)
        btnSave = view.findViewById(R.id.btnSaveBlacklist)
        tvLoading = view.findViewById(R.id.tvLoadingApps)

        rv.layoutManager = LinearLayoutManager(requireContext())
        loadInstalledApps()

        btnSave.setOnClickListener { saveBlacklist() }
    }

    // ── Load apps ────────────────────────────────────────────────────────────

    private fun loadInstalledApps() {
        tvLoading.visibility = View.VISIBLE
        rv.visibility = View.GONE

        lifecycleScope.launch(Dispatchers.IO) {
            val ctx = context ?: return@launch
            val pm = ctx.packageManager
            val apps = pm.getInstalledApplications(PackageManager.GET_META_DATA)
                .filter { appInfo ->
                    // Exclude system apps and our own package
                    (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) == 0 &&
                            appInfo.packageName != ctx.packageName
                }
                .map { appInfo ->
                    val label = pm.getApplicationLabel(appInfo).toString()
                    labelByPackage[appInfo.packageName] = label
                    InstalledApp(
                        packageName = appInfo.packageName,
                        label = label,
                        icon = pm.getApplicationIcon(appInfo),
                    )
                }
                .sortedBy { it.label }

            if (scheduleId >= 0) {
                try {
                    val existing = RetrofitClient.create(ctx).getBlacklist(scheduleId)
                    if (existing.isSuccessful) {
                        existing.body()?.forEach { selectedPackages.add(it.packageName) }
                    }
                } catch (_: Exception) { }
            }

            withContext(Dispatchers.Main) {
                if (!isAdded) return@withContext
                tvLoading.visibility = View.GONE
                rv.visibility = View.VISIBLE
                adapter = AppAdapter(apps, selectedPackages)
                rv.adapter = adapter
            }
        }
    }

    // ── Save blacklist ────────────────────────────────────────────────────────

    private fun saveBlacklist() {
        if (scheduleId < 0) {
            android.widget.Toast.makeText(
                requireContext(), "Create a schedule first on the Dashboard", android.widget.Toast.LENGTH_SHORT
            ).show()
            return
        }
        val api = RetrofitClient.create(requireContext())
        val appInputs = selectedPackages.map { pkg ->
            BlacklistAppInput(packageName = pkg, appLabel = labelByPackage[pkg])
        }

        lifecycleScope.launch {
            try {
                val resp = api.setBlacklist(scheduleId, SetBlacklistRequest(appInputs))
                if (resp.isSuccessful) {
                    onBlacklistSaved?.invoke(selectedPackages.toList())
                    android.widget.Toast.makeText(
                        requireContext(), "Blocked apps saved (${appInputs.size})", android.widget.Toast.LENGTH_SHORT
                    ).show()
                } else {
                    android.widget.Toast.makeText(
                        requireContext(), "Failed to save (${resp.code()})", android.widget.Toast.LENGTH_SHORT
                    ).show()
                }
            } catch (e: Exception) {
                android.widget.Toast.makeText(
                    requireContext(), "Failed to save: ${e.message}", android.widget.Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    // ── Data class & Adapter ──────────────────────────────────────────────────

    data class InstalledApp(
        val packageName: String,
        val label: String,
        val icon: Drawable,
    )

    class AppAdapter(
        private val apps: List<InstalledApp>,
        private val selected: MutableSet<String>,
    ) : RecyclerView.Adapter<AppAdapter.VH>() {

        inner class VH(view: View) : RecyclerView.ViewHolder(view) {
            val ivIcon: ImageView = view.findViewById(R.id.ivAppIcon)
            val tvLabel: TextView = view.findViewById(R.id.tvAppLabel)
            val tvPackage: TextView = view.findViewById(R.id.tvPackageName)
            val cbSelect: CheckBox = view.findViewById(R.id.cbSelectApp)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_app_blacklist, parent, false)
            return VH(v)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            val app = apps[position]
            holder.ivIcon.setImageDrawable(app.icon)
            holder.tvLabel.text = app.label
            holder.tvPackage.text = app.packageName
            holder.cbSelect.isChecked = app.packageName in selected

            holder.itemView.setOnClickListener {
                if (app.packageName in selected) {
                    selected.remove(app.packageName)
                    holder.cbSelect.isChecked = false
                } else {
                    selected.add(app.packageName)
                    holder.cbSelect.isChecked = true
                }
            }
        }

        override fun getItemCount() = apps.size
    }
}
