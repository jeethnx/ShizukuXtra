package moe.shizuku.manager.cloner.container

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Application
import android.app.Instrumentation
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.util.Log
import android.view.LayoutInflater
import androidx.core.content.ContextCompat
import dalvik.system.DexClassLoader
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * Process-local runtime & Instrumentation host running ONLY inside `:xtra_slot0..3` processes.
 * Never loaded in the main Shizuku Xtra UI process so main-app stability is 100% untouched.
 *
 * Resource & Battery Optimizations:
 * - Zero wakelocks and zero persistent background services inside container slots.
 * - Registers `ComponentCallbacks2` (`onTrimMemory`) to immediately flush caches & hint GC when backgrounded.
 * - Automatic idle reaper: when a slot has 0 visible activities for `idleReapMs` (or its last activity finishes),
 *   it trims `cache`/`code_cache` and terminates its process so idle RAM drops to 0 MB and battery draw drops to 0%.
 */
object XtraContainerRuntime {

    private const val TAG = "XtraContainerRuntime"

    data class LoadedApp(
        val meta: XtraContainerManager.ContainerApp,
        val classLoader: DexClassLoader,
        val resources: Resources,
        val appInfo: ApplicationInfo,
        val containerContext: XtraContainerContext,
        val application: Application?,
        val appThemeResId: Int,
        val activityInfos: Map<String, ActivityInfo>
    )

    @Volatile
    private var installedInstrumentation = false

    @Volatile
    private var loadedApp: LoadedApp? = null

    @Volatile
    var lastLoadError: String? = null
        private set

    @Volatile
    private var slotIndex: Int = 0

    private val mainHandler = Handler(Looper.getMainLooper())
    private val liveActivities = AtomicInteger(0)
    private val visibleActivities = AtomicInteger(0)

    private val idleReapRunnable = Runnable {
        if (visibleActivities.get() <= 0) {
            reapSelfNow("idle timeout")
        }
    }

    fun isContainerSlotProcess(processName: String?): Boolean =
        processName?.contains(":xtra_slot") == true

    fun initSlotProcess(appContext: Context, processName: String) {
        slotIndex = processName.substringAfter(":xtra_slot", "0").toIntOrNull() ?: 0
        installInstrumentation(appContext)
        registerReaperReceiver(appContext, slotIndex)
        registerMemoryTrimCallback(appContext)
        Log.i(TAG, "Initialized lightweight container process $processName (slot $slotIndex)")
    }

