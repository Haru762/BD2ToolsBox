package com.bd2toolsbox.core.storage

import android.content.Context
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.zip.GZIPInputStream

object CatalogSeedInstaller {
    private const val SEED_DIRECTORY = "catalog_seed"
    private val seedName = Regex("""([a-z_]+)_(HD|SD)_([0-9]+)\.json\.gz""")

    @Volatile private var seededDir: String? = null

    fun ensureSeeded(context: Context) {
        val filesDir = runCatching { context.filesDir }.getOrNull() ?: return
        val path = filesDir.absolutePath
        if (seededDir == path) return

        synchronized(this) {
            if (seededDir == path) return
            val assets = runCatching { context.assets }.getOrNull() ?: return
            val names = runCatching { assets.list(SEED_DIRECTORY) }.getOrNull() ?: return
            var complete = true
            for (name in names) {
                val match = seedName.matchEntire(name) ?: continue
                val (stem, quality, version) = match.destructured
                val table = CatalogCacheTable.entries.firstOrNull { it.stem == stem } ?: continue
                val seeded = runCatching {
                    if (!LocalCatalogCacheReader.hasValidVersionAtLeast(filesDir, table, quality, version)) {
                        val target = File(filesDir, name.removeSuffix(".gz"))
                        val staged = File.createTempFile(".catalog-seed-", ".tmp", filesDir)
                        try {
                            assets.open("$SEED_DIRECTORY/$name").use { compressed ->
                                GZIPInputStream(compressed).use { input ->
                                    staged.outputStream().use { input.copyTo(it) }
                                }
                            }
                            Files.move(staged.toPath(), target.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
                        } finally {
                            staged.delete()
                        }
                    }
                }
                if (seeded.isFailure) complete = false
            }
            // A transient asset or IO failure should not prevent a later retry.
            if (complete) seededDir = path
        }
    }

    internal fun resetForTest() {
        synchronized(this) { seededDir = null }
    }
}
