package com.bd2toolsbox.data.repository

import com.bd2toolsbox.core.model.OperationError
import com.bd2toolsbox.core.model.OperationErrorKind
import com.bd2toolsbox.core.storage.JournalTarget

/**
 * Journal-gated Download/Shared submission. Unknown partial moves retain intent;
 * only a successful move and ledger commit may close the recovery window.
 */
class MoveInstallSubmitter(private val repository: InstalledModRepository) {
    suspend fun submit(
        operationId: String,
        targets: List<JournalTarget>,
        moveFiles: suspend () -> Pair<Boolean, String>,
        commitLedger: suspend () -> OperationError?
    ): ConvertedSubmitResult = submitWithWrites(operationId, targets, commitLedger) {
        markIntent(targets)?.let { return@submitWithWrites it }
        performWrite(null, moveFiles)
    }

    suspend fun submitTargets(
        operationId: String,
        targets: List<JournalTarget>,
        validate: suspend (JournalTarget) -> OperationError?,
        replace: suspend (JournalTarget) -> Pair<Boolean, String>,
        commitLedger: suspend () -> OperationError?
    ): ConvertedSubmitResult = submitWithWrites(operationId, targets, commitLedger) {
        for (target in targets) {
            validate(target)?.let { error ->
                return@submitWithWrites if (hasIntent) error else repository.clearJournal() ?: error
            }
            // No intent for untouched targets: recovery must not infer "unchanged" from a SHA mismatch.
            markIntent(listOf(target))?.let { return@submitWithWrites it }
            performWrite(target.bundleName) { replace(target) }?.let { return@submitWithWrites it }
        }
        null
    }

    private suspend fun submitWithWrites(
        operationId: String,
        targets: List<JournalTarget>,
        commitLedger: suspend () -> OperationError?,
        writes: suspend WriteAttempt.() -> OperationError?
    ): ConvertedSubmitResult {
        val gate = repository.beginSubmit(operationId, targets)
        if (gate != null) {
            return ConvertedSubmitResult(
                filesReplaced = false,
                error = gate,
                message = gate.message,
                requiresReconciliation = repository.submitBlockRequiresRecovery(gate)
            )
        }

        var released = false
        try {
            val stagedError = repository.markStaged(targets)
            if (stagedError != null) {
                return ConvertedSubmitResult(
                    filesReplaced = false,
                    error = stagedError,
                    message = "暂存阶段记录失败，未触碰游戏文件：" + stagedError.message,
                    requiresReconciliation = false
                )
            }

            val attempt = WriteAttempt()
            val writeError = attempt.writes()
            if (writeError != null) {
                return ConvertedSubmitResult(
                    filesReplaced = attempt.anyReplaced,
                    error = writeError,
                    message = attempt.intentFailureMessage ?: writeError.message,
                    requiresReconciliation = attempt.hasIntent
                )
            }

            val replacedError = repository.markTargetReplaced(targets)
            if (replacedError != null) {
                return ConvertedSubmitResult(
                    filesReplaced = true,
                    error = replacedError,
                    message = "游戏文件已替换，但替换标记未能保存，请先核对：" + replacedError.message,
                    requiresReconciliation = true
                )
            }
            
            val ledgerError = commitLedger()
            val finishError = repository.finishSubmit(ledgerError)
            released = true
            if (finishError != null) {
                return ConvertedSubmitResult(
                    filesReplaced = true,
                    error = finishError,
                    message = "游戏文件已替换，但记账未完成，请先核对：" + finishError.message,
                    requiresReconciliation = true
                )
            }
            return ConvertedSubmitResult(
                filesReplaced = true,
                error = null,
                message = attempt.message,
                requiresReconciliation = false
            )
        } finally {
            // Propagate exceptions/cancellation unchanged; release only this operation.
            if (!released) repository.releaseSubmit(operationId)
        }
    }

    private inner class WriteAttempt {
        var hasIntent = false
            private set
        var anyReplaced = false
            private set
        var message = ""
            private set
        var intentFailureMessage: String? = null
            private set

        fun markIntent(targets: List<JournalTarget>): OperationError? {
            val error = repository.markTargetReplacing(targets)
            if (error == null) {
                hasIntent = true
                return null
            }
            intentFailureMessage = "写前意图记录失败：" + error.message
            return error
        }

        suspend fun performWrite(target: String?, write: suspend () -> Pair<Boolean, String>): OperationError? {
            val (replaced, detail) = write()
            if (!replaced) return OperationError(
                OperationErrorKind.IO, detail.ifBlank { "装入未完成，请先核对游戏文件" }, target = target
            )
            anyReplaced = true
            message = detail
            return null
        }
    }
}
