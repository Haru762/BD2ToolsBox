package com.bd2toolsbox.ui.screens

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CardGiftcard
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bd2toolsbox.data.model.CdkItem
import com.bd2toolsbox.data.model.RedeemRecord
import com.bd2toolsbox.feature.cdk.BatchRedeemSummary
import com.bd2toolsbox.feature.cdk.CdkCodeStatus
import com.bd2toolsbox.feature.cdk.CdkUiState
import com.bd2toolsbox.feature.cdk.CdkViewModel
import com.bd2toolsbox.feature.cdk.resultLabel
import com.bd2toolsbox.ui.components.RedeemAccountResultRow
import com.bd2toolsbox.ui.components.StatusBadge
import com.bd2toolsbox.ui.components.StatusTone
import com.bd2toolsbox.ui.components.batchResultText
import com.bd2toolsbox.ui.theme.AppTheme
import com.bd2toolsbox.ui.theme.appColorScheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun CdkScreen(viewModel: CdkViewModel) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val state by viewModel.ui.collectAsStateWithLifecycle()

    var newAccount by rememberSaveable { mutableStateOf("") }
    var manualInput by rememberSaveable { mutableStateOf("") }
    var manualRedeeming by remember { mutableStateOf(false) }
    var showHistory by rememberSaveable { mutableStateOf(false) }
    var batchResult by remember { mutableStateOf<BatchRedeemSummary?>(null) }

    fun toast(message: String) = Toast.makeText(context, message, Toast.LENGTH_SHORT).show()

    suspend fun <T> submit(silent: Boolean = false, redeem: suspend () -> T): T? = try {
        redeem()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        if (!silent) toast("兑换失败：${e.message ?: "未知原因"}")
        null
    }

    suspend fun redeemListed(items: List<CdkItem>, silent: Boolean) {
        val summary = submit(silent) { viewModel.redeemAll(items) } ?: return
        if (!silent || summary.successCount > 0) {
            batchResult = viewModel.ui.value.lastBatch ?: BatchRedeemSummary(emptyList())
        }
    }

    suspend fun redeemPending(silent: Boolean) {
        val current = viewModel.ui.value
        if (current.busy || manualRedeeming || current.accounts.isEmpty()) return
        val pending = current.pendingItems()
        if (pending.isNotEmpty()) redeemListed(pending, silent)
    }

    LaunchedEffect(Unit) {
        if (viewModel.ui.value.items == null) {
            viewModel.refreshAccounts()
            if (viewModel.loadItems().isFailure) return@LaunchedEffect
        }
        redeemPending(silent = true)
    }

    fun refresh() {
        scope.launch {
            if (viewModel.ui.value.busy || manualRedeeming) return@launch
            val result = viewModel.loadItems()
            if (result.isSuccess) {
                redeemPending(silent = true)
            } else if (viewModel.ui.value.items != null) {
                toast("刷新失败：${viewModel.ui.value.error ?: "未知原因"}")
            }
        }
    }

    fun addAccount() {
        if (viewModel.ui.value.busy || manualRedeeming) return
        if (!viewModel.addAccount(newAccount)) {
            toast("昵称为空，或已经添加过了")
            return
        }
        newAccount = ""
        // A newly bound nickname might still need codes settled for every previous nickname.
        val available = viewModel.ui.value.items.orEmpty().filterNot { it.expired }
        if (available.isNotEmpty()) {
            scope.launch { redeemListed(available, silent = true) }
        }
    }

    fun redeemManual() {
        scope.launch {
            if (viewModel.ui.value.busy || manualRedeeming || manualInput.isBlank()) return@launch
            manualRedeeming = true
            try {
                val result = submit { viewModel.redeemManualCodes(manualInput) } ?: return@launch
                val summary = result.aggregate
                if (summary.successCount > 0 && summary.allRedeemed) manualInput = ""
                batchResult = result
            } finally {
                manualRedeeming = false
            }
        }
    }

    fun redeemOne(cdk: CdkItem) {
        scope.launch {
            if (viewModel.ui.value.busy || manualRedeeming) return@launch
            val summary = submit { viewModel.redeemOne(cdk) } ?: return@launch
            if (summary.total == 0) {
                toast("这个码所有账号都处理完了")
            } else {
                Toast.makeText(
                    context,
                    summary.resultLabel() + "（成功 ${summary.successCount}、已兑换 " +
                        "${summary.alreadyRedeemedCount}、失败 ${summary.terminalFailureCount}、" +
                        "待重试 ${summary.pendingCount}、未知 ${summary.unknownCount}）",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    val codes = state.items
    val pendingCount = state.pendingItems().size
    val busy = state.busy || manualRedeeming
    val hasAccounts = state.accounts.isNotEmpty()

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item(key = "accounts") {
            NicknameCard(
                accounts = state.accounts,
                newAccount = newAccount,
                onNewAccount = { newAccount = it.take(24) },
                onAddAccount = ::addAccount,
                onRemoveAccount = { account -> scope.launch { viewModel.removeAccount(account) } },
                pendingCount = pendingCount,
                busy = busy,
                refreshing = state.loading,
                batchRedeeming = state.batchRedeeming && !manualRedeeming,
                onRedeemAll = { scope.launch { redeemPending(silent = false) } },
                onShowHistory = {
                    viewModel.loadHistory()
                    showHistory = true
                },
                onRefresh = ::refresh
            )
        }
        item(key = "manual") {
            ManualRedeemCard(
                input = manualInput,
                onInputChange = { manualInput = it },
                onPaste = {
                    val copied = clipboard.getText()?.text.orEmpty().trim()
                    if (copied.isNotEmpty()) {
                        manualInput = if (manualInput.isBlank()) copied else "$manualInput\n$copied"
                    } else {
                        toast("剪贴板没有可粘贴的文字")
                    }
                },
                onRedeem = ::redeemManual,
                hasAccounts = hasAccounts,
                busy = busy,
                redeeming = manualRedeeming
            )
        }
        if (codes.isNullOrEmpty()) {
            item(key = "list-state") {
                val loadingList = codes == null && state.loading
                val error = state.error.takeIf { codes == null && !loadingList }
                CdkCard(cornerRadius = 16.dp) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        if (loadingList) {
                            CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                        }
                        Text(
                            when {
                                loadingList -> "正在获取兑换码…"
                                error != null -> "加载失败：$error"
                                codes == null -> "尚未获取兑换码"
                                else -> "当前没有可用的兑换码"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            textAlign = TextAlign.Center,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (codes == null && !loadingList) {
                            TextButton(onClick = ::refresh, enabled = !busy) { Text("重试") }
                        }
                    }
                }
            }
        } else {
            val (expired, active) = codes.partition { it.expired }
            items(active + expired, key = { "cdk-${it.code}" }) { cdk ->
                CdkTicket(
                    cdk = cdk,
                    status = state.codeStatuses[cdk.code] ?: CdkCodeStatus.PENDING,
                    hasAccounts = hasAccounts,
                    busy = busy,
                    redeeming = state.redeemingCode == cdk.code,
                    onCopy = {
                        clipboard.setText(AnnotatedString(cdk.code))
                        toast("已复制 ${cdk.code}")
                    },
                    onRedeem = { redeemOne(cdk) }
                )
            }
        }
    }

    if (showHistory) {
        HistoryDialog(state.history) { showHistory = false }
    } else {
        batchResult?.let { batch -> BatchResultDialog(batch) { batchResult = null } }
    }
}

private fun CdkUiState.pendingItems(): List<CdkItem> = items.orEmpty().filter {
    !it.expired && codeStatuses[it.code] == CdkCodeStatus.PENDING
}

@Composable
private fun CdkCard(cornerRadius: Dp, content: @Composable () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(cornerRadius),
        color = scheme.surface,
        border = BorderStroke(1.dp, scheme.outlineVariant.copy(alpha = 0.65f)),
        content = content
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NicknameCard(
    accounts: List<String>,
    newAccount: String,
    onNewAccount: (String) -> Unit,
    onAddAccount: () -> Unit,
    onRemoveAccount: (String) -> Unit,
    pendingCount: Int,
    busy: Boolean,
    refreshing: Boolean,
    batchRedeeming: Boolean,
    onRedeemAll: () -> Unit,
    onShowHistory: () -> Unit,
    onRefresh: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    CdkCard(cornerRadius = 18.dp) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconTile(Icons.Default.Person, scheme.primaryContainer, scheme.onPrimaryContainer)
                Column(Modifier.weight(1f).padding(start = 10.dp)) {
                    Text("绑定游戏昵称", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Text(
                        "新码自动兑换，奖励发送至游戏内邮箱",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onRefresh, enabled = !busy) {
                    if (refreshing) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Default.Refresh, contentDescription = "刷新兑换码")
                    }
                }
            }
            if (accounts.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    accounts.forEach { account ->
                        AccountChip(account, enabled = !busy, onRemove = { onRemoveAccount(account) })
                    }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = newAccount,
                    onValueChange = onNewAccount,
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    label = { Text("游戏内昵称") },
                    shape = RoundedCornerShape(12.dp)
                )
                OutlinedButton(onClick = onAddAccount, enabled = !busy && newAccount.isNotBlank()) { Text("添加") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(
                    onClick = onRedeemAll,
                    modifier = Modifier.weight(1f),
                    enabled = !busy && accounts.isNotEmpty() && pendingCount > 0,
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    if (batchRedeeming) {
                        RedeemProgress()
                    } else {
                        Text("一键兑换可用码" + if (pendingCount > 0) " ($pendingCount)" else "")
                    }
                }
                TextButton(onClick = onShowHistory) { Text("兑换记录") }
            }
        }
    }
}

