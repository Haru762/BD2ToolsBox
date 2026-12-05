package com.bd2toolsbox.feature.install

import com.bd2toolsbox.data.repository.InstalledModRepository
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 卸载规划只读取同包保留项；真正销账由装入提交在覆盖成功之后执行。
 */
@Singleton
class UninstallExecutor @Inject constructor(
    private val repository: InstalledModRepository
) {
    fun remainingAfterRemoval(targetHash: String, urisToRemove: Set<String>) =
        repository.listByTargetHash(targetHash).filterNot { it.modUri in urisToRemove }

    /** A stale or unrelated selection must not turn into a full-bundle restore. */
    fun planRemoval(targetHash: String, urisToRemove: Set<String>): List<com.bd2toolsbox.data.model.InstalledModRecord>? {
        val installed = repository.listByTargetHash(targetHash)
        if (installed.none { it.modUri in urisToRemove }) return null
        return installed.filterNot { it.modUri in urisToRemove }
    }

    /**
     * 兼容旧账本调用方；游戏卸载规划必须用 [remainingAfterRemoval]。
     */
    fun removeSingleModRecord(modUri: String, targetHash: String): SingleModRemoval {
        // 早先是 detachMod(familyKey, uri)，而账本按 familyKey「一包一条」记 ——
        // 卸同包第二个 mod 时按它自己的 familyKey 查不到记录，detachMod 返回空，
        // 就被当成「该包已无 mod」而整包还原，把同包其他 mod 一起卸了。
        // 这里按 modUri 摘，listByTargetHash 按包查剩余，两者不再混用。
        val removal = repository.remove(modUri)
        val remaining = repository.listByTargetHash(targetHash).map { it.modUri }
        return SingleModRemoval(listOf(LedgerNotice("账本移除", removal)), remaining)
    }

    /**
     * 兼容旧账本调用方；未提交还原前不得调用。
     */
    fun clearTargetLedger(targetHash: String): List<LedgerNotice> {
        val removal = repository.removeByTargetHash(targetHash)
        return listOf(LedgerNotice("账本清理", removal))
    }
}

/** 摘记录的结果：写通知 + 同包剩余 mod uri（空表示该包已无 mod）。 */
data class SingleModRemoval(
    val notices: List<LedgerNotice>,
    val remainingModUris: List<String>
)
