package moe.shizuku.manager.updater

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.graphics.ColorUtils
import androidx.core.net.toUri
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.widget.NestedScrollView
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.progressindicator.LinearProgressIndicator
import kotlinx.coroutines.launch
import moe.shizuku.manager.app.AppBarActivity
import moe.shizuku.manager.protection.ThreatIntelRepository
import moe.shizuku.manager.utils.ShizukuShell
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Trusted App Updater and Deep Discovery Hub:
 * Styled natively with AppBarActivity edge-to-edge scrolling, extra-rounded bubbly cards,
 * minimalist hierarchy, and zero clutter.
 */
class AppUpdaterActivity : AppBarActivity() {

    companion object {
        private const val EXTRA_FILTER_PKG = "extra_filter_pkg"
        private const val EXTRA_INITIAL_TAB = "extra_initial_tab"

        fun openForPackage(context: Context, packageName: String) {
            context.startActivity(
                Intent(context, AppUpdaterActivity::class.java).apply {
                    putExtra(EXTRA_FILTER_PKG, packageName)
                    putExtra(EXTRA_INITIAL_TAB, 0)
                }
            )
        }

        fun openSecurityTab(context: Context) {
            context.startActivity(
                Intent(context, AppUpdaterActivity::class.java).apply {
                    putExtra(EXTRA_INITIAL_TAB, 4)
                }
            )
        }
    }

    private enum class Tab(val label: String) {
        UPDATES("Updates"),
        DISCOVER("Discover"),
        DEEP_SEARCH("Deep Search"),
        SOURCES("Sources"),
        SECURITY("Security")
    }

    private var currentTab = Tab.UPDATES
    private var filterPackage: String? = null
    private var sourceCategory = AppSourceRegistry.SourceCategory.ALL
    private var sourceQuery = ""
    private var updateFilter = 0
    private var deepQuery = ""

    private var lastUpdates: List<AppUpdaterEngine.UpdateCandidate> = emptyList()
    private var lastRecommendations: List<AppUpdaterEngine.RecommendedApp> = emptyList()
    private var trendingHits: List<AppUpdaterEngine.DiscoveryHit> = emptyList()
    private var deepResults: List<AppUpdaterEngine.DiscoveryHit> = emptyList()
    private var isDeepSearching = false

    private lateinit var summaryPillTv: TextView
    private lateinit var statusLineTv: TextView
    private lateinit var progressBar: LinearProgressIndicator
    private lateinit var intervalBtn: MaterialButton
    private lateinit var contentContainer: LinearLayout
    private lateinit var scrollView: NestedScrollView

    private var primaryColor: Int = 0
    private var primaryLight: Int = 0
    private var containerColor: Int = 0
    private var onContainerColor: Int = 0
    private var surfaceLow: Int = 0
    private var surfaceHigh: Int = 0
    private var onSurface: Int = 0
    private var onSurfaceVar: Int = 0

    override val enableCollapsibleSubHeader: Boolean get() = false

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        filterPackage = intent?.getStringExtra(EXTRA_FILTER_PKG)?.takeIf { it.isNotBlank() }
        val initTabIdx = intent?.getIntExtra(EXTRA_INITIAL_TAB, 0) ?: 0
        currentTab = Tab.entries.getOrElse(initTabIdx) { Tab.UPDATES }

        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        supportActionBar?.title = "App Updater"
        supportActionBar?.subtitle = "Updates, discovery, and security"