@Composable
private fun AccountChip(name: String, enabled: Boolean, onRemove: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Surface(shape = CircleShape, color = scheme.secondaryContainer) {
        Row(Modifier.padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                name,
                style = MaterialTheme.typography.labelMedium,
                color = scheme.onSecondaryContainer,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 145.dp)
            )
            IconButton(onClick = onRemove, enabled = enabled, modifier = Modifier.size(40.dp)) {
                Icon(Icons.Default.Close, contentDescription = "删除账号 $name", modifier = Modifier.size(15.dp))
            }
        }
    }
}

@Composable
private fun ManualRedeemCard(
    input: String,
    onInputChange: (String) -> Unit,
    onPaste: () -> Unit,
    onRedeem: () -> Unit,
    hasAccounts: Boolean,
    busy: Boolean,
    redeeming: Boolean
) {
    val scheme = MaterialTheme.colorScheme
    CdkCard(cornerRadius = 18.dp) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconTile(Icons.Default.Edit, scheme.tertiaryContainer, scheme.onTertiaryContainer)
                Column(Modifier.padding(start = 10.dp)) {
                    Text("手动兑换", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Text(
                        if (hasAccounts) "多个兑换码可用换行、空格或逗号分隔" else "请先添加游戏昵称",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant
                    )
                }
            }
            OutlinedTextField(
                value = input,
                onValueChange = onInputChange,
                modifier = Modifier.fillMaxWidth(),
                enabled = !redeeming,
                minLines = 2,
                maxLines = 5,
                label = { Text("输入或粘贴兑换码") },
                shape = RoundedCornerShape(12.dp)
            )
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onPaste, enabled = !redeeming) { Text("粘贴") }
                Spacer(Modifier.weight(1f))
                Button(
                    onClick = onRedeem,
                    enabled = hasAccounts && input.isNotBlank() && !busy,
                    shape = RoundedCornerShape(12.dp)
                ) {
                    if (redeeming) RedeemProgress() else Text("立即兑换")
                }
            }
        }
    }
}

