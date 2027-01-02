package moe.shizuku.manager.plugins.aiagent

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Lightweight trampoline for Google Assistant & Gemini App Actions (`shortcuts.xml` + `shizukuxtra://agent`).
 * Allows users to say or type commands in Google / Gemini like:
 * - "Start Shizuku in Shizuku Xtra"
 * - "Pair Shizuku in Shizuku Xtra"
 * - "Stop Shizuku in Shizuku Xtra"
 * - "Open diagnostics / automations / terminal in Shizuku Xtra"
 */
class AiAgentVoiceTrampolineActivity : AppCompatActivity() {

    companion object {
        // Application-lifetime scope so short voice/intent actions complete cleanly even after finish()
        private val trampolineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    }

    private inline fun <T> safeAction(block: () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val appCtx = applicationContext
        if (!AiAgentBridgeEngine.isBridgeActive()) {
            Toast.makeText(
                appCtx,
                "Install & enable AI Agent Bridge in Settings → Plugins first",
                Toast.LENGTH_LONG
            ).show()
            finish()
            return
        }

        val uri = intent?.data
        val feature = intent?.getStringExtra("feature")
            ?: uri?.getQueryParameter("feature")
            ?: uri?.getQueryParameter("cmd")
            ?: uri?.lastPathSegment
            ?: ""

        val clean = feature.trim().lowercase()
        when {
            clean.isEmpty() || clean == "agent" || clean == "console" -> {
                startActivity(Intent(this, AiAgentBridgeActivity::class.java))
                finish()
            }
            clean == "start" || clean == "start_shizuku" || clean == "start shizuku" -> {
                finish()
                trampolineScope.launch {
                    val res = safeAction {
                        AiAgentBridgeEngine.startShizukuService(appCtx, source = "Google / Gemini")
                    }
                    Toast.makeText(
                        appCtx,
                        res?.message ?: "Could not start Shizuku",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
            clean == "stop" || clean == "stop_shizuku" || clean == "stop shizuku" -> {
                finish()
                trampolineScope.launch {
                    val res = safeAction {
                        AiAgentBridgeEngine.stopShizukuService(source = "Google / Gemini")
                    }
                    Toast.makeText(
                        appCtx,
                        res?.message ?: "Could not stop Shizuku",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
            clean == "pair" || clean == "pair_shizuku" || clean == "pair shizuku" -> {
                val (_, pi) = AiAgentBridgeEngine.preparePairingFlow(appCtx, source = "Google / Gemini")
                runCatching { pi?.send() }
                finish()
            }
            clean == "autofix" || clean == "auto_fix" || clean == "heal" -> {
                Toast.makeText(appCtx, "Running Shizuku Xtra Health Auto-Fix…", Toast.LENGTH_SHORT).show()
                finish()
                trampolineScope.launch {
                    val diag = safeAction {
                        AiAgentBridgeEngine.runDiagnostics(appCtx, autoFix = true, source = "Google / Gemini")
                    }
                    Toast.makeText(
                        appCtx,
                        diag?.summary ?: "Health Auto-Fix failed",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
            else -> {
                val resolved = AiAgentBridgeEngine.resolveModuleActivityClass(clean.replace(' ', '_'))
                if (resolved != null && AiAgentBridgeEngine.isScreenOpenAllowed()) {
                    AiAgentBridgeEngine.recordAudit("Google / Gemini", "openModuleScreen($clean)", "Opened ${resolved.first}", true)
                    runCatching {
                        startActivity(
                            Intent(this, resolved.second).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                        )
                    }
                    finish()
                } else {
                    finish()
                    trampolineScope.launch {
                        val res = safeAction {
                            AiAgentBridgeEngine.executeNaturalCommand(appCtx, feature, source = "Google / Gemini")
                        }
                        val msg = if (res != null) "${res.title}: ${res.output.take(140)}" else "AI command failed"
                        Toast.makeText(appCtx, msg, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }
}
