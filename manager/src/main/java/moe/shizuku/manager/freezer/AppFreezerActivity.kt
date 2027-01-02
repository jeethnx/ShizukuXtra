package moe.shizuku.manager.freezer

import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import kotlinx.coroutines.launch
import moe.shizuku.manager.R
import moe.shizuku.manager.app.AppBarActivity
import moe.shizuku.manager.utils.ShizukuShell

class AppFreezerActivity : AppBarActivity() {

    private lateinit var summaryText: TextView
    private lateinit var progress: LinearProgressIndicator
    private lateinit var recycler: RecyclerView
    private lateinit var searchInput: EditText
    private lateinit var filterGroup: ChipGroup

    private var allItems: List<FreezerAppItem> = emptyList()
    private var visibleItems: List<FreezerAppItem> = emptyList()
    private var searchQuery: String = ""
    private var filterMode: Int = 0 // 0=all, 1=frozen, 2=running
    private var showSystemApps: Boolean = false

    private val adapter = FreezerAdapter()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!ShizukuShell.isAvailable()) {
            Toast.makeText(this, R.string.tool_requires_shizuku, Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        setContentView(R.layout.app_freezer_activity)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.title = getString(R.string.home_freezer_title)
        supportActionBar?.subtitle = "Zero-battery suspend and deep freeze"

        summaryText = findViewById(R.id.freezer_summary)
        progress = findViewById(R.id.freezer_progress)
        recycler = findViewById(R.id.freezer_list)
        searchInput = findViewById(R.id.freezer_search)
        filterGroup = findViewById(R.id.freezer_filter_group)

        recycler.layoutManager = LinearLayoutManager(this)
        recycler.adapter = adapter

        findViewById<MaterialButton>(R.id.btn_freezer_hibernate_all).setOnClickListener {
            lifecycleScope.launch {
                progress.visibility = View.VISIBLE
                val msg = AppFreezerManager.hibernateManagedApps(applicationContext)
                Toast.makeText(this@AppFreezerActivity, msg, Toast.LENGTH_LONG).show()
                reloadApps()
            }
        }

        findViewById<MaterialButton>(R.id.btn_freezer_presets).setOnClickListener {
            showFreezerPresetsDialog()
        }

        findViewById<MaterialButton>(R.id.btn_freezer_unfreeze_all).setOnClickListener {
            lifecycleScope.launch {
                progress.visibility = View.VISIBLE
                val msg = AppFreezerManager.unfreezeAllManaged()
                Toast.makeText(this@AppFreezerActivity, msg, Toast.LENGTH_LONG).show()
                reloadApps()
            }
        }

        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                searchQuery = s?.toString()?.trim()?.lowercase().orEmpty()
                applyFilter()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        filterGroup.setOnCheckedStateChangeListener { _, checkedIds ->
            filterMode = when (checkedIds.firstOrNull()) {
                R.id.chip_freezer_frozen -> 1
                R.id.chip_freezer_running -> 2
                else -> 0
            }
            applyFilter()
        }

        reloadApps()
    }

    private fun reloadApps() {
        lifecycleScope.launch {
            progress.visibility = View.VISIBLE
            allItems = AppFreezerManager.loadApps(applicationContext, includeSystem = showSystemApps)
            val frozenCount = allItems.count { it.isFrozen }
            val runningCount = allItems.count { it.isRunning }
            val managedCount = AppFreezerManager.getManagedFreezeList().size
            summaryText.text = "$frozenCount frozen · $runningCount running · $managedCount in auto-hibernate list"
            applyFilter()
            progress.visibility = View.GONE
        }
    }

    private fun showFreezerPresetsDialog() {
        val presets = AppFreezerManager.FREEZER_PRESETS
        val labels = presets.map { "${it.title}\n${it.subtitle}" }.toTypedArray()
        MaterialAlertDialogBuilder(this)
            .setTitle("Freezer Presets")
            .setItems(labels) { _, which ->
                val chosen = presets[which]
                progress.visibility = View.VISIBLE
                lifecycleScope.launch {
                    val msg = AppFreezerManager.applyPreset(applicationContext, chosen.id)
                    Toast.makeText(this@AppFreezerActivity, msg, Toast.LENGTH_LONG).show()
                    reloadApps()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun applyFilter() {
        visibleItems = allItems.filter { item ->
            val matchesTab = when (filterMode) {
                1 -> item.isFrozen || item.isInAutoList
                2 -> item.isRunning
                else -> true
            }
            val matchesQuery = searchQuery.isEmpty() ||
                item.label.lowercase().contains(searchQuery) ||
                item.packageName.lowercase().contains(searchQuery)
            matchesTab && matchesQuery
        }
        adapter.notifyDataSetChanged()
    }

    private fun showAppActions(item: FreezerAppItem) {
        val actions = if (item.isHidden) {
            arrayOf(
                "Unhide App (Restore to Launcher)",
                "Force-Stop and Restrict Standby"
            )
        } else if (item.isFrozen) {
            arrayOf(
                "Unfreeze / Resume App",
                "Hide App (Remove from Launcher completely)",
                "Force-Stop and Restrict Standby"
            )
        } else {
            arrayOf(
                "Soft Freeze (Suspend — keeps icon, 0% background)",
                "Deep Freeze (Disable — kills receivers)",
                "Hide App (Remove from Launcher completely)",
                "Force-Stop and Restrict Standby Only"
            )
        }

        MaterialAlertDialogBuilder(this)
            .setTitle(item.label)
            .setItems(actions) { _, which ->
                lifecycleScope.launch {
                    progress.visibility = View.VISIBLE
                    val res = if (item.isHidden) {
                        when (which) {
                            0 -> AppFreezerManager.hidePackage(item.packageName, hide = false)
                            else -> AppFreezerManager.forceStopAndTrim(item.packageName)
                        }
                    } else if (item.isFrozen) {
                        when (which) {
                            0 -> AppFreezerManager.deepFreezePackage(item.packageName, freeze = false)
                            1 -> AppFreezerManager.hidePackage(item.packageName, hide = true)
                            else -> AppFreezerManager.forceStopAndTrim(item.packageName)
                        }
                    } else {
                        when (which) {
                            0 -> AppFreezerManager.suspendPackage(item.packageName, suspend = true)
                            1 -> AppFreezerManager.deepFreezePackage(item.packageName, freeze = true)
                            2 -> AppFreezerManager.hidePackage(item.packageName, hide = true)
                            else -> AppFreezerManager.forceStopAndTrim(item.packageName)
                        }
                    }
                    Toast.makeText(
                        this@AppFreezerActivity,
                        if (res.isSuccess) "Updated ${item.label}" else res.combined.ifBlank { "Operation failed" },
                        Toast.LENGTH_SHORT
                    ).show()
                    reloadApps()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun resolveAttrColor(attr: Int): Int {
        val tv = TypedValue()
        return if (theme.resolveAttribute(attr, tv, true)) {
            if (tv.resourceId != 0) ContextCompat.getColor(this, tv.resourceId) else tv.data
        } else 0xFFCAC4D0.toInt()
    }

    private inner class FreezerAdapter : RecyclerView.Adapter<FreezerAdapter.VH>() {
        inner class VH(view: View) : RecyclerView.ViewHolder(view) {
            val title: TextView = view.findViewById(R.id.health_item_title)
            val badge: TextView = view.findViewById(R.id.health_item_badge)
            val detail: TextView = view.findViewById(R.id.health_item_detail)
            val btn: MaterialButton = view.findViewById(R.id.health_item_fix_btn)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_health_module, parent, false)
            return VH(v)
        }

        override fun getItemCount(): Int = visibleItems.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = visibleItems[position]
            holder.title.text = item.label
            holder.detail.text = item.packageName

            val primaryColor = resolveAttrColor(android.R.attr.colorPrimary)
            val secondaryColor = resolveAttrColor(android.R.attr.textColorSecondary)
            when {
                item.isHidden -> {
                    holder.badge.text = "HIDDEN"
                    holder.badge.setTextColor(primaryColor)
                }
                item.isDisabled -> {
                    holder.badge.text = "DEEP FROZEN"
                    holder.badge.setTextColor(primaryColor)
                }
                item.isSuspended -> {
                    holder.badge.text = "SUSPENDED"
                    holder.badge.setTextColor(primaryColor)
                }
                item.isRunning -> {
                    holder.badge.text = "RUNNING"
                    holder.badge.setTextColor(moe.shizuku.manager.utils.ThemeColors.warning(this@AppFreezerActivity))
                }
                else -> {
                    holder.badge.text = "IDLE"
                    holder.badge.setTextColor(secondaryColor)
                }
            }

            holder.btn.visibility = View.VISIBLE
            holder.btn.text = when {
                item.isHidden -> "Unhide"
                item.isFrozen -> "Unfreeze"
                else -> "Freeze"
            }
            holder.btn.setOnClickListener {
                lifecycleScope.launch {
                    progress.visibility = View.VISIBLE
                    if (item.isHidden) {
                        AppFreezerManager.hidePackage(item.packageName, hide = false)
                    } else if (item.isFrozen) {
                        AppFreezerManager.deepFreezePackage(item.packageName, freeze = false)
                    } else {
                        AppFreezerManager.suspendPackage(item.packageName, suspend = true)
                    }
                    reloadApps()
                }
            }
            holder.itemView.setOnClickListener { showAppActions(item) }
        }
    }

    override fun onCreateOptionsMenu(menu: android.view.Menu): Boolean {
        menu.add(0, 1, 0, if (showSystemApps) "Hide System Apps" else "Show System Apps")
        menu.add(0, 2, 1, "Export Frozen List")
        menu.add(0, 3, 2, "Refresh")
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            android.R.id.home -> { finish(); true }
            1 -> {
                showSystemApps = !showSystemApps
                invalidateOptionsMenu()
                reloadApps()
                true
            }
            2 -> {
                val managed = AppFreezerManager.getManagedFreezeList().sorted()
                val frozen = allItems.filter { it.isFrozen }.map { "${it.label} (${it.packageName})" }
                val report = buildString {
                    appendLine("=== App Freezer Snapshot ===")
                    appendLine("Currently Frozen (${frozen.size}):")
                    frozen.forEach { appendLine("• $it") }
                    appendLine()
                    appendLine("Auto-Hibernate Managed List (${managed.size}):")
                    managed.forEach { appendLine("• $it") }
                }.trimEnd()
                val cm = getSystemService(CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                cm?.setPrimaryClip(android.content.ClipData.newPlainText("App Freezer Report", report))
                Toast.makeText(this, "Copied freezer report to clipboard", Toast.LENGTH_SHORT).show()
                true
            }
            3 -> { reloadApps(); true }
            else -> super.onOptionsItemSelected(item)
        }
    }
}
