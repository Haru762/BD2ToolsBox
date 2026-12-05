package com.bd2toolsbox.ui.dialogs

import android.net.Uri
import android.provider.DocumentsContract
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bd2toolsbox.core.model.BackupPurge
import com.bd2toolsbox.core.model.PurgeOutcome
import com.bd2toolsbox.data.model.ModInfo
import com.bd2toolsbox.ui.components.AppDialog

// 保留旧调用的尾随 lambda（onDismiss）。
@Composable
fun BackupManageDialog(
    enabled: Boolean,
    usage: Pair<Long, Int>,
    onToggle: (Boolean) -> Unit,
    onConfirmClear: (String) -> Unit,
    blocker: String?,
    result: PurgeOutcome?,
    onAcknowledgeResult: () -> Unit,
    onDismiss: () -> Unit,
) {
    BackupManageDialog(
        enabled = enabled,
        usage = usage,
        onToggle = onToggle,
        onConfirmClear = onConfirmClear,
        blocker = blocker,
        result = result,
        onAcknowledgeResult = onAcknowledgeResult,
        onDismiss = onDismiss,
        currentFingerprint = { "" },
    )
}

@Composable
fun BackupManageDialog(
    enabled: Boolean,
    usage: Pair<Long, Int>,
    onToggle: (Boolean) -> Unit,
    onConfirmClear: (String) -> Unit,
    blocker: String?,
    result: PurgeOutcome?,
    onAcknowledgeResult: () -> Unit,
    onDismiss: () -> Unit,
    currentFingerprint: () -> String = { "" },
) {
    // 确认时的目标集合指纹：执行前复核，变了就要求重新确认
    var confirmedFingerprint by remember { mutableStateOf<String?>(null) }

    if (result != null) {
        AppDialog(
            title = "清空原版备份",
            message = BackupPurge.resultText(result, formatBytes(result.remainingBytes)),
            confirmLabel = "知道了",
            onConfirm = onAcknowledgeResult,
            dismissLabel = "关闭",
            onDismiss = onAcknowledgeResult
        )
        return
    }

    val fingerprint = confirmedFingerprint
    if (fingerprint != null) {
        AppDialog(
            title = BackupPurge.DIALOG_TITLE,
            message = buildString {
                append(BackupPurge.consequence(usage.second, formatBytes(usage.first)))
                if (blocker != null) {
                    append("\n\n")
                    append(blocker)
                }
            },
            confirmLabel = BackupPurge.CONFIRM_LABEL,
            onConfirm = if (blocker == null) {
                {
                    onConfirmClear(fingerprint)
                    confirmedFingerprint = null
                }
            } else {
                null
            },
            dismissLabel = BackupPurge.CANCEL_LABEL,
            onDismiss = { confirmedFingerprint = null }
        )
        return
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(24.dp),
        containerColor = dialogContainerColor(),
        icon = { SettingsIconBadge(Icons.Default.Save) },
        title = { SettingsDialogTitle("原版备份") },
        text = {
            val colors = MaterialTheme.colorScheme
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = colors.primaryContainer,
                    contentColor = colors.onPrimaryContainer,
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text("备份占用", style = MaterialTheme.typography.labelMedium)
                        Text(
                            "当前已备份 ${usage.second} 个，占用 ${formatBytes(usage.first)}",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        if (usage.second > 0) {
                            Text(
                                "清空后，卸载 mod 将改为从官方 CDN 重新下载原版。",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = colors.surfaceContainerLowest,
                    contentColor = colors.onSurface,
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                "装入前自动备份",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                "卸载时可直接拷回原版，不会预先占用空间。",
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurfaceVariant,
                            )
                        }
                        Switch(checked = enabled, onCheckedChange = onToggle)
                    }
                }
            }
        },
        confirmButton = { Button(onClick = onDismiss) { Text("完成") } },
        dismissButton = {
            if (usage.second > 0) {
                TextButton(
                    onClick = {
                        confirmedFingerprint = currentFingerprint()
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                ) { Text("清空备份") }
            }
        }
    )
}

