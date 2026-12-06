package com.bd2toolsbox.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.bd2toolsbox.di.rememberUiRepositories
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 角色头像（列表里那个方块）。
 *
 * 图来自 `ui/illust/illust_inven_char/` 的立绘半身像 —— 早先这里是 Q 版小人图标
 * （128 px 的一张小脸），换成立绘是因为角色列表里要答的是「这个人是谁」。
 * 立绘的覆盖也更全：随包数据里 190 套皮肤一套不落。
 *
 * 三种状态刻意分开呈现，否则用户分不清「没图」和「网慢」：
 *   有图        → 画图
 *   还在取      → 灰人形图标
 *   确定没有图  → 角色名首字母
 *
 * 「确定没有」是真实存在的情况：那 12 个 file_id 为 `npc*` 的剧情 NPC
 * （Ailee、Guild Girl、Darian Silverstein 等）在随包的角色附加信息里没有条目，
 * 也就没有可拼的图片文件名 —— 图源仓库里其实有 `illust_npc*` 那套，但「NPC 名 ->
 * npc 编号」的对照表不在随包数据里，取不到就是取不到，不是加载失败。
 * 下载失败（没网、被墙）也归到这一类，同样是「最终没有图」；整趟都失败时
 * 列表上会有一句「请检查网络」（见 CharacterScreen）。
 */
@Composable
fun CharacterAvatar(
    characterName: String,
    modifier: Modifier = Modifier,
    size: Dp = 40.dp,
    cornerRadius: Dp = 12.dp
) {
    val repo = rememberUiRepositories().avatarRepository()
    val epoch by repo.epoch.collectAsStateWithLifecycle()

    // 初值走 peek 那条不建表、不解码的快路：附加数据表已就绪且图已解码时，
    // 首帧就能直接画出来，来回滚动不会每次先闪一下占位图。
    val initial = remember(characterName) {
        repo.peekAvatar(characterName)?.let { (key, _) -> repo.peek(key) }
    }
    var image by remember(characterName) { mutableStateOf(initial) }
    var settled by remember(characterName) { mutableStateOf(initial != null) }

    LaunchedEffect(characterName, epoch) {
        if (image == null) {
            // avatarFor 可能要建表（读 52 KB assets json），所以放 IO 上
            val resolved = withContext(Dispatchers.IO) { repo.avatarFor(characterName) }
            val loaded = resolved?.let { repo.load(it.first, it.second) }
            if (loaded != null) {
                image = loaded
            }
            settled = true
        }
    }

    AvatarFrame(
        image = image,
        size = size,
        cornerRadius = cornerRadius,
        contentDescription = characterName,
        // 取完了还是没图 —— 显示首字母而不是继续摆着加载中的图标
        fallbackText = if (settled) initialOf(characterName) else null,
        modifier = modifier
    )
}

private fun initialOf(name: String): String {
    val c = name.trim().firstOrNull() ?: return "?"
    return if (c.isLetter()) c.uppercaseChar().toString() else "?"
}

/**
 * 某套皮肤的立绘缩略图（角色卡片里每行那个小图）。
 *
 * [fileId] 是 mod 的 file_id（`char000708` / `cutscene_char004091_1` /
 * `illust_dating16`），内部负责剥出 costume_id 或 dating_id 去反查。
 * 找不到立绘时，[fallbackCharacter] 可提供角色头像或首字母。
 */
@Composable
fun SkinThumbnail(
    fileId: String?,
    modifier: Modifier = Modifier,
    size: Dp = 44.dp,
    cornerRadius: Dp = 11.dp,
    contentDescription: String? = null,
    fallbackCharacter: String? = null
) {
    val repo = rememberUiRepositories().avatarRepository()
    val epoch by repo.epoch.collectAsStateWithLifecycle()
    val fallback = fallbackCharacter?.takeIf { it.isNotBlank() }

    var skinImage by remember(fileId, fallbackCharacter) {
        mutableStateOf(fileId?.let(repo::illustForFileId)?.let { (key, _) -> repo.peek(key) })
    }
    var avatarImage by remember(fileId, fallbackCharacter) {
        mutableStateOf(
            if (skinImage == null) fallback?.let(repo::peekAvatar)?.let { (key, _) -> repo.peek(key) }
            else null
        )
    }
    var settled by remember(fileId, fallbackCharacter) { mutableStateOf(false) }

    LaunchedEffect(fileId, fallbackCharacter, epoch) {
        if (skinImage != null) return@LaunchedEffect
        val skin = fileId?.let { withContext(Dispatchers.IO) { repo.illustForFileId(it) } }
        skinImage = skin?.let { (key, url) -> repo.load(key, url) }
        if (skinImage == null && avatarImage == null && fallback != null) {
            val avatar = withContext(Dispatchers.IO) { repo.avatarFor(fallback) }
            avatarImage = avatar?.takeIf { it.first != skin?.first }?.let { (key, url) ->
                repo.load(key, url)
            }
        }
        settled = true
    }

    AvatarFrame(
        image = skinImage ?: avatarImage,
        size = size,
        cornerRadius = cornerRadius,
        contentDescription = contentDescription,
        fallbackText = if (settled) fallback?.let(::initialOf) else null,
        modifier = modifier
    )
}

@Composable
private fun AvatarFrame(
    image: ImageBitmap?,
    size: Dp,
    cornerRadius: Dp,
    contentDescription: String?,
    fallbackText: String?,
    modifier: Modifier = Modifier
) {
    val shape = RoundedCornerShape(cornerRadius)
    val frame = if (image != null) {
        Modifier.clip(shape)
    } else {
        Modifier.liquidGlass(shape = shape, elevation = GlassElevation.Subtle)
    }
    Box(
        modifier = modifier.size(size).then(frame),
        contentAlignment = Alignment.Center
    ) {
        when {
            image != null -> Image(
                bitmap = image,
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(size)
            )
            fallbackText != null -> Text(
                fallbackText,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            else -> Icon(
                Icons.Default.Person,
                contentDescription = contentDescription,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                modifier = Modifier.size(size * 0.55f)
            )
        }
    }
}
