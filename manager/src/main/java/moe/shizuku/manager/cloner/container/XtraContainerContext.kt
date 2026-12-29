package moe.shizuku.manager.cloner.container

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.ApplicationInfo
import android.content.res.AssetManager
import android.content.res.Resources
import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteDatabase
import android.os.Bundle
import android.view.LayoutInflater
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

/**
 * Isolated per-app ContextWrapper inside an XtraSpace Container slot:
 * - Redirects files, cache, code_cache, databases, and SharedPreferences into the app's
 *   dedicated container sandbox directory (`files/xtra_container/apps/<pkg>/data/`).
 * - Supplies the hosted app's own Resources, AssetManager, Theme, ClassLoader, ApplicationInfo,
 *   LayoutInflater, and hosted Application instance.
 * - Keeps `opPackageName` bound to the host process so Android 10–17 AppOps / Binder IPC checks pass.
 * - Routes internal in-app `startActivity(...)` calls right back into the active container slot.
 */
class XtraContainerContext(
    base: Context,
    private val hostPackageName: String,
    val containerPackageName: String,
    private val containerSlotIndex: Int,
    private val containerDataDir: File,
    private val containerBaseApkPath: String,
    private val containerResources: Resources,
    private val containerClassLoader: ClassLoader,
    private val containerAppInfo: ApplicationInfo,
    @Volatile var containerApplication: Application? = null
) : ContextWrapper(base) {

    private var customTheme: Resources.Theme? = null
    private var cachedInflater: LayoutInflater? = null
    private val pkgScopePrefix: String =
        "xc_${(containerPackageName.hashCode() and 0x7FFFFFFF).toString(16)}_"

    override fun getApplicationContext(): Context = containerApplication ?: this

    override fun getApplicationInfo(): ApplicationInfo = containerAppInfo

    override fun getOpPackageName(): String = hostPackageName

    override fun getPackageCodePath(): String = containerBaseApkPath

    override fun getPackageResourcePath(): String = containerBaseApkPath

    override fun getResources(): Resources = containerResources

    override fun getAssets(): AssetManager = containerResources.assets

    override fun getClassLoader(): ClassLoader = containerClassLoader

    override fun getSystemService(name: String): Any? {
        if (LAYOUT_INFLATER_SERVICE == name) {
            val existing = cachedInflater
            if (existing != null) return existing
            val baseInflater = baseContext.getSystemService(LAYOUT_INFLATER_SERVICE) as? LayoutInflater
            if (baseInflater != null) {
                val cloned = baseInflater.cloneInContext(this)
                cachedInflater = cloned
                return cloned
            }
        }
        return super.getSystemService(name)
    }

    override fun getTheme(): Resources.Theme {
        val existing = customTheme
        if (existing != null) return existing
        val created = containerResources.newTheme()
        runCatching { created.setTo(baseContext.theme) }
        customTheme = created
        return created
    }

    override fun setTheme(resid: Int) {
        if (resid != 0) {
            theme.applyStyle(resid, true)
        }
    }

    override fun getDataDir(): File = containerDataDir.apply { mkdirs() }

    override fun getFilesDir(): File = File(containerDataDir, "files").apply { mkdirs() }

    override fun getNoBackupFilesDir(): File = File(containerDataDir, "no_backup").apply { mkdirs() }

    override fun getCacheDir(): File = File(containerDataDir, "cache").apply { mkdirs() }

    override fun getCodeCacheDir(): File = File(containerDataDir, "code_cache").apply { mkdirs() }

    override fun getExternalFilesDir(type: String?): File {
        val base = File(containerDataDir, "ext_files")
        val target = if (type.isNullOrBlank()) base else File(base, type)
        return target.apply { mkdirs() }
    }

    override fun getExternalCacheDir(): File =
        File(containerDataDir, "ext_cache").apply { mkdirs() }

    override fun getDir(name: String, mode: Int): File =
        File(containerDataDir, "app_$name").apply { mkdirs() }

    override fun getFileStreamPath(name: String): File = File(filesDir, name)

    override fun openFileInput(name: String): FileInputStream = FileInputStream(File(filesDir, name))

    override fun openFileOutput(name: String, mode: Int): FileOutputStream {
        val target = File(filesDir, name)
        target.parentFile?.mkdirs()
        return FileOutputStream(target, (mode and MODE_APPEND) != 0)
    }

    override fun deleteFile(name: String): Boolean = File(filesDir, name).delete()

    override fun fileList(): Array<String> = filesDir.list()?.filterNotNull()?.toTypedArray() ?: emptyArray()

    override fun getDatabasePath(name: String): File {
        val dbDir = File(containerDataDir, "databases").apply { mkdirs() }
        return if (name.startsWith("/")) File(name) else File(dbDir, name)
    }

    override fun openOrCreateDatabase(
        name: String,
        mode: Int,
        factory: SQLiteDatabase.CursorFactory?
    ): SQLiteDatabase = openOrCreateDatabase(name, mode, factory, null)

    override fun openOrCreateDatabase(
        name: String,
        mode: Int,
        factory: SQLiteDatabase.CursorFactory?,
        errorHandler: DatabaseErrorHandler?
    ): SQLiteDatabase {
        val path = getDatabasePath(name)
        path.parentFile?.mkdirs()
        return SQLiteDatabase.openOrCreateDatabase(path.absolutePath, factory, errorHandler)
    }

    override fun deleteDatabase(name: String): Boolean =
        SQLiteDatabase.deleteDatabase(getDatabasePath(name))

    override fun databaseList(): Array<String> =
        File(containerDataDir, "databases").list()?.filterNotNull()?.toTypedArray() ?: emptyArray()

    override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences {
        val safeName = "$pkgScopePrefix${name ?: "default"}"
        return baseContext.getSharedPreferences(safeName, mode)
    }

    override fun deleteSharedPreferences(name: String?): Boolean {
        val safeName = "$pkgScopePrefix${name ?: "default"}"
        return baseContext.deleteSharedPreferences(safeName)
    }

    override fun startActivity(intent: Intent) {
        super.startActivity(rewriteIntentForContainer(intent))
    }

    override fun startActivity(intent: Intent, options: Bundle?) {
        super.startActivity(rewriteIntentForContainer(intent), options)
    }

    fun rewriteIntentForContainer(intent: Intent): Intent {
        val comp = intent.component ?: return intent
        if (comp.packageName == containerPackageName || comp.packageName == hostPackageName) {
            val cls = comp.className
            if (!cls.startsWith("moe.shizuku.manager.")) {
                val slotClass = XtraContainerManager.SLOT_ACTIVITY_CLASSES[
                    containerSlotIndex.coerceIn(0, XtraContainerManager.SLOT_ACTIVITY_CLASSES.lastIndex)
                ]
                return Intent(intent).apply {
                    setClassName(hostPackageName, slotClass.name)
                    putExtra(XtraContainerManager.EXTRA_CONTAINER_PKG, containerPackageName)
                    putExtra(XtraContainerManager.EXTRA_TARGET_ACTIVITY, cls)
                    putExtra(XtraContainerManager.EXTRA_SLOT_INDEX, containerSlotIndex)
                }
            }
        }
        return intent
    }
}
