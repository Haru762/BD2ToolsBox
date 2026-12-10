package com.bd2toolsbox.ui.viewmodel

import com.bd2toolsbox.core.i18n.I18n
import com.bd2toolsbox.data.model.MoveState

/**
 * Final state of a direct converted install (files go straight into the game directory).
 */
internal fun directInstallOutcome(committed: Int, failed: Int, needsReconciliation: Int): MoveState {
    require(committed >= 0 && failed >= 0 && needsReconciliation in 0..failed)
    if (failed == 0) {
        return MoveState.Success(
            I18n.tr(
                "已装入 $committed 个，重启游戏后生效。",
                "Installed $committed item(s). Restart the game to take effect."
            )
        )
    }
    val reconcile = if (needsReconciliation > 0) {
        I18n.tr(
            "其中 $needsReconciliation 个可能已改动游戏文件，请先核对，不要直接重试。",
            " $needsReconciliation item(s) may have modified game files; verify before retrying."
        )
    } else ""
    return if (committed > 0) {
        MoveState.Failed(
            I18n.tr(
                "已装入 $committed 个（重启游戏后生效），$failed 个未装入。$reconcile",
                "Installed $committed item(s) (restart game to take effect), $failed failed.$reconcile"
            )
        )
    } else {
        MoveState.Failed(
            I18n.tr(
                "没有装入成功，$failed 个未装入。$reconcile",
                "No items were installed; $failed failed.$reconcile"
            )
        )
    }
}
