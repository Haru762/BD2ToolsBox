package com.bd2toolsbox.feature.install

import com.bd2toolsbox.core.fileaccess.GameFileAccess
import com.bd2toolsbox.core.fileaccess.TargetWritePreflight
import com.bd2toolsbox.core.i18n.I18n
import com.bd2toolsbox.core.log.AppLog
import com.bd2toolsbox.core.model.OperationError
import com.bd2toolsbox.core.model.OperationErrorKind
import com.bd2toolsbox.core.model.OperationId
import com.bd2toolsbox.core.storage.JournalTarget
import com.bd2toolsbox.core.storage.LedgerWrite
import com.bd2toolsbox.core.storage.MoveInstallStaging
import com.bd2toolsbox.data.repository.ConvertedSubmitResult
import com.bd2toolsbox.data.repository.InstalledModRepository
import com.bd2toolsbox.data.repository.MoveInstallSubmitter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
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
            AppLog.w(
                "InstallExecutor",
                "Submit blocked before staging",
                traceId = id.value,
                fields = mapOf("kind" to it.kind, "reason" to it.message),
            )
            return MoveExecutionResult(ConvertedSubmitResult(false, it, it.message, repository.submitBlockRequiresRecovery(it)))
        }
        AppLog.i(
            "InstallExecutor",
            "Starting move commit",
            traceId = id.value,
            fields = mapOf("targets" to targets.size, "restores" to restoredTargets.size),
        )
        val notices = mutableListOf<LedgerNotice>()
        val connection = access.acquire()
        try {
            val prepared = MoveInstallStaging(stagingRoot).prepare(shared, targets)
            try {
                // prepare() 刚刚完成全量流式 copySha256 与 snapshotCopied 校验，不再重复整批二刷 SHA-256；
                // 每个目标写入前后仍保留 prepared.verifyTarget() 逐包防篡改校验。
                val (writableTargets, skippedUnwritableTargets) = if (access is TargetWritePreflight) {
                    if (prepared.targets.size <= 2) {
                        prepared.targets.partition { access.canWriteGameBundleTarget(it.bundleName, it.hashDir) }
                    } else {
                        val gate = Semaphore(6)
                        val checked = coroutineScope {
                            prepared.targets.map { target ->
                                async(Dispatchers.IO) {
                                    gate.withPermit {
                                        target to access.canWriteGameBundleTarget(target.bundleName, target.hashDir)
                                    }
                                }
                            }.awaitAll()
                        }
                        val writable = ArrayList<JournalTarget>(checked.size)
                        val skipped = ArrayList<JournalTarget>()
                        for ((target, ok) in checked) {
                            if (ok) writable.add(target) else skipped.add(target)
                        }
                        writable to skipped
                    }
                } else prepared.targets to emptyList()
                if (skippedUnwritableTargets.isNotEmpty()) {
                    AppLog.w(
                        "InstallExecutor",
                        "Preflight skipped unwritable targets",
                        traceId = id.value,
                        fields = mapOf("skipped" to skippedUnwritableTargets.joinToString("|") { "${it.bundleName}/${it.hashDir}" }),
                    )
                }
                if (writableTargets.isEmpty()) {
                    val first = skippedUnwritableTargets.first()
                    val label = first.recoveryFacts?.ledgerUpserts?.firstOrNull()?.modName
                        ?.takeIf { it.isNotBlank() } ?: first.bundleName
                    val message = I18n.tr(
                        "游戏内尚未缓存「$label」的原版资源，无线/ADB 模式无法新建未下载目录；请先打开游戏查看对应角色（或在游戏设置中下载完整资源）后再试",
                        "Pristine game asset for \"$label\" has not been downloaded yet, and wireless/ADB Shizuku cannot create missing bundle folders. View the character in-game (or download full game assets) first."
                    )
                    val error = OperationError(OperationErrorKind.IO, message, target = first.bundleName)
                    return MoveExecutionResult(ConvertedSubmitResult(false, error, message, false))
                }
                val submitted = MoveInstallSubmitter(repository).submitTargets(
                    operationId = id.value,
                    targets = writableTargets,
                    validate = { target -> prepared.verifyTarget(target.bundleName) },
                    replace = { target ->
                        val copied = access.installConvertedBundle(
                            File(prepared.sourceDir, target.bundleName).absolutePath, target.bundleName
                        )
                        val drift = if (copied.first) prepared.verifyTarget(target.bundleName) else null
                        if (drift == null) copied else false to drift.message
                    },
                    commitLedger = { recordSuccessfulInstall(writableTargets, restoredTargets, notices) }
                )
                AppLog.i(
                    "InstallExecutor",
                    "Move commit finished",
                    traceId = id.value,
                    fields = mapOf(
                        "ok" to submitted.completedSuccessfully,
                        "writable" to writableTargets.size,
                        "skipped" to skippedUnwritableTargets.size,
                        "error" to (submitted.error?.message ?: "none"),
                    ),
                )
                val result = if (submitted.completedSuccessfully) {
                    val warnings = prepared.cleanupSources(writableTargets.map { it.bundleName }.toSet())
                    val message = buildString {
                        append(submitted.message)
                        if (skippedUnwritableTargets.isNotEmpty()) {
                            append(
                                I18n.tr(
                                    "（另有 ${skippedUnwritableTargets.size} 个游戏内尚未缓存的资源已自动跳过）",
                                    " (${skippedUnwritableTargets.size} undownloaded game asset(s) skipped)"
                                )
                            )
                        }
                        if (warnings.isNotEmpty()) {
                            append(I18n.tr("\n部分源文件已变化或无法清理，已保留：\n", "\nSome source files changed or could not be cleaned up and were retained:\n"))
                            append(warnings.joinToString("\n"))
                        }
                    }
                    submitted.copy(message = message)
                } else submitted
                return MoveExecutionResult(result, notices.toList())
            } finally {
                try { prepared.close() } catch (cleanup: Exception) {
                    AppLog.w("InstallExecutor", "本次暂存清理失败，保留以便检查", cleanup, traceId = id.value)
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
