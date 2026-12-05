package com.bd2toolsbox.core.storage

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.io.File

val JournalRecoveryFacts.clearTargetLedger: Boolean get() = ledgerUpserts.isEmpty()

object JournalMoveFacts {
    private const val RESTORE_NOTE_PREFIX = "bd2-restore-facts-v1:"

    fun target(
        sharedRoot: File,
        hashedName: String,
        relativePath: String,
        uris: List<String>,
        upserts: List<LedgerRecord>
    ): JournalTarget {
        val parts = relativePath.replace('\\', '/').split('/')
        require(parts.size == 3 && parts[0] == hashedName && parts[2] == "__data" &&
            isSafeSegment(hashedName) && isSafeSegment(parts[1])) { "无效的转换产物路径：$relativePath" }
        val hashDir = parts[1]
        val dataFile = GameBundleLayout.dataFile(sharedRoot, hashedName, hashDir).takeIf { it.isFile }
        val facts = if (dataFile != null && uris.isEmpty() == upserts.isEmpty()) {
            JournalRecoveryFacts(1, StreamingDigest.sha256().digest(dataFile), upserts.toList())
        } else {
            null
        }
        return JournalTarget(
            bundleName = hashedName,
            hashDir = hashDir,
            dataBytes = dataFile?.length() ?: 0L,
            modUris = uris.toList(),
            recoveryFacts = facts
        )
    }

    // The v1 journal codec only accepts nonempty upserts. Keep restore intent in its
    // optional note so older readers still block on the pending window, without fake mod URIs.
    internal fun encodeRestores(entry: JournalEntry): JournalEntry {
        val restores = entry.targets.filter { it.recoveryFacts?.clearTargetLedger == true }
        if (restores.isEmpty()) return entry
        val metadata = buildJsonObject {
            entry.note?.let { put("note", it) }
            put("restores", buildJsonObject {
                for (target in restores) {
                    val facts = requireNotNull(target.recoveryFacts)
                    require(target.modUris.isEmpty() && facts.formatVersion == 1)
                    validateRestore(target, facts.expectedContentSha256)
                    put(target.bundleName, buildJsonObject {
                        put("clearTargetLedger", true)
                        put("expectedContentSha256", facts.expectedContentSha256)
                    })
                }
            })
        }
        require(restores.map { it.bundleName }.distinct().size == restores.size)
        return entry.copy(
            targets = entry.targets.map {
                if (it.recoveryFacts?.clearTargetLedger == true) it.copy(recoveryFacts = null) else it
            },
            note = RESTORE_NOTE_PREFIX + metadata
        )
    }

    internal fun decodeRestores(entry: JournalEntry): JournalEntry {
        val note = entry.note ?: return entry
        if (!note.startsWith(RESTORE_NOTE_PREFIX)) return entry
        val metadata = Json.parseToJsonElement(note.removePrefix(RESTORE_NOTE_PREFIX)) as? JsonObject
            ?: error("Invalid restore facts")
        val restores = metadata["restores"] as? JsonObject ?: error("Missing restore facts")
        require(restores.isNotEmpty())
        val seen = hashSetOf<String>()
        val targets = entry.targets.map { target ->
            val stored = restores[target.bundleName] ?: return@map target
            require(seen.add(target.bundleName) && target.modUris.isEmpty() && target.recoveryFacts == null)
            require(stored is JsonObject && stored["clearTargetLedger"] == JsonPrimitive(true))
            val sha = requireNotNull((stored["expectedContentSha256"] as? JsonPrimitive)
                ?.takeIf { it.isString }?.content)
            validateRestore(target, sha)
            target.copy(recoveryFacts = JournalRecoveryFacts(1, sha, emptyList()))
        }
        require(seen == restores.keys) { "Restore facts refer to a missing target" }
        return entry.copy(targets = targets, note = (metadata["note"] as? JsonPrimitive)?.content)
    }

    private fun validateRestore(target: JournalTarget, sha: String) {
        require(isSafeSegment(target.bundleName) && isSafeSegment(target.hashDir) &&
            target.dataBytes > 0 && TargetContentAudit.isValidSha256(sha)) { "Invalid restore target" }
    }

    internal fun isSafeSegment(value: String?): Boolean = !value.isNullOrBlank() &&
        value != "." && value != ".." && value.none { it == '/' || it == '\\' || it == ':' || it.isISOControl() }
}
