package com.bd2toolsbox.data.repository

import android.content.Context
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import org.json.JSONObject

/**
 * 角色附加信息：性别、是否联动、中文名、头像图文件名。
 *
 * ## 数据从哪来
 *
 * 随 APK 打包的 `assets/character_meta.json`。基础皮肤信息来自 PC 端
 * BD2ModManager（bruhnn 那个，Tauri 应用）exe 里内嵌的 characters.json。
 * NPC 和其他无皮肤条目的角色通过 `extras` 补充，头像优先用 GameKee 的 CDN。
 *
 * 为什么不联网取：那个项目原先在 GitHub 上有 characters.csv，但仓库已经改成
 * Vue 前端项目，manifest 里指的 `src/data/characters.csv` 现在是 404。
 * 没有可靠的更新源，所以随包走 —— 反正这些字段只在新皮肤上线时才变。
 *
 * ## 与 characters.json 的关系
 *
 * 游戏侧的 `characters.json` 仍是角色全量的唯一来源；这里补充性别、中文名和头像。
 * 没有独立条目的单人名字变体可继承可玩角色的信息，性别未知仍不算男或女。
 */
@Singleton
class CharacterMetaRepository @Inject constructor(@param:ApplicationContext private val appContext: Context) {

    companion object {
        private const val TAG = "CharacterMeta"
        private const val ASSET_NAME = "character_meta.json"
        private const val WORD_CHAR = "[\\p{L}\\p{M}\\p{N}_]"
        private val groupName = Regex("\\s+and\\s+", RegexOption.IGNORE_CASE)

        /** 方形头像图标，约 10 KB —— 列表里 40 dp 的头像位用它。 */
        private const val HEAD_BASE =
            "https://raw.githubusercontent.com/myssal/Brown-Dust-2-Asset/" +
                    "refs/heads/master/ui/icon/icon_char/"

        /** 立绘缩略图，约 70 KB —— 角色卡片里每套皮肤那一行用它。 */
        private const val ILLUST_BASE =
            "https://raw.githubusercontent.com/myssal/Brown-Dust-2-Asset/" +
                    "refs/heads/master/ui/illust/illust_inven_char/"
    }

    /** 一套皮肤的附加信息。 */
    data class Costume(
        val costumeId: String,
        val character: String,
        val characterCn: String,
        val costume: String,
        val costumeCn: String,
        val gender: String,
        val isCollab: Boolean,
        val datingId: String,
        val headImage: String,
        val illustImage: String,
        val element: String,
        val grade: Int,
        val skinType: String,
        val gkIconUrl: String = ""
    ) {
        val headUrl: String? get() = headImage.takeIf { it.isNotBlank() }?.let { HEAD_BASE + it }
        val illustUrl: String? get() = illustImage.takeIf { it.isNotBlank() }?.let { ILLUST_BASE + it }
        val fallbackUrls: List<String> =
            listOfNotNull(gkIconUrl.takeIf { it.isNotBlank() }, illustUrl, headUrl).distinct()
    }

    /** 一个角色的汇总信息（取该角色各套皮肤的共有属性 + 一套代表皮肤）。 */
    data class CharacterMeta(
        val name: String,
        val nameCn: String,
        val gender: String,
        val isCollab: Boolean,
        val element: String,
        /** 代表皮肤：按 costume_id 最小的那套，也就是初始形象。 */
        val representative: Costume?,
        val avatarUrl: String = "",
        val gkIconUrl: String = ""
    ) {
        val isMale: Boolean get() = gender.equals("male", true)
        val isFemale: Boolean get() = gender.equals("female", true)
        val avatarUrls: List<String> = representative?.fallbackUrls ?: listOfNotNull(
            gkIconUrl.takeIf { it.isNotBlank() },
            avatarUrl.takeIf { it.isNotBlank() }
        ).distinct()
    }

