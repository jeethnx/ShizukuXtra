package moe.shizuku.manager.apk

import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.progressindicator.LinearProgressIndicator
import kotlinx.coroutines.launch
import moe.shizuku.manager.R
import moe.shizuku.manager.app.AppBarActivity
import moe.shizuku.manager.utils.ShizukuShell
import java.util.Locale

class ApkToolkitActivity : AppBarActivity() {

    private lateinit var progress: LinearProgressIndicator
    private lateinit var recycler: RecyclerView
    private lateinit var searchInput: EditText

    private var allItems: List<InstalledApkItem> = emptyList()
    private var visibleItems: List<InstalledApkItem> = emptyList()
    private var query: String = ""
    private var pendingAllowDowngrade = false
    private var includeSystemApps = false

    private val adapter = ApkAdapter()

    private val pickApkLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            progress.visibility = View.VISIBLE
            Toast.makeText(this@ApkToolkitActivity, "Installing APK silently via Shizuku…", Toast.LENGTH_SHORT).show()
            val msg = ApkToolkitManager.silentInstallApk(applicationContext, uri, allowDowngrade = pendingAllowDowngrade)
            progress.visibility = View.GONE
            Toast.makeText(this@ApkToolkitActivity, msg, Toast.LENGTH_LONG).show()
            reloadApps()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!ShizukuShell.isAvailable()) {
            Toast.makeText(this, R.string.tool_requires_shizuku, Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        setContentView(R.layout.apk_toolkit_activity)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.title = getString(R.string.home_apk_toolkit_title)
        supportActionBar?.subtitle = "Zero-prompt pm install & APK backup"

        progress = findViewById(R.id.apk_progress)
        recycler = findViewById(R.id.apk_list)
        searchInput = findViewById(R.id.apk_search)

        recycler.layoutManager = LinearLayoutManager(this)
        recycler.adapter = adapter

        findViewById<MaterialButton>(R.id.btn_apk_silent_install).setOnClickListener {
            pendingAllowDowngrade = false
            pickApkLauncher.launch(arrayOf("application/vnd.android.package-archive", "*/*"))
        }

        findViewById<MaterialButton>(R.id.btn_apk_downgrade_install).setOnClickListener {
            pendingAllowDowngrade = true
            pickApkLauncher.launch(arrayOf("application/vnd.android.package-archive", "*/*"))
        }

        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                query = s?.toString()?.trim()?.lowercase().orEmpty()
                filter()
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        reloadApps()
    }

    private fun reloadApps() {
        lifecycleScope.launch {
            progress.visibility = View.VISIBLE
            allItems = ApkToolkitManager.loadInstalledApps(applicationContext, includeSystem = includeSystemApps)
            filter()
            progress.visibility = View.GONE
        }
    }

    private fun filter() {
        visibleItems = if (query.isEmpty()) allItems else {
            allItems.filter { it.label.lowercase().contains(query) || it.packageName.lowercase().contains(query) }
        }
        adapter.notifyDataSetChanged()
    }

    private inner class ApkAdapter : RecyclerView.Adapter<ApkAdapter.VH>() {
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
            val mb = item.sizeBytes / (1024.0 * 1024.0)
            holder.title.text = item.label
            holder.detail.text = "${item.packageName} · v${item.versionName}"
            holder.badge.text = String.format(Locale.US, "%.1f MB%s", mb, if (item.isSplit) " (Split)" else "")
            holder.btn.visibility = View.VISIBLE
            holder.btn.text = "Extract"
            holder.btn.setOnClickListener {
                lifecycleScope.launch {
                    progress.visibility = View.VISIBLE
                    val msg = ApkToolkitManager.extractApk(applicationContext, item)
                    progress.visibility = View.GONE
                    Toast.makeText(this@ApkToolkitActivity, msg, Toast.LENGTH_LONG).show()
                }
            }
            holder.itemView.setOnClickListener {
                val info = "${item.label}\n${item.packageName}\nVersion: ${item.versionName}\nSize: ${String.format(Locale.US, "%.2f MB", mb)}\nSplit APK: ${if (item.isSplit) "Yes" else "No"}\nPath: ${item.apkPath}"
                com.google.android.material.dialog.MaterialAlertDialogBuilder(this@ApkToolkitActivity)
                    .setTitle(item.label)
                    .setMessage(info)
                    .setPositiveButton("Extract APK") { _, _ -> holder.btn.performClick() }
                    .setNeutralButton("Copy Info") { _, _ ->
                        val cm = getSystemService(CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                        cm?.setPrimaryClip(android.content.ClipData.newPlainText(item.label, info))
                        Toast.makeText(this@ApkToolkitActivity, "Copied APK details", Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
        }
    }

    override fun onCreateOptionsMenu(menu: android.view.Menu): Boolean {
        menu.add(0, 1, 0, if (includeSystemApps) "Hide System APKs" else "Show System APKs")
        menu.add(0, 2, 1, "Refresh")
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            android.R.id.home -> { finish(); true }
            1 -> {
                includeSystemApps = !includeSystemApps
                invalidateOptionsMenu()
                reloadApps()
                true
            }
            2 -> { reloadApps(); true }
            else -> super.onOptionsItemSelected(item)
        }
    }
}
