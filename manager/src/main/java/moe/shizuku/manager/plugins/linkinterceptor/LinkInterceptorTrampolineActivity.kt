package moe.shizuku.manager.plugins.linkinterceptor

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.launch

/**
 * Lightweight transparent trampoline for incoming VIEW (http/https) and SEND (shared URL) intents:
 * - In Silent Toast mode (default): cleans trackers, screens Threat Intel, flashes a concise toast,
 *   and forwards straight to the user's real browser with zero extra taps.
 * - If a Threat Intel / phishing / malware domain is detected (or Always-Inspect mode is enabled):
 *   pauses and presents a Material 3 inspection / warning dialog before opening anything.
 */
class LinkInterceptorTrampolineActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val incomingUrl = when (intent?.action) {
            Intent.ACTION_VIEW -> intent.dataString
            Intent.ACTION_SEND -> LinkInterceptorEngine.extractUrlFromText(
                intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
            )
            else -> intent?.dataString
        }

        if (incomingUrl.isNullOrBlank()) {
            Toast.makeText(this, "No valid link found", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        // Never run Xtra interceptor UI in Standard Shizuku mode
        if (moe.shizuku.manager.app.AppExperienceController.isEffectiveStandardMode()) {
            LinkInterceptorEngine.forwardToBrowser(this, incomingUrl)
            finish()
            return
        }

        lifecycleScope.launch {
            val result = LinkInterceptorEngine.processUrl(incomingUrl, recordHistory = true)

            val shouldBlock = result.verdict == LinkInterceptorEngine.LinkVerdict.DANGER &&
                LinkInterceptorEngine.isBlockThreats()

            if (shouldBlock) {
                showThreatWarningDialog(result)
            } else if (LinkInterceptorEngine.isSilentToastMode()) {
                val browserName = LinkInterceptorEngine.forwardToBrowser(this@LinkInterceptorTrampolineActivity, result.cleanedUrl)
                val toastMsg = buildString {
                    when {
                        result.strippedParams.isNotEmpty() ->
                            append("Cleaned ${result.strippedParams.size} tracker(s)")
                        result.redirectHops.size > 1 ->
                            append("Unwrapped ${result.redirectHops.size - 1} redirect(s)")
                        else ->
                            append("Clean link")
                    }
                    if (browserName != null) append(" · Opening in $browserName")
                }
                Toast.makeText(applicationContext, toastMsg, Toast.LENGTH_SHORT).show()
                finish()
            } else {
                showInspectDialog(result)
            }
        }
    }

    private fun showThreatWarningDialog(result: LinkInterceptorEngine.ProcessedLink) {
        val body = buildString {
            appendLine("Destination: ${result.finalHost.ifBlank { result.cleanedUrl }}")
            appendLine("Warning: ${result.verdictReason}")
            if (result.redirectHops.size > 1) {
                appendLine()
                appendLine("Redirect chain (${result.redirectHops.size} hops):")
                result.redirectHops.forEachIndexed { idx, hop ->
                    appendLine("${idx + 1}. $hop")
                }
            }
            appendLine()
            appendLine("Clean URL:")
            append(result.cleanedUrl)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Suspicious Link Blocked")
            .setMessage(body)
            .setNegativeButton("Cancel (Safe)") { _, _ -> finish() }
            .setNeutralButton("Inspect") { _, _ ->
                LinkInterceptorActivity.openWithUrl(this, result.originalUrl)
                finish()
            }
            .setPositiveButton("Open Anyway") { _, _ ->
                LinkInterceptorEngine.forwardToBrowser(this, result.cleanedUrl)
                finish()
            }
            .setOnCancelListener { finish() }
            .show()
    }

    private fun showInspectDialog(result: LinkInterceptorEngine.ProcessedLink) {
        val body = buildString {
            appendLine("Verdict: ${result.verdict.label}")
            appendLine(result.verdictReason)
            if (result.strippedParams.isNotEmpty()) {
                appendLine()
                appendLine("Stripped: ${result.strippedParams.joinToString(", ")}")
            }
            if (result.redirectHops.size > 1) {
                appendLine("Unwrapped ${result.redirectHops.size - 1} redirect hop(s)")
            }
            appendLine()
            append(result.cleanedUrl)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Link Interceptor")
            .setMessage(body)
            .setPositiveButton("Open Clean") { _, _ ->
                LinkInterceptorEngine.forwardToBrowser(this, result.cleanedUrl)
                finish()
            }
            .setNeutralButton("Copy Clean") { _, _ ->
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("Clean URL", result.cleanedUrl))
                Toast.makeText(applicationContext, "Copied clean URL", Toast.LENGTH_SHORT).show()
                finish()
            }
            .setNegativeButton("Cancel") { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .show()
    }
}