@Composable
private fun IconTile(icon: ImageVector, color: Color, tint: Color, size: Dp = 36.dp) {
    Surface(modifier = Modifier.size(size), shape = RoundedCornerShape(11.dp), color = color) {
        Box(contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(21.dp))
        }
    }
}

@Composable
private fun CdkTicket(
    cdk: CdkItem,
    status: CdkCodeStatus,
    hasAccounts: Boolean,
    busy: Boolean,
    redeeming: Boolean,
    onCopy: () -> Unit,
    onRedeem: () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    val expiry = if (cdk.endAt <= 0) "长期有效" else "有效期至 ${formatDate(cdk.endAt)}"
    CdkCard(cornerRadius = 16.dp) {
        Column {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 6.dp, end = 6.dp, top = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(onClickLabel = "复制兑换码", onClick = onCopy)
                        .padding(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconTile(
                        Icons.Default.CardGiftcard,
                        if (cdk.expired) scheme.surfaceVariant else scheme.primaryContainer,
                        if (cdk.expired) scheme.onSurfaceVariant else scheme.onPrimaryContainer,
                        size = 44.dp
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            cdk.code,
                            style = MaterialTheme.typography.titleMedium,
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            color = if (cdk.expired) scheme.onSurfaceVariant else scheme.onSurface,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (cdk.reward.isNotBlank()) {
                            Surface(shape = RoundedCornerShape(6.dp), color = scheme.surfaceContainerHigh) {
                                Text(
                                    cdk.reward,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = scheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
                FilledTonalButton(
                    onClick = onCopy,
                    shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp)
                ) {
                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("复制")
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 46.dp).padding(horizontal = 14.dp, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    expiry,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.labelSmall,
                    color = scheme.onSurfaceVariant
                )
                when {
                    status == CdkCodeStatus.REDEEMED || status == CdkCodeStatus.TERMINAL_FAILURE ->
                        CdkSettlementBadge(status)
                    cdk.expired -> StatusBadge(text = "已过期")
                    hasAccounts -> Button(
                        onClick = onRedeem,
                        enabled = !busy,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp)
                    ) {
                        if (redeeming) RedeemProgress() else Text("兑换")
                    }
                }
            }
        }
    }
}

@Composable
private fun CdkSettlementBadge(status: CdkCodeStatus) {
    val redeemed = status == CdkCodeStatus.REDEEMED
    val scheme = MaterialTheme.colorScheme
    val badgeScheme = remember(scheme, redeemed) {
        val accent = appColorScheme(
            theme = if (redeemed) AppTheme.GREEN else AppTheme.ORANGE,
            dark = scheme.background.luminance() < 0.5f
        )
        if (redeemed) {
            scheme.copy(tertiaryContainer = accent.primaryContainer, onTertiaryContainer = accent.onPrimaryContainer)
        } else {
            scheme.copy(secondaryContainer = accent.primaryContainer, onSecondaryContainer = accent.onPrimaryContainer)
        }
    }
    MaterialTheme(colorScheme = badgeScheme) {
        if (redeemed) StatusBadge(text = "已兑换", tone = StatusTone.SUCCESS)
        else StatusBadge(text = "已失效", tone = StatusTone.WARNING)
    }
}

@Composable
private fun RedeemProgress() {
    CircularProgressIndicator(Modifier.size(14.dp), color = LocalContentColor.current, strokeWidth = 2.dp)
    Spacer(Modifier.width(6.dp))
    Text("兑换中…")
}

private fun formatDate(epochSeconds: Long): String =
    SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(epochSeconds * 1000))

@Composable
private fun BatchResultDialog(batch: BatchRedeemSummary, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(24.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        title = { Text("兑换结果") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(batchResultText(batch), style = MaterialTheme.typography.bodyMedium)
                if (batch.aggregate.successCount > 0) {
                    Text(
                        "成功的奖励已发往游戏内邮箱，重启游戏后查收。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (batch.perAccount.isNotEmpty()) {
                    LazyColumn(Modifier.heightIn(max = 320.dp)) {
                        items(batch.perAccount, key = { it.accountId }) { row ->
                            RedeemAccountResultRow(row)
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("好") } }
    )
}

@Composable
private fun HistoryDialog(history: List<RedeemRecord>, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(24.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        title = { Text("兑换记录") },
        text = {
            if (history.isEmpty()) {
                Text("还没有成功兑换的记录")
            } else {
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    items(history, key = { "${it.at}-${it.code}-${it.userId}" }) { record ->
                        Column(Modifier.padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(record.code, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
                            Text(
                                listOf(record.reward, record.userId, formatDate(record.at))
                                    .filter { it.isNotBlank() }.joinToString(" · "),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        HorizontalDivider()
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } }
    )
}
