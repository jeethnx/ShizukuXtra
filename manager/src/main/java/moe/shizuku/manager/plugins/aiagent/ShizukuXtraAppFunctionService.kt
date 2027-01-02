package moe.shizuku.manager.plugins.aiagent

import android.app.appfunctions.AppFunctionException
import android.app.appfunctions.AppFunctionService
import android.app.appfunctions.ExecuteAppFunctionRequest
import android.app.appfunctions.ExecuteAppFunctionResponse
import android.app.appsearch.GenericDocument
import android.content.pm.SigningInfo
import android.os.Bundle
import android.os.CancellationSignal
import android.os.OutcomeReceiver
import androidx.annotation.RequiresApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Android 16+ platform [AppFunctionService] implementation exposing 16 Shizuku Xtra capabilities
 * to Google Gemini and on-device system AI agents when the AI Agent Bridge plugin is active.
 */
@RequiresApi(36)
class ShizukuXtraAppFunctionService : AppFunctionService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onExecuteFunction(
        request: ExecuteAppFunctionRequest,
        callingPackage: String,
        callingPackageSigningInfo: SigningInfo,
        cancellationSignal: CancellationSignal,
        callback: OutcomeReceiver<ExecuteAppFunctionResponse, AppFunctionException>
    ) {
        if (!AiAgentBridgeEngine.isBridgeActive()) {
            callback.onError(
                AppFunctionException(
                    AppFunctionException.ERROR_DISABLED,
                    "AI Agent Bridge plugin is not installed or is currently disabled in Shizuku Xtra Settings."
                )
            )
            return
        }

        val job = serviceScope.launch {
            try {
                val fnId = request.functionIdentifier.substringAfterLast('#')
                val params = request.parameters
                val response = dispatchFunction(fnId, params)
                callback.onResult(response)
            } catch (e: AppFunctionException) {
                callback.onError(e)
            } catch (e: Throwable) {
                callback.onError(
                    AppFunctionException(
                        AppFunctionException.ERROR_APP_UNKNOWN_ERROR,
                        e.message ?: "AppFunction execution failed"
                    )
                )
            }
        }
        cancellationSignal.setOnCancelListener {
            job.cancel()
            callback.onError(AppFunctionException(AppFunctionException.ERROR_CANCELLED, "Cancelled"))
        }
    }

    private suspend fun dispatchFunction(
        fnId: String,
        params: GenericDocument
    ): ExecuteAppFunctionResponse {
        return when (fnId) {
            "getShizukuStatus" -> {
                val st = AiAgentBridgeEngine.inspectStatus(applicationContext, source = "Gemini AppFunctions")
                val payload = GenericDocument.Builder<GenericDocument.Builder<*>>("", "status", "ShizukuStatusSnapshot")
                    .setPropertyBoolean("isRunning", st.isRunning)
                    .setPropertyLong("uid", st.uid.toLong())
                    .setPropertyString("privilegeLevel", st.privilegeLevel)
                    .setPropertyString("deviceLabel", st.deviceLabel)
                    .setPropertyLong("activeOverridesCount", st.activeOverridesCount.toLong())
                    .setPropertyLong("lastHealthScore", st.lastHealthScore.toLong())
                    .setPropertyString("summary", st.summary)
                    .build()
                val extras = Bundle().apply {
                    st.setupOrPairingIntent?.let { putParcelable("setupOrPairingIntent", it) }
                }
                wrapResponse(payload, extras)
            }

            "startShizuku" -> {
                if (!AiAgentBridgeEngine.isModuleControlAllowed()) {
                    throw AppFunctionException(AppFunctionException.ERROR_DENIED, "Module control is disabled in AI Agent Bridge settings.")
                }
                val res = AiAgentBridgeEngine.startShizukuService(applicationContext, source = "Gemini AppFunctions")
                val payload = GenericDocument.Builder<GenericDocument.Builder<*>>("", "startShizuku", "ModuleControlSnapshot")
                    .setPropertyString("module", res.module)
                    .setPropertyString("action", res.action)
                    .setPropertyBoolean("success", res.success)
                    .setPropertyString("message", res.message)
                    .build()
                val extras = Bundle().apply {
                    AiAgentBridgeEngine.createModulePendingIntent(applicationContext, "home")?.let {
                        putParcelable("homeIntent", it)
                    }
                }
                wrapResponse(payload, extras)
            }

            "stopShizuku" -> {
                if (!AiAgentBridgeEngine.isModuleControlAllowed()) {
                    throw AppFunctionException(AppFunctionException.ERROR_DENIED, "Module control is disabled in AI Agent Bridge settings.")
                }
                val res = AiAgentBridgeEngine.stopShizukuService(source = "Gemini AppFunctions")
                val payload = GenericDocument.Builder<GenericDocument.Builder<*>>("", "stopShizuku", "ModuleControlSnapshot")
                    .setPropertyString("module", res.module)
                    .setPropertyString("action", res.action)
                    .setPropertyBoolean("success", res.success)
                    .setPropertyString("message", res.message)
                    .build()
                wrapResponse(payload)
            }

            "pairShizuku" -> {
                if (!AiAgentBridgeEngine.isScreenOpenAllowed()) {
                    throw AppFunctionException(AppFunctionException.ERROR_DENIED, "Live screen navigation is disabled in AI Agent Bridge settings.")
                }
                val (msg, pi) = AiAgentBridgeEngine.preparePairingFlow(applicationContext, source = "Gemini AppFunctions")
                val payload = GenericDocument.Builder<GenericDocument.Builder<*>>("", "pairShizuku", "ModuleScreenLaunchResult")
                    .setPropertyString("screenTitle", "Wireless ADB Pairing")
                    .setPropertyString("message", msg)
                    .build()
                val extras = Bundle().apply {
                    if (pi != null) putParcelable("launchIntent", pi)
                }
                wrapResponse(payload, extras)
            }

            "runTerminalCommand" -> {
                if (!AiAgentBridgeEngine.isTerminalAllowed()) {
                    throw AppFunctionException(
                        AppFunctionException.ERROR_DENIED,
                        "Privileged Terminal execution is OFF. Enable 'Privileged Terminal (Opt-In)' in AI Agent Bridge."
                    )
                }
                val cmd = params.getPropertyString("command").orEmpty().trim()
                if (cmd.isEmpty()) {
                    throw AppFunctionException(AppFunctionException.ERROR_INVALID_ARGUMENT, "command must not be blank.")
                }
                val res = AiAgentBridgeEngine.runTerminalCommand(cmd, source = "Gemini AppFunctions")
                val payload = GenericDocument.Builder<GenericDocument.Builder<*>>("", "terminal", "TerminalExecSnapshot")
                    .setPropertyBoolean("success", res.success)
                    .setPropertyLong("exitCode", res.exitCode.toLong())
                    .setPropertyString("output", res.output)
                    .build()
                wrapResponse(payload)
            }

            "runSystemDiagnostics" -> {
                if (!AiAgentBridgeEngine.isDiagnosticsAllowed()) {
                    throw AppFunctionException(AppFunctionException.ERROR_DENIED, "Diagnostics access is disabled in AI Agent Bridge settings.")
                }
                val autoFix = params.getPropertyBoolean("autoFix")
                val diag = AiAgentBridgeEngine.runDiagnostics(applicationContext, autoFix = autoFix, source = "Gemini AppFunctions")
                val payload = GenericDocument.Builder<GenericDocument.Builder<*>>("", "diagnostics", "SystemDiagnosticsSnapshot")
                    .setPropertyLong("score", diag.score.toLong())
                    .setPropertyLong("healthyDomains", diag.healthyDomains.toLong())
                    .setPropertyLong("totalDomains", diag.totalDomains.toLong())
                    .setPropertyLong("autoFixedCount", diag.autoFixedCount.toLong())
                    .setPropertyLong("heapUsedMb", diag.heapUsedMb.toLong())
                    .setPropertyLong("unresolvedCrashes", diag.unresolvedCrashes.toLong())
                    .setPropertyString("issues", *diag.issues.toTypedArray())
                    .setPropertyString("summary", diag.summary)
                    .build()
                wrapResponse(payload)
            }

            "getDeviceTelemetry" -> {
                if (!AiAgentBridgeEngine.isDiagnosticsAllowed()) {
                    throw AppFunctionException(AppFunctionException.ERROR_DENIED, "Telemetry access is disabled in AI Agent Bridge settings.")
                }
                val tel = AiAgentBridgeEngine.collectTelemetry(applicationContext, source = "Gemini AppFunctions")
                val payload = GenericDocument.Builder<GenericDocument.Builder<*>>("", "telemetry", "DeviceTelemetrySnapshot")
                    .setPropertyString("deviceModel", tel.deviceModel)
                    .setPropertyString("romBadge", tel.romBadge)
                    .setPropertyString("androidVersion", tel.androidVersion)
                    .setPropertyString("batterySummary", tel.batterySummary)
                    .setPropertyLong("totalMetricsCollected", tel.totalMetricsCollected.toLong())
                    .setPropertyString("keyMetrics", *tel.keyMetrics.toTypedArray())
                    .setPropertyString("summary", tel.summary)
                    .build()
                wrapResponse(payload)
            }

            "getRecentDiagnosticsLogs" -> {
                if (!AiAgentBridgeEngine.isDiagnosticsAllowed()) {
                    throw AppFunctionException(AppFunctionException.ERROR_DENIED, "Diagnostic log access is disabled in AI Agent Bridge settings.")
                }
                val requested = params.getPropertyLong("maxEntries").toInt()
                val limit = if (requested <= 0) 20 else requested.coerceIn(1, 50)
                val logs = AiAgentBridgeEngine.readRecentLogs(limit, source = "Gemini AppFunctions")
                val payload = GenericDocument.Builder<GenericDocument.Builder<*>>("", "logs", "DiagnosticsLogSnapshot")
                    .setPropertyLong("entryCount", logs.entryCount.toLong())
                    .setPropertyString("entries", *logs.entries.toTypedArray())
                    .build()
                wrapResponse(payload)
            }

            "listAutomations" -> {
                if (!AiAgentBridgeEngine.isAutomationsAllowed()) {
                    throw AppFunctionException(AppFunctionException.ERROR_DENIED, "Automation access is disabled in AI Agent Bridge settings.")
                }
                val list = AiAgentBridgeEngine.listAutomations(applicationContext, source = "Gemini AppFunctions")
                val items = list.map { "${it.id} | ${it.name} (${it.trigger}) — ${it.description}" }
                val payload = GenericDocument.Builder<GenericDocument.Builder<*>>("", "automations", "AutomationListSnapshot")
                    .setPropertyLong("count", list.size.toLong())
                    .setPropertyString("automations", *items.toTypedArray())
                    .build()
                wrapResponse(payload)
            }

            "runAutomation" -> {
                if (!AiAgentBridgeEngine.isAutomationsAllowed()) {
                    throw AppFunctionException(AppFunctionException.ERROR_DENIED, "Automation execution is disabled in AI Agent Bridge settings.")
                }
                val target = params.getPropertyString("ruleIdOrName").orEmpty().trim()
                if (target.isEmpty()) {
                    throw AppFunctionException(AppFunctionException.ERROR_INVALID_ARGUMENT, "ruleIdOrName must not be blank.")
                }
                val res = AiAgentBridgeEngine.runAutomation(applicationContext, target, source = "Gemini AppFunctions")
                    ?: throw AppFunctionException(AppFunctionException.ERROR_INVALID_ARGUMENT, "No automation matches '$target'.")
                val payload = GenericDocument.Builder<GenericDocument.Builder<*>>("", "automationRun", "AutomationRunSnapshot")
                    .setPropertyString("id", res.id)
                    .setPropertyString("name", res.name)
                    .setPropertyBoolean("success", res.success)
                    .setPropertyLong("exitCode", res.exitCode.toLong())
                    .setPropertyString("output", res.output)
                    .build()
                wrapResponse(payload)
            }

            "listModules" -> {
                val mods = AiAgentBridgeEngine.listAllModules(source = "Gemini AppFunctions")
                val payload = GenericDocument.Builder<GenericDocument.Builder<*>>("", "modules", "ModuleCatalogSnapshot")
                    .setPropertyLong("count", mods.size.toLong())
                    .setPropertyString("modules", *mods.toTypedArray())
                    .build()
                wrapResponse(payload)
            }

            "controlModule" -> {
                if (!AiAgentBridgeEngine.isModuleControlAllowed()) {
                    throw AppFunctionException(AppFunctionException.ERROR_DENIED, "Module control is disabled in AI Agent Bridge settings.")
                }
                val module = params.getPropertyString("module").orEmpty().trim()
                val action = params.getPropertyString("action").orEmpty().trim()
                if (module.isEmpty() || action.isEmpty()) {
                    throw AppFunctionException(AppFunctionException.ERROR_INVALID_ARGUMENT, "Both module and action must be non-empty.")
                }
                val res = AiAgentBridgeEngine.controlModule(applicationContext, module, action, source = "Gemini AppFunctions")
                val payload = GenericDocument.Builder<GenericDocument.Builder<*>>("", "moduleControl", "ModuleControlSnapshot")
                    .setPropertyString("module", res.module)
                    .setPropertyString("action", res.action)
                    .setPropertyBoolean("success", res.success)
                    .setPropertyString("message", res.message)
                    .build()
                wrapResponse(payload)
            }

            "manageApp" -> {
                if (!AiAgentBridgeEngine.isModuleControlAllowed()) {
                    throw AppFunctionException(AppFunctionException.ERROR_DENIED, "Module control is disabled in AI Agent Bridge settings.")
                }
                val pkg = params.getPropertyString("packageName").orEmpty().trim()
                val action = params.getPropertyString("action").orEmpty().trim()
                if (pkg.isEmpty() || action.isEmpty()) {
                    throw AppFunctionException(AppFunctionException.ERROR_INVALID_ARGUMENT, "Both packageName and action must be non-empty.")
                }
                val res = AiAgentBridgeEngine.manageApp(applicationContext, pkg, action, source = "Gemini AppFunctions")
                val payload = GenericDocument.Builder<GenericDocument.Builder<*>>("", "manageApp", "ModuleControlSnapshot")
                    .setPropertyString("module", res.module)
                    .setPropertyString("action", res.action)
                    .setPropertyBoolean("success", res.success)
                    .setPropertyString("message", res.message)
                    .build()
                wrapResponse(payload)
            }

            "runScreenXray" -> {
                if (!AiAgentBridgeEngine.isDiagnosticsAllowed()) {
                    throw AppFunctionException(AppFunctionException.ERROR_DENIED, "Diagnostics access is disabled in AI Agent Bridge settings.")
                }
                val (ok, body) = AiAgentBridgeEngine.runScreenXrayCapture(source = "Gemini AppFunctions")
                val payload = GenericDocument.Builder<GenericDocument.Builder<*>>("", "screenXray", "ScreenXraySnapshot")
                    .setPropertyBoolean("success", ok)
                    .setPropertyString("content", body.take(3000))
                    .build()
                wrapResponse(payload)
            }

            "cleanStorageCaches" -> {
                if (!AiAgentBridgeEngine.isModuleControlAllowed()) {
                    throw AppFunctionException(AppFunctionException.ERROR_DENIED, "Module control is disabled in AI Agent Bridge settings.")
                }
                val res = AiAgentBridgeEngine.cleanStorageCaches(source = "Gemini AppFunctions")
                val payload = GenericDocument.Builder<GenericDocument.Builder<*>>("", "cleanCaches", "ModuleControlSnapshot")
                    .setPropertyString("module", res.module)
                    .setPropertyString("action", res.action)
                    .setPropertyBoolean("success", res.success)
                    .setPropertyString("message", res.message)
                    .build()
                wrapResponse(payload)
            }

            "openModuleScreen" -> {
                if (!AiAgentBridgeEngine.isScreenOpenAllowed()) {
                    throw AppFunctionException(AppFunctionException.ERROR_DENIED, "Live screen navigation is disabled in AI Agent Bridge settings.")
                }
                val target = params.getPropertyString("target").orEmpty().trim()
                val resolved = AiAgentBridgeEngine.resolveModuleActivityClass(target)
                    ?: throw AppFunctionException(AppFunctionException.ERROR_INVALID_ARGUMENT, "Unknown screen target '$target'.")
                val pi = AiAgentBridgeEngine.createModulePendingIntent(applicationContext, target)
                    ?: throw AppFunctionException(AppFunctionException.ERROR_APP_UNKNOWN_ERROR, "Could not build launch intent for '$target'.")
                AiAgentBridgeEngine.recordAudit("Gemini AppFunctions", "openModuleScreen($target)", "Prepared launch for ${resolved.first}", true)
                val payload = GenericDocument.Builder<GenericDocument.Builder<*>>("", "screenLaunch", "ModuleScreenLaunchResult")
                    .setPropertyString("screenTitle", resolved.first)
                    .setPropertyString("target", target)
                    .build()
                val extras = Bundle().apply { putParcelable("launchIntent", pi) }
                wrapResponse(payload, extras)
            }

            else -> throw AppFunctionException(
                AppFunctionException.ERROR_FUNCTION_NOT_FOUND,
                "Unknown AppFunction identifier: $fnId"
            )
        }
    }

    private fun wrapResponse(
        returnDocument: GenericDocument,
        extras: Bundle = Bundle.EMPTY
    ): ExecuteAppFunctionResponse {
        val resultDoc = GenericDocument.Builder<GenericDocument.Builder<*>>("", "result", "AppFunctionResult")
            .setPropertyDocument(ExecuteAppFunctionResponse.PROPERTY_RETURN_VALUE, returnDocument)
            .build()
        return ExecuteAppFunctionResponse(resultDoc, extras)
    }
}
