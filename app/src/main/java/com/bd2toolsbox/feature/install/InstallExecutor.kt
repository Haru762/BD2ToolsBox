package com.bd2toolsbox.feature.install

import android.util.Log
import com.bd2toolsbox.core.fileaccess.GameFileAccess
import com.bd2toolsbox.core.model.OperationError
import com.bd2toolsbox.core.model.OperationId
import com.bd2toolsbox.core.storage.JournalTarget
import com.bd2toolsbox.core.storage.LedgerWrite
import com.bd2toolsbox.core.storage.MoveInstallStaging
import com.bd2toolsbox.core.storage.StreamingDigest
import com.bd2toolsbox.core.storage.clearTargetLedger
import com.bd2toolsbox.core.storage.TargetContentAudit
import com.bd2toolsbox.data.repository.ConvertedSubmitResult
import com.bd2toolsbox.data.repository.InstalledModRepository
import com.bd2toolsbox.data.repository.MoveInstallSubmitter
import java.io.File
import java.io.IOException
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
            val restoreFacts = targets.mapNotNull { target ->
                target.recoveryFacts?.takeIf { it.clearTargetLedger }?.let { facts ->
                    if (target.modUris.isNotEmpty() || facts.formatVersion != 1 ||
                        !TargetContentAudit.isValidSha256(facts.expectedContentSha256)) {
                        throw IOException("还原事实无效：${target.bundleName}")
                    }
                    target.bundleName to facts.copy(ledgerUpserts = emptyList())
                }
            }.toMap()
            // The legacy staging codec expects upsert facts. Bind restore digests to its
            // owned copy before reattaching the clear-ledger facts for submission.
            val prepared = MoveInstallStaging(stagingRoot).prepare(shared, targets.map {
                if (it.bundleName in restoreFacts) it.copy(recoveryFacts = null) else it
            })
            try {
                prepared.verifyUnchanged()?.let {
                    return MoveExecutionResult(ConvertedSubmitResult(false, it, it.message, false))
                }
                val boundTargets = prepared.targets.map { target ->
                    val facts = restoreFacts[target.bundleName] ?: return@map target
                    val stagedData = File(prepared.sourceDir, "${target.bundleName}/${target.hashDir}/__data")
                    if (StreamingDigest.sha256().digest(stagedData) != facts.expectedContentSha256) {
                        throw IOException("还原文件已改变，拒绝提交：${target.bundleName}")
                    }
                    target.copy(recoveryFacts = facts)
                }
                val submitted = MoveInstallSubmitter(repository).submitTargets(
                    operationId = id.value,
                    targets = boundTargets,
                    validate = { prepared.verifyTarget(it.bundleName) },
                    replace = { target ->
                        val copied = access.installConvertedBundle(
                            File(prepared.sourceDir, target.bundleName).absolutePath, target.bundleName
                        )
                        val drift = if (copied.first) prepared.verifyTarget(target.bundleName) else null
                        if (drift == null) copied else false to drift.message
                    },
                    commitLedger = { recordSuccessfulInstall(boundTargets, restoredTargets, notices) }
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
