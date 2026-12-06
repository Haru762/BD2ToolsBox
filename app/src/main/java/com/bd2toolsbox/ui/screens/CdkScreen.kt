package com.bd2toolsbox.ui.screens

import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bd2toolsbox.data.model.CdkItem
import com.bd2toolsbox.data.model.RedeemRecord
import com.bd2toolsbox.feature.cdk.BatchRedeemSummary
import com.bd2toolsbox.feature.cdk.CdkCodeStatus
import com.bd2toolsbox.feature.cdk.CdkUiState
import com.bd2toolsbox.feature.cdk.CdkViewModel
import com.bd2toolsbox.feature.cdk.resultLabel
import com.bd2toolsbox.ui.components.GlassElevation
import com.bd2toolsbox.ui.components.LiquidGlassCard
import com.bd2toolsbox.ui.components.LiquidGlassPill
import com.bd2toolsbox.ui.components.LocalGlassChromePadding
import com.bd2toolsbox.ui.components.RedeemAccountResultRow
import com.bd2toolsbox.ui.components.StatusBadge
import com.bd2toolsbox.ui.components.StatusTone
import com.bd2toolsbox.ui.components.batchResultText
import com.bd2toolsbox.ui.components.liquidGlass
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
    val chromePadding = LocalGlassChromePadding.current

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = 16.dp,
            end = 16.dp,
            top = chromePadding.calculateTopPadding() + 10.dp,
            bottom = chromePadding.calculateBottomPadding() + 16.dp
        ),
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
                            LiquidGlassPill(onClick = ::refresh, enabled = !busy) { Text("重试") }
                        }
                    }
                }
            }
        } else {
            val (expired, active) = codes.partition { it.expired }
            item(key = "coupons-heading") {
                Text(
                    "兑换码列表",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp).semantics { heading() }
                )
            }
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
private fun CdkCard(
    cornerRadius: Dp = 22.dp,
    tint: Color = Color.Unspecified,
    content: @Composable () -> Unit
) {
    LiquidGlassCard(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(cornerRadius),
        tint = tint
    ) { content() }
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
    CdkCard(tint = scheme.primaryContainer.copy(alpha = 0.24f)) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconTile(Icons.Default.Person, scheme.primaryContainer, scheme.onPrimaryContainer)
                Column(Modifier.weight(1f).padding(start = 10.dp)) {
                    Text("绑定游戏昵称", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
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
                        Icon(Icons.Default.Refresh, contentDescription = "刷新兑换码", modifier = Modifier.size(20.dp))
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
                CdkGlassField(
                    value = newAccount,
                    onValueChange = onNewAccount,
                    modifier = Modifier.weight(1f),
                    singleLine = true,
                    label = "游戏内昵称"
                )
                FilledTonalButton(
                    onClick = onAddAccount,
                    modifier = Modifier.height(46.dp),
                    enabled = !busy && newAccount.isNotBlank(),
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 16.dp)
                ) { Text("添加", fontWeight = FontWeight.SemiBold, maxLines = 1) }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = onRedeemAll,
                    modifier = Modifier.weight(1f).height(44.dp),
                    enabled = !busy && accounts.isNotEmpty() && pendingCount > 0,
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 10.dp)
                ) {
                    if (batchRedeeming) {
                        RedeemProgress()
                    } else {
                        Text(
                            "一键兑换可用码 ($pendingCount)",
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                OutlinedButton(
                    onClick = onShowHistory,
                    modifier = Modifier.height(44.dp),
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 12.dp)
                ) { Text("兑换记录", maxLines = 1) }
            }
        }
    }
}

@Composable
private fun AccountChip(name: String, enabled: Boolean, onRemove: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(
        Modifier.height(32.dp)
            .background(scheme.secondaryContainer.copy(alpha = 0.65f), CircleShape)
            .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            name,
            style = MaterialTheme.typography.labelMedium,
            color = scheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 145.dp)
        )
        IconButton(
            onClick = onRemove,
            modifier = Modifier.size(24.dp),
            enabled = enabled,
            colors = IconButtonDefaults.iconButtonColors(
                containerColor = scheme.onSurface.copy(alpha = 0.08f),
                contentColor = scheme.onSurfaceVariant
            )
        ) {
            Icon(Icons.Default.Close, contentDescription = "删除账号 $name", modifier = Modifier.size(15.dp))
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
    CdkCard(tint = scheme.tertiaryContainer.copy(alpha = 0.18f)) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconTile(Icons.Default.Edit, scheme.tertiaryContainer, scheme.onTertiaryContainer)
                Column(Modifier.padding(start = 10.dp)) {
                    Text("手动兑换", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    Text(
                        if (hasAccounts) "多个兑换码可用换行、空格或逗号分隔" else "请先添加游戏昵称",
                        style = MaterialTheme.typography.bodySmall,
                        color = scheme.onSurfaceVariant
                    )
                }
            }
            CdkGlassField(
                value = input,
                onValueChange = onInputChange,
                modifier = Modifier.fillMaxWidth(),
                enabled = !redeeming,
                minLines = 2,
                maxLines = 5,
                label = "输入或粘贴兑换码"
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(
                    onClick = onPaste,
                    modifier = Modifier.height(44.dp),
                    enabled = !redeeming,
                    contentPadding = PaddingValues(horizontal = 12.dp)
                ) { Text("粘贴") }
                Button(
                    onClick = onRedeem,
                    modifier = Modifier.height(44.dp),
                    enabled = hasAccounts && input.isNotBlank() && !busy,
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 16.dp)
                ) {
                    if (redeeming) RedeemProgress() else Text("立即兑换", fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
private fun CdkGlassField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    singleLine: Boolean = false,
    minLines: Int = 1,
    maxLines: Int = 1
) {
    val container = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.24f)
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        modifier = modifier,
        enabled = enabled,
        singleLine = singleLine,
        minLines = minLines,
        maxLines = maxLines,
        shape = RoundedCornerShape(15.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = container,
            unfocusedContainerColor = container
        )
    )
}

