package com.bd2toolsbox.ui.dialogs

import android.net.Uri
import android.provider.DocumentsContract
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.RemoveCircleOutline
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import com.bd2toolsbox.core.i18n.I18n
import com.bd2toolsbox.core.model.BackupPurge
import com.bd2toolsbox.core.model.PurgeOutcome
import com.bd2toolsbox.data.model.ModInfo
import com.bd2toolsbox.ui.i18n.tr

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
        GlassDetailDialog(
            title = tr("清空原版备份", "Clear Original Backups"),
            subtitle = tr("清理结果", "Cleanup Result"),
            icon = Icons.Default.Save,
            onDismissRequest = onAcknowledgeResult,
            actions = { GlassDetailAction(tr("知道了", "Got It"), onAcknowledgeResult) },
            body = {
                GlassDetailPanel {
                    Text(
                        BackupPurge.resultText(result, formatBytes(result.remainingBytes)),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
            },
        )
        return
    }

    val fingerprint = confirmedFingerprint
    if (fingerprint != null) {
        GlassDetailDialog(
            title = BackupPurge.dialogTitle(),
            subtitle = tr("空间清理", "Storage Cleanup"),
            icon = Icons.Default.Warning,
            tone = GlassDetailTone.Danger,
            onDismissRequest = { confirmedFingerprint = null },
            actions = {
                GlassDetailAction(
                    BackupPurge.cancelLabel(),
                    onClick = { confirmedFingerprint = null },
                    prominent = false,
                )
                if (blocker == null) {
                    GlassDetailAction(
                        BackupPurge.confirmLabel(),
                        onClick = {
                            onConfirmClear(fingerprint)
                            confirmedFingerprint = null
                        },
                        tone = GlassDetailTone.Danger,
                    )
                }
            },
            body = {
                GlassDetailPanel {
                    Text(
                        BackupPurge.consequence(usage.second, formatBytes(usage.first)),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                if (blocker != null) {
                    GlassDetailPanel(tone = GlassDetailTone.Danger) {
                        Text(blocker, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            },
        )
        return
    }

    GlassDetailDialog(
        title = tr("原版备份", "Original Backups"),
        subtitle = tr("存储管理", "Storage Management"),
        icon = Icons.Default.Save,
        onDismissRequest = onDismiss,
        actions = {
            if (usage.second > 0) {
                GlassDetailAction(
                    tr("清空备份", "Clear Backups"),
                    onClick = { confirmedFingerprint = currentFingerprint() },
                    tone = GlassDetailTone.Danger,
                    prominent = false,
                )
            }
            GlassDetailAction(tr("完成", "Done"), onDismiss)
        },
        body = {
            val colors = MaterialTheme.colorScheme
            val autoBackupLabel = tr("装入前自动备份", "Auto-backup before installing")
            GlassDetailPanel(tone = GlassDetailTone.Accent) {
                Text(tr("备份占用", "Backup Usage"), style = MaterialTheme.typography.labelMedium)
                Text(
                    formatBytes(usage.first),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                GlassDetailPill(tr("${usage.second} 个文件", "${usage.second} file(s)"))
                if (usage.second > 0) {
                    Text(
                        tr(
                            "清空后，卸载 mod 将改为从官方 CDN 重新下载原版。",
                            "Once cleared, uninstalling mods will re-download pristine bundles from the official CDN."
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
            GlassDetailPanel {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(autoBackupLabel, style = MaterialTheme.typography.titleSmall)
                        Text(
                            tr(
                                "卸载时可直接拷回原版，不会预先占用空间。",
                                "Restores pristine bundles locally on uninstall without pre-allocating storage."
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = enabled,
                        onCheckedChange = onToggle,
                        modifier = Modifier.semantics { contentDescription = autoBackupLabel },
                    )
                }
            }
        },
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
        val documents = mods.map { mod ->
            val uri = mod.uri
            SourceDocument(
                uri = uri,
                documentId = readDocumentId(uri, DocumentsContract::getDocumentId),
                treeId = readDocumentId(uri, DocumentsContract::getTreeDocumentId),
            )
        }
        dirs.associateWith { dir ->
            val treeId = readDocumentId(dir, DocumentsContract::getTreeDocumentId)
            // 卷根 ID（如 primary:）已含分隔符；普通目录用 / 排除同名前缀的兄弟目录。
            val childPrefix = treeId?.let {
                if (it.endsWith('/') || it.endsWith(':')) it else "$it/"
            }
            val authority = dir.authority
            val fallbackPrefix = "$dir/document/"
            documents.count { (uri, documentId, documentTreeId) ->
                when {
                    uri.authority != authority -> false
                    authority == null || childPrefix == null || documentId == null ->
                        uri.toString().startsWith(fallbackPrefix)
                    else -> documentId == treeId || documentId.startsWith(childPrefix) ||
                        // 不透明 ID 没有路径层级，改用文档 URI 中的授权目录。
                        documentTreeId == treeId
                }
            }
        }
    }

    GlassDetailDialog(
        title = tr("mod 文件夹", "Mod Folders"),
        subtitle = tr("来源管理", "Source Management"),
        icon = Icons.Default.FolderOpen,
        onDismissRequest = onDismiss,
        actions = {
            GlassDetailAction(tr("完成", "Done"), onDismiss, prominent = false)
            GlassDetailAction(tr("添加文件夹", "Add Folder"), onAdd, icon = Icons.Default.Add)
        },
        body = {
            val colors = MaterialTheme.colorScheme
            if (dirs.isEmpty()) {
                GlassDetailPanel(tone = GlassDetailTone.Accent) {
                    Text(tr("还没有添加文件夹", "No Folders Added Yet"), style = MaterialTheme.typography.titleMedium)
                    Text(
                        tr(
                            "选择保存 mod 的文件夹，再在系统文件选择器里点「使用此文件夹」。",
                            "Pick the folder containing your mods and tap \"Use this folder\" in the system picker."
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.onSurfaceVariant,
                    )
                }
            } else {
                Text(
                    tr(
                        "已添加 ${dirs.size} 个文件夹，其中的 mod 会合并显示在同一个列表里。",
                        "${dirs.size} folder(s) added. Mods inside are merged into a single library."
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Text(
                    tr(
                        "移除文件夹只会停止扫描，不会删除手机上的文件。",
                        "Removing a folder only stops scanning it; your local files are untouched."
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
                dirs.forEach { uri ->
                    key(uri) {
                        ModSourceDirRow(
                            path = dirLabel(uri),
                            count = counts[uri] ?: 0,
                            onRemove = { onRemove(uri) },
                        )
                    }
                }
            }
        },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ModSourceDirRow(path: String, count: Int, onRemove: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val folderName = path.trimEnd('/').substringAfterLast('/').ifBlank { path }
    GlassDetailPanel {
        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GlassDetailBadge(Icons.Default.FolderOpen, size = 36.dp)
            Column(
                modifier = Modifier.weight(1f).semantics(mergeDescendants = true) {},
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    folderName,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (folderName != path) {
                    Text(
                        path,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        val removeDesc = tr("移除文件夹：$path", "Remove folder: $path")
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            GlassDetailPill(
                tr("$count 个 mod", "$count mod(s)"),
                tone = if (count > 0) GlassDetailTone.Accent else GlassDetailTone.Neutral,
                modifier = Modifier.align(Alignment.CenterVertically),
            )
            GlassDetailAction(
                tr("移除", "Remove"),
                onClick = onRemove,
                icon = Icons.Default.RemoveCircleOutline,
                prominent = false,
                modifier = Modifier
                    .align(Alignment.CenterVertically)
                    .semantics { contentDescription = removeDesc },
            )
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
    GlassDetailDialog(
        title = tr("文件夹访问授权已失效", "Folder Permission Expired"),
        subtitle = tr("来源授权", "Folder Access"),
        icon = Icons.Default.Warning,
        tone = GlassDetailTone.Danger,
        onDismissRequest = onDismiss,
        actions = {
            GlassDetailAction(tr("知道了", "Got It"), onDismiss, prominent = false)
            GlassDetailAction(
                tr("重新选择文件夹", "Re-select Folder"),
                onClick = {
                    onReselect()
                    onDismiss()
                },
                icon = Icons.Default.FolderOpen,
            )
        },
        body = {
            GlassDetailPanel(tone = GlassDetailTone.Danger) {
                Text(
                    tr(
                        "这些 mod 文件夹已停止扫描，手机上的文件没有被删除。重新选择对应文件夹即可恢复。",
                        "Scanning paused for these folders (your files are safe). Re-select the folders to restore access."
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            dirs.forEach { dir ->
                GlassDetailPanel {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        GlassDetailBadge(Icons.Default.FolderOpen, size = 36.dp)
                        Text(dirLabel(Uri.parse(dir)), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        },
    )
}

private data class SourceDocument(val uri: Uri, val documentId: String?, val treeId: String?)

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
        volume == "primary" -> I18n.tr("内部存储", "Internal Storage")
        volume.isEmpty() -> ""
        else -> I18n.tr("SD 卡($volume)", "SD Card ($volume)")
    }
    return listOf(root, rel).filter { it.isNotEmpty() }.joinToString("/")
        .ifEmpty { uri.toString() }
}

internal enum class GlassDetailTone { Neutral, Accent, Success, Warning, Danger }

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun GlassDetailDialog(
    title: String,
    subtitle: String,
    icon: ImageVector,
    onDismissRequest: () -> Unit,
    tone: GlassDetailTone = GlassDetailTone.Accent,
    dismissible: Boolean = true,
    actions: (@Composable () -> Unit)? = null,
    body: @Composable ColumnScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    GlassDialog(
        onDismissRequest = { if (dismissible) onDismissRequest() },
        modifier = Modifier.semantics { paneTitle = title },
        properties = DialogProperties(
            dismissOnBackPress = dismissible,
            dismissOnClickOutside = dismissible,
        ),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GlassDetailBadge(icon, tone)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        subtitle,
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.onSurfaceVariant,
                    )
                    Text(
                        title,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.semantics { heading() },
                    )
                }
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                content = body,
            )
            if (actions != null) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) { actions() }
            }
        }
    }
}

@Composable
internal fun GlassDetailPanel(
    tone: GlassDetailTone = GlassDetailTone.Neutral,
    content: @Composable ColumnScope.() -> Unit,
) {
    val (color, _) = tone.badgeColors()
    GlassSurface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        color = dialogPanelContainerColor(if (tone == GlassDetailTone.Neutral) Color.Unspecified else color),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp),
            content = content,
        )
    }
}

@Composable
internal fun GlassDetailBadge(
    icon: ImageVector,
    tone: GlassDetailTone = GlassDetailTone.Accent,
    size: Dp = 46.dp,
) {
    val (color, ink) = tone.badgeColors()
    GlassBadge(modifier = Modifier.size(size), color = color, contentColor = ink) {
        Icon(icon, contentDescription = null, modifier = Modifier.align(Alignment.Center).size(20.dp))
    }
}

@Composable
internal fun GlassDetailPill(
    text: String,
    modifier: Modifier = Modifier,
    tone: GlassDetailTone = GlassDetailTone.Neutral,
) {
    val (color, ink) = tone.badgeColors()
    GlassSurface(
        modifier = modifier,
        shape = CircleShape,
        color = dialogPanelContainerColor(if (tone == GlassDetailTone.Neutral) Color.Unspecified else color),
        contentColor = ink,
    ) {
        Text(
            text,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            style = MaterialTheme.typography.labelMedium,
        )
    }
}

@Composable
internal fun GlassDetailAction(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    prominent: Boolean = true,
    tone: GlassDetailTone = GlassDetailTone.Accent,
    contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
) {
    val colors = MaterialTheme.colorScheme
    val content: @Composable RowScope.() -> Unit = {
        if (icon != null) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(17.dp))
            Spacer(Modifier.width(5.dp))
        }
        Text(text, maxLines = 1, softWrap = false)
    }
    when {
        prominent && tone == GlassDetailTone.Danger -> {
            GlassSurface(
                modifier = modifier,
                shape = CircleShape,
                color = colors.error,
                contentColor = colors.onError,
            ) {
                Button(
                    onClick = onClick,
                    shape = CircleShape,
                    contentPadding = contentPadding,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color.Transparent,
                        contentColor = colors.onError,
                    ),
                    content = content,
                )
            }
        }
        prominent -> GlassPrimaryButton(
            onClick = onClick,
            modifier = modifier,
            contentPadding = contentPadding,
            content = content
        )
        else -> GlassSecondaryButton(
            onClick = onClick,
            modifier = modifier,
            contentPadding = contentPadding
        ) {
            if (tone == GlassDetailTone.Danger) {
                CompositionLocalProvider(LocalContentColor provides colors.error) { content() }
            } else {
                content()
            }
        }
    }
}

@Composable
private fun GlassDetailTone.badgeColors(): Pair<Color, Color> {
    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    return when (this) {
        GlassDetailTone.Neutral -> colors.surfaceContainerHigh to colors.onSurfaceVariant
        GlassDetailTone.Accent -> colors.primaryContainer to colors.onPrimaryContainer
        GlassDetailTone.Success -> colors.tertiaryContainer to colors.onTertiaryContainer
        GlassDetailTone.Warning -> Color(0xFFF59E0B).copy(alpha = if (isDark) 0.22f else 0.16f) to
            (if (isDark) Color(0xFFFBBF24) else Color(0xFFB45309))
        GlassDetailTone.Danger -> colors.errorContainer to colors.onErrorContainer
    }
}

@Composable
internal fun PcPluginInfoDialog(onDismiss: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val isDark = colors.surface.luminance() < 0.5f
    val amberInk = if (isDark) Color(0xFFFBBF24) else Color(0xFFB45309)
    GlassDetailDialog(
        title = tr("包含桌面端插件 (.dll)", "Desktop Plugin Detected (.dll)"),
        subtitle = tr("跨平台兼容性说明", "Cross-Platform Compatibility"),
        icon = Icons.Default.Extension,
        tone = GlassDetailTone.Warning,
        onDismissRequest = onDismiss,
        actions = {
            GlassDetailAction(tr("确定", "OK"), onClick = onDismiss)
        }
    ) {
        GlassDetailPanel {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Default.CheckCircle,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = colors.tertiary
                )
                Text(
                    text = tr("美术资源正常生效", "Visual Assets Work Normally"),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onSurface
                )
            }
            Text(
                text = tr(
                    "该模组内的立绘、Spine 骨骼及贴图资源仍可正常转换并载入游戏，替换原有画面与动作的内容不受影响；骨骼文件中附带的扩展动作亦可在内置预览器中直接查看。",
                    "Illustrations, Spine skeletons, and textures in this mod can still be repacked and loaded into the game as usual. Any extended animations bundled in the skeleton file can also be viewed directly in the built-in Spine Previewer."
                ),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant
            )
        }
        GlassDetailPanel {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Default.Info,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = amberInk
                )
                Text(
                    text = tr("桌面端组件不受支持", "Desktop Binaries Not Supported"),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onSurface
                )
            }
            Text(
                text = tr(
                    "包内的 .dll 文件系基于 Windows 平台与 BepInEx 框架编译的桌面端程序模块，用于在桌面版客户端中提供附加交互控件。受操作系统与运行环境限制，Android 平台无法加载或执行该模块，相关扩展交互功能不会在移动端生效。",
                    "The bundled .dll module is a desktop binary compiled for Windows and the BepInEx framework to provide custom in-game UI controls on PC. Due to operating system and runtime constraints, Android cannot load or execute this module, so its extended interactive controls will not take effect on mobile."
                ),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant
            )
        }
    }
}
