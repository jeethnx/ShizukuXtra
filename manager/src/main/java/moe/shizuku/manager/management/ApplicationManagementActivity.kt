package moe.shizuku.manager.management

import android.content.Intent
import android.content.pm.PackageInfo
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.util.TypedValue
import android.view.Menu
import android.view.MenuItem
import android.widget.Toast
import androidx.activity.viewModels
import androidx.core.graphics.ColorUtils
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.RecyclerView.AdapterDataObserver
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch
import moe.shizuku.manager.app.AppBarActivity
import moe.shizuku.manager.authorization.AuthorizationManager
import moe.shizuku.manager.databinding.AppsActivityBinding
import moe.shizuku.manager.updater.AppUpdateDiffWatcher
import moe.shizuku.manager.updater.AppUpdaterActivity
import moe.shizuku.manager.utils.ShizukuStateMachine
import rikka.lifecycle.Status
import rikka.recyclerview.addEdgeSpacing
import rikka.recyclerview.fixEdgeEffect
import java.util.Objects

class ApplicationManagementActivity : AppBarActivity() {

    companion object {
        private const val MENU_CHECK_UPDATES = 9001
        private const val MENU_AUDIT_DIFFS = 9002
        private const val MENU_OPEN_UPDATER = 9003
    }

    private val viewModel: AppsViewModel by viewModels()
    private val adapter = AppsAdapter()

