package com.bd2toolsbox.feature.install

import android.util.Log
import com.bd2toolsbox.core.fileaccess.GameFileAccess
import com.bd2toolsbox.core.fileaccess.TargetWritePreflight
import com.bd2toolsbox.core.model.OperationError
import com.bd2toolsbox.core.model.OperationErrorKind
import com.bd2toolsbox.core.model.OperationId
import com.bd2toolsbox.core.storage.JournalTarget
import com.bd2toolsbox.core.storage.LedgerWrite
import com.bd2toolsbox.core.storage.MoveInstallStaging
import com.bd2toolsbox.data.repository.ConvertedSubmitResult
import com.bd2toolsbox.data.repository.InstalledModRepository
import com.bd2toolsbox.data.repository.MoveInstallSubmitter
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** 账本写入的附带提示由宿主展示，不把 ViewModel/Toast 回调传进提交过程。 */
data class LedgerNotice(val action: String, val result: LedgerWrite)

data class MoveExecutionResult(
    val submission: ConvertedSubmitResult,
    val ledgerNotices: List<LedgerNotice> = emptyList()
)

/**
 * 已转换产物的真实提交路径：冻结暂存、逐目标校验/替换、记账、精确清理和连接收尾。
 * 只接受已经冻结的目标事实，不读取 UI 状态、不保存调用方闭包、不拥有后台 scope。
 * 重打包与 Service 宿主迁移是 T22 的后续步骤，当前先替换 MainViewModel 中的这条提交链。
 */
@Singleton
class InstallExecutor @Inject constructor(
    private val repository: InstalledModRepository,
    private val access: GameFileAccess
) {
    suspend fun move(
        id: OperationId,
        shared: File,
        stagingRoot: File,
        targets: List<JournalTarget>,
        restoredTargets: Set<String>
    ): MoveExecutionResult {
        repository.checkSubmitAllowed()?.let {
            return MoveExecutionResult(ConvertedSubmitResult(false, it, it.message, repository.submitBlockRequiresRecovery(it)))
        }
        val notices = mutableListOf<LedgerNotice>()
        val connection = access.acquire()
        try {
            val prepared = MoveInstallStaging(stagingRoot).prepare(shared, targets)
            try {
                prepared.verifyUnchanged()?.let {
                    return MoveExecutionResult(ConvertedSubmitResult(false, it, it.message, false))
                }
                val submitted = MoveInstallSubmitter(repository).submitTargets(
                    operationId = id.value,
                    targets = prepared.targets,
                    validate = { target ->
                        prepared.verifyTarget(target.bundleName)
                            ?: if ((access as? TargetWritePreflight)?.canWriteGameBundleTarget(target.bundleName, target.hashDir) == false) {
                                OperationError(
                                    OperationErrorKind.IO,
                                    "游戏尚未下载该资源包（${target.bundleName}），无线/ADB Shizuku 无法在游戏目录新建文件夹；请先进入游戏下载完整资源或查看对应角色后再装入",
                                    target = target.bundleName,
                                )
                            } else null
                    },
                    replace = { target ->
                        val copied = access.installConvertedBundle(
                            File(prepared.sourceDir, target.bundleName).absolutePath, target.bundleName
                        )
                        val drift = if (copied.first) prepared.verifyTarget(target.bundleName) else null
                        if (drift == null) copied else false to drift.message
                    },
                    commitLedger = { recordSuccessfulInstall(prepared.targets, restoredTargets, notices) }
                )
                val result = if (submitted.completedSuccessfully) {
                    val warnings = prepared.cleanupSources()
                    if (warnings.isEmpty()) submitted else submitted.copy(
                        message = submitted.message + "\n部分源文件已变化或无法清理，已保留：\n" + warnings.joinToString("\n")
                    )
                } else submitted
                return MoveExecutionResult(result, notices.toList())
            } finally {
                try { prepared.close() } catch (cleanup: Exception) {
                    Log.w("InstallExecutor", "本次暂存清理失败，保留以便检查", cleanup)
                }
            }
        } finally {
            access.release(connection)
        }
    }

    private fun recordSuccessfulInstall(
        targets: List<JournalTarget>,
        restoredTargets: Set<String>,
        notices: MutableList<LedgerNotice>
    ): OperationError? {
        val overwrites = buildMap {
            for (target in targets) {
                val facts = target.recoveryFacts
                if (facts != null) put(target.bundleName, facts.ledgerUpserts)
                else if (target.modUris.isEmpty() && target.bundleName in restoredTargets) {
                    put(target.bundleName, emptyList())
                }
            }
        }
        val result = repository.recordTargetOverwrites(overwrites)
        if (result !is LedgerWrite.Written) notices.add(LedgerNotice("装入记账", result))
        return (result as? LedgerWrite.Failed)?.error
    }
}
