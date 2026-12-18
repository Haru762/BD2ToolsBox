package com.bd2toolsbox.core.storage

import com.bd2toolsbox.core.fileaccess.SafeArchivePaths
import java.io.File

/**
 * 游戏 UnityCache/Shared 下 converted bundle 的 `__data` 路径（T08）。
 * 只做路径合成与逃逸拒绝，不读文件、不调 Shizuku。
 */
object GameBundleLayout {
    fun dataFile(sharedRoot: File, bundleName: String, hashDir: String?): File {
        val bundleDir = SafeArchivePaths.resolveInside(sharedRoot, bundleName)
        val parent = if (hashDir.isNullOrEmpty()) bundleDir
        else SafeArchivePaths.resolveInside(bundleDir, hashDir)
        return SafeArchivePaths.resolveInside(parent, "__data")
    }

    /**
     * 构造远端进程（Shizuku / 内置无线调试 `uid=2000`）访问的 `__data` POSIX 路径。
     *
     * 仅做纯词法校验与路径合成，**不访问本地文件系统（不调 `Files.exists` / `toRealPath`）**：
     * 在 Android 11–16 FUSE 下，App 进程无权访问目标游戏 `Android/data` 目录，若在并发预检时
     * 对远端路径调本地 `toRealPath()`，会与 `uid=2000` 共享的 FUSE dentry 缓存竞态并抛出
     * `NoSuchFileException`。
     */
    fun remoteDataPath(sharedRoot: String, bundleName: String, hashDir: String?): String {
        val cleanRoot = validateRemoteRoot(sharedRoot)
        val safeBundle = requireSafeRemoteSegment(bundleName)
        val safeHash = if (hashDir.isNullOrEmpty()) null else requireSafeRemoteSegment(hashDir)
        return if (safeHash == null) {
            "$cleanRoot/$safeBundle/__data"
        } else {
            "$cleanRoot/$safeBundle/$safeHash/__data"
        }
    }

    private fun validateRemoteRoot(sharedRoot: String): String {
        if (sharedRoot.isBlank() || sharedRoot.indexOf('\u0000') >= 0) {
            throw IllegalArgumentException("拒绝远端根目录：路径为空或包含非法字符")
        }
        val normalized = sharedRoot.replace('\\', '/').trimEnd('/')
        if (normalized.isEmpty() || normalized.split('/').any { it == ".." }) {
            throw IllegalArgumentException("拒绝远端根目录：路径非法或包含父目录回退段")
        }
        return normalized
    }

    private fun requireSafeRemoteSegment(segment: String): String {
        val rejection = SafeArchivePaths.entryNameRejectionReason(segment)
        if (rejection != null) {
            throw IllegalArgumentException(
                "拒绝远端路径段 ${SafeArchivePaths.describeForLog(segment)}：$rejection"
            )
        }
        if (segment == "." || segment.indexOf('/') >= 0) {
            throw IllegalArgumentException(
                "拒绝远端路径段 ${SafeArchivePaths.describeForLog(segment)}：必须为单级有效目录名"
            )
        }
        return segment
    }
}