    private val stateListener: (ShizukuStateMachine.State) -> Unit = {
        if (ShizukuStateMachine.isDead() && !isFinishing)
            finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (!ShizukuStateMachine.isRunning()) {
            finish()
            return
        }

        val binding = AppsActivityBinding.inflate(layoutInflater, rootView, true)

        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.subtitle = "Swipe any app for more"

        viewModel.packages.observe(this) {
            when (it.status) {
                Status.SUCCESS -> {
                    adapter.updateData(it.data)
                    val pkgs = it.data?.mapNotNull { pi -> pi.packageName }.orEmpty()
                    lifecycleScope.launch {
                        AppUpdateDiffWatcher.scanAndSeedAll(applicationContext, pkgs, updateBaselinesOnChange = false)
                    }
                }
                Status.ERROR -> {
                    finish()
                    val tr = it.error
                    Toast.makeText(this, Objects.toString(tr, "unknown"), Toast.LENGTH_SHORT).show()
                    tr.printStackTrace()
                }
                Status.LOADING -> Unit
            }
        }
        viewModel.load()

        val recyclerView = binding.list
        recyclerView.adapter = adapter
        recyclerView.fixEdgeEffect()
        recyclerView.addEdgeSpacing(top = 8f, bottom = 8f, unit = TypedValue.COMPLEX_UNIT_DIP)

        attachSwipeActions(recyclerView)

        adapter.registerAdapterDataObserver(object : AdapterDataObserver() {
            override fun onItemRangeChanged(positionStart: Int, itemCount: Int, payload: Any?) {
                viewModel.load(true)
            }
        })

        ShizukuStateMachine.addListener(stateListener)
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menu.add(Menu.NONE, MENU_OPEN_UPDATER, 1, "App Updater")
        menu.add(Menu.NONE, MENU_AUDIT_DIFFS, 2, "Audit Diffs")
        menu.add(Menu.NONE, MENU_CHECK_UPDATES, 3, "Check for Updates")
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            MENU_OPEN_UPDATER -> {
                startActivity(Intent(this, AppUpdaterActivity::class.java))
                true
            }
            MENU_AUDIT_DIFFS -> {
                lifecycleScope.launch {
                    val (_, diffs) = AppUpdateDiffWatcher.scanAndSeedAll(applicationContext, updateBaselinesOnChange = false)
                    Toast.makeText(
                        this@ApplicationManagementActivity,
                        if (diffs.isEmpty()) "No diffs found"
                        else "${diffs.size} app(s) changed",
                        Toast.LENGTH_LONG
                    ).show()
                    if (diffs.isNotEmpty()) {
                        AppUpdaterActivity.openSecurityTab(this@ApplicationManagementActivity)
                    }
                }
                true
            }
            MENU_CHECK_UPDATES -> {
                supportActionBar?.subtitle = "Checking for updates"
                lifecycleScope.launch {
                    val results = moe.shizuku.manager.updater.AppUpdaterEngine.checkAllInstalledApps(
                        context = applicationContext
                    ) { done, total, _ ->
                        runOnUiThread {
                            supportActionBar?.subtitle = "Checking $done of $total"
                        }
                    }
                    supportActionBar?.subtitle = "Swipe any app for more"
                    val ready = results.count { it.hasUpdate }
                    if (ready > 0) {
                        MaterialAlertDialogBuilder(this@ApplicationManagementActivity)
                            .setTitle("$ready Update(s) Ready")
                            .setMessage(
                                results.filter { it.hasUpdate }.take(8).joinToString("\n") {
                                    "${it.appLabel}: ${it.currentVersionName} to ${it.latestVersionName}"
                                }
                            )
                            .setPositiveButton("Open App Updater") { _, _ ->
                                startActivity(Intent(this@ApplicationManagementActivity, AppUpdaterActivity::class.java))
                            }
                            .setNegativeButton("Close", null)
                            .show()
                    } else {
                        Toast.makeText(
                            this@ApplicationManagementActivity,
                            "Checked ${results.size} apps. All up to date",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    private fun attachSwipeActions(recyclerView: RecyclerView) {
        val primary = MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary, 0xFF5C6BC0.toInt())
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ColorUtils.setAlphaComponent(primary, 52)
        }
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ColorUtils.blendARGB(primary, Color.WHITE, 0.35f)
            textSize = 13f * resources.displayMetrics.scaledDensity
            isFakeBoldText = true
        }

        val callback = object : ItemTouchHelper.SimpleCallback(
            0,
            ItemTouchHelper.LEFT or ItemTouchHelper.RIGHT
        ) {
            override fun getSwipeDirs(rv: RecyclerView, vh: RecyclerView.ViewHolder): Int {
                return if (vh is AppViewHolder) super.getSwipeDirs(rv, vh) else 0
            }

            override fun onMove(rv: RecyclerView, vh: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder): Boolean = false

            override fun onChildDraw(
                c: Canvas,
                rv: RecyclerView,
                vh: RecyclerView.ViewHolder,
                dX: Float,
                dY: Float,
                actionState: Int,
                isCurrentlyActive: Boolean
            ) {
                val itemView = vh.itemView
                if (dX > 0) {
                    c.drawRect(itemView.left.toFloat(), itemView.top.toFloat(), itemView.left + dX, itemView.bottom.toFloat(), bgPaint)
                    val label = "Diff Audit"
                    val cy = (itemView.top + itemView.bottom) * 0.5f - (textPaint.descent() + textPaint.ascent()) * 0.5f
                    c.drawText(label, itemView.left + 20f * resources.displayMetrics.density, cy, textPaint)
                } else if (dX < 0) {
                    c.drawRect(itemView.right + dX, itemView.top.toFloat(), itemView.right.toFloat(), itemView.bottom.toFloat(), bgPaint)
                    val label = "More"
                    val tw = textPaint.measureText(label)
                    val cy = (itemView.top + itemView.bottom) * 0.5f - (textPaint.descent() + textPaint.ascent()) * 0.5f
                    c.drawText(label, itemView.right - tw - 20f * resources.displayMetrics.density, cy, textPaint)
                }
                super.onChildDraw(c, rv, vh, dX, dY, actionState, isCurrentlyActive)
            }

            override fun onSwiped(vh: RecyclerView.ViewHolder, direction: Int) {
                val pos = vh.bindingAdapterPosition
                if (pos == RecyclerView.NO_POSITION) return
                val pkgInfo = runCatching { adapter.getItemAt<Any>(pos) as? PackageInfo }.getOrNull()
                adapter.notifyItemChanged(pos)
                if (pkgInfo == null) return
                if (direction == ItemTouchHelper.RIGHT) {
                    AppUpdateDiffWatcher.showDiffAuditDialog(this@ApplicationManagementActivity, pkgInfo.packageName)
                } else {
                    showSwipeActionsSheet(pkgInfo)
                }
            }
        }
        ItemTouchHelper(callback).attachToRecyclerView(recyclerView)
    }

    private fun showSwipeActionsSheet(pkgInfo: PackageInfo) {
        val pkg = pkgInfo.packageName
        val ai = pkgInfo.applicationInfo
        val label = runCatching { ai?.loadLabel(packageManager)?.toString() }.getOrNull() ?: pkg
        val uid = ai?.uid ?: return
        val granted = runCatching { AuthorizationManager.granted(pkg, uid) }.getOrDefault(false)
        val actions = arrayOf(
            "Update Diff Audit",
            "Save Baseline Snapshot",
            "Check Trusted Updates",
            if (granted) "Revoke Shizuku Access" else "Grant Shizuku Access",
            "Open App Info"
        )
        MaterialAlertDialogBuilder(this)
            .setTitle(label)
            .setItems(actions) { _, which ->
                when (which) {
                    0 -> AppUpdateDiffWatcher.showDiffAuditDialog(this, pkg)
                    1 -> lifecycleScope.launch {
                        AppUpdateDiffWatcher.saveBaselineForPackage(applicationContext, pkg)
                        Toast.makeText(this@ApplicationManagementActivity, "Saved baseline for $label", Toast.LENGTH_SHORT).show()
                    }
                    2 -> AppUpdaterActivity.openForPackage(this, pkg)
                    3 -> {
                        runCatching {
                            if (granted) AuthorizationManager.revoke(pkg, uid)
                            else AuthorizationManager.grant(pkg, uid)
                            adapter.notifyDataSetChanged()
                        }.onFailure {
                            Toast.makeText(this, "Could not update Shizuku access", Toast.LENGTH_SHORT).show()
                        }
                    }
                    4 -> runCatching {
                        startActivity(
                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg"))
                        )
                    }
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    override fun onDestroy() {
        ShizukuStateMachine.removeListener(stateListener)
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        adapter.notifyDataSetChanged()
    }
}
