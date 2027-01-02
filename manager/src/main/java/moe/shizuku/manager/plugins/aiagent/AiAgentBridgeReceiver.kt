package moe.shizuku.manager.plugins.aiagent

import android.content.Context
import android.content.Intent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import moe.shizuku.manager.receiver.AuthenticatedReceiver

/**
 * Authenticated broadcast endpoint (`${applicationId}.AI_AGENT_EXEC`) so on-device AI apps,
 * Termux/local LLM agents, or Tasker can execute Shizuku Xtra capabilities on any Android version
 * using the user's Shizuku auth token (`auth` extra) and a `command` extra.
 */
class AiAgentBridgeReceiver : AuthenticatedReceiver() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onAuthenticated(context: Context, intent: Intent) {
        if (!AiAgentBridgeEngine.isBridgeActive()) return
        val command = intent.getStringExtra("command")?.trim().orEmpty()
        if (command.isEmpty()) return

        val pending = goAsync()
        scope.launch {
            try {
                AiAgentBridgeEngine.executeNaturalCommand(
                    context = context.applicationContext,
                    rawPrompt = command,
                    source = "Local Bridge Intent"
                )
            } finally {
                runCatching { pending.finish() }
            }
        }
    }
}
