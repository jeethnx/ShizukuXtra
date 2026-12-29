package moe.shizuku.manager.apk

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.widget.NestedScrollView
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.progressindicator.LinearProgressIndicator
import kotlinx.coroutines.launch
import moe.shizuku.manager.R
import moe.shizuku.manager.ShizukuSettings
import moe.shizuku.manager.app.AppBarActivity
import moe.shizuku.manager.app.AppFontHelper
import moe.shizuku.manager.utils.ShizukuShell
import java.io.File

/**
 * Built-in Shizuku Package Installer Activity & Android system installer handler.
 * - Supports single `.apk` and split bundles (`.apks`, `.xapk`, `.apkm`)
 * - Streams directly over Shizuku Binder stdin (zero private-cache permission errors)
 * - Allows toggling replace, auto-grant permissions, downgrade, test-only, and SDK-bypass flags
 * - Also offers one-tap installation of the native standalone installer plugin
 */
class ShizukuInstallerActivity : AppBarActivity() {

    private var stagedFile: File? = null
    private var previewInfo: ShizukuPackageInstaller.ApkPreviewInfo? = null

    private lateinit var progressBar: LinearProgressIndicator
    private lateinit var statusTv: TextView
    private lateinit var pkgCard: MaterialCardView
    private lateinit var pkgTitleTv: TextView
    private lateinit var pkgMetaTv: TextView
    private lateinit var pkgPermsTv: TextView
    private lateinit var btnInstall: MaterialButton
    private lateinit var btnSystemFallback: MaterialButton
    private lateinit var btnPluginInstall: MaterialButton
    private lateinit var pluginStatusTv: TextView

    private var optReplace = true
    private var optAutoGrant = ShizukuSettings.getApkInstallAutoGrant()
    private var optDowngrade = false
    private var optTestOnly = true
    private var optBypassSdk = true