    private data class Metadata(
        val byCostumeId: Map<String, Costume>,
        val byCharacter: Map<String, CharacterMeta>,
        val playableNames: List<Pair<Regex, CharacterMeta>>,
        val version: String
    ) {
        fun findCharacter(name: String): CharacterMeta? {
            val key = name.trim().lowercase()
            byCharacter[key]?.let { return it }
            if (groupName.containsMatchIn(key)) return null
            return playableNames.firstOrNull { (pattern, _) -> pattern.containsMatchIn(key) }?.second
        }
    }

    @Volatile
    private var metadata: Metadata? = null

    private fun ensureLoaded(): Metadata {
        metadata?.let { return it }
        return synchronized(this) {
            metadata?.let { return@synchronized it }
            val costumes = HashMap<String, Costume>()
            val extras = ArrayList<CharacterMeta>()
            var dataVersion = ""
            try {
                val text = appContext.assets.open(ASSET_NAME).bufferedReader().use { it.readText() }
                val root = JSONObject(text)
                dataVersion = root.optString("dataVersion")
                val arr = root.optJSONArray("costumes")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val cid = o.optString("cid").trim()
                        if (cid.isBlank()) continue
                        costumes[cid] = Costume(
                            costumeId = cid,
                            character = o.optString("char").trim(),
                            characterCn = o.optString("charCn").trim(),
                            costume = o.optString("costume").trim(),
                            costumeCn = o.optString("costumeCn").trim(),
                            gender = o.optString("gender").trim(),
                            isCollab = o.optBoolean("collab"),
                            datingId = o.optString("dating").trim(),
                            headImage = o.optString("head").trim(),
                            illustImage = o.optString("illust").trim(),
                            element = o.optString("element").trim(),
                            grade = o.optInt("grade"),
                            skinType = o.optString("skin").trim(),
                            gkIconUrl = o.optionalHttpsUrl("gkIcon")
                        )
                    }
                }
                val extraArr = root.optJSONArray("extras")
                if (extraArr != null) {
                    for (i in 0 until extraArr.length()) {
                        val o = extraArr.optJSONObject(i) ?: continue
                        val name = o.optString("name").trim()
                        if (name.isBlank()) continue
                        extras += CharacterMeta(
                            name = name,
                            nameCn = o.optString("nameCn").trim(),
                            gender = o.optString("gender").trim(),
                            isCollab = false,
                            element = "",
                            representative = null,
                            avatarUrl = o.optionalHttpsUrl("avatar"),
                            gkIconUrl = o.optionalHttpsUrl("gkIcon")
                        )
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "读取 $ASSET_NAME 失败，性别/联动筛选与头像将不可用", e)
            }

            // 汇总到角色。同一角色的各套皮肤性别/联动一致，取第一套即可；
            // 代表皮肤取 costume_id 最小的那套（编号按上线顺序发，最小的是初始形象）。
            val chars = HashMap<String, CharacterMeta>()
            costumes.values.groupBy { it.character.lowercase() }.forEach { (key, list) ->
                if (key.isBlank() || key == "unknown character" || key == "unknown") return@forEach
                val rep = list.minByOrNull { it.costumeId }
                chars[key] = CharacterMeta(
                    name = rep?.character ?: return@forEach,
                    nameCn = list.firstOrNull { it.characterCn.isNotBlank() }?.characterCn ?: "",
                    gender = list.firstOrNull { it.gender.isNotBlank() }?.gender ?: "",
                    isCollab = list.any { it.isCollab },
                    element = list.firstOrNull { it.element.isNotBlank() }?.element ?: "",
                    representative = rep
                )
            }

            // 最长的完整角色名优先；NPC 只按名称精确查，不用于推断名字变体。
            val playableNames = chars.values
                .sortedWith(compareByDescending<CharacterMeta> { it.name.length }.thenBy { it.name })
                .map {
                    Regex("(?<!$WORD_CHAR)${Regex.escape(it.name)}(?!$WORD_CHAR)", RegexOption.IGNORE_CASE) to it
                }
            extras.forEach { chars.putIfAbsent(it.name.lowercase(), it) }
            Metadata(costumes, chars, playableNames, dataVersion).also {
                metadata = it
                Log.d(TAG, "角色附加信息载入: ${costumes.size} 套皮肤 / ${chars.size} 个角色（数据版本 $dataVersion）")
            }
        }
    }

    private fun JSONObject.optionalHttpsUrl(key: String): String =
        optString(key).trim().takeIf { it.startsWith("https://", ignoreCase = true) }.orEmpty()

    // ---------------------------------------------------------------- 查询

    fun forCharacter(name: String): CharacterMeta? = ensureLoaded().findCharacter(name)

    /** 表已就绪时同步查，未就绪返回 null 且不触发加载 —— 给 Compose 首帧用。 */
    fun peekCharacter(name: String): CharacterMeta? = metadata?.findCharacter(name)

    /** 按尝试顺序返回角色头像的地址。 */
    fun primaryAvatarUrls(characterName: String): List<String> =
        forCharacter(characterName)?.avatarUrls.orEmpty()

    /** 优先预取首页的可玩角色，每组按名称排序。 */
    internal fun allAvatarCharacters(): List<CharacterMeta> =
        ensureLoaded().byCharacter.values.sortedWith(
            compareBy<CharacterMeta> { it.representative == null }.thenBy { it.name.lowercase() }
        )

    fun allRepresentatives(): List<Costume> = allAvatarCharacters().mapNotNull { it.representative }

    fun forCostumeId(costumeId: String): Costume? = ensureLoaded().byCostumeId[costumeId.trim()]

    /**
     * 从资源名/file_id 里剥出 costume_id。
     *
     * mod 侧的 file_id 形如 `char000708`、`cutscene_char004091_1`、`illust_dating16`，
     * 而这里的 costume_id 是纯六位数字（`000708`）。所以取 `char` 后面那六位数字。
     * 取不到就返回 null —— 心契之约的 `illust_datingNN` 没有 char 段，那类走
     * [forDatingId]。
     */
    fun costumeIdFromFileId(fileId: String?): String? {
        val s = fileId?.lowercase() ?: return null
        val m = Regex("char(\\d{6})").find(s) ?: return null
        return m.groupValues[1]
    }

    fun forFileId(fileId: String?): Costume? {
        val cid = costumeIdFromFileId(fileId) ?: return null
        return forCostumeId(cid)
    }

    /** 心契之约按 dating_id 反查（`illust_dating16` -> dating_id "16"）。 */
    fun forDatingId(fileId: String?): Costume? {
        val s = fileId?.lowercase() ?: return null
        val m = Regex("dating(\\d+)").find(s) ?: return null
        val id = m.groupValues[1]
        return ensureLoaded().byCostumeId.values.firstOrNull {
            it.datingId.isNotBlank() && it.datingId.trimStart('0').ifEmpty { "0" } ==
                    id.trimStart('0').ifEmpty { "0" }
        }
    }

    /** Fallback for converted bundles whose resolved family key does not contain a costume id. */
    fun forCharacterAndCostume(character: String?, costume: String?): Costume? {
        val charKey = character?.trim()?.lowercase().orEmpty()
        val costumeKey = costume?.substringBefore(" /")?.trim()?.lowercase().orEmpty()
        if (charKey.isBlank() || costumeKey.isBlank()) return null
        return ensureLoaded().byCostumeId.values.firstOrNull {
            it.character.equals(charKey, ignoreCase = true) &&
                    it.costume.equals(costumeKey, ignoreCase = true)
        }
    }

    /** 数据版本，给设置页显示「附加信息来自哪一版」。 */
    fun version(): String = ensureLoaded().version

    fun counts(): Triple<Int, Int, Int> {
        val chars = ensureLoaded().byCharacter.values
        return Triple(
            chars.count { it.isMale },
            chars.count { it.isFemale },
            chars.count { it.isCollab }
        )
    }
}
