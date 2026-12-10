package com.bd2toolsbox.feature.cdk

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bd2toolsbox.core.i18n.I18n
import com.bd2toolsbox.data.model.CdkItem
import com.bd2toolsbox.data.model.RedeemCodeSettlement
import com.bd2toolsbox.data.model.RedeemRecord
import com.bd2toolsbox.data.repository.Bd2RedeemRepository
import com.bd2toolsbox.data.repository.GamekeeRepository
import com.bd2toolsbox.di.IoDispatcher
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

@HiltViewModel
class CdkViewModel @Inject constructor(
    private val repo: Bd2RedeemRepository,
    private val gamekee: GamekeeRepository,
    @IoDispatcher private val io: CoroutineDispatcher = Dispatchers.IO
) : ViewModel() {
    private val _ui = MutableStateFlow(CdkUiState())
    val ui: StateFlow<CdkUiState> = _ui.asStateFlow()

    private val _startupRedeemNotice = MutableStateFlow<String?>(null)
    val startupRedeemNotice: StateFlow<String?> = _startupRedeemNotice.asStateFlow()

    private val submitMutex = Mutex()
    private val listMutex = Mutex()

    init {
        // MainActivity creates this ViewModel when it enters AppRoot, not when the CDK tab is opened.
        silentAutoRedeemOnStartup()
    }

    fun silentAutoRedeemOnStartup() {
        if (!repo.tryStartStartupRedemption()) return
        viewModelScope.launch {
            try {
                if (withContext(io) { repo.savedUserIds().isEmpty() }) return@launch
                val items = listMutex.withLock { _ui.value.items ?: gamekee.loadCdk() }
                _ui.update { it.copy(items = items) }
                if (items.none { !it.expired }) return@launch
                submitMutex.withLock {
                    val result = repo.autoRedeem(items)
                    val successfulCodes = result.asSequence().map { it.second }
                        .filter { it.success }.map { it.code }.distinct().count()
                    if (successfulCodes > 0) {
                        _startupRedeemNotice.value = I18n.tr(
                            "已自动兑换 $successfulCodes 个新兑换码",
                            "Auto-redeemed $successfulCodes new coupon code(s)"
                        )
                    }
                    refreshLocalState()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Startup must not replace the tab's foreground error or show a notification.
            }
        }
    }

    fun consumeStartupRedeemNotice() {
        _startupRedeemNotice.value = null
    }

    fun refreshAccounts() {
        val accounts = repo.savedUserIds()
        _ui.update { state ->
            if (state.accounts == accounts) state else state.copy(accounts = accounts, codeStatuses = emptyMap())
        }
    }

    fun loadHistory() {
        viewModelScope.launch { refreshLocalState() }
    }

    fun addAccount(userId: String): Boolean {
        val ok = repo.addUserId(userId)
        if (ok) {
            refreshAccounts()
            refreshMarks()
        }
        return ok
    }

    suspend fun removeAccount(userId: String) {
        viewModelScope.async {
            submitMutex.withLock {
                repo.removeUserId(userId)
                refreshLocalState()
            }
        }.await()
    }

    suspend fun loadItems(): Result<List<CdkItem>> = listMutex.withLock {
        _ui.update { it.copy(loading = true, error = null) }
        try {
            val items = gamekee.loadCdk()
            val local = readLocalState()
            _ui.update { local.applyTo(it.copy(items = items)) }
            Result.success(items)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _ui.update { it.copy(error = e.message ?: I18n.tr("加载失败", "Load failed")) }
            Result.failure(e)
        } finally {
            _ui.update { it.copy(loading = false) }
        }
    }

    fun refreshMarks() {
        viewModelScope.launch { refreshLocalState() }
    }

    suspend fun redeemAll(items: List<CdkItem>): RedeemSummary =
        submit { repo.redeemAutoBatch(items) }.aggregate

    suspend fun redeemOne(item: CdkItem): RedeemSummary =
        submit(item.code) { BatchRedeemSummary.fromOutcomes(repo.redeemCodeForAll(item.code, item.reward)) }.aggregate

    suspend fun redeemManualCodes(rawInput: String): BatchRedeemSummary =
        submit { repo.redeemManualCodes(rawInput) }

    /** The caller may leave composition while the ViewModel still owns the redemption. */
    private suspend fun submit(
        code: String? = null,
        redeem: suspend () -> BatchRedeemSummary
    ): BatchRedeemSummary = viewModelScope.async {
        submitMutex.withLock {
            _ui.update { it.copy(batchRedeeming = code == null, redeemingCode = code, error = null) }
            try {
                val result = redeem()
                val local = readLocalState()
                _ui.update { local.applyTo(it.copy(lastSummary = result.aggregate, lastPerAccount = result.perAccount)) }
                result
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _ui.update { it.copy(error = e.message ?: I18n.tr("兑换失败", "Redemption failed")) }
                throw e
            } finally {
                _ui.update { it.copy(batchRedeeming = false, redeemingCode = null) }
            }
        }
    }.await()

    private suspend fun refreshLocalState() {
        val local = readLocalState()
        _ui.update(local::applyTo)
    }

    private suspend fun readLocalState(): LocalState = withContext(io) {
        val accounts = repo.savedUserIds()
        val history = repo.loadHistory()
        LocalState(accounts, history, repo.codeSettlements(history))
    }

    private data class LocalState(
        val accounts: List<String>,
        val history: List<RedeemRecord>,
        val settlements: Map<String, Map<String, RedeemCodeSettlement>>
    ) {
        fun applyTo(state: CdkUiState): CdkUiState {
            val codes = state.items.orEmpty().map { it.code }.toSet() +
                accounts.flatMap { settlements[it].orEmpty().keys }
            return state.copy(accounts = accounts, history = history, codeStatuses = codes.associateWith { code ->
                val perAccount = accounts.map { settlements[it]?.get(code) }
                when {
                    perAccount.isEmpty() || perAccount.any { it == null } -> CdkCodeStatus.PENDING
                    perAccount.all { it == RedeemCodeSettlement.REDEEMED } -> CdkCodeStatus.REDEEMED
                    else -> CdkCodeStatus.TERMINAL_FAILURE
                }
            })
        }
    }
}