    private val pickPackageLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) loadIncomingUri(uri)
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (moe.shizuku.manager.app.AppExperienceController.isEffectiveStandardMode()) {
            finish()
            return
        }
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.title = "Shizuku Installer"
        supportActionBar?.subtitle = "Direct Binder APK & split installer"

        val primary = MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary, 0xFF6B7AE8.toInt())
        val surfaceLow = MaterialColors.getColor(this, com.google.android.material.R.attr.colorSurfaceContainer, 0xFF1A1D26.toInt())
        val onSurface = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurface, Color.WHITE)
        val onSurfaceVar = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant, 0xFFA5ABB8.toInt())

        val scroll = NestedScrollView(this).apply {
            isFillViewport = true
            setPadding(dp(16), dp(12), dp(16), dp(36))
            clipToPadding = false
        }
        val stack = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }

        // 1. Header / Pick APK Card
        val heroCard = makeCard(surfaceLow)
        val heroCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        val heroRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        heroRow.addView(ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(44), dp(44)).apply { marginEnd = dp(12) }
            setImageResource(R.drawable.ic_plugin_shizuku_installer)
            scaleType = ImageView.ScaleType.FIT_CENTER
        })
        val heroTitles = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        heroTitles.addView(TextView(this).apply {
            text = "Shizuku Package Installer"
            textSize = 16.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(onSurface)
        })
        statusTv = TextView(this).apply {
            text = if (ShizukuShell.isAvailable()) {
                "Shizuku engine ready · Supports .apk, .apks, .xapk, .apkm"
            } else {
                "Shizuku stopped · Start Shizuku for silent streaming installs"
            }
            textSize = 12f
            setTextColor(onSurfaceVar)
        }
        heroTitles.addView(statusTv)
        heroRow.addView(heroTitles)
        heroCol.addView(heroRow)

        progressBar = LinearProgressIndicator(this).apply {
            isIndeterminate = true
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10)
            }
        }
        heroCol.addView(progressBar)

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(12)
            }
        }
        btnRow.addView(MaterialButton(this).apply {
            text = "Pick APK / Bundle"
            isAllCaps = false
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener {
                pickPackageLauncher.launch(arrayOf("application/vnd.android.package-archive", "application/zip", "*/*"))
            }
        })
        heroCol.addView(btnRow)
        heroCard.addView(heroCol)
        stack.addView(heroCard)

        // 2. Selected Package Preview Card
        pkgCard = makeCard(surfaceLow).apply { visibility = View.GONE }
        val pkgCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }
        pkgTitleTv = TextView(this).apply {
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(primary)
        }
        pkgMetaTv = TextView(this).apply {
            textSize = 12.5f
            typeface = Typeface.MONOSPACE
            setTextColor(onSurface)
            setPadding(0, dp(6), 0, dp(6))
        }
        pkgPermsTv = TextView(this).apply {
            textSize = 11.5f
            setTextColor(onSurfaceVar)
            setPadding(0, 0, 0, dp(10))
        }
        val installBtns = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        btnInstall = MaterialButton(this).apply {
            text = "Install via Shizuku"
            isAllCaps = false
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8) }
            setOnClickListener { runShizukuInstall() }
        }
        btnSystemFallback = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "Android UI"
            isAllCaps = false
            setOnClickListener {
                val f = stagedFile ?: return@setOnClickListener
                if (!ShizukuPackageInstaller.launchAndroidSystemInstaller(this@ShizukuInstallerActivity, f)) {
                    Toast.makeText(this@ShizukuInstallerActivity, "Could not launch system installer", Toast.LENGTH_SHORT).show()
                }
            }
        }
        installBtns.addView(btnInstall)
        installBtns.addView(btnSystemFallback)
        pkgCol.addView(pkgTitleTv)
        pkgCol.addView(pkgMetaTv)
        pkgCol.addView(pkgPermsTv)
        pkgCol.addView(installBtns)
        pkgCard.addView(pkgCol)
        stack.addView(pkgCard)

        // 3. Install Options Card
        val optCard = makeCard(surfaceLow)
        val optCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        optCol.addView(TextView(this).apply {
            text = "Install Options"
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(primary)
            setPadding(0, 0, 0, dp(6))
        })
        optCol.addView(makeSwitch("Set as Default Android Installer", "Use Shizuku Installer as Android's default APK installer", ShizukuPackageInstaller.isDefaultAndroidInstallerEnabled(this), onSurface, onSurfaceVar) {
            lifecycleScope.launch {
                val msg = ShizukuPackageInstaller.setDefaultAndroidInstaller(applicationContext, it)
                if (!isFinishing && !isDestroyed) {
                    Toast.makeText(this@ShizukuInstallerActivity, msg, Toast.LENGTH_LONG).show()
                }
            }
        })
        optCol.addView(makeSwitch("Replace existing app (-r)", "Update installed package and preserve data", optReplace, onSurface, onSurfaceVar) { optReplace = it })
        optCol.addView(makeSwitch("Auto-grant runtime permissions (-g)", "Grant requested runtime permissions on install", optAutoGrant, onSurface, onSurfaceVar) { optAutoGrant = it })
        optCol.addView(makeSwitch("Allow version downgrade (-d)", "Install an older version over a newer build", optDowngrade, onSurface, onSurfaceVar) { optDowngrade = it })
        optCol.addView(makeSwitch("Allow test packages (-t)", "Allow APKs flagged android:testOnly=true", optTestOnly, onSurface, onSurfaceVar) { optTestOnly = it })
        optCol.addView(makeSwitch("Bypass low target SDK block", "Install legacy APKs on Android 14+", optBypassSdk, onSurface, onSurfaceVar) { optBypassSdk = it })
        optCard.addView(optCol)
        stack.addView(optCard)

        // 4. Native Standalone Installer Plugin Card
        val pluginCard = makeCard(surfaceLow)
        val pluginCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        val pluginHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        pluginHeader.addView(ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(12) }
            setImageResource(R.drawable.ic_plugin_shizuku_installer)
            scaleType = ImageView.ScaleType.FIT_CENTER
        })
        val pTextCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        pTextCol.addView(TextView(this).apply {
            text = "Native Shizuku Installer Plugin"
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(onSurface)
        })
        pluginStatusTv = TextView(this).apply {
            textSize = 11.5f
            setTextColor(onSurfaceVar)
        }
        pTextCol.addView(pluginStatusTv)
        pluginHeader.addView(pTextCol)
        pluginCol.addView(pluginHeader)

        val pluginBtns = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10)
            }
        }
        btnPluginInstall = MaterialButton(this, null, com.google.android.material.R.attr.materialButtonTonalStyle).apply {
            isAllCaps = false
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        pluginBtns.addView(btnPluginInstall)
        pluginCol.addView(pluginBtns)
        pluginCard.addView(pluginCol)
        stack.addView(pluginCard)

        refreshPluginState()

        scroll.addView(stack)
        AppFontHelper.applyToView(this, scroll)
        setContentView(scroll)

        // Handle incoming APK VIEW / INSTALL_PACKAGE intent
        val incoming = intent?.data
        if (incoming != null) {
            loadIncomingUri(incoming)
        }
    }

    private fun refreshPluginState() {
        val installedPkg = ShizukuPackageInstaller.findInstalledNativePluginPkg(this)
        if (installedPkg != null) {
            pluginStatusTv.text = "Installed · Native standalone Android & Shizuku package installer active"
            btnPluginInstall.text = "Reinstall / Update Plugin"
            btnPluginInstall.setOnClickListener { installCompanionPlugin() }
        } else {
            pluginStatusTv.text = "Install the lightweight native package installer plugin with split-APK support"
            btnPluginInstall.text = "Install Native Plugin"
            btnPluginInstall.setOnClickListener { installCompanionPlugin() }
        }
    }

    private fun installCompanionPlugin() {
        progressBar.visibility = View.VISIBLE
        btnPluginInstall.isEnabled = false
        lifecycleScope.launch {
            val (_, msg) = ShizukuPackageInstaller.downloadAndInstallNativePlugin(applicationContext) { step ->
                runOnUiThread { statusTv.text = step }
            }
            if (isFinishing || isDestroyed) return@launch
            progressBar.visibility = View.GONE
            btnPluginInstall.isEnabled = true
            statusTv.text = msg
            Toast.makeText(this@ShizukuInstallerActivity, msg, Toast.LENGTH_LONG).show()
            refreshPluginState()
        }
    }

    private fun loadIncomingUri(uri: Uri) {
        progressBar.visibility = View.VISIBLE
        statusTv.text = "Inspecting package…"
        var name = uri.lastPathSegment?.substringAfterLast('/') ?: "package.apk"
        runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) name = c.getString(0) ?: name
            }
        }
        lifecycleScope.launch {
            stagedFile?.let { runCatching { it.delete() } }
            val (file, info) = ShizukuPackageInstaller.stageAndInspectUri(applicationContext, uri, name)
            if (isFinishing || isDestroyed) return@launch
            progressBar.visibility = View.GONE
            if (file == null || info == null) {
                statusTv.text = "Could not read selected file"
                Toast.makeText(this@ShizukuInstallerActivity, "Unable to open APK file", Toast.LENGTH_LONG).show()
                return@launch
            }
            stagedFile = file
            previewInfo = info
            pkgCard.visibility = View.VISIBLE
            pkgTitleTv.text = info.appLabel
            pkgMetaTv.text = buildString {
                appendLine("Package: ${info.packageName.ifBlank { "(unknown)" }}")
                appendLine("Version: ${info.versionName} (${info.versionCode}) · Target SDK ${info.targetSdk}")
                append("Size: ${ShizukuPackageInstaller.formatSize(info.totalSizeBytes)}")
                if (info.isSplitBundle) append(" · Split bundle (${info.apkCount} APKs)")
            }
            pkgPermsTv.text = if (info.requestedPermissions.isEmpty()) {
                "Permissions: None declared"
            } else {
                val sample = info.requestedPermissions.take(6).joinToString(", ") { it.substringAfterLast('.') }
                val more = if (info.requestedPermissions.size > 6) " +${info.requestedPermissions.size - 6} more" else ""
                "Permissions (${info.requestedPermissions.size}): $sample$more"
            }
            statusTv.text = "Ready to install ${info.fileName}"
        }
    }

    private fun runShizukuInstall() {
        val file = stagedFile ?: return
        progressBar.visibility = View.VISIBLE
        btnInstall.isEnabled = false
        val opts = ShizukuPackageInstaller.InstallOptions(
            replaceExisting = optReplace,
            allowDowngrade = optDowngrade,
            autoGrantPermissions = optAutoGrant,
            allowTestPackages = optTestOnly,
            bypassLowTargetSdk = optBypassSdk
        )
        lifecycleScope.launch {
            val (ok, msg) = ShizukuPackageInstaller.installFile(applicationContext, file, opts) { step ->
                runOnUiThread { statusTv.text = step }
            }
            if (isFinishing || isDestroyed) return@launch
            progressBar.visibility = View.GONE
            btnInstall.isEnabled = true
            statusTv.text = msg
            Toast.makeText(this@ShizukuInstallerActivity, msg, Toast.LENGTH_LONG).show()
            if (ok) {
                val pkg = previewInfo?.packageName.orEmpty()
                if (pkg.isNotBlank()) {
                    btnInstall.text = "Open App"
                    btnInstall.setOnClickListener {
                        packageManager.getLaunchIntentForPackage(pkg)?.let { startActivity(it) }
                    }
                }
            }
        }
    }

    private fun makeCard(bgColor: Int): MaterialCardView = MaterialCardView(this).apply {
        radius = dp(24).toFloat()
        cardElevation = 0f
        strokeWidth = 0
        setCardBackgroundColor(bgColor)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(12)
        }
    }

    private fun makeSwitch(
        title: String,
        subtitle: String,
        checked: Boolean,
        titleColor: Int,
        subColor: Int,
        onToggle: (Boolean) -> Unit
    ): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(6), 0, dp(6))
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(10) }
        }
        col.addView(TextView(context).apply {
            text = title
            textSize = 13f
            setTextColor(titleColor)
        })
        col.addView(TextView(context).apply {
            text = subtitle
            textSize = 11f
            setTextColor(subColor)
        })
        val sw = MaterialSwitch(context).apply {
            isChecked = checked
            setOnCheckedChangeListener { _, isChecked -> onToggle(isChecked) }
        }
        addView(col)
        addView(sw)
    }

    override fun onDestroy() {
        stagedFile?.let { runCatching { it.delete() } }
        super.onDestroy()
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home) {
            finish()
            return true
        }
        return super.onOptionsItemSelected(item)
    }
}
