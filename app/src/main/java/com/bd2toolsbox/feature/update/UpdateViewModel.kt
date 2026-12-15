package com.bd2toolsbox.feature.update

import android.content.Context
import android.util.Log
import android.widget.Toast
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bd2toolsbox.core.i18n.I18n
import com.bd2toolsbox.data.repository.UpdateRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 更新检查与下载调度的宿主（T32）。
 *
 * 从 `MainViewModel`（当时 5300 行）里独立出来：更新是一条**与 mod 列表无关**的
 * 支线 —— 它有自己的状态（检查中 / 有新版 / 安装包就绪）、自己的持久化
 * （忽略过的版本号）和自己的失败面（连不上 GitHub、DownloadManager 被 ROM 掐）。
 * 混在 mod 状态机里只会让两边的失败互相污染。
 *
 * 架构选择（本机 ABI → 该下哪个包）仍在 [UpdateRepository] + `ApkSelector` 里，
 * 本类只负责调度与状态。**实际安装**由 Activity 做（要 FileProvider + 系统安装意图，
 * 见 `MainActivity.installUpdateApk`）。
 */
data class UpdateDownloadProgress(
    val version: String,
    val fileName: String,
    val downloadedBytes: Long,
    val totalBytes: Long
)

@HiltViewModel
class UpdateViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repository: UpdateRepository,
    /** T17 的注入调度器：纯逻辑测试可换成 StandardTestDispatcher，不必真起线程池。 */
    @com.bd2toolsbox.di.IoDispatcher private val io: kotlinx.coroutines.CoroutineDispatcher
) : ViewModel() {

    private val _latestRelease = MutableStateFlow<UpdateRepository.Release?>(null)

    /** 有新版本时的发布信息；null = 没有待处理的更新。 */
    val latestRelease: StateFlow<UpdateRepository.Release?> = _latestRelease.asStateFlow()

    private val _updateApkReady = MutableStateFlow<String?>(null)

    /** 下载完成的安装包文件名；非 null 时界面弹「立即安装」。 */
    val updateApkReady: StateFlow<String?> = _updateApkReady.asStateFlow()

    private val _downloadProgress = MutableStateFlow<UpdateDownloadProgress?>(null)

    /** 应用进程内实时流式下载进度；非 null 时在更新框展示百分比与取消入口。 */
    val downloadProgress: StateFlow<UpdateDownloadProgress?> = _downloadProgress.asStateFlow()

    private val _updateChecking = MutableStateFlow(false)
    val updateChecking: StateFlow<Boolean> = _updateChecking.asStateFlow()

    private val _hotfixAppliedSeq = MutableStateFlow(0)
    /** 每次后台成功应用一份新的 Python 引擎热补丁时递增，供界面联动刷新 Mod 解析缓存。 */
    val hotfixAppliedSeq: StateFlow<Int> = _hotfixAppliedSeq.asStateFlow()

    private val _betaChannel = MutableStateFlow(repository.isBetaChannelEnabled())
    val betaChannel: StateFlow<Boolean> = _betaChannel.asStateFlow()

    private var checkJob: Job? = null
    private var downloadJob: Job? = null
    private var pollJob: Job? = null
    private var completionJob: Job? = null
    private var resumeCheckJob: Job? = null
    private var checkGeneration = 0L
    private var downloadGeneration = 0L
    private var acceptDownloadEvents = true

    init {
        monitorDownload()
    }

    /** Recheck prompts after returning from the package installer or settings. */
    fun refreshAfterResume() {
        resumeCheckJob?.cancel()
        val ready = _updateApkReady.value
        val release = _latestRelease.value
        val generation = downloadGeneration
        resumeCheckJob = viewModelScope.launch {
            try {
                val (hasApk, releaseIsStale) = withContext(io) {
                    val hasApk = repository.downloadedApkFile() != null
                    val releaseIsStale = release != null && !repository.isNewerThanInstalled(release.version)
                    hasApk to releaseIsStale
                }
                if (!hasApk && generation == downloadGeneration) _updateApkReady.compareAndSet(ready, null)
                if (releaseIsStale) _latestRelease.compareAndSet(release, null)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Unable to revalidate update state on resume", e)
            }
        }
    }

    fun setBetaChannel(enabled: Boolean) {
        if (enabled == _betaChannel.value) return
        repository.setBetaChannelEnabled(enabled)
        _betaChannel.value = enabled
        checkGeneration++
        checkJob?.cancel()
        _updateChecking.value = false
        _latestRelease.value = null
        downloadJob?.cancel()
        downloadJob = null
        _downloadProgress.value = null
        dismissUpdateReady()
    }

    fun checkForUpdates(auto: Boolean = false) {
        if (_updateChecking.value || (auto && _updateApkReady.value != null)) return
        val generation = ++checkGeneration
        val channel = _betaChannel.value
        _updateChecking.value = true
        checkJob = viewModelScope.launch {
            try {
                val release = repository.fetchLatest(channel)
                if (generation != checkGeneration) return@launch
                val appliedHotfixRev = runCatching { repository.syncPythonHotfix(release) }.getOrDefault(0)
                if (appliedHotfixRev > 0) {
                    _hotfixAppliedSeq.value += 1
                }
                if (generation != checkGeneration) return@launch
                when {
                    release == null ->
                        if (!auto) {
                            if (appliedHotfixRev > 0) {
                                toast(I18n.tr("已应用底层热更新 (r$appliedHotfixRev)", "Applied engine hotfix (r$appliedHotfixRev)"))
                            } else {
                                toast(I18n.tr("检查更新失败：连不上 GitHub，请检查网络或代理", "Update check failed: cannot reach GitHub. Check network or proxy."))
                            }
                        }
                    !repository.isNewerThanInstalled(release.version) ->
                        if (!auto) {
                            if (appliedHotfixRev > 0) {
                                toast(I18n.tr("已应用底层热更新 (r$appliedHotfixRev)", "Applied engine hotfix (r$appliedHotfixRev)"))
                            } else {
                                val activeRev = repository.activePythonHotfixRevision()
                                val verLabel = if (activeRev > 0) {
                                    "${repository.installedVersion()} · r$activeRev"
                                } else {
                                    repository.installedVersion()
                                }
                                toast(I18n.tr("已是最新版本（当前 $verLabel）", "Already up to date ($verLabel)"))
                            }
                        }
                    auto && (_updateApkReady.value != null || release.version == ignoredUpdateVersion()) -> Unit
                    else -> _latestRelease.value = release
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation == checkGeneration) {
                    Log.w(TAG, "检查更新失败", e)
                    val err = e.message ?: I18n.tr("未知原因", "Unknown error")
                    if (!auto) toast(I18n.tr("检查更新失败：$err", "Update check failed: $err"))
                }
            } finally {
                if (generation == checkGeneration) _updateChecking.value = false
            }
        }
    }

    fun ignoreUpdateVersion(version: String) {
        dismissUpdate()
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            ?.edit()?.putString(KEY_IGNORED, version)?.apply()
    }

    private fun ignoredUpdateVersion(): String =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            ?.getString(KEY_IGNORED, "").orEmpty()

    fun dismissUpdate() {
        _latestRelease.value = null
    }

    fun dismissUpdateReady() {
        invalidateDownloadObservation()
        acceptDownloadEvents = false
        _updateApkReady.value = null
    }

    private fun invalidateDownloadObservation() {
        downloadGeneration++
        pollJob?.cancel()
        pollJob = null
        completionJob?.cancel()
        completionJob = null
    }

    fun cancelUpdateDownload() {
        val active = downloadJob?.isActive == true
        downloadJob?.cancel()
        downloadJob = null
        _downloadProgress.value = null
        if (active) {
            toast(I18n.tr("已取消更新包下载", "Update download cancelled"))
        }
    }

    fun downloadUpdate(release: UpdateRepository.Release) {
        val channel = _betaChannel.value
        if (downloadJob?.isActive == true || (!channel && release.isPrerelease)) return
        invalidateDownloadObservation()
        acceptDownloadEvents = true
        _updateApkReady.value = null
        val generation = downloadGeneration
        downloadJob = viewModelScope.launch {
            try {
                val ready = withContext(io) {
                    if (repository.isApkDownloaded(release)) repository.downloadedApkFile()?.name else null
                }
                if (generation != downloadGeneration) return@launch
                if (ready != null) {
                    showReady(ready)
                    return@launch
                }
                val directAsset = if (release.apkAssets.isNotEmpty()) {
                    repository.pickInstallableAsset(release)
                } else null
                if (directAsset != null) {
                    _downloadProgress.value = UpdateDownloadProgress(
                        version = release.version,
                        fileName = directAsset.name,
                        downloadedBytes = 0L,
                        totalBytes = directAsset.bytes
                    )
                    val downloaded = withContext(io) {
                        repository.downloadApkDirect(release, channel) { bytes, total ->
                            if (generation == downloadGeneration) {
                                _downloadProgress.value = UpdateDownloadProgress(
                                    version = release.version,
                                    fileName = directAsset.name,
                                    downloadedBytes = bytes,
                                    totalBytes = total
                                )
                            }
                        }
                    }
                    if (generation != downloadGeneration) return@launch
                    _downloadProgress.value = null
                    showReady(downloaded.name)
                    return@launch
                }
                val started = withContext(io) { repository.startApkDownload(release, channel) }
                if (generation != downloadGeneration) return@launch
                when {
                    started != null -> {
                        if (_updateApkReady.value == null) {
                            toast(I18n.tr("已开始下载 ${started.name}，进度见通知栏", "Downloading ${started.name}. Check notifications for progress."))
                            monitorDownload()
                        }
                    }
                    withContext(io) { repository.hasActiveDownload() } -> {
                        if (generation != downloadGeneration) return@launch
                        toast(I18n.tr("已有下载在进行中", "A download is already in progress"))
                        monitorDownload()
                    }
                    generation == downloadGeneration -> toast(I18n.tr("这个版本没有可下载的安装包，请到发布页手动下载", "No downloadable APK asset found for this release. Open GitHub Releases manually."))
                }
            } catch (e: CancellationException) {
                _downloadProgress.value = null
                throw e
            } catch (e: Exception) {
                _downloadProgress.value = null
                if (generation == downloadGeneration) {
                    Log.w(TAG, "下载更新失败", e)
                    val err = e.message ?: I18n.tr("未知原因", "Unknown error")
                    toast(I18n.tr("下载更新失败：$err", "Update download failed: $err"))
                }
            }
        }
    }

    /** Check once immediately to recover work that finished while the app was closed. */
    private fun monitorDownload() {
        pollJob?.cancel()
        val generation = downloadGeneration
        pollJob = viewModelScope.launch {
            try {
                while (generation == downloadGeneration && acceptDownloadEvents && _updateApkReady.value == null) {
                    val (ready, active) = withContext(io) {
                        // Read active first so completion between the two queries is not missed.
                        val active = repository.hasActiveDownload()
                        repository.downloadedApkFile()?.name to active
                    }
                    if (generation != downloadGeneration) return@launch
                    if (ready != null) {
                        showReady(ready)
                        return@launch
                    }
                    if (!active) return@launch
                    delay(POLL_INTERVAL_MS)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "恢复更新包状态失败", e)
            }
        }
    }

    fun onUpdateDownloadComplete(id: Long) {
        if (!acceptDownloadEvents || _updateApkReady.value != null || completionJob?.isActive == true) return
        val generation = downloadGeneration
        completionJob = viewModelScope.launch {
            try {
                val (current, ready) = withContext(io) {
                    if (id < 0L || id != repository.currentDownloadId()) return@withContext false to null
                    val ready = repository.downloadedApkFile()?.name
                    (id == repository.currentDownloadId()) to ready
                }
                if (!current || generation != downloadGeneration || _updateApkReady.value != null) return@launch
                if (ready != null) showReady(ready)
                else toast(I18n.tr("更新包下载失败，请检查网络或代理后重试", "Update download failed. Check network or proxy and retry."))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "读取下载完成状态失败", e)
            }
        }
    }

    private fun showReady(name: String) {
        if (!acceptDownloadEvents || _updateApkReady.value != null) return
        pollJob?.cancel()
        pollJob = null
        _latestRelease.value = null
        _updateApkReady.value = name
    }

    private fun toast(message: String) {
        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
    }

    private companion object {
        const val TAG = "UpdateViewModel"
        const val PREFS = "update_check"
        const val KEY_IGNORED = "ignored_version"
        const val POLL_INTERVAL_MS = 3000L
    }
}
