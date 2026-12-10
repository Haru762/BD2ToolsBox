package com.bd2toolsbox.feature.preview

import com.bd2toolsbox.core.i18n.I18n
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 预览页多形态实时切换与「所见即所得直装」会话桥（纯 Kotlin，无 Android / UI 依赖，符合 R3/R4）。
 *
 * `MainViewModel` 在拉起预览前注册当前皮肤的全部候选形态与按需解压回调；
 * `SpinePreviewActivity` 在底部控制坞中展示形态胶囊与 Spine Skin 选项：
 * - 点击其他形态胶囊 → 调用 [prepareVariant] 在原预览页内即时热切换骨骼与贴图，不退出预览；
 * - 点击「装入此形态 / 秒切此形态」→ 通过 [installRequests] 发回所选形态 URI 与需要烘焙进 default 的 Spine Skin。
 */
data class PreviewVariantOption(
    val uriString: String,
    val label: String,
    val isInstalled: Boolean,
    val isFastCached: Boolean
)

data class PreparedPreviewPaths(
    val skelPath: String?,
    val atlasPath: String?,
    val error: String? = null
)

data class PreviewVariantSession(
    val sessionId: String,
    val title: String,
    val activeUriString: String,
    val options: List<PreviewVariantOption>,
    val loader: suspend (uriString: String) -> PreparedPreviewPaths
)

data class PreviewInstallRequest(
    val uriString: String,
    val bakedSpineSkin: String? = null
)

object PreviewVariantBridge {
    private val _session = MutableStateFlow<PreviewVariantSession?>(null)
    val session: StateFlow<PreviewVariantSession?> = _session.asStateFlow()

    private val _installRequests = MutableSharedFlow<PreviewInstallRequest>(extraBufferCapacity = 4)
    val installRequests: SharedFlow<PreviewInstallRequest> = _installRequests.asSharedFlow()

    fun publishSession(session: PreviewVariantSession?) {
        _session.value = session
    }

    fun clearSession(sessionId: String?) {
        if (sessionId == null || _session.value?.sessionId == sessionId) {
            _session.value = null
        }
    }

    suspend fun prepareVariant(sessionId: String, uriString: String): PreparedPreviewPaths {
        val current = _session.value
        if (current == null || current.sessionId != sessionId) {
            return PreparedPreviewPaths(
                null,
                null,
                I18n.tr("预览会话已过期，请返回列表重新打开", "Preview session expired. Please reopen from the mod list.")
            )
        }
        val result = current.loader(uriString)
        if (result.skelPath != null && result.atlasPath != null && _session.value?.sessionId == sessionId) {
            _session.value = current.copy(activeUriString = uriString)
        }
        return result
    }

    fun requestInstall(uriString: String, bakedSpineSkin: String?) {
        val cleanSkin = bakedSpineSkin?.trim()?.takeIf { it.isNotEmpty() && !it.equals("default", ignoreCase = true) }
        _installRequests.tryEmit(PreviewInstallRequest(uriString, cleanSkin))
    }
}
