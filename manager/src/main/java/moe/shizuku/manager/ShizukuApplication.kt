package moe.shizuku.manager

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.util.Log
import androidx.appcompat.app.AppCompatDelegate
import com.topjohnwu.superuser.Shell
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import moe.shizuku.manager.automation.AutomationEngine
import moe.shizuku.manager.automation.AutomationWorker
import moe.shizuku.manager.firewall.FirewallManager
import moe.shizuku.manager.freezer.AppFreezerManager
import moe.shizuku.manager.health.AppLogSentinel
import moe.shizuku.manager.health.CrashWatchdog
import moe.shizuku.manager.health.HealthCheckWorker
import moe.shizuku.manager.ktx.logd
import moe.shizuku.manager.service.WatchdogService
import moe.shizuku.manager.tools.PrivilegeEscalator
import moe.shizuku.manager.utils.ShizukuStateMachine
import org.lsposed.hiddenapibypass.HiddenApiBypass
import rikka.core.util.BuildUtils.atLeast30
import rikka.material.app.LocaleDelegate
import java.util.concurrent.atomic.AtomicBoolean

class ShizukuApplication : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val postConnectRunning = AtomicBoolean(false)

    companion object {

        init {
            logd("ShizukuApplication", "init")

            Shell.setDefaultBuilder(Shell.Builder.create().setFlags(Shell.FLAG_REDIRECT_STDERR))
            if (Build.VERSION.SDK_INT >= 28) {
                HiddenApiBypass.setHiddenApiExemptions("")
            }
            if (atLeast30) {
                System.loadLibrary("adb")
            }
        }

        lateinit var application: ShizukuApplication
            private set

        lateinit var appContext: Context
            private set

    }

    private fun init(context: Context) {
        ShizukuSettings.initialize(context)
        moe.shizuku.manager.about.AboutActivity.recordAppBoot()
        LocaleDelegate.defaultLocale = ShizukuSettings.getLocale()
        AppCompatDelegate.setDefaultNightMode(ShizukuSettings.getNightMode())

        // Defer launcher icon <activity-alias> swaps until the app enters background so
        // picking a theme or icon NEVER closes the app while the user is inside it,
        // and pause AppLogSentinel loops in background to prevent battery drain & heat.
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            private var startedCount = 0
            override fun onActivityStarted(activity: android.app.Activity) {
                startedCount++
                if (startedCount == 1) {
                    moe.shizuku.manager.app.AppExperienceController.onAppForegrounded()
                    if (!ShizukuSettings.isEmergencyKillSwitchActive()) {
                        AppLogSentinel.setAppInForeground(appContext, true)
                    }
                }
            }
            override fun onActivityStopped(activity: android.app.Activity) {
                startedCount = (startedCount - 1).coerceAtLeast(0)
                if (startedCount == 0 && !activity.isChangingConfigurations) {
                    moe.shizuku.manager.app.AppExperienceController.onAppBackgrounded()
                    AppLogSentinel.setAppInForeground(appContext, false)
                    // Run synchronously (only touches 2 changed aliases) so Samsung One UI never drops the swap
                    runCatching {
                        moe.shizuku.manager.settings.AppIconManager.applyPendingIconIfNeeded(appContext)
                    }
                }
            }
            override fun onActivityCreated(activity: android.app.Activity, savedInstanceState: android.os.Bundle?) {
                moe.shizuku.manager.app.AppFontHelper.registerActivity(activity)
            }
            override fun onActivityResumed(activity: android.app.Activity) {
                moe.shizuku.manager.app.AppFontHelper.applyToActivity(activity)
            }
            override fun onActivityPaused(activity: android.app.Activity) = Unit
            override fun onActivitySaveInstanceState(activity: android.app.Activity, outState: android.os.Bundle) = Unit
            override fun onActivityDestroyed(activity: android.app.Activity) {
                moe.shizuku.manager.app.AppFontHelper.unregisterActivity(activity)
            }
        })

        if (!ShizukuSettings.isEmergencyKillSwitchActive()) {
            if (ShizukuSettings.getWatchdog()) WatchdogService.start(context)
            moe.shizuku.manager.authority.AuthorityEngine.markBootScanPending()
            // Flush any queued launcher icon swap on cold start so Samsung One UI never leaves it pending
            runCatching {
                moe.shizuku.manager.settings.AppIconManager.applyPendingIconIfNeeded(appContext)
            }
            // Defer WorkManager DB sync & boot pre-scan off the main thread for fast, cool cold start
            appScope.launch {
                runCatching { HealthCheckWorker.syncSchedule(appContext) }
                runCatching { AutomationWorker.syncSchedule(appContext) }
                runCatching { moe.shizuku.manager.cloner.SpaceDisguiseNotificationManager.restoreAllActiveDisguises(appContext) }
                runCatching { moe.shizuku.manager.protection.ThreatFeedSyncWorker.syncSchedule(appContext) }
                runCatching { moe.shizuku.manager.updater.RepoAutoScraperWorker.syncSchedule(appContext) }
                if (!ShizukuSettings.isStandardMode()) {
                    runCatching { moe.shizuku.manager.authority.AuthorityEngine.runBootPreScanIfEnabled(appContext) }
                    runCatching {
                        if (moe.shizuku.manager.lab.XrayGestureTriggerService.getEnabledTriggers().isNotEmpty()) {
                            moe.shizuku.manager.lab.XrayGestureTriggerService.syncService(appContext)
                        }
                    }
                    runCatching {
                        if (moe.shizuku.manager.lab.ShizukuCornerCatService.isEnabled() &&
                            android.provider.Settings.canDrawOverlays(appContext)
                        ) {
                            moe.shizuku.manager.lab.ShizukuCornerCatService.start(appContext, peekImmediately = false)
                        }
                    }
                    runCatching {
                        if (moe.shizuku.manager.plugins.clipboard.ClipboardGuardianEngine.isGuardianEnabled() &&
                            moe.shizuku.manager.plugins.clipboard.ClipboardGuardianEngine.isPluginInstalled()
                        ) {
                            moe.shizuku.manager.plugins.clipboard.ClipboardGuardianService.start(appContext)
                        }
                    }
                }
            }
        } else {
            Log.w("ShizukuApplication", "Emergency Kill Switch active — all background monitors & auto-hooks halted")
        }

        val pkgFilter = IntentFilter(Intent.ACTION_PACKAGE_ADDED).apply { addDataScheme("package") }
        val pkgReceiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (ShizukuSettings.isEmergencyKillSwitchActive()) return
                val pkg = intent?.data?.schemeSpecificPart ?: return
                val replacing = intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)
                if (!replacing && ShizukuSettings.getFirewallAutoBlockNewApps()) {
                    appScope.launch {
                        try {
                            FirewallManager.onPackageInstalled(appContext, pkg)
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (_: Throwable) {
                        }
                    }
                }
            }
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(pkgReceiver, pkgFilter, RECEIVER_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                context.registerReceiver(pkgReceiver, pkgFilter)
            }
        }

        ShizukuStateMachine.addListener { state ->
            if (ShizukuSettings.isEmergencyKillSwitchActive()) return@addListener
            if (state == ShizukuStateMachine.State.RUNNING && postConnectRunning.compareAndSet(false, true)) {
                appScope.launch {
                    try {
                        CrashWatchdog.autoResolveTransientBinderFaults(appContext)
                        if (ShizukuSettings.getAutoMaxPrivilegesOnConnect()) {
                            val current = PrivilegeEscalator.inspectPrivilegeLevel(appContext)
                            if (!current.isMaxedOut) {
                                PrivilegeEscalator.maxOutPrivileges(appContext)
                            }
                        }
                        if (ShizukuSettings.getShizukuPriorityBoost()) {
                            PrivilegeEscalator.optimizeShizukuSystemPriority(appContext)
                        }
                        if (FirewallManager.isMasterEnabled()) {
                            FirewallManager.reapplySavedRules(appContext)
                        }
                        if (ShizukuSettings.getAutoHibernateOnConnect()) {
                            AppFreezerManager.hibernateManagedApps(appContext)
                        }
                        if (ShizukuSettings.getAutoHardenPrivacyOnConnect()) {
                            moe.shizuku.manager.antifeatures.AntiFeaturesEngine.hardenAllPrivacy(appContext)
                        }
                        if (ShizukuSettings.getAutoTrimRamOnConnect()) {
                            moe.shizuku.manager.utils.ShizukuShell.exec("pm trim-caches 4G 2>/dev/null; am send-trim-memory --user 0 RUNNING_LOW 2>/dev/null", timeoutMs = 15_000L)
                        }
                        if (!ShizukuSettings.isStandardMode()) {
                            if (moe.shizuku.manager.lab.GhostModeEngine.isGhostModeEnabled()) {
                                runCatching { moe.shizuku.manager.lab.GhostModeEngine.setGhostMode(appContext, true) }
                            }
                            if (moe.shizuku.manager.lab.XrayGestureTriggerService.getEnabledTriggers().isNotEmpty()) {
                                runCatching { moe.shizuku.manager.lab.XrayGestureTriggerService.syncService(appContext) }
                            }
                        }
                        if (ShizukuSettings.getRunConnectAutomations()) {
                            AutomationEngine.runOnConnectAutomations(appContext)
                        }
                        runCatching { moe.shizuku.manager.authority.AuthorityEngine.assessAuthority(appContext) }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (t: Throwable) {
                        CrashWatchdog.recordHandledFault(appContext, "ShizukuApplication:PostConnect", t)
                        Log.w("ShizukuApplication", "Post-connect self-heal skipped: ${t.message}")
                    } finally {
                        postConnectRunning.set(false)
                    }
                }
            }
        }
    }

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        application = this
        appContext = base.applicationContext ?: base
    }

    override fun onCreate() {
        super.onCreate()
        application = this
        appContext = applicationContext

        // Ultra-lightweight path for isolated `:xtra_slot0..3` container processes:
        // skips main-app Watchdog/WorkManager/LogSentinel to keep container RAM & battery near zero!
        val procName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            getProcessName()
        } else {
            runCatching { java.io.File("/proc/self/cmdline").readText().trim('\u0000') }.getOrNull()
        }
        if (moe.shizuku.manager.cloner.container.XtraContainerRuntime.isContainerSlotProcess(procName)) {
            ShizukuSettings.initialize(this)
            moe.shizuku.manager.cloner.container.XtraContainerRuntime.initSlotProcess(this, procName!!)
            return
        }

        CrashWatchdog.install(this)
        init(this)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_UI_HIDDEN) {
            runCatching {
                moe.shizuku.manager.settings.AppIconManager.applyPendingIconIfNeeded(applicationContext)
            }
        }
    }

}
