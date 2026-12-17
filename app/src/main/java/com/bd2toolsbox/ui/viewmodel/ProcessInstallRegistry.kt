package com.bd2toolsbox.ui.viewmodel

import com.bd2toolsbox.data.model.FailedJobInfo
import com.bd2toolsbox.data.model.FinalInstallResult
import com.bd2toolsbox.data.model.InstallJob
import com.bd2toolsbox.data.model.MoveState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicLong

/**
 * 进程级装入与转换批次状态桥。
 *
 * 转换和提交刻意跑在脱离 Activity 生命周期的 `installScope` 上。应用长时间切后台时，
 * 系统或定制 ROM 可能销毁并重建 `MainActivity`（连同其 `MainViewModel`），而旧
 * `MainViewModel` 仍在后台跑完当前批次。本桥将批次快照和活跃宿主控制权维持在进程内，
 * 让新建的 `MainViewModel` 在 `initialize()` 时立即恢复实时进度并代理追加/移除/终止操作，
 * 批次结束后立即释放对旧 `MainViewModel` 的强引用。
 */
internal object ProcessInstallRegistry {

    private val nextOwnerId = AtomicLong(1L)
    private val nextCompletedEpoch = AtomicLong(0L)
    private val lock = Any()

    data class Snapshot(
        val ownerId: Long = 0L,
        val jobs: List<InstallJob> = emptyList(),
        val finalResult: FinalInstallResult? = null,
        val moveState: MoveState = MoveState.Idle,
        val isConversionQueueOpen: Boolean = false,
        val canCancelInstallBatch: Boolean = false,
        val unfinishedBackups: List<FailedJobInfo> = emptyList(),
        val batchStartTimeMs: Long = 0L,
        val completedEpoch: Long = 0L,
        val lastCommitReplacedFiles: Boolean = false,
    ) {
        val hasDisplayState: Boolean
            get() = jobs.isNotEmpty() || finalResult != null || moveState !is MoveState.Idle
    }

    private val _snapshot = MutableStateFlow(Snapshot())
    val snapshot: StateFlow<Snapshot> = _snapshot.asStateFlow()

    @Volatile
    private var activeOwner: MainViewModel? = null

    private val attachedUis = mutableListOf<WeakReference<MainViewModel>>()

    fun allocateOwnerId(): Long = nextOwnerId.getAndIncrement()

    fun currentActiveOwner(): MainViewModel? = activeOwner

    fun registerAttachedUi(vm: MainViewModel) {
        synchronized(lock) {
            pruneDeadAttachedUisLocked()
            if (attachedUis.none { it.get() === vm }) {
                attachedUis.add(WeakReference(vm))
            }
        }
    }

    fun unregisterAttachedUi(vm: MainViewModel) {
        synchronized(lock) {
            attachedUis.removeAll { ref ->
                val target = ref.get()
                target == null || target === vm
            }
        }
    }

    fun isAnyAttachedTaskUiVisible(): Boolean = synchronized(lock) {
        pruneDeadAttachedUisLocked()
        attachedUis.any { ref ->
            val vm = ref.get() ?: return@any false
            vm._showTaskCenter.value || vm._showInstallDialog.value
        }
    }

    fun markActiveOwner(owner: MainViewModel) {
        synchronized(lock) {
            activeOwner = owner
            val prev = _snapshot.value
            _snapshot.value = captureFrom(
                owner = owner,
                completedEpoch = prev.completedEpoch,
                lastCommitReplacedFiles = prev.lastCommitReplacedFiles,
            )
        }
    }

    fun publishFrom(owner: MainViewModel) {
        synchronized(lock) {
            val currentOwner = activeOwner
            if (currentOwner != null && currentOwner !== owner) return
            val prev = _snapshot.value
            _snapshot.value = captureFrom(
                owner = owner,
                completedEpoch = prev.completedEpoch,
                lastCommitReplacedFiles = prev.lastCommitReplacedFiles,
            )
        }
    }

    fun finishActiveOwner(owner: MainViewModel) {
        synchronized(lock) {
            val currentOwner = activeOwner
            if (currentOwner == null || currentOwner === owner) {
                val prev = _snapshot.value
                _snapshot.value = captureFrom(
                    owner = owner,
                    completedEpoch = prev.completedEpoch,
                    lastCommitReplacedFiles = prev.lastCommitReplacedFiles,
                )
            }
            if (currentOwner === owner) {
                activeOwner = null
            }
        }
    }

    fun notifyBatchCompleted(owner: MainViewModel, filesReplaced: Boolean) {
        synchronized(lock) {
            if (activeOwner != null) return
            if (_snapshot.value.ownerId != owner.vmInstanceId) return
            val epoch = nextCompletedEpoch.incrementAndGet()
            _snapshot.value = captureFrom(
                owner = owner,
                completedEpoch = epoch,
                lastCommitReplacedFiles = filesReplaced,
            )
        }
    }

    fun clearFrom(owner: MainViewModel) {
        synchronized(lock) {
            val currentOwner = activeOwner
            if (currentOwner != null && currentOwner !== owner) return
            _snapshot.value = Snapshot(completedEpoch = _snapshot.value.completedEpoch)
        }
    }

    internal fun resetForTest() {
        synchronized(lock) {
            activeOwner = null
            attachedUis.clear()
            _snapshot.value = Snapshot()
        }
    }

    private fun pruneDeadAttachedUisLocked() {
        attachedUis.removeAll { it.get() == null }
    }

    private fun captureFrom(
        owner: MainViewModel,
        completedEpoch: Long,
        lastCommitReplacedFiles: Boolean,
    ): Snapshot = Snapshot(
        ownerId = owner.vmInstanceId,
        jobs = owner._installJobs.value,
        finalResult = owner._finalInstallResult.value,
        moveState = owner._moveState.value,
        isConversionQueueOpen = owner._isConversionQueueOpen.value,
        canCancelInstallBatch = owner._canCancelInstallBatch.value,
        unfinishedBackups = owner.unfinishedBackupsSnapshot(),
        batchStartTimeMs = owner.batchStartTimeMs,
        completedEpoch = completedEpoch,
        lastCommitReplacedFiles = lastCommitReplacedFiles,
    )
}