@Composable
private fun IconTile(icon: ImageVector, color: Color, tint: Color, size: Dp = 36.dp) {
    Box(
        modifier = Modifier.size(size).background(color, RoundedCornerShape(13.dp)),
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp), tint = tint)
    }
}

@OptIn(ExperimentalLayoutApi::class)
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
    val settled = status == CdkCodeStatus.REDEEMED || status == CdkCodeStatus.TERMINAL_FAILURE
    val dimmed = settled || cdk.expired
    val accent = if (dimmed) scheme.surfaceContainerHigh else scheme.primaryContainer
    CdkCard(cornerRadius = 20.dp, tint = accent.copy(alpha = if (dimmed) 0.1f else 0.24f)) {
        Column {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 14.dp, bottom = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconTile(
                    Icons.Default.CardGiftcard, accent,
                    if (dimmed) scheme.onSurfaceVariant else scheme.onPrimaryContainer,
                    size = 42.dp
                )
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(
                        cdk.code,
                        style = MaterialTheme.typography.titleMedium,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.5.sp,
                        color = if (dimmed) scheme.onSurfaceVariant else scheme.onSurface
                    )
                    if (cdk.reward.isNotBlank()) {
                        Text(
                            cdk.reward,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                            color = if (dimmed) scheme.onSurfaceVariant else scheme.primary
                        )
                    }
                }
            }
            TicketPerforation()
            Column(
                Modifier.fillMaxWidth().padding(start = 14.dp, end = 14.dp, top = 4.dp, bottom = 4.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        expiry,
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.labelMedium,
                        color = scheme.onSurfaceVariant
                    )
                    when {
                        settled -> CdkSettlementBadge(status)
                        cdk.expired -> StatusBadge(text = "已过期")
                        else -> StatusBadge(text = "可用", tone = StatusTone.INFO)
                    }
                }
                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End)
                ) {
                    TextButton(onClick = onCopy) {
                        Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(5.dp))
                        Text("复制")
                    }
                    if (!dimmed && hasAccounts) {
                        LiquidGlassPill(onClick = onRedeem, enabled = !busy, active = true) {
                            if (redeeming) RedeemProgress() else Text("兑换", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TicketPerforation() {
    val color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)
    Canvas(Modifier.fillMaxWidth().height(10.dp)) {
        val y = size.height / 2f
        val inset = 12.dp.toPx()
        val radius = 3.dp.toPx()
        if (size.width > inset * 2f) {
            drawLine(
                color = color,
                start = Offset(inset, y),
                end = Offset(size.width - inset, y),
                strokeWidth = 1.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 4.dp.toPx()))
            )
            drawCircle(color, radius, center = Offset(radius, y))
            drawCircle(color, radius, center = Offset(size.width - radius, y))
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
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.size(14.dp), color = LocalContentColor.current, strokeWidth = 2.dp)
        Text("兑换中…", maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

private fun formatDate(epochSeconds: Long): String =
    SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(epochSeconds * 1000))

private val CdkDialogShape = RoundedCornerShape(24.dp)

@Composable
private fun BatchResultDialog(batch: BatchRedeemSummary, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.liquidGlass(CdkDialogShape, GlassElevation.Sheet),
        shape = CdkDialogShape,
        containerColor = Color.Transparent,
        tonalElevation = 0.dp,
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
        confirmButton = { LiquidGlassPill(onClick = onDismiss, active = true) { Text("好") } }
    )
}

@Composable
private fun HistoryDialog(history: List<RedeemRecord>, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.liquidGlass(CdkDialogShape, GlassElevation.Sheet),
        shape = CdkDialogShape,
        containerColor = Color.Transparent,
        tonalElevation = 0.dp,
        title = { Text("兑换记录") },
        text = {
            if (history.isEmpty()) {
                Text("还没有成功兑换的记录")
            } else {
                LazyColumn(
                    Modifier.heightIn(max = 360.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    items(history, key = { "${it.at}-${it.code}-${it.userId}" }) { record ->
                        LiquidGlassCard(Modifier.fillMaxWidth(), elevation = GlassElevation.Subtle) {
                            Column(
                                Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Text(record.code, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold)
                                Text(
                                    listOf(record.reward, record.userId, formatDate(record.at))
                                        .filter { it.isNotBlank() }.joinToString(" · "),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { LiquidGlassPill(onClick = onDismiss, active = true) { Text("关闭") } }
    )
}
