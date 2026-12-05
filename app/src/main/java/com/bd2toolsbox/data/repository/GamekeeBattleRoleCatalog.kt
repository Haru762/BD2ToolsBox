package com.bd2toolsbox.data.repository

import android.content.Context
import android.util.Log
import com.bd2toolsbox.core.fileaccess.AtomicFileWriter
import com.bd2toolsbox.data.remote.GamekeeApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** Resolves the compact GameKee battle IDs against an immutable, per-render dictionary. */
internal object GamekeeBattleRoleCatalog {
    private const val TAG = "GamekeeRoleCatalog"
    private const val ASSET = "bd2_roles_battle.json"
    internal const val ONLINE_URL = "https://cdnimg-v2.gamekee.com/wiki2.0/bd2roles/data.json"
    internal const val ONLINE_CACHE_PATH = "gamekee/bd2_roles_battle_online.json"
    private const val FRESH_MS = 6 * 60 * 60 * 1000L
    private const val RETRY_MS = 15 * 60 * 1000L
    private const val MAX_BYTES = 8 * 1024 * 1024

    data class Potential(val image: String?, val description: String)
    data class Strengthen(val name: String, val image: String?, val sp: Int?, val recover: Int?, val cd: Int?, val description: String)

    data class Skin(
        val name: String,
        val nameCode: String,
        val icon: String?,
        val repel: String?,
        val damageTypeIcon: String?,
        val skillIcon: String?,
        val skillCastIcon: String?,
        val skillName: String,
        val potentials: List<Potential>,
        val strengthens: List<Strengthen>
    ) {
        val styleTab: Int? get() = nameCode.substringAfter('-', "").toIntOrNull()?.takeIf { it > 0 }

        fun strengthen(level: Int?, potential: Int): Strengthen? {
            val full = level == 5 && potentials.isNotEmpty() && potential >= potentials.size
            return (if (full) strengthens.firstOrNull { it.name in MAX_STRENGTHEN } else null)
                ?: strengthens.firstOrNull { it.name == "+$level" }
                ?: strengthens.firstOrNull { it.name == "+0" }
                ?: strengthens.firstOrNull()
        }

        fun rangeImage(level: Int?, potential: Int): String? =
            potentials.take(potential.coerceAtLeast(0)).firstOrNull { it.description.isBlank() && it.image != null }?.image
                ?: strengthen(level, potential)?.image
    }

    data class Role(
        val contentId: Long,
        val name: String,
        val icon: String?,
        val icon1: String?,
        val stars: Int?,
        val element: String,
        val elementIcon: String?,
        val damage: String,
        val damageTypeIcon: String?,
        val skins: List<Skin>
    )

    data class Pet(
        val name: String,
        val icon: String?,
        val skillImage: String?,
        val skillName: String,
        val skillDesc: String,
        val repel: String?,
        val damageTypeIcon: String?,
        val sp: Int?,
        val cd: Int?
    )

    data class ResolvedRoleSkin(val role: Role, val skin: Skin)

    class Snapshot internal constructor(
        val revision: String,
        private val byCode: Map<String, ResolvedRoleSkin> = emptyMap(),
        private val byContent: Map<Long, Role> = emptyMap(),
        private val byId: Map<Int, Role> = emptyMap(),
        private val byName: Map<String, Role> = emptyMap(),
        private val petById: Map<String, Pet> = emptyMap(),
        private val petByName: Map<String, Pet> = emptyMap(),
        private val fallback: Snapshot? = null
    ) {
        fun skin(nameCode: String?): ResolvedRoleSkin? = byCode[nameCode?.trim()] ?: fallback?.skin(nameCode)
        fun role(contentId: Long?): Role? = byContent[contentId] ?: fallback?.role(contentId)
        fun roleByIdOrName(id: Int?, name: String?): Role? = byId[id] ?: byName[name?.trim()] ?: fallback?.roleByIdOrName(id, name)
        fun pet(id: String?, name: String?): Pet? = petById[id?.trim()] ?: petByName[name?.trim()] ?: fallback?.pet(id, name)

        fun withFallback(base: Snapshot): Snapshot = Snapshot(
            "$revision-${base.revision}", byCode, byContent, byId, byName, petById, petByName, base
        )
    }

    private val maxFileAge = 0L until FRESH_MS
    private val MAX_STRENGTHEN = setOf("满破满潜力", "满破满潜能", "满破满潜")
    private val lock = Any()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var bundled: Snapshot? = null
    private var online: Snapshot? = null
    private var loadedFile: File? = null
    private var refresh: Job? = null
    private var nextRefresh = 0L
    private var generation = 0L

    fun load(context: Context? = null): Snapshot = synchronized(lock) {
        val base = bundled ?: (loadBundled(context)?.let(::parse) ?: Snapshot("builtin-missing")).also { bundled = it }
        if (context == null) return@synchronized base
        val file = File(context.cacheDir, ONLINE_CACHE_PATH)
        if (loadedFile != file) {
            online = readOnline(file)?.withFallback(base)
            loadedFile = file
        }
        online ?: base
    }