        primaryColor = MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary, 0xFF6B7AE8.toInt())
        primaryLight = ColorUtils.blendARGB(primaryColor, Color.WHITE, 0.34f)
        containerColor = MaterialColors.getColor(
            this,
            com.google.android.material.R.attr.colorPrimaryContainer,
            ColorUtils.setAlphaComponent(primaryColor, 48)
        )
        onContainerColor = MaterialColors.getColor(
            this,
            com.google.android.material.R.attr.colorOnPrimaryContainer,
            primaryLight
        )
        surfaceLow = MaterialColors.getColor(
            this,
            com.google.android.material.R.attr.colorSurfaceContainer,
            0xFF191C24.toInt()
        )
        surfaceHigh = MaterialColors.getColor(
            this,
            com.google.android.material.R.attr.colorSurfaceContainerHigh,
            0xFF212631.toInt()
        )
        onSurface = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurface, Color.WHITE)
        onSurfaceVar = MaterialColors.getColor(
            this,
            com.google.android.material.R.attr.colorOnSurfaceVariant,
            0xFFA3AAB5.toInt()
        )

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }

        // Scrollable single minimalist container (fits cleanly beneath AppBar via setContentView)
        scrollView = NestedScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            clipToPadding = false
            isVerticalScrollBarEnabled = false
            setPadding(dp(16), dp(8), dp(16), dp(36))
        }

        val pageStack = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        // Minimalist bubbly hero status card
        val heroCard = makeCard(radiusDp = 30, bgColor = surfaceLow).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(12) }
        }
        val heroInner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(16))
        }
        val heroTop = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        summaryPillTv = makePill("LIVE", primaryLight)
        statusLineTv = TextView(this).apply {
            textSize = 13f
            setTextColor(onSurfaceVar)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(10)
            }
        }
        heroTop.addView(statusLineTv)
        heroTop.addView(summaryPillTv)

        val heroBtns = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) }
        }
        val scanBtn = MaterialButton(this).apply {
            text = if (filterPackage != null) "Check App" else "Deep Scan"
            isAllCaps = false
            cornerRadius = dp(999)
            textSize = 13f
            insetTop = 0
            insetBottom = 0
            minimumHeight = dp(44)
            backgroundTintList = ColorStateList.valueOf(primaryColor)
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f).apply { marginEnd = dp(8) }
            setOnClickListener { runUpdateCheck() }
        }
        intervalBtn = MaterialButton(this).apply {
            isAllCaps = false
            cornerRadius = dp(999)
            textSize = 12.5f
            insetTop = 0
            insetBottom = 0
            minimumHeight = dp(44)
            backgroundTintList = ColorStateList.valueOf(containerColor)
            setTextColor(onContainerColor)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44))
            setOnClickListener { showIntervalPicker() }
        }
        updateIntervalButtonLabel()
        heroBtns.addView(scanBtn)
        heroBtns.addView(intervalBtn)

        progressBar = LinearProgressIndicator(this).apply {
            max = 100
            trackCornerRadius = dp(999)
            trackThickness = dp(6)
            setIndicatorColor(primaryLight)
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(12) }
        }

        heroInner.addView(heroTop)
        heroInner.addView(heroBtns)
        heroInner.addView(progressBar)
        heroCard.addView(heroInner)
        pageStack.addView(heroCard)

        // Bubbly pill navigation tabs
        val tabGroup = ChipGroup(this).apply {
            isSingleSelection = true
            isSelectionRequired = true
            chipSpacingHorizontal = dp(8)
            setPadding(0, 0, 0, dp(12))
        }
        Tab.entries.forEach { tab ->
            tabGroup.addView(makeTabChip(tab.label, tab == currentTab) {
                currentTab = tab
                renderCurrentTab()
            })
        }
        pageStack.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
            addView(tabGroup)
        })

        contentContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        pageStack.addView(contentContainer)
        scrollView.addView(pageStack)
        root.addView(scrollView)

        // Use AppBarActivity.setContentView so ScrollingViewBehavior and edge-to-edge work properly!
        setContentView(root)

        ViewCompat.setOnApplyWindowInsetsListener(scrollView) { v, insets ->
            val nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(dp(16), dp(8), dp(16), dp(28) + nav.bottom)
            insets
        }

        refreshStatusSummary()
        renderCurrentTab()

        val incomingUri = intent?.data
        if (intent?.action == Intent.ACTION_VIEW && incomingUri != null) {
            handleIncomingApkUri(incomingUri)
        }
    }

    private fun makeCard(radiusDp: Int = 26, bgColor: Int = surfaceHigh): MaterialCardView =
        MaterialCardView(this).apply {
            radius = dp(radiusDp).toFloat()
            cardElevation = 0f
            strokeWidth = 0
            setCardBackgroundColor(bgColor)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(10) }
        }

    private fun makeTabChip(label: String, checked: Boolean, onClick: () -> Unit): Chip =
        Chip(this).apply {
            text = label
            isCheckable = true
            isChecked = checked
            chipCornerRadius = dp(999).toFloat()
            chipStrokeWidth = 0f
            setEnsureMinTouchTargetSize(false)
            chipMinHeight = dp(38).toFloat()
            textSize = 12.5f
            chipBackgroundColor = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(containerColor, surfaceHigh)
            )
            setTextColor(
                ColorStateList(
                    arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                    intArrayOf(onContainerColor, onSurfaceVar)
                )
            )
            setOnClickListener { onClick() }
        }

    private fun makePill(text: String, color: Int): TextView = TextView(this).apply {
        this.text = text
        textSize = 10.5f
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(color)
        setPadding(dp(10), dp(4), dp(10), dp(4))
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 999f
            setColor(ColorUtils.setAlphaComponent(color, 34))
        }
    }

    private fun makeRoundedInput(hintText: String, value: String): EditText = EditText(this).apply {
        hint = hintText
        setText(value)
        textSize = 14f
        setTextColor(onSurface)
        setHintTextColor(onSurfaceVar)
        setSingleLine(true)
        setPadding(dp(18), dp(13), dp(18), dp(13))
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(999).toFloat()
            setColor(surfaceHigh)
        }
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(10) }
    }

    private fun updateIntervalButtonLabel() {
        val hrs = AppUpdaterEngine.getIntervalHours()
        val label = when (hrs) {
            0 -> "Manual"
            6 -> "6h"
            12 -> "12h"
            24 -> "Daily"
            72 -> "3 days"
            168 -> "Weekly"
            else -> "${hrs}h"
        }
        intervalBtn.text = label
    }

    private fun refreshStatusSummary() {
        val repoApps = AppUpdaterEngine.detectInstalledRepoApps(this)
        val enabledSrc = AppSourceRegistry.getEnabledSources().size
        val lastMs = AppUpdaterEngine.getLastCheckMs()
        val lastStr = if (lastMs > 0L) {
            SimpleDateFormat("MMM d HH:mm", Locale.US).format(Date(lastMs))
        } else "Ready"
        summaryPillTv.text = "$enabledSrc SOURCES"
        val repoShort = if (repoApps.isEmpty()) "All of GitHub, F-Droid, and public web"
        else "${repoApps.size} device store(s) plus GitHub and web"
        statusLineTv.text = "Last scan: $lastStr\n$repoShort"
    }

    private fun showIntervalPicker() {
        val opts = AppUpdaterEngine.INTERVAL_OPTIONS
        val labels = opts.map { it.second }.toTypedArray()
        val curIdx = opts.indexOfFirst { it.first == AppUpdaterEngine.getIntervalHours() }.coerceAtLeast(0)
        MaterialAlertDialogBuilder(this)
            .setTitle("Auto-Scan Interval")
            .setSingleChoiceItems(labels, curIdx) { dlg, which ->
                val hrs = opts[which].first
                AppUpdaterEngine.setIntervalHours(applicationContext, hrs)
                updateIntervalButtonLabel()
                Toast.makeText(
                    this,
                    if (hrs == 0) "Auto-scans set to manual only"
                    else "Auto-scan scheduled: ${opts[which].second}",
                    Toast.LENGTH_SHORT
                ).show()
                dlg.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun runUpdateCheck() {
        progressBar.visibility = View.VISIBLE
        progressBar.isIndeterminate = false
        progressBar.progress = 0
        statusLineTv.text = "Scanning repos"
        lifecycleScope.launch {
            val results = AppUpdaterEngine.checkAllInstalledApps(
                context = applicationContext,
                filterPackage = filterPackage
            ) { done, total, pkg ->
                runOnUiThread {
                    progressBar.max = total.coerceAtLeast(1)
                    progressBar.progress = done
                    statusLineTv.text = "Checking $done of $total\n${pkg.substringAfterLast('.')}"
                }
            }
            lastUpdates = results
            progressBar.visibility = View.GONE
            refreshStatusSummary()
            if (currentTab == Tab.UPDATES) renderUpdatesTab()
            val ready = results.count { it.hasUpdate }
            Toast.makeText(
                this@AppUpdaterActivity,
                "Scanned ${results.size} apps · $ready update(s) ready",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun renderCurrentTab() {
        contentContainer.removeAllViews()
        when (currentTab) {
            Tab.UPDATES -> renderUpdatesTab()
            Tab.DISCOVER -> renderDiscoverTab()
            Tab.DEEP_SEARCH -> renderDeepSearchTab()
            Tab.SOURCES -> renderSourcesTab()
            Tab.SECURITY -> renderSecurityTab()
        }
        scrollView.smoothScrollTo(0, 0)
    }

    // --- Tab 1: Updates ---

    private fun renderUpdatesTab() {
        contentContainer.removeAllViews()
        if (filterPackage != null) {
            val banner = makeCard(22, containerColor)
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(10), dp(12), dp(10))
            }
            row.addView(TextView(this).apply {
                text = "Filtered: $filterPackage"
                textSize = 12.5f
                setTextColor(onContainerColor)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            row.addView(MaterialButton(this, null, androidx.appcompat.R.attr.borderlessButtonStyle).apply {
                text = "Show All"
                textSize = 12f
                isAllCaps = false
                setOnClickListener {
                    filterPackage = null
                    renderUpdatesTab()
                }
            })
            banner.addView(row)
            contentContainer.addView(banner)
        }

        val chips = ChipGroup(this).apply {
            isSingleSelection = true
            isSelectionRequired = true
            chipSpacingHorizontal = dp(8)
            setPadding(0, 0, 0, dp(10))
        }
        listOf("All (${lastUpdates.size})", "Updates (${lastUpdates.count { it.hasUpdate }})")
            .forEachIndexed { idx, txt ->
                chips.addView(makeTabChip(txt, updateFilter == idx) {
                    updateFilter = idx
                    renderUpdatesTab()
                })
            }
        contentContainer.addView(chips)

        val shown = if (updateFilter == 1) lastUpdates.filter { it.hasUpdate } else lastUpdates
        if (shown.isEmpty()) {
            val emptyCard = makeCard(28, surfaceLow)
            emptyCard.addView(TextView(this).apply {
                text = if (lastUpdates.isEmpty()) {
                    "Tap Deep Scan to check installed apps across all of GitHub, F-Droid, and IzzyOnDroid."
                } else {
                    "Everything checked is up to date."
                }
                textSize = 13.5f
                setTextColor(onSurfaceVar)
                gravity = Gravity.CENTER
                setPadding(dp(22), dp(30), dp(22), dp(30))
            })
            contentContainer.addView(emptyCard)
            return
        }

        shown.forEach { cand ->
            val card = makeCard(26)
            val col = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(18), dp(16), dp(18), dp(14))
            }
            val titleRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            titleRow.addView(TextView(this).apply {
                text = cand.appLabel
                textSize = 15.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(onSurface)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            titleRow.addView(makePill(
                text = if (cand.hasUpdate) "UPDATE" else if (cand.checkError != null) "CHECK" else "OK",
                color = if (cand.hasUpdate) primaryLight else onSurfaceVar
            ))
            col.addView(titleRow)

            col.addView(TextView(this).apply {
                text = "${cand.currentVersionName} to ${cand.latestVersionName} · ${cand.sourceName}"
                textSize = 12.5f
                setTextColor(primaryLight)
                setPadding(0, dp(4), 0, dp(2))
            })
            col.addView(TextView(this).apply {
                text = "${cand.packageName} · ${cand.sourceTrust.label}"
                textSize = 11.5f
                setTextColor(onSurfaceVar)
            })

            val btnRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(12) }
            }
            if (!cand.downloadUrl.isNullOrBlank()) {
                btnRow.addView(MaterialButton(this).apply {
                    text = if (cand.hasUpdate) "Audit & Install" else "Reinstall"
                    isAllCaps = false
                    cornerRadius = dp(999)
                    textSize = 12f
                    insetTop = 0; insetBottom = 0
                    backgroundTintList = ColorStateList.valueOf(if (cand.hasUpdate) primaryColor else containerColor)
                    setTextColor(if (cand.hasUpdate) Color.WHITE else onContainerColor)
                    layoutParams = LinearLayout.LayoutParams(0, dp(40), 1f).apply { marginEnd = dp(8) }
                    setOnClickListener { downloadAuditAndInstall(cand) }
                })
            } else {
                btnRow.addView(MaterialButton(this).apply {
                    text = "Open Release"
                    isAllCaps = false
                    cornerRadius = dp(999)
                    textSize = 12f
                    insetTop = 0; insetBottom = 0
                    backgroundTintList = ColorStateList.valueOf(containerColor)
                    setTextColor(onContainerColor)
                    layoutParams = LinearLayout.LayoutParams(0, dp(40), 1f).apply { marginEnd = dp(8) }
                    setOnClickListener { openSafeUrl(cand.sourceUrl) }
                })
            }
            btnRow.addView(MaterialButton(this).apply {
                text = "Diff"
                isAllCaps = false
                cornerRadius = dp(999)
                textSize = 12f
                insetTop = 0; insetBottom = 0
                backgroundTintList = ColorStateList.valueOf(containerColor)
                setTextColor(onContainerColor)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40)).apply { marginEnd = dp(6) }
                setOnClickListener { AppUpdateDiffWatcher.showDiffAuditDialog(this@AppUpdaterActivity, cand.packageName) }
            })
            btnRow.addView(MaterialButton(this, null, androidx.appcompat.R.attr.borderlessButtonStyle).apply {
                text = "Web"
                isAllCaps = false
                textSize = 12f
                setOnClickListener { showExternalLookupDialog(cand.packageName, isPackageName = true) }
            })
            col.addView(btnRow)
            card.addView(col)
            contentContainer.addView(card)
        }
    }

    // --- Tab 2: Discover (Personalized + Live GitHub / Reddit / HN) ---

    private fun renderDiscoverTab() {
        contentContainer.removeAllViews()
        if (lastRecommendations.isEmpty() && trendingHits.isEmpty()) {
            val loadingCard = makeCard(26, surfaceLow)
            loadingCard.addView(TextView(this).apply {
                text = "Loading trending apps"
                textSize = 13f
                setTextColor(onSurfaceVar)
                gravity = Gravity.CENTER
                setPadding(dp(20), dp(26), dp(20), dp(26))
            })
            contentContainer.addView(loadingCard)
            lifecycleScope.launch {
                lastRecommendations = AppUpdaterEngine.getPersonalizedRecommendations(applicationContext)
                trendingHits = AppUpdaterEngine.fetchTrendingNewApps(applicationContext)
                if (currentTab == Tab.DISCOVER) renderDiscoverTab()
            }
            return
        }

        if (trendingHits.isNotEmpty()) {
            addSectionHeader("Live Trending Across the Web")
            trendingHits.forEach { hit -> contentContainer.addView(buildHitCard(hit)) }
        }

        if (lastRecommendations.isNotEmpty()) {
            addSectionHeader("Matched to Your Installed Apps")
            lastRecommendations.forEach { rec ->
                val src = rec.source
                val card = makeCard(26)
                val col = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(18), dp(14), dp(18), dp(14))
                }
                val top = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                top.addView(TextView(this).apply {
                    text = src.name
                    textSize = 15f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(onSurface)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                })
                top.addView(makePill(src.trustTier.label, primaryLight))
                col.addView(top)
                col.addView(TextView(this).apply {
                    text = src.description
                    textSize = 12.5f
                    setTextColor(onSurface)
                    setPadding(0, dp(4), 0, dp(2))
                })
                col.addView(TextView(this).apply {
                    text = rec.reason
                    textSize = 11.5f
                    setTextColor(primaryLight)
                })
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) }
                }
                val canDirectInstall = !src.githubRepo.isNullOrBlank() || !src.packageName.isNullOrBlank()
                if (canDirectInstall) {
                    row.addView(MaterialButton(this).apply {
                        text = "Install"
                        isAllCaps = false
                        cornerRadius = dp(999)
                        textSize = 12f
                        insetTop = 0; insetBottom = 0
                        backgroundTintList = ColorStateList.valueOf(primaryColor)
                        setTextColor(Color.WHITE)
                        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38)).apply { marginEnd = dp(8) }
                        setOnClickListener { resolveAndInstallSource(src) }
                    })
                }
                row.addView(MaterialButton(this).apply {
                    text = "Open Repo"
                    isAllCaps = false
                    cornerRadius = dp(999)
                    textSize = 12f
                    insetTop = 0; insetBottom = 0
                    backgroundTintList = ColorStateList.valueOf(containerColor)
                    setTextColor(onContainerColor)
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38)).apply { marginEnd = dp(8) }
                    setOnClickListener { openSafeUrl(src.url) }
                })
                row.addView(MaterialButton(this, null, androidx.appcompat.R.attr.borderlessButtonStyle).apply {
                    text = "Find Anywhere"
                    isAllCaps = false
                    textSize = 12f
                    setOnClickListener { showExternalLookupDialog(src.packageName ?: src.name, src.packageName != null) }
                })
                col.addView(row)
                card.addView(col)
                contentContainer.addView(card)
            }
        }
    }

    // --- Tab 3: Deep Search (All of GitHub, GitLab, Codeberg, Reddit, HN, Play, APKMirror, XDA, SourceForge) ---

    private fun renderDeepSearchTab() {
        contentContainer.removeAllViews()
        val input = makeRoundedInput("Search apps and tools", deepQuery).apply {
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                    deepQuery = text?.toString().orEmpty()
                    runDeepSearch(deepQuery)
                    true
                } else false
            }
        }
        contentContainer.addView(input)

        val searchBtn = MaterialButton(this).apply {
            text = if (isDeepSearching) "Searching" else "Search Everywhere"
            isEnabled = !isDeepSearching
            isAllCaps = false
            cornerRadius = dp(999)
            insetTop = 0; insetBottom = 0
            backgroundTintList = ColorStateList.valueOf(primaryColor)
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46)).apply { bottomMargin = dp(12) }
            setOnClickListener {
                deepQuery = input.text?.toString().orEmpty()
                runDeepSearch(deepQuery)
            }
        }
        contentContainer.addView(searchBtn)

        // Instant safe web shortcuts (Play Store, APKMirror, SourceForge, XDA, Reddit, GitHub, AlternativeTo)
        val qLabel = deepQuery.trim().ifEmpty { "android tool" }
        addSectionHeader("Quick Lookup Sites")
        val linkGroup = ChipGroup(this).apply {
            chipSpacingHorizontal = dp(8)
            chipSpacingVertical = dp(6)
            setPadding(0, 0, 0, dp(12))
        }
        AppUpdaterEngine.buildExternalLookupLinks(qLabel, isPackageName = false).forEach { (name, url) ->
            linkGroup.addView(makeTabChip(name, false) { openSafeUrl(url) })
        }
        contentContainer.addView(linkGroup)

        if (deepResults.isNotEmpty()) {
            addSectionHeader("Live Results (${deepResults.size})")
            deepResults.forEach { hit -> contentContainer.addView(buildHitCard(hit)) }
        } else if (!isDeepSearching) {
            val hint = makeCard(24, surfaceLow)
            hint.addView(TextView(this).apply {
                text = "Live search across GitHub, GitLab, Codeberg, Reddit, and Hacker News."
                textSize = 12.5f
                setTextColor(onSurfaceVar)
                setPadding(dp(18), dp(18), dp(18), dp(18))
            })
            contentContainer.addView(hint)
        }
    }

    private fun runDeepSearch(query: String) {
        val clean = query.trim().ifEmpty { "android" }
        isDeepSearching = true
        renderDeepSearchTab()
        lifecycleScope.launch {
            deepResults = AppUpdaterEngine.deepSearchEverywhere(clean)
            isDeepSearching = false
            if (currentTab == Tab.DEEP_SEARCH) renderDeepSearchTab()
            Toast.makeText(
                this@AppUpdaterActivity,
                "Found ${deepResults.size} result(s) across GitHub, GitLab, Codeberg, Reddit, and HN",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun buildHitCard(hit: AppUpdaterEngine.DiscoveryHit): View {
        val card = makeCard(24)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        top.addView(TextView(this).apply {
            text = hit.title
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(onSurface)
            maxLines = 2
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8) }
        })
        top.addView(makePill(hit.origin, primaryLight))
        col.addView(top)

        col.addView(TextView(this).apply {
            text = hit.subtitle
            textSize = 12f
            maxLines = 2
            setTextColor(onSurfaceVar)
            setPadding(0, dp(4), 0, dp(4))
        })
        if (hit.badge.isNotBlank()) {
            col.addView(TextView(this).apply {
                text = hit.badge
                textSize = 11f
                setTextColor(primaryLight)
            })
        }
        if (hit.origin == "GitHub" && hit.title.contains('/')) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(8) }
            }
            row.addView(MaterialButton(this).apply {
                text = "Install Latest APK"
                isAllCaps = false
                cornerRadius = dp(999)
                textSize = 11.5f
                insetTop = 0; insetBottom = 0
                backgroundTintList = ColorStateList.valueOf(primaryColor)
                setTextColor(Color.WHITE)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(34)).apply { marginEnd = dp(8) }
                setOnClickListener { resolveAndInstallGitHubHit(hit) }
            })
            row.addView(MaterialButton(this, null, androidx.appcompat.R.attr.borderlessButtonStyle).apply {
                text = "Open Repo"
                isAllCaps = false
                textSize = 11.5f
                setOnClickListener { openSafeUrl(hit.url) }
            })
            col.addView(row)
        }
        card.setOnClickListener { openSafeUrl(hit.url) }
        card.addView(col)
        return card
    }

    // --- Tab 4: Sources (134+ verified) ---

    private fun renderSourcesTab() {
        contentContainer.removeAllViews()
        val searchBox = makeRoundedInput("Filter ${AppSourceRegistry.getAllSources().size} sources", sourceQuery).apply {
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    sourceQuery = s?.toString().orEmpty()
                    renderSourcesListOnly()
                }
            })
        }
        // Background Auto-Scraper & Obtainium Repos Card
        val scraperCard = makeCard(26, surfaceLow)
        val scraperCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        val scraperTop = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val scraperTitleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        scraperTitleCol.addView(TextView(this).apply {
            text = "Background Auto-Scraper"
            textSize = 14.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(onSurface)
        })
        val lastScrapeMs = ObtainiumRepoImporter.getLastScrapeMs()
        val lastScrapeStr = if (lastScrapeMs > 0L) {
            SimpleDateFormat("MMM d HH:mm", Locale.US).format(Date(lastScrapeMs))
        } else "Ready"
        scraperTitleCol.addView(TextView(this).apply {
            text = "Last: $lastScrapeStr · ${ObtainiumRepoImporter.getLastScrapeSummary()}"
            textSize = 11.5f
            setTextColor(onSurfaceVar)
        })
        scraperTop.addView(scraperTitleCol)
        scraperTop.addView(MaterialSwitch(this).apply {
            isChecked = ObtainiumRepoImporter.isAutoScraperEnabled()
            setOnCheckedChangeListener { _, checked ->
                ObtainiumRepoImporter.setAutoScraperEnabled(checked)
                RepoAutoScraperWorker.syncSchedule(applicationContext)
                Toast.makeText(
                    this@AppUpdaterActivity,
                    if (checked) "Background auto-scraper ON (every 12h)" else "Background auto-scraper paused",
                    Toast.LENGTH_SHORT
                ).show()
            }
        })
        scraperCol.addView(scraperTop)

        val scraperBtns = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10)
            }
        }
        scraperBtns.addView(MaterialButton(this).apply {
            text = "Scrape Now"
            isAllCaps = false
            cornerRadius = dp(999)
            textSize = 12f
            insetTop = 0; insetBottom = 0
            backgroundTintList = ColorStateList.valueOf(primaryColor)
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, dp(38), 1f).apply { marginEnd = dp(8) }
            setOnClickListener { runRecycleAndScrape(switchToDiscover = false) }
        })
        scraperBtns.addView(MaterialButton(this).apply {
            text = "Import Obtainium"
            isAllCaps = false
            cornerRadius = dp(999)
            textSize = 12f
            insetTop = 0; insetBottom = 0
            backgroundTintList = ColorStateList.valueOf(containerColor)
            setTextColor(onContainerColor)
            layoutParams = LinearLayout.LayoutParams(0, dp(38), 1f)
            setOnClickListener { showObtainiumImportDialog() }
        })
        scraperCol.addView(scraperBtns)
        scraperCard.addView(scraperCol)
        contentContainer.addView(scraperCard)

        contentContainer.addView(searchBox)

        contentContainer.addView(MaterialButton(this).apply {
            text = "Add Source"
            isAllCaps = false
            cornerRadius = dp(999)
            insetTop = 0; insetBottom = 0
            backgroundTintList = ColorStateList.valueOf(containerColor)
            setTextColor(onContainerColor)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(42)).apply { bottomMargin = dp(10) }
            setOnClickListener { showAddSourceDialog() }
        })

        val catGroup = ChipGroup(this).apply {
            isSingleSelection = true
            isSelectionRequired = true
            chipSpacingHorizontal = dp(6)
            setPadding(0, 0, 0, dp(10))
        }
        AppSourceRegistry.SourceCategory.entries.forEach { cat ->
            catGroup.addView(makeTabChip(cat.label, cat == sourceCategory) {
                sourceCategory = cat
                renderSourcesListOnly()
            })
        }
        contentContainer.addView(HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(catGroup)
        })

        contentContainer.addView(LinearLayout(this).apply {
            tag = "sources_list_wrapper"
            orientation = LinearLayout.VERTICAL
        })
        renderSourcesListOnly()
    }

    private fun renderSourcesListOnly() {
        val wrapper = contentContainer.findViewWithTag<LinearLayout>("sources_list_wrapper") ?: return
        wrapper.removeAllViews()
        val disabled = AppSourceRegistry.getDisabledSourceIds()
        val q = sourceQuery.trim().lowercase(Locale.ROOT)
        val filtered = AppSourceRegistry.getAllSources().filter { src ->
            (sourceCategory == AppSourceRegistry.SourceCategory.ALL || src.category == sourceCategory) &&
                (q.isEmpty() || src.name.lowercase(Locale.ROOT).contains(q) ||
                    src.url.lowercase(Locale.ROOT).contains(q) ||
                    src.description.lowercase(Locale.ROOT).contains(q))
        }

        wrapper.addView(TextView(this).apply {
            text = "${filtered.size} sources"
            textSize = 11.5f
            setTextColor(onSurfaceVar)
            setPadding(dp(6), 0, 0, dp(6))
        })

        filtered.forEach { src ->
            val card = makeCard(24)
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(16), dp(12), dp(14), dp(12))
            }
            val meta = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(8)
                }
                setOnClickListener {
                    lifecycleScope.launch {
                        val ok = AppUpdaterEngine.probeSourceReachable(src.url)
                        Toast.makeText(
                            this@AppUpdaterActivity,
                            "${src.name}: ${if (ok) "Reachable" else "Offline"}",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
            val nameRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            nameRow.addView(TextView(this).apply {
                text = src.name
                textSize = 14f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(onSurface)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = dp(8)
                }
            })
            if (src.trustTier == AppSourceRegistry.TrustTier.CAUTION) {
                nameRow.addView(makePill("CAUTION", 0xFFE5A032.toInt()))
            }
            meta.addView(nameRow)
            meta.addView(TextView(this).apply {
                text = src.description
                textSize = 11.5f
                setTextColor(onSurfaceVar)
            })
            row.addView(meta)
            row.addView(MaterialSwitch(this).apply {
                isChecked = src.id !in disabled
                setOnCheckedChangeListener { _, checked ->
                    AppSourceRegistry.setSourceEnabled(src.id, checked)
                    refreshStatusSummary()
                }
            })
            card.addView(row)
            card.setOnLongClickListener {
                if (src.isCustom) {
                    AppSourceRegistry.removeCustomSource(src.id)
                    renderSourcesListOnly()
                    refreshStatusSummary()
                } else {
                    openSafeUrl(src.url)
                }
                true
            }
            wrapper.addView(card)
        }
    }

    // --- Tab 5: Security and Diffs ---

    private fun renderSecurityTab() {
        contentContainer.removeAllViews()

        val installerCard = makeCard(28)
        val iCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(16))
        }
        iCol.addView(TextView(this).apply {
            text = "Installer and Audit Rules"
            textSize = 15.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(primaryLight)
        })
        val canInstall = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            packageManager.canRequestPackageInstalls()
        } else true
        iCol.addView(TextView(this).apply {
            text = "Shizuku engine: ${if (ShizukuShell.isAvailable()) "Ready" else "Stopped"} · Unknown apps: ${if (canInstall) "Granted" else "Off"}"
            textSize = 12f
            setTextColor(onSurfaceVar)
            setPadding(0, dp(4), 0, dp(8))
        })
        iCol.addView(makeSwitchRow("APK installer handler", "Offer Shizuku Xtra when opening APKs", AppUpdaterEngine.isApkHandlerEnabled(this)) {
            AppUpdaterEngine.setApkHandlerEnabled(this, it)
        })
        iCol.addView(makeSwitchRow("Strict HTTPS only", "Block plain HTTP downloads and redirects", AppUpdaterEngine.isStrictHttps()) {
            AppUpdaterEngine.setStrictHttps(it)
        })
        iCol.addView(makeSwitchRow("Signing cert SHA-256 match", "Block updates with mismatched certificates", AppUpdaterEngine.isRequireCertMatch()) {
            AppUpdaterEngine.setRequireCertMatch(it)
        })
        iCol.addView(makeSwitchRow("Auto-audit before install", "Run permission diff and Threat Intel checks", AppUpdaterEngine.isAutoAuditEnabled()) {
            AppUpdaterEngine.setAutoAuditEnabled(it)
        })
        iCol.addView(MaterialButton(this).apply {
            text = "Install Unknown Apps Settings"
            isAllCaps = false
            cornerRadius = dp(999)
            insetTop = 0; insetBottom = 0
            backgroundTintList = ColorStateList.valueOf(containerColor)
            setTextColor(onContainerColor)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(42)).apply { topMargin = dp(8) }
            setOnClickListener {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    runCatching {
                        startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package:$packageName".toUri()))
                    }
                }
            }
        })
        installerCard.addView(iCol)
        contentContainer.addView(installerCard)

        val diffCard = makeCard(28)
        val dCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(16))
        }
        val baselines = AppUpdateDiffWatcher.loadBaselines(this).size
        val events = AppUpdateDiffWatcher.loadRecentEvents(this)
        dCol.addView(TextView(this).apply {
            text = "Update Diff Watcher ($baselines baselines)"
            textSize = 15.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(primaryLight)
        })
        val diffBtns = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10); bottomMargin = dp(6)
            }
        }
        diffBtns.addView(MaterialButton(this).apply {
            text = "Audit All"
            isAllCaps = false
            cornerRadius = dp(999)
            insetTop = 0; insetBottom = 0
            backgroundTintList = ColorStateList.valueOf(primaryColor)
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, dp(40), 1f).apply { marginEnd = dp(8) }
            setOnClickListener {
                lifecycleScope.launch {
                    val (seeded, found) = AppUpdateDiffWatcher.scanAndSeedAll(applicationContext)
                    Toast.makeText(
                        this@AppUpdaterActivity,
                        "Seeded $seeded baseline(s) · ${found.size} diff(s)",
                        Toast.LENGTH_SHORT
                    ).show()
                    renderSecurityTab()
                }
            }
        })
        diffBtns.addView(MaterialButton(this).apply {
            text = "Clear"
            isAllCaps = false
            cornerRadius = dp(999)
            insetTop = 0; insetBottom = 0
            backgroundTintList = ColorStateList.valueOf(containerColor)
            setTextColor(onContainerColor)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40))
            setOnClickListener {
                AppUpdateDiffWatcher.clearEvents(applicationContext)
                renderSecurityTab()
            }
        })
        dCol.addView(diffBtns)
        if (events.isEmpty()) {
            dCol.addView(TextView(this).apply {
                text = "No permission, cert, or component diffs recorded yet."
                textSize = 12f
                setTextColor(onSurfaceVar)
            })
        } else {
            events.take(15).forEach { ev ->
                dCol.addView(TextView(this).apply {
                    text = "[${ev.severity.label}] ${ev.appLabel} · ${ev.summaryLine()}"
                    textSize = 12f
                    setTextColor(
                        if (ev.severity.rank >= AppUpdateDiffWatcher.Severity.HIGH.rank) primaryLight else onSurfaceVar
                    )
                    setPadding(0, dp(5), 0, dp(5))
                    setOnClickListener { AppUpdateDiffWatcher.showDiffAuditDialog(this@AppUpdaterActivity, ev.packageName) }
                })
            }
        }
        diffCard.addView(dCol)
        contentContainer.addView(diffCard)

        val blockCard = makeCard(28)
        val bCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(16))
        }
        val threatCount = ThreatIntelRepository.getTotalLoadedDomains()
        bCol.addView(TextView(this).apply {
            text = "Danger Repo Blocklist"
            textSize = 15.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(primaryLight)
        })
        bCol.addView(TextView(this).apply {
            text = "${AppSourceRegistry.getActiveBlockedDomains().count { it.third }} repo patterns active · $threatCount Threat Intel domains"
            textSize = 12f
            setTextColor(onSurfaceVar)
            setPadding(0, dp(4), 0, dp(8))
        })
        bCol.addView(MaterialButton(this).apply {
            text = "Block Domain"
            isAllCaps = false
            cornerRadius = dp(999)
            insetTop = 0; insetBottom = 0
            backgroundTintList = ColorStateList.valueOf(containerColor)
            setTextColor(onContainerColor)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(40)).apply { bottomMargin = dp(6) }
            setOnClickListener {
                val input = EditText(this@AppUpdaterActivity).apply { hint = "bad-mirror.example" }
                MaterialAlertDialogBuilder(this@AppUpdaterActivity)
                    .setTitle("Block Dangerous Repository")
                    .setView(input)
                    .setPositiveButton("Block") { _, _ ->
                        AppSourceRegistry.addBlockedDomain(input.text?.toString().orEmpty())
                        renderSecurityTab()
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        })
        val defaults = AppSourceRegistry.DEFAULT_BLOCKED_REPO_PATTERNS.map { it.first }.toSet()
        AppSourceRegistry.getActiveBlockedDomains().forEach { (domain, reason, enabled) ->
            bCol.addView(makeSwitchRow(domain, reason, enabled) { checked ->
                if (domain in defaults) {
                    AppSourceRegistry.setDefaultBlockEnabled(domain, checked)
                } else if (!checked) {
                    AppSourceRegistry.removeCustomBlockedDomain(domain)
                    renderSecurityTab()
                }
            })
        }
        blockCard.addView(bCol)
        contentContainer.addView(blockCard)
    }

    // --- Shared Helpers ---

    private fun addSectionHeader(text: String) {
        contentContainer.addView(TextView(this).apply {
            this.text = text
            textSize = 12.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(primaryLight)
            setPadding(dp(6), dp(8), dp(6), dp(6))
        })
    }

    private fun makeSwitchRow(
        title: String,
        subtitle: String,
        checked: Boolean,
        onToggle: (Boolean) -> Unit
    ): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, dp(6))
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            }
        }
        col.addView(TextView(this).apply {
            text = title
            textSize = 13f
            setTextColor(onSurface)
        })
        col.addView(TextView(this).apply {
            text = subtitle
            textSize = 11f
            setTextColor(onSurfaceVar)
        })
        row.addView(col)
        row.addView(MaterialSwitch(this).apply {
            isChecked = checked
            setOnCheckedChangeListener { _, isChecked -> onToggle(isChecked) }
        })
        return row
    }

    private fun showAddSourceDialog() {
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(4))
        }
        val nameIn = EditText(this).apply { hint = "Source name" }
        val urlIn = EditText(this).apply { hint = "https://github.com/owner/repo" }
        wrap.addView(nameIn)
        wrap.addView(urlIn)

        MaterialAlertDialogBuilder(this)
            .setTitle("Add HTTPS Source")
            .setMessage("Screened against HTTPS policy, the danger-repository blocklist, and Threat Intel.")
            .setView(wrap)
            .setPositiveButton("Verify and Add") { _, _ ->
                val (ok, msg) = AppSourceRegistry.addCustomSource(
                    nameIn.text?.toString().orEmpty(),
                    urlIn.text?.toString().orEmpty()
                )
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                if (ok) {
                    refreshStatusSummary()
                    renderSourcesListOnly()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showExternalLookupDialog(queryOrPkg: String, isPackageName: Boolean) {
        val links = AppUpdaterEngine.buildExternalLookupLinks(queryOrPkg, isPackageName)
        val labels = links.map { it.first }.toTypedArray()
        MaterialAlertDialogBuilder(this)
            .setTitle("Find on Trusted Sites")
            .setItems(labels) { _, which -> openSafeUrl(links[which].second) }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun resolveAndInstallSource(src: AppSourceRegistry.AppSource) {
        progressBar.visibility = View.VISIBLE
        progressBar.isIndeterminate = true
        statusLineTv.text = "Finding latest APK for ${src.name}…"
        lifecycleScope.launch {
            val cand = AppUpdaterEngine.resolveSourceForInstall(applicationContext, src)
            if (cand == null || cand.downloadUrl.isNullOrBlank()) {
                progressBar.visibility = View.GONE
                refreshStatusSummary()
                MaterialAlertDialogBuilder(this@AppUpdaterActivity)
                    .setTitle(src.name)
                    .setMessage("No direct APK release asset was found automatically. You can open the upstream page to download it manually.")
                    .setPositiveButton("Open Repo") { _, _ -> openSafeUrl(src.url) }
                    .setNegativeButton("Close", null)
                    .show()
                return@launch
            }
            downloadAuditAndInstall(cand)
        }
    }

    private fun resolveAndInstallGitHubHit(hit: AppUpdaterEngine.DiscoveryHit) {
        progressBar.visibility = View.VISIBLE
        progressBar.isIndeterminate = true
        statusLineTv.text = "Checking releases for ${hit.title}…"
        lifecycleScope.launch {
            val cand = AppUpdaterEngine.resolveGitHubRepoForInstall(applicationContext, hit.title, hit.title.substringAfter('/'))
            if (cand == null || cand.downloadUrl.isNullOrBlank()) {
                progressBar.visibility = View.GONE
                refreshStatusSummary()
                Toast.makeText(this@AppUpdaterActivity, "No APK release found — opening repository", Toast.LENGTH_SHORT).show()
                openSafeUrl(hit.url)
                return@launch
            }
            downloadAuditAndInstall(cand)
        }
    }

    private fun downloadAuditAndInstall(cand: AppUpdaterEngine.UpdateCandidate) {
        val dlUrl = cand.downloadUrl ?: return
        progressBar.visibility = View.VISIBLE
        progressBar.isIndeterminate = true
        statusLineTv.text = "Downloading ${cand.appLabel}…"
        lifecycleScope.launch {
            val (file, err) = AppUpdaterEngine.downloadApk(
                context = applicationContext,
                downloadUrl = dlUrl,
                packageName = cand.packageName
            ) { bytes, total ->
                runOnUiThread {
                    if (total > 0L) {
                        progressBar.isIndeterminate = false
                        progressBar.max = 100
                        progressBar.progress = ((bytes * 100L) / total).toInt().coerceIn(0, 100)
                        val mbDone = bytes / (1024f * 1024f)
                        val mbTot = total / (1024f * 1024f)
                        statusLineTv.text = String.format(Locale.US, "Downloading %s… %.1f / %.1f MB", cand.appLabel, mbDone, mbTot)
                    } else {
                        val mbDone = bytes / (1024f * 1024f)
                        statusLineTv.text = String.format(Locale.US, "Downloading %s… %.1f MB", cand.appLabel, mbDone)
                    }
                }
            }
            if (file == null) {
                progressBar.visibility = View.GONE
                refreshStatusSummary()
                MaterialAlertDialogBuilder(this@AppUpdaterActivity)
                    .setTitle("Download Failed")
                    .setMessage(err ?: "Could not download APK from upstream source.")
                    .setPositiveButton("Open Release Page") { _, _ -> openSafeUrl(cand.sourceUrl) }
                    .setNegativeButton("Close", null)
                    .show()
                return@launch
            }
            progressBar.isIndeterminate = true
            statusLineTv.text = "Auditing ${cand.appLabel}…"
            val audit = AppUpdaterEngine.auditDownloadedApk(
                context = applicationContext,
                apkFile = file,
                expectedPackageName = cand.packageName,
                sourceUrl = dlUrl,
                expectedSha256 = cand.expectedSha256
            )
            progressBar.visibility = View.GONE
            refreshStatusSummary()
            showAuditResultDialog(cand.appLabel, file, audit)
        }
    }

    private fun showAuditResultDialog(label: String, apkFile: File, audit: AppUpdaterEngine.SecurityAuditResult) {
        val body = buildString {
            appendLine("Verdict: ${audit.verdict.label}")
            appendLine("Package: ${audit.apkPackageName.ifBlank { "Unknown" }}")
            appendLine("Version: ${audit.apkVersionName} (${audit.apkVersionCode})")
            appendLine("Target SDK: ${audit.apkTargetSdk}")
            appendLine("SHA-256: ${audit.fileSha256.take(28)}…")
            appendLine()
            audit.findings.forEach { appendLine("• $it") }
        }.trim()

        val builder = MaterialAlertDialogBuilder(this)
            .setTitle("Security Audit: $label")
            .setMessage(body)
            .setNegativeButton("Discard") { _, _ -> runCatching { apkFile.delete() } }

        val canInstall = audit.verdict != AppUpdaterEngine.AuditVerdict.BLOCKED ||
            (audit.certMismatch && !audit.blockedByDangerRepo)
        if (canInstall) {
            val installLabel = when {
                audit.verdict == AppUpdaterEngine.AuditVerdict.VERIFIED_SAFE ->
                    if (ShizukuShell.isAvailable()) "Install via Shizuku" else "Install APK"
                else -> "Install Anyway"
            }
            builder.setPositiveButton(installLabel) { _, _ ->
                progressBar.visibility = View.VISIBLE
                progressBar.isIndeterminate = true
                statusLineTv.text = "Installing $label…"
                lifecycleScope.launch {
                    val (ok, msg) = AppUpdaterEngine.installVerifiedApk(applicationContext, apkFile)
                    progressBar.visibility = View.GONE
                    refreshStatusSummary()
                    if (ok) {
                        Toast.makeText(this@AppUpdaterActivity, msg, Toast.LENGTH_LONG).show()
                        if (currentTab == Tab.UPDATES) runUpdateCheck()
                    } else {
                        MaterialAlertDialogBuilder(this@AppUpdaterActivity)
                            .setTitle("Install Failed")
                            .setMessage(msg)
                            .setPositiveButton("Android Installer") { _, _ ->
                                val launched = moe.shizuku.manager.apk.ShizukuPackageInstaller.launchAndroidSystemInstaller(
                                    this@AppUpdaterActivity,
                                    apkFile
                                )
                                if (!launched) {
                                    Toast.makeText(this@AppUpdaterActivity, "Could not open Android installer", Toast.LENGTH_SHORT).show()
                                }
                            }
                            .setNeutralButton("Open Shizuku Installer") { _, _ ->
                                startActivity(Intent(this@AppUpdaterActivity, moe.shizuku.manager.apk.ShizukuInstallerActivity::class.java))
                            }
                            .setNegativeButton("Close", null)
                            .show()
                    }
                }
            }
        } else {
            builder.setPositiveButton("Blocked", null)
        }
        builder.show()
    }

    private fun handleIncomingApkUri(uri: Uri) {
        lifecycleScope.launch {
            val tmpFile = File(cacheDir, "incoming_audit.apk")
            val copied = runCatching {
                contentResolver.openInputStream(uri)?.use { input ->
                    tmpFile.outputStream().use { output -> input.copyTo(output) }
                } != null
            }.getOrDefault(false)
            if (!copied) {
                Toast.makeText(this@AppUpdaterActivity, "Could not read APK", Toast.LENGTH_SHORT).show()
                return@launch
            }
            @Suppress("DEPRECATION")
            val pkg = runCatching { packageManager.getPackageArchiveInfo(tmpFile.absolutePath, 0)?.packageName }.getOrNull().orEmpty()
            val audit = AppUpdaterEngine.auditDownloadedApk(
                context = applicationContext,
                apkFile = tmpFile,
                expectedPackageName = pkg,
                sourceUrl = "https://local.device/incoming-apk",
                expectedSha256 = null
            )
            showAuditResultDialog(pkg.ifBlank { "Local APK" }, tmpFile, audit)
        }
    }

    private var recycleMenuItem: android.view.MenuItem? = null

    override fun onCreateOptionsMenu(menu: android.view.Menu): Boolean {
        recycleMenuItem = menu.add(0, 9001, 0, "Refresh & Recycle APKs").apply {
            setIcon(moe.shizuku.manager.R.drawable.ic_recycle_refresh_24)
            setShowAsAction(android.view.MenuItem.SHOW_AS_ACTION_ALWAYS)
        }
        return super.onCreateOptionsMenu(menu)
    }

    override fun onOptionsItemSelected(item: android.view.MenuItem): Boolean {
        if (item.itemId == 9001) {
            runRecycleAndScrape(switchToDiscover = true)
            return true
        }
        if (item.itemId == android.R.id.home) {
            finish()
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    /**
     * Simultaneously runs the background repository + blocklist scraper AND
     * recycles/shuffles the suggested APKs to install in Discover.
     */
    private fun runRecycleAndScrape(switchToDiscover: Boolean) {
        progressBar.visibility = View.VISIBLE
        progressBar.isIndeterminate = true
        statusLineTv.text = "Scraping repos & recycling APK suggestions…"
        recycleMenuItem?.isEnabled = false
        lifecycleScope.launch {
            val scrape = ObtainiumRepoImporter.runFullScrape(applicationContext)
            val recs = AppUpdaterEngine.getPersonalizedRecommendations(applicationContext).shuffled()
            val trending = AppUpdaterEngine.fetchTrendingNewApps(applicationContext).shuffled()
            lastRecommendations = recs
            trendingHits = trending
            progressBar.visibility = View.GONE
            recycleMenuItem?.isEnabled = true
            refreshStatusSummary()
            if (switchToDiscover) {
                currentTab = Tab.DISCOVER
            }
            renderCurrentTab()
            Toast.makeText(
                this@AppUpdaterActivity,
                "Recycled ${recs.size + trending.size} suggestions · ${scrape.summary}",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun showObtainiumImportDialog() {
        val input = makeRoundedInput("Paste Obtainium JSON export or https:// feed URL", "").apply {
            isSingleLine = false
            maxLines = 5
            minLines = 3
        }
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(4))
            addView(TextView(context).apply {
                text = "Paste an Obtainium export JSON to import apps immediately, or paste an HTTPS JSON feed URL to keep scraping automatically in the background."
                textSize = 12f
                setTextColor(onSurfaceVar)
                setPadding(0, 0, 0, dp(10))
            })
            addView(input)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Import Obtainium Repos")
            .setView(wrap)
            .setPositiveButton("Import") { _, _ ->
                val raw = input.text?.toString().orEmpty().trim()
                if (raw.isEmpty()) return@setPositiveButton
                if (raw.startsWith("https://", ignoreCase = true) && !raw.contains('{')) {
                    val (ok, msg) = ObtainiumRepoImporter.addFeedUrl(raw)
                    Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                    if (ok) runRecycleAndScrape(switchToDiscover = false)
                } else {
                    val (added, blocked) = ObtainiumRepoImporter.importObtainiumJson(raw)
                    Toast.makeText(
                        this,
                        "Imported $added Obtainium app(s) · Blocked $blocked unsafe",
                        Toast.LENGTH_LONG
                    ).show()
                    refreshStatusSummary()
                    if (currentTab == Tab.SOURCES) renderSourcesTab()
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun openSafeUrl(rawUrl: String) {
        val danger = AppSourceRegistry.checkUrlSafety(rawUrl)
        if (danger != null) {
            Toast.makeText(this, "Blocked unsafe URL: $danger", Toast.LENGTH_LONG).show()
            return
        }
        runCatching {
            startActivity(Intent(Intent.ACTION_VIEW, rawUrl.toUri()))
        }.onFailure {
            Toast.makeText(this, "No browser available", Toast.LENGTH_SHORT).show()
        }
    }
}