    private fun registerReaperReceiver(appContext: Context, slotIdx: Int) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                val targetSlot = intent?.getIntExtra(XtraContainerManager.EXTRA_SLOT_INDEX, -1) ?: -1
                if (targetSlot == -1 || targetSlot == slotIdx) {
                    reapSelfNow("reap broadcast")
                }
            }
        }
        runCatching {
            ContextCompat.registerReceiver(
                appContext,
                receiver,
                IntentFilter(XtraContainerManager.ACTION_REAP_SLOT),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
        }
    }

    private fun registerMemoryTrimCallback(appContext: Context) {
        runCatching {
            appContext.registerComponentCallbacks(object : ComponentCallbacks2 {
                override fun onConfigurationChanged(newConfig: Configuration) = Unit
                @Deprecated("Deprecated in Java")
                override fun onLowMemory() {
                    trimCurrentSlotMemory(aggressive = true)
                }

                @Suppress("DEPRECATION")
                override fun onTrimMemory(level: Int) {
                    if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
                        trimCurrentSlotMemory(aggressive = level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
                    }
                }
            })
        }
    }

    private fun trimCurrentSlotMemory(aggressive: Boolean) {
        val loaded = loadedApp ?: return
        runCatching {
            loaded.application?.onTrimMemory(
                if (aggressive) ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
                else ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN
            )
        }
        if (aggressive && XtraContainerManager.isAutoTrimOnClose()) {
            val dataDir = loaded.containerContext.dataDir
            runCatching {
                File(dataDir, "cache").deleteRecursively()
                File(dataDir, "cache").mkdirs()
            }
            System.gc()
        }
    }

    internal fun onSlotActivityStarted() {
        visibleActivities.incrementAndGet()
        mainHandler.removeCallbacks(idleReapRunnable)
    }

    internal fun onSlotActivityCreated() {
        liveActivities.incrementAndGet()
        mainHandler.removeCallbacks(idleReapRunnable)
    }

    internal fun onSlotActivityStopped() {
        val rem = visibleActivities.decrementAndGet().coerceAtLeast(0)
        visibleActivities.set(rem)
        if (rem == 0) {
            trimCurrentSlotMemory(aggressive = false)
            val reapSec = XtraContainerManager.getIdleReapSeconds()
            if (reapSec > 0) {
                mainHandler.removeCallbacks(idleReapRunnable)
                mainHandler.postDelayed(idleReapRunnable, reapSec * 1000L)
            }
        }
    }

    internal fun onSlotActivityDestroyed() {
        val rem = liveActivities.decrementAndGet().coerceAtLeast(0)
        liveActivities.set(rem)
        if (rem == 0 && XtraContainerManager.isAutoTrimOnClose()) {
            mainHandler.removeCallbacks(idleReapRunnable)
            // Short grace delay so transitions to a second Activity in the same slot don't get killed
            mainHandler.postDelayed({
                if (liveActivities.get() <= 0) {
                    reapSelfNow("all slot activities closed")
                }
            }, 1500L)
        }
    }

    private fun reapSelfNow(reason: String) {
        Log.i(TAG, "Reaping container slot $slotIndex ($reason) to reclaim 100% RAM & 0% idle battery")
        runCatching {
            val loaded = loadedApp
            if (loaded != null && XtraContainerManager.isAutoTrimOnClose()) {
                val dataDir = loaded.containerContext.dataDir
                File(dataDir, "cache").deleteRecursively()
                File(dataDir, "cache").mkdirs()
            }
        }
        Process.killProcess(Process.myPid())
    }

    private fun installInstrumentation(appContext: Context) {
        if (installedInstrumentation) return
        runCatching {
            val atClass = Class.forName("android.app.ActivityThread")
            val currentAt = atClass.getDeclaredMethod("currentActivityThread").apply {
                isAccessible = true
            }.invoke(null) ?: return
            val instField = atClass.getDeclaredField("mInstrumentation").apply {
                isAccessible = true
            }
            val orig = instField.get(currentAt) as? Instrumentation ?: return
            if (orig is XtraContainerInstrumentation) {
                installedInstrumentation = true
                return
            }
            instField.set(currentAt, XtraContainerInstrumentation(orig, appContext))
            installedInstrumentation = true
        }.onFailure {
            Log.e(TAG, "Failed to install slot Instrumentation", it)
        }
    }

    @Synchronized
    fun ensureAppLoaded(hostContext: Context, packageName: String, slotIdx: Int): LoadedApp? {
        val existing = loadedApp
        if (existing != null && existing.meta.packageName == packageName) {
            return existing
        }
        lastLoadError = null
        return runCatching {
            val meta = XtraContainerManager.getContainerApp(hostContext, packageName)
                ?: error("Container metadata missing for $packageName")
            val baseApk = XtraContainerManager.getAppBaseApk(hostContext, packageName)
            if (!baseApk.exists()) error("Container base APK missing")
            baseApk.setReadOnly()

            val splits = XtraContainerManager.getAppSplitsDir(hostContext, packageName)
                .listFiles { f -> f.extension.equals("apk", true) }
                ?.sortedBy { it.name }
                ?.onEach { it.setReadOnly() }
                .orEmpty()

            val dexPath = (listOf(baseApk) + splits).joinToString(File.pathSeparator) { it.absolutePath }
            val optDir = File(XtraContainerManager.getAppDataDir(hostContext, packageName), "oat_opt").apply { mkdirs() }
            val libDir = XtraContainerManager.getAppLibDir(hostContext, packageName)
            val dataDir = XtraContainerManager.getAppDataDir(hostContext, packageName).apply { mkdirs() }

            val cl = DexClassLoader(
                dexPath,
                optDir.absolutePath,
                libDir.absolutePath,
                hostContext.classLoader.parent ?: ClassLoader.getSystemClassLoader()
            )

            val pm = hostContext.packageManager
            @Suppress("DEPRECATION")
            val archiveInfo = pm.getPackageArchiveInfo(
                baseApk.absolutePath,
                PackageManager.GET_ACTIVITIES or PackageManager.GET_META_DATA
            )
            val appInfo = ApplicationInfo(archiveInfo?.applicationInfo ?: ApplicationInfo()).apply {
                this.packageName = packageName
                sourceDir = baseApk.absolutePath
                publicSourceDir = baseApk.absolutePath
                this.dataDir = dataDir.absolutePath
                nativeLibraryDir = libDir.absolutePath
                if (splits.isNotEmpty()) {
                    splitSourceDirs = splits.map { it.absolutePath }.toTypedArray()
                    splitPublicSourceDirs = splitSourceDirs
                }
            }
            val resources = pm.getResourcesForApplication(appInfo)

            val actMap = buildMap<String, ActivityInfo> {
                archiveInfo?.activities?.forEach { ai ->
                    val normalized = if (ai.name.startsWith(".")) "$packageName${ai.name}" else ai.name
                    put(normalized, ai)
                    put(ai.name, ai)
                }
            }

            val containerCtx = XtraContainerContext(
                base = hostContext.applicationContext,
                hostPackageName = hostContext.packageName,
                containerPackageName = packageName,
                containerSlotIndex = slotIdx,
                containerDataDir = dataDir,
                containerBaseApkPath = baseApk.absolutePath,
                containerResources = resources,
                containerClassLoader = cl,
                containerAppInfo = appInfo
            )

            // Best-effort Application initialization inside isolated container context
            val createdApp = runCatching {
                val appClsName = meta.applicationClass.takeIf { it.isNotBlank() }
                val appInstance = if (appClsName != null) {
                    cl.loadClass(appClsName).getDeclaredConstructor().newInstance() as? Application
                } else {
                    Application()
                }
                if (appInstance != null) {
                    val attachMethod = Application::class.java.getDeclaredMethod("attach", Context::class.java).apply {
                        isAccessible = true
                    }
                    attachMethod.invoke(appInstance, containerCtx)
                    containerCtx.containerApplication = appInstance
                    appInstance.onCreate()
                }
                appInstance
            }.onFailure {
                Log.w(TAG, "Hosted Application.onCreate skipped for $packageName: ${it.message}")
            }.getOrNull()

            LoadedApp(
                meta = meta,
                classLoader = cl,
                resources = resources,
                appInfo = appInfo,
                containerContext = containerCtx,
                application = createdApp,
                appThemeResId = appInfo.theme,
                activityInfos = actMap
            ).also { loadedApp = it }
        }.onFailure { t ->
            lastLoadError = "${t.javaClass.simpleName}: ${t.message}"
            Log.e(TAG, "Container load failed for $packageName", t)
        }.getOrNull()
    }

    fun getCurrentLoadedApp(): LoadedApp? = loadedApp
}