    fun refreshInBackground(context: Context, api: GamekeeApi) {
        val file = File(context.cacheDir, ONLINE_CACHE_PATH)
        synchronized(lock) {
            load(context)
            val now = System.currentTimeMillis()
            if (refresh?.isActive == true || now < nextRefresh) return
            if (online != null && now - file.lastModified() in maxFileAge) return
            val token = generation
            nextRefresh = now + RETRY_MS
            refresh = scope.launch {
                // This uses the same Referer handling as GameKee's other public CDN data.
                val raw = api.getJson(ONLINE_URL, referer = true) ?: return@launch
                val parsed = parse(raw) ?: return@launch
                ensureActive()
                synchronized(lock) publish@{
                    if (token != generation || loadedFile != file) return@publish
                    online = parsed.withFallback(requireNotNull(bundled))
                    nextRefresh = System.currentTimeMillis() + FRESH_MS
                    try {
                        AtomicFileWriter().write(file) { it.write(raw.toByteArray(Charsets.UTF_8)) }
                    } catch (e: IOException) {
                        Log.w(TAG, "角色图鉴在线缓存写入失败", e)
                    }
                }
            }
        }
    }

    fun clearOnlineCache(context: Context) {
        synchronized(lock) {
            generation++
            refresh?.cancel()
            refresh = null
            nextRefresh = 0L
            loadedFile = null
            online = null
            File(context.cacheDir, ONLINE_CACHE_PATH).delete()
        }
    }

    private fun readOnline(file: File): Snapshot? = try {
        if (file.isFile && file.length() in 1L..MAX_BYTES.toLong()) parse(file.readText()) else null
    } catch (_: IOException) {
        null
    }

    private fun loadBundled(context: Context?): String? {
        if (context != null) {
            return try { context.assets.open(ASSET).bufferedReader().use { it.readText() } }
            catch (_: IOException) { null }
        }
        // Pure renderer tests can also be run directly from the repository or app directory.
        javaClass.classLoader?.getResourceAsStream(ASSET)?.let { return it.bufferedReader().use { reader -> reader.readText() } }
        return listOf(File("src/main/assets", ASSET), File("app/src/main/assets", ASSET))
            .firstOrNull { it.isFile }?.readText()
    }

    internal fun parse(raw: String): Snapshot? {
        if (raw.length > MAX_BYTES) return null
        val root = parseObject(raw) ?: return null
        val data = root.obj("data") ?: root
        val byCode = HashMap<String, ResolvedRoleSkin>()
        val byContent = HashMap<Long, Role>()
        val byId = HashMap<Int, Role>()
        val byName = HashMap<String, Role>()
        for (group in data.array("role").objects()) {
            for (obj in group.array("children").objects()) {
                val contentId = obj.long("content_id")?.takeIf { it > 0 } ?: continue
                val name = obj.text("name")?.takeIf(String::isNotBlank) ?: continue
                val damageIcon = wikiUrl(obj.text("damage_type"))
                val skins = obj.array("skin").objects().mapNotNull { skin ->
                    val code = skin.text("name_code")?.takeIf(String::isNotBlank) ?: return@mapNotNull null
                    val skills = skin.obj("skills")
                    Skin(
                        skin.text("name").orEmpty(), code, wikiUrl(skin.text("icon")), wikiUrl(skin.text("repel")),
                        wikiUrl(skin.text("damage_type")) ?: damageIcon, wikiUrl(skin.text("skill_icon")),
                        wikiUrl(skin.text("skill_cast_icon")), skin.text("skill_name").orEmpty(),
                        skills?.array("potential").objects().map { Potential(wikiUrl(it.text("image")), it.text("desc").orEmpty()) },
                        skills?.array("strengthen").objects().mapNotNull strengthen@{
                            val level = it.text("name")?.takeIf(String::isNotBlank) ?: return@strengthen null
                            Strengthen(level, wikiUrl(it.text("image")), it.int("sp"), it.int("sp_recover"), it.int("cd"), it.text("desc").orEmpty())
                        }
                    )
                }
                val role = Role(
                    contentId, name, wikiUrl(obj.text("icon")), wikiUrl(obj.text("icon_1")),
                    (obj.text("star") ?: group.text("star"))?.filter(Char::isDigit)?.toIntOrNull()?.takeIf { it in 1..6 },
                    obj.text("attr").orEmpty(), wikiUrl(obj.text("attr_icon")), obj.text("damage").orEmpty(), damageIcon, skins
                )
                byContent[contentId] = role
                obj.int("id")?.takeIf { it > 0 }?.let { byId[it] = role }
                byName[name] = role
                skins.forEach { byCode[it.nameCode] = ResolvedRoleSkin(role, it) }
            }
        }
        // Ignore failed/placeholder responses rather than replacing a working catalog with them.
        if (byCode.isEmpty()) return null
        val petsById = HashMap<String, Pet>()
        val petsByName = HashMap<String, Pet>()
        for (obj in data.array("pet").objects()) {
            val name = obj.text("name")?.takeIf(String::isNotBlank) ?: continue
            val pet = Pet(name, wikiUrl(obj.text("icon")), wikiUrl(obj.text("skill_image")), obj.text("skill_name").orEmpty(),
                obj.text("skill_desc").orEmpty(), wikiUrl(obj.text("repel")), wikiUrl(obj.text("damage_type")), obj.int("sp"), obj.int("cd"))
            obj.text("id")?.takeIf(String::isNotBlank)?.let { petsById[it] = pet }
            petsByName[name] = pet
        }
        val revision = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray()).take(10)
            .joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
        return Snapshot(revision, byCode, byContent, byId, byName, petsById, petsByName)
    }
}
