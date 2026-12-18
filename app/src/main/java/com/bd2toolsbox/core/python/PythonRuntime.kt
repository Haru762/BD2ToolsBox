package com.bd2toolsbox.core.python

import android.content.Context
import androidx.core.content.pm.PackageInfoCompat
import com.bd2toolsbox.core.log.AppLog
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import java.io.File

/** The only production entry point for initializing the process-wide Python interpreter. */
object PythonRuntime {
    private const val TAG = "PythonRuntime"

    @Volatile
    private var appliedHotfixStamp: String? = null

    private const val HOTFIX_BOOTSTRAP_PY = """
import importlib, os, sys

_RELOAD_ORDER = (
    "utils.file_operations",
    "utils.image_operations",
    "utils.spine_binary",
    "utils.atlas_operations",
    "texture2ddecoder",
    "maintenance_info_pb2",
    "catalog_parser",
    "spine_merger",
    "mod_diagnostics",
    "cdn_downloader",
    "catalog_indexer",
    "resolver",
    "local_bundle_indexer",
    "pc_exclusive",
    "unpacker",
    "character_scraper",
    "repacker.astc_runtime",
    "repacker.json_to_skel",
    "repacker.repacker",
    "repacker",
    "main_script",
)

def _bd2_apply_hotfix(overlay_dir, hotfix_root, force_purge_loaded):
    norm_root = os.path.normpath(hotfix_root)
    sys.path[:] = [
        p for p in sys.path
        if not (isinstance(p, str) and os.path.normpath(p).startswith(norm_root))
    ]
    if overlay_dir:
        sys.path.insert(0, overlay_dir)
    importlib.invalidate_caches()
    if force_purge_loaded:
        for mod_name in reversed(_RELOAD_ORDER):
            sys.modules.pop(mod_name, None)
        importlib.import_module("main_script")
        return
    if "main_script" in sys.modules:
        for mod_name in _RELOAD_ORDER:
            mod = sys.modules.get(mod_name)
            if mod is not None:
                importlib.reload(mod)
    else:
        importlib.import_module("main_script")
"""

    @JvmStatic
    @Suppress("DEPRECATION") // AndroidPlatform.ABI is internal to pinned Chaquopy 16.1.0.
    fun ensureStarted(context: Context) {
        PythonStartup(
            // Python.start/isStarted/getInstance also synchronize on Python.class.
            lock = Python::class.java,
            isStarted = Python::isStarted,
            startWithAbi = { abi ->
                val appContext = context.applicationContext ?: context
                // Fail before entering native initialization if packaging is inconsistent.
                // Close each stream: AndroidPlatform's own ABI scan doesn't close its stream.
                appContext.assets.open("chaquopy/stdlib-$abi.imy").use { }
                // Chaquopy 16 names bootstrap extensions with the CPython tag (15.x: zlib.so).
                appContext.assets.open("chaquopy/bootstrap-native/$abi/zlib.cpython-38.so").use { }
                val platform = AndroidPlatform(appContext)
                // MUST be after construction: the constructor selects from device ABIs,
                // which may prefer x86_64 even when this process loads ARM64 via translation.
                // Keep this compatibility adaptation local; do not use reflection or bypass
                // Python.start's failed-start protection, and never reset ABI on a live runtime.
                AndroidPlatform.ABI = abi
                Python.start(platform)
            }
        ).ensureStarted { context.applicationInfo.nativeLibraryDir }

        val appContext = context.applicationContext ?: context
        runCatching { File(appContext.cacheDir, "chaquopy/tmp").mkdirs() }
        applyActiveHotfix(context, forceReload = false)
    }

    /**
     * 挂载（或在线热重载）当前已验签的 Python 脚本热补丁。
     * 若补丁在导入或重载阶段抛错，立即拉黑该补丁并无缝回退至 APK 内置原版模块。
     */
    @JvmStatic
    fun applyActiveHotfix(context: Context, forceReload: Boolean = true) {
        if (!Python.isStarted()) return
        val appContext = context.applicationContext ?: context
        runCatching { File(appContext.cacheDir, "chaquopy/tmp").mkdirs() }
        val filesDir = appContext.filesDir ?: return
        val versionCode = currentVersionCode(appContext)
        if (versionCode <= 0L) return

        synchronized(Python::class.java) {
            val active = PythonHotfixManager.resolveActiveOverlay(filesDir, versionCode)
            val desiredStamp = active?.stamp.orEmpty()
            if (!forceReload && appliedHotfixStamp == desiredStamp) return

            val hotfixRoot = File(filesDir, "python_hotfix").absolutePath
            val overlayPath = active?.overlayDir?.absolutePath.orEmpty()
            try {
                runHotfixSwitch(overlayPath, hotfixRoot, forcePurge = false)
                appliedHotfixStamp = desiredStamp
                if (active != null) {
                    AppLog.i(TAG, "Mounted Python hotfix vc${active.targetVersionCode}-r${active.revision}")
                }
            } catch (t: Throwable) {
                if (active != null) {
                    PythonHotfixManager.markRevisionBroken(
                        filesDir = filesDir,
                        versionCode = active.targetVersionCode,
                        revision = active.revision,
                        reason = "${t.javaClass.simpleName}: ${t.message}",
                    )
                    runCatching { runHotfixSwitch("", hotfixRoot, forcePurge = true) }
                        .onFailure { fallbackErr ->
                            AppLog.e(TAG, "Fallback reload after broken hotfix also reported error", fallbackErr)
                        }
                    appliedHotfixStamp = ""
                } else {
                    AppLog.w(TAG, "Python built-in prewarm reported error", t)
                }
            }
        }
    }

    private fun runHotfixSwitch(overlayPath: String, hotfixRoot: String, forcePurge: Boolean) {
        val py = Python.getInstance()
        val builtins = py.getModule("builtins")
        val ns = builtins.callAttr("dict")
        builtins.callAttrThrows("exec", HOTFIX_BOOTSTRAP_PY, ns)
        val fn = ns.callAttrThrows("__getitem__", "_bd2_apply_hotfix")
        fn.callThrows(overlayPath, hotfixRoot, forcePurge)
    }

    private fun currentVersionCode(context: Context): Long = try {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        PackageInfoCompat.getLongVersionCode(info)
    } catch (_: Exception) {
        -1L
    }
}