/**
 * Lightweight Instrumentation wrapper active ONLY inside `:xtra_slot0..3` processes.
 * Redirects Slot Activity instantiation to the hosted app's real Activity class and injects
 * `XtraContainerContext`, exact Activity theme, `ActivityInfo`, `Application`, and `LayoutInflater`
 * so resources, files, prefs, and databases stay isolated inside XtraSpace.
 */
class XtraContainerInstrumentation(
    private val base: Instrumentation,
    private val hostAppContext: Context
) : Instrumentation() {

    override fun newActivity(cl: ClassLoader?, className: String?, intent: Intent?): Activity {
        val targetPkg = intent?.getStringExtra(XtraContainerManager.EXTRA_CONTAINER_PKG)
        val targetAct = intent?.getStringExtra(XtraContainerManager.EXTRA_TARGET_ACTIVITY)
        val slotIdx = intent?.getIntExtra(XtraContainerManager.EXTRA_SLOT_INDEX, 0) ?: 0

        if (!targetPkg.isNullOrBlank() && !targetAct.isNullOrBlank()) {
            val loaded = XtraContainerRuntime.ensureAppLoaded(hostAppContext, targetPkg, slotIdx)
            if (loaded != null) {
                val hosted = runCatching {
                    loaded.classLoader.loadClass(targetAct).getDeclaredConstructor().newInstance() as Activity
                }.onFailure { t ->
                    Log.e("XtraContainerInst", "Failed instantiating $targetAct in $targetPkg", t)
                }.getOrNull()
                if (hosted != null) {
                    return hosted
                }
            }
            // Safe graceful fallback — never hard-crash the container slot!
            return base.newActivity(cl, className, intent)
        }
        return base.newActivity(cl, className, intent)
    }

    override fun callActivityOnCreate(activity: Activity, icicle: Bundle?) {
        XtraContainerRuntime.onSlotActivityCreated()
        val intent = activity.intent
        val targetPkg = intent?.getStringExtra(XtraContainerManager.EXTRA_CONTAINER_PKG)
        val slotIdx = intent?.getIntExtra(XtraContainerManager.EXTRA_SLOT_INDEX, 0) ?: 0
        val isFallbackHost = activity is BaseXtraContainerSlotActivity

        if (!targetPkg.isNullOrBlank() && !isFallbackHost) {
            val loaded = XtraContainerRuntime.ensureAppLoaded(hostAppContext, targetPkg, slotIdx)
            if (loaded != null) {
                runCatching { intent.setExtrasClassLoader(loaded.classLoader) }
                injectContainerContextIntoActivity(activity, loaded, slotIdx)
            }
        }
        try {
            base.callActivityOnCreate(activity, icicle)
        } catch (t: Throwable) {
            if (!isFallbackHost && !targetPkg.isNullOrBlank()) {
                Log.e("XtraContainerInst", "Hosted onCreate failed for $targetPkg: ${t.message}", t)
                val fallbackSlot = XtraContainerManager.SLOT_ACTIVITY_CLASSES[
                    slotIdx.coerceIn(0, XtraContainerManager.SLOT_ACTIVITY_CLASSES.lastIndex)
                ]
                runCatching {
                    activity.startActivity(
                        Intent(hostAppContext, fallbackSlot).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                            putExtra(XtraContainerManager.EXTRA_CONTAINER_PKG, targetPkg)
                            putExtra(XtraContainerManager.EXTRA_SLOT_INDEX, slotIdx)
                            putExtra(XtraContainerManager.EXTRA_APP_LABEL, intent.getStringExtra(XtraContainerManager.EXTRA_APP_LABEL))
                            putExtra(BaseXtraContainerSlotActivity.EXTRA_FAILURE_REASON, "${t.javaClass.simpleName}: ${t.message}")
                        }
                    )
                }
                activity.finish()
            } else {
                throw t
            }
        }
    }

    override fun callActivityOnStart(activity: Activity) {
        XtraContainerRuntime.onSlotActivityStarted()
        base.callActivityOnStart(activity)
    }

    override fun callActivityOnStop(activity: Activity) {
        base.callActivityOnStop(activity)
        XtraContainerRuntime.onSlotActivityStopped()
    }

    override fun callActivityOnDestroy(activity: Activity) {
        base.callActivityOnDestroy(activity)
        XtraContainerRuntime.onSlotActivityDestroyed()
    }

    @Suppress("unused")
    fun execStartActivity(
        who: Context,
        contextThread: IBinder?,
        token: IBinder?,
        target: Activity?,
        intent: Intent,
        requestCode: Int,
        options: Bundle?
    ): ActivityResult? {
        val loaded = XtraContainerRuntime.getCurrentLoadedApp()
        val finalIntent = if (loaded != null) {
            loaded.containerContext.rewriteIntentForContainer(intent)
        } else {
            intent
        }
        return runCatching {
            val m = Instrumentation::class.java.getDeclaredMethod(
                "execStartActivity",
                Context::class.java,
                IBinder::class.java,
                IBinder::class.java,
                Activity::class.java,
                Intent::class.java,
                Int::class.javaPrimitiveType,
                Bundle::class.java
            ).apply { isAccessible = true }
            m.invoke(base, who, contextThread, token, target, finalIntent, requestCode, options) as? ActivityResult
        }.getOrNull()
    }

    @SuppressLint("BlockedPrivateApi", "DiscouragedPrivateApi")
    private fun injectContainerContextIntoActivity(
        activity: Activity,
        loaded: XtraContainerRuntime.LoadedApp,
        slotIdx: Int
    ) {
        runCatching {
            val mBaseField = ContextWrapper::class.java.getDeclaredField("mBase").apply {
                isAccessible = true
            }

            // Walk down any attachBaseContext wrappers so we replace the innermost ContextImpl cleanly
            var holder: ContextWrapper = activity
            var innerBase = holder.baseContext
            var guard = 0
            while (innerBase is ContextWrapper && innerBase !is XtraContainerContext && guard++ < 8) {
                holder = innerBase
                innerBase = holder.baseContext
            }

            val wrapped = XtraContainerContext(
                base = innerBase,
                hostPackageName = hostAppContext.packageName,
                containerPackageName = loaded.meta.packageName,
                containerSlotIndex = slotIdx,
                containerDataDir = XtraContainerManager.getAppDataDir(hostAppContext, loaded.meta.packageName),
                containerBaseApkPath = XtraContainerManager.getAppBaseApk(hostAppContext, loaded.meta.packageName).absolutePath,
                containerResources = loaded.resources,
                containerClassLoader = loaded.classLoader,
                containerAppInfo = loaded.appInfo,
                containerApplication = loaded.application
            )
            mBaseField.set(holder, wrapped)

            // Replace mResources and reset mTheme on ContextThemeWrapper so Activity resolves hosted theme cleanly
            val ctwClass = android.view.ContextThemeWrapper::class.java
            runCatching {
                ctwClass.declaredFields.firstOrNull { it.name == "mResources" }?.apply {
                    isAccessible = true
                    set(activity, loaded.resources)
                }
            }
            runCatching {
                ctwClass.declaredFields.firstOrNull { it.name == "mTheme" }?.apply {
                    isAccessible = true
                    set(activity, null)
                }
            }
            runCatching {
                ctwClass.declaredFields.firstOrNull { it.name == "mInflater" }?.apply {
                    isAccessible = true
                    set(activity, null)
                }
            }

            // Resolve the Activity's exact declared ActivityInfo & theme (falls back to Application theme)
            val actInfo = loaded.activityInfos[activity.javaClass.name]
            val fallbackTheme = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                android.R.style.Theme_DeviceDefault_DayNight
            } else {
                android.R.style.Theme_DeviceDefault
            }
            val resolvedTheme = actInfo?.theme?.takeIf { it != 0 }
                ?: loaded.appThemeResId.takeIf { it != 0 }
                ?: fallbackTheme
            runCatching { activity.setTheme(resolvedTheme) }

            if (actInfo != null) {
                runCatching {
                    Activity::class.java.declaredFields.firstOrNull { it.name == "mActivityInfo" }?.apply {
                        isAccessible = true
                        set(activity, actInfo)
                    }
                }
            }

            // Refresh PhoneWindow's cached LayoutInflater so setContentView() uses the hosted Resources & ClassLoader
            runCatching {
                val win = activity.window
                if (win != null) {
                    val freshInflater = LayoutInflater.from(activity)
                    var cls: Class<*>? = win.javaClass
                    while (cls != null && cls != Any::class.java) {
                        val field = cls.declaredFields.firstOrNull { it.name == "mLayoutInflater" }
                        if (field != null) {
                            field.isAccessible = true
                            field.set(win, freshInflater)
                            break
                        }
                        cls = cls.superclass
                    }
                }
            }

            if (loaded.application != null) {
                runCatching {
                    Activity::class.java.getDeclaredField("mApplication").apply {
                        isAccessible = true
                        set(activity, loaded.application)
                    }
                }
            }
        }.onFailure {
            Log.w("XtraContainerInst", "Context injection warning: ${it.message}")
        }
    }
}
