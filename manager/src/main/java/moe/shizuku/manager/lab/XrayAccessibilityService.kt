package moe.shizuku.manager.lab

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.Build
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.delay
import moe.shizuku.manager.utils.ShizukuShell
import java.util.LinkedHashSet

/**
 * High-speed in-process AccessibilityService for Universal Screen X-Ray.
 *
 * Advantages over shell `uiautomator dump`:
 * - Reads `rootInActiveWindow` directly in ~5–20ms per viewport (vs ~1.5–2s per shell dump).
 * - Avoids `could not get idle state` contention with other active accessibility services.
 * - Detects browser URLs immediately for zero-scroll HTML fast-fetch.
 * - Scrolls via `ACTION_SCROLL_FORWARD`, deduplicates lines across the full scrollable page,
 *   and auto-returns back to the user's starting scroll position via `ACTION_SCROLL_BACKWARD`.
 */
class XrayAccessibilityService : AccessibilityService() {

    data class A11yCaptureOutput(
        val extractedTexts: List<String>,
        val treeSummary: String,
        val pagesScanned: Int,
        val foregroundPackage: String,
        val detectedUrl: String?
    )

    companion object {
        @Volatile
        var instance: XrayAccessibilityService? = null
            private set

        fun componentName(context: Context): String =
            ComponentName(context.packageName, XrayAccessibilityService::class.java.name).flattenToString()

        fun isConnected(): Boolean = instance != null

        fun isEnabled(context: Context): Boolean {
            if (instance != null) return true
            return runCatching {
                val expected = componentName(context)
                val enabled = Settings.Secure.getString(
                    context.contentResolver,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
                ).orEmpty()
                enabled.split(':').any { it.equals(expected, ignoreCase = true) }
            }.getOrDefault(false)
        }

        /**
         * Safely enables this AccessibilityService via Shizuku without disturbing any
         * other accessibility services already active on the device.
         */
        suspend fun enableViaShizuku(context: Context): Pair<Boolean, String> {
            val target = componentName(context)
            val current = ShizukuShell.exec(
                "settings get secure enabled_accessibility_services 2>/dev/null",
                timeoutMs = 4_000L
            ).stdout.trim().let { if (it == "null") "" else it }

            val parts = current.split(':').map { it.trim() }.filter { it.isNotEmpty() }.toMutableSet()
            parts.add(target)
            val merged = parts.joinToString(":")
            val res = ShizukuShell.exec(
                "settings put secure enabled_accessibility_services ${ShizukuShell.shellQuote(merged)} && " +
                    "settings put secure accessibility_enabled 1",
                timeoutMs = 5_000L
            )
            return if (res.isSuccess) {
                true to "Fast Accessibility X-Ray enabled"
            } else {
                false to (res.stderr.trim().ifBlank { "Could not enable Accessibility service" })
            }
        }

        fun openAccessibilitySettings(context: Context) {
            runCatching {
                context.startActivity(
                    Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onUnbind(intent: Intent?): Boolean {
        instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        instance = null
        super.onDestroy()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Intentionally zero-overhead during normal phone usage; only pulls trees on demand.
    }

    override fun onInterrupt() {
        // No persistent feedback loop to interrupt.
    }

    /**
     * Reads the active window tree once to inspect the current foreground package and
     * detect a website URL (if inside a browser), without scrolling.
     */
    fun peekForegroundAndUrl(): Pair<String, String?> {
        val root = runCatching { rootInActiveWindow }.getOrNull() ?: return "" to null
        return try {
            val pkg = runCatching { root.packageName?.toString().orEmpty() }.getOrDefault("")
            val url = runCatching { detectBrowserUrl(root, pkg) }.getOrNull()
            pkg to url
        } finally {
            recycleSafe(root)
        }
    }

    /**
     * Captures the active window via in-process Accessibility tree traversal.
     * When [scrollFullPage] is true, scrolls the largest scrollable container step-by-step
     * using `ACTION_SCROLL_FORWARD`, deduplicates content, and scrolls back to the start.
     */
    suspend fun capture(
        scrollFullPage: Boolean,
        maxScrollPages: Int = 16,
        skipOwnPackage: Boolean = true
    ): A11yCaptureOutput? {
        val initialRoot = runCatching { rootInActiveWindow }.getOrNull() ?: return null
        val initialPkg = runCatching { initialRoot.packageName?.toString().orEmpty() }.getOrDefault("")
        if (skipOwnPackage && initialPkg == packageName) {
            recycleSafe(initialRoot)
            return null
        }

        val detectedUrl = runCatching { detectBrowserUrl(initialRoot, initialPkg) }.getOrNull()
        val uniqueTexts = LinkedHashSet<String>()
        val treeBuilder = StringBuilder()
        var totalTreeNodes = 0
        var pagesScanned = 0
        var scrollsDone = 0
        var drySteps = 0
        val limit = if (scrollFullPage) maxScrollPages.coerceIn(1, 24) else 1

        try {
            for (page in 1..limit) {
                val root = if (page == 1) initialRoot else (runCatching { rootInActiveWindow }.getOrNull() ?: break)
                try {
                    val pkgNow = runCatching { root.packageName?.toString().orEmpty() }.getOrDefault("")
                    if (page > 1 && initialPkg.isNotBlank() && pkgNow.isNotBlank() && pkgNow != initialPkg) {
                        // User switched apps mid-capture — stop cleanly
                        break
                    }

                    pagesScanned++
                    val beforeCount = uniqueTexts.size
                    if (totalTreeNodes < 240) {
                        treeBuilder.appendLine("--- Page $page ---")
                    }
                    totalTreeNodes = runCatching {
                        collectTextsAndTree(
                            root = root,
                            uniqueTexts = uniqueTexts,
                            treeBuilder = treeBuilder,
                            nodeCountStart = totalTreeNodes,
                            maxTreeNodes = 240
                        )
                    }.getOrDefault(totalTreeNodes)

                    if (!scrollFullPage || page >= limit) break

                    val added = uniqueTexts.size - beforeCount
                    if (page > 1 && added == 0) {
                        drySteps++
                        if (drySteps >= 2) break
                    } else {
                        drySteps = 0
                    }

                    val scrollable = runCatching { findLargestScrollable(root, forward = true) }.getOrNull() ?: break
                    val didScroll = try {
                        runCatching { scrollable.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) }
                            .getOrDefault(false)
                    } finally {
                        if (scrollable !== root) recycleSafe(scrollable)
                    }
                    if (!didScroll) break
                    scrollsDone++
                    // Fast settle window for RecyclerView/LazyColumn/WebView binding
                    delay(190L)
                } finally {
                    if (page > 1) recycleSafe(root)
                }
            }

            // Auto-return back to the user's starting position
            if (scrollsDone > 0) {
                for (i in 0 until scrollsDone) {
                    val r = runCatching { rootInActiveWindow }.getOrNull() ?: break
                    try {
                        val backTarget = runCatching { findLargestScrollable(r, forward = false) }.getOrNull() ?: break
                        val ok = try {
                            runCatching { backTarget.performAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) }
                                .getOrDefault(false)
                        } finally {
                            if (backTarget !== r) recycleSafe(backTarget)
                        }
                        if (!ok) break
                    } finally {
                        recycleSafe(r)
                    }
                    delay(55L)
                }
            }
        } finally {
            recycleSafe(initialRoot)
        }

        if (uniqueTexts.isEmpty()) return null

        val header = buildString {
            val modeLabel = if (scrollFullPage) "Fast A11y Auto-Scroll + Return" else "Fast A11y Snapshot"
            appendLine("=== $modeLabel (${uniqueTexts.size} items · $pagesScanned page${if (pagesScanned == 1) "" else "s"}) ===")
            if (initialPkg.isNotBlank()) appendLine("Source App: $initialPkg")
            if (scrollsDone > 0) appendLine("Returned to starting scroll position ($scrollsDone step${if (scrollsDone == 1) "" else "s"}). ")
            appendLine()
            append(treeBuilder)
        }.trimEnd()

        return A11yCaptureOutput(
            extractedTexts = uniqueTexts.toList(),
            treeSummary = header,
            pagesScanned = pagesScanned,
            foregroundPackage = initialPkg,
            detectedUrl = detectedUrl
        )
    }

    private fun detectBrowserUrl(root: AccessibilityNodeInfo, pkg: String): String? {
        val isBrowser = XrayWebFetcher.isBrowserPackage(pkg)
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.add(root to 0)
        var visited = 0
        var fallbackUrl: String? = null

        while (queue.isNotEmpty() && visited < 180) {
            val (node, depth) = queue.removeFirst()
            visited++
            val rid = node.viewIdResourceName
            val textStr = node.text?.toString()

            if (!textStr.isNullOrBlank()) {
                if (XrayWebFetcher.isAddressBarViewId(rid)) {
                    val norm = XrayWebFetcher.normalizeUrl(textStr)
                    if (norm != null) {
                        drainAndRecycle(queue, root)
                        if (node !== root) recycleSafe(node)
                        return norm
                    }
                } else if (isBrowser && fallbackUrl == null && textStr.trim().startsWith("http", ignoreCase = true)) {
                    fallbackUrl = XrayWebFetcher.normalizeUrl(textStr)
                }
            }

            if (depth < 14) {
                val count = node.childCount
                for (i in 0 until count) {
                    val child = node.getChild(i) ?: continue
                    queue.add(child to (depth + 1))
                }
            }
            if (node !== root) recycleSafe(node)
        }
        return fallbackUrl
    }

    private fun findLargestScrollable(root: AccessibilityNodeInfo, forward: Boolean): AccessibilityNodeInfo? {
        val desiredAction = if (forward) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
        } else {
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        }
        var best: AccessibilityNodeInfo? = null
        var bestArea = 0L
        val rect = Rect()

        val stack = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        stack.add(root to 0)
        var visited = 0

        while (stack.isNotEmpty() && visited < 350) {
            val (node, depth) = stack.removeLast()
            visited++
            val supportsAction = node.actionList.any { it.id == desiredAction }
            val scrollable = node.isScrollable || supportsAction
            var keptAsBest = false

            if (scrollable && supportsAction) {
                node.getBoundsInScreen(rect)
                val w = rect.width().coerceAtLeast(0).toLong()
                val h = rect.height().coerceAtLeast(0).toLong()
                val area = w * h
                // Prefer vertically significant containers (avoid tiny horizontal carousels)
                val weightedArea = if (h >= w / 2) area * 2 else area
                if (weightedArea > bestArea) {
                    if (best != null && best !== root) recycleSafe(best)
                    best = node
                    bestArea = weightedArea
                    keptAsBest = true
                }
            }

            if (depth < 24) {
                val count = node.childCount
                for (i in 0 until count) {
                    val child = node.getChild(i) ?: continue
                    stack.add(child to (depth + 1))
                }
            }
            if (!keptAsBest && node !== root) recycleSafe(node)
        }
        return best
    }

    private fun collectTextsAndTree(
        root: AccessibilityNodeInfo,
        uniqueTexts: LinkedHashSet<String>,
        treeBuilder: StringBuilder,
        nodeCountStart: Int,
        maxTreeNodes: Int
    ): Int {
        var nodeCount = nodeCountStart
        val rect = Rect()
        val stack = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        stack.add(root to 0)
        var visited = 0

        while (stack.isNotEmpty() && visited < 1600) {
            val (node, depth) = stack.removeLast()
            visited++

            val txt = node.text?.toString()?.trim().orEmpty()
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            val hint = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                node.hintText?.toString()?.trim().orEmpty()
            } else ""
            val state = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                node.stateDescription?.toString()?.trim().orEmpty()
            } else ""

            if (txt.isNotEmpty()) uniqueTexts.add(txt)
            if (desc.isNotEmpty() && desc != txt) uniqueTexts.add(desc)
            if (hint.isNotEmpty() && hint != txt && hint != desc) uniqueTexts.add(hint)
            if (state.isNotEmpty() && state != txt) uniqueTexts.add(state)

            if (nodeCount < maxTreeNodes) {
                val rid = node.viewIdResourceName?.substringAfterLast('/').orEmpty()
                if (txt.isNotEmpty() || desc.isNotEmpty() || rid.isNotEmpty()) {
                    node.getBoundsInScreen(rect)
                    val cls = node.className?.toString()?.substringAfterLast('.').orEmpty()
                    nodeCount++
                    treeBuilder.append("• ").append(cls)
                    if (rid.isNotEmpty()) treeBuilder.append(" #").append(rid)
                    if (txt.isNotEmpty()) treeBuilder.append(" \"").append(txt.take(120)).append('"')
                    else if (desc.isNotEmpty()) treeBuilder.append(" [").append(desc.take(120)).append(']')
                    treeBuilder.append(" [").append(rect.left).append(',').append(rect.top)
                        .append("][").append(rect.right).append(',').append(rect.bottom).append(']')
                    treeBuilder.appendLine()
                }
            }

            if (depth < 40) {
                // Push children in reverse so pre-order traversal reads top-to-bottom naturally
                for (i in (node.childCount - 1) downTo 0) {
                    val child = node.getChild(i) ?: continue
                    stack.add(child to (depth + 1))
                }
            }
            if (node !== root) recycleSafe(node)
        }
        return nodeCount
    }

    private fun drainAndRecycle(queue: ArrayDeque<Pair<AccessibilityNodeInfo, Int>>, root: AccessibilityNodeInfo) {
        while (queue.isNotEmpty()) {
            val (n, _) = queue.removeFirst()
            if (n !== root) recycleSafe(n)
        }
    }

    private fun recycleSafe(node: AccessibilityNodeInfo) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            @Suppress("DEPRECATION")
            runCatching { node.recycle() }
        }
    }
}