@Composable
fun ModSourceDirsDialog(
    dirs: List<Uri>,
    mods: List<ModInfo>,
    onAdd: () -> Unit,
    onRemove: (Uri) -> Unit,
    onDismiss: () -> Unit
) {
    val counts = remember(dirs, mods) {
        val documents = mods.map { it.uri to readDocumentId(it.uri, DocumentsContract::getDocumentId) }
        dirs.associateWith { dir ->
            val treeId = readDocumentId(dir, DocumentsContract::getTreeDocumentId)
            // 卷根 ID（如 primary:）已含分隔符；普通目录用 / 排除同名前缀的兄弟目录。
            val childPrefix = treeId?.let {
                if (it.endsWith('/') || it.endsWith(':')) it else "$it/"
            }
            val authority = dir.authority
            val fallbackPrefix = "$dir/document/"
            documents.count { (uri, documentId) ->
                when {
                    uri.authority != authority -> false
                    authority == null || childPrefix == null || documentId == null ->
                        uri.toString().startsWith(fallbackPrefix)
                    else -> documentId == treeId || documentId.startsWith(childPrefix) ||
                        // 不透明 ID 没有路径层级，改用文档 URI 中的授权目录。
                        readDocumentId(uri, DocumentsContract::getTreeDocumentId) == treeId
                }
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(24.dp),
        containerColor = dialogContainerColor(),
        title = { SettingsDialogTitle("mod 文件夹") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    if (dirs.isEmpty()) "还没有添加任何目录。"
                    else "下面 ${dirs.size} 个目录里的 mod 会合并显示在同一个列表里。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (dirs.isNotEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .heightIn(max = 260.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        dirs.forEach { uri ->
                            ModSourceDirRow(
                                path = dirLabel(uri),
                                count = counts[uri] ?: 0,
                                onRemove = { onRemove(uri) },
                            )
                        }
                    }
                }
                FilledTonalButton(
                    onClick = onAdd,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Text("添加文件夹")
                    }
                }
                Text(
                    "移除只是不再扫描它，手机上的文件不会被删。",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("完成") } }
    )
}

@Composable
private fun ModSourceDirRow(path: String, count: Int, onRemove: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = colors.surfaceContainerLowest,
        contentColor = colors.onSurface,
    ) {
        Row(
            modifier = Modifier.padding(start = 10.dp, top = 8.dp, end = 4.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SettingsIconBadge(Icons.Default.FolderOpen)
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    path,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Surface(
                    shape = CircleShape,
                    color = colors.surfaceContainerHigh,
                    contentColor = colors.onSurfaceVariant,
                ) {
                    Text(
                        "$count 个 mod",
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
            IconButton(onClick = onRemove) {
                Icon(
                    Icons.Default.Close,
                    contentDescription = "移除这个目录",
                    tint = colors.error,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
fun LostSourceDirsDialog(
    dirs: List<String>?,
    onDismiss: () -> Unit,
    onReselect: () -> Unit
) {
    if (dirs.isNullOrEmpty()) return
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(24.dp),
        containerColor = dialogContainerColor(),
        icon = { SettingsIconBadge(Icons.Default.Warning, warning = true) },
        title = { SettingsDialogTitle("文件夹访问授权已失效") },
        text = {
            val colors = MaterialTheme.colorScheme
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    "下面的 mod 文件夹不能再读取（授权被系统或你撤销了），已从列表移除。" +
                        "文件本身没有被删除，重新选择一次文件夹即可恢复。",
                    style = MaterialTheme.typography.bodyMedium,
                )
                dirs.forEach { dir ->
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        color = colors.surfaceContainerLowest,
                        contentColor = colors.onSurface,
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                Icons.Default.FolderOpen,
                                contentDescription = null,
                                tint = colors.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(dirLabel(Uri.parse(dir)), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                onReselect()
                onDismiss()
            }) { Text("重新选择文件夹") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("知道了") } }
    )
}

@Composable
private fun SettingsDialogTitle(title: String) {
    Text(
        title,
        style = MaterialTheme.typography.titleLarge,
        fontWeight = FontWeight.SemiBold,
    )
}

@Composable
private fun SettingsIconBadge(icon: ImageVector, warning: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (warning) colors.errorContainer else colors.primaryContainer,
        contentColor = if (warning) colors.onErrorContainer else colors.onPrimaryContainer,
    ) {
        Box(modifier = Modifier.size(38.dp), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
        }
    }
}

private fun readDocumentId(uri: Uri, extract: (Uri) -> String): String? = try {
    extract(uri).takeIf { it.isNotEmpty() }
} catch (_: IllegalArgumentException) {
    null
}

private fun dirLabel(uri: Uri): String {
    // pathSegments 已经是解码后的，形如 "primary:Download/mods"
    val segs = uri.pathSegments
    val i = segs.indexOf("tree")
    val raw = if (i >= 0 && i + 1 < segs.size) segs[i + 1] else return uri.toString()
    val volume = raw.substringBefore(':', "")
    val rel = raw.substringAfter(':', raw)
    val root = when {
        // "primary" 是系统给内置存储的固定卷名；其余是 SD 卡/U 盘的卷 ID
        volume == "primary" -> "内部存储"
        volume.isEmpty() -> ""
        else -> "SD 卡($volume)"
    }
    return listOf(root, rel).filter { it.isNotEmpty() }.joinToString("/")
        .ifEmpty { uri.toString() }
}
