package com.bd2toolsbox.utils

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.result.contract.ActivityResultContract
import java.util.concurrent.atomic.AtomicReference

/** mod 源目录的 SAF 选择入口。 */
class SafManager {

    internal data class DocumentIdentity(val authority: String, val documentId: String) {
        fun contains(other: DocumentIdentity): Boolean {
            if (authority != other.authority) return false
            if (documentId == other.documentId) return true
            val separator = if (authority == "com.android.externalstorage.documents" && documentId.endsWith(':')) "" else "/"
            return other.documentId.startsWith(documentId + separator)
        }
    }

    companion object {
        internal const val ACCESS_FLAGS =
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        private val lastDirectoryGrant = AtomicReference<Pair<Uri, Int>?>(null)

        internal fun treeIdentity(uri: Uri): DocumentIdentity? =
            identity(uri, DocumentsContract::getTreeDocumentId)

        internal fun documentIdentity(uri: Uri): DocumentIdentity? =
            identity(uri, DocumentsContract::getDocumentId)

        private fun identity(uri: Uri, getId: (Uri) -> String): DocumentIdentity? = try {
            val authority = uri.authority
            val id = getId(uri)
            if (authority.isNullOrBlank() || id.isBlank()) null else DocumentIdentity(authority, id)
        } catch (_: Exception) {
            null
        }

        internal fun consumeDirectoryGrant(uri: Uri): Int =
            lastDirectoryGrant.getAndSet(null)?.takeIf { it.first == uri }?.second
                ?: Intent.FLAG_GRANT_READ_URI_PERMISSION

        /**
         * 打开目录选择器。刻意不设 INITIAL_URI：早期版本把它指向游戏
         * UnityCache/Shared（写入目标），选 mod 文件夹每次都要先导航出来；
         * 交给系统记上次的位置更贴近用户放 mod 的地方。
         */
        fun createAccessIntent(): Intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(
            ACCESS_FLAGS or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION
        )
    }

    /** ActivityResult 契约：拉起目录选择器，返回选中的树 URI。
     *  权限持久化由调用方负责（takePersistableUriPermission）。 */
    class PickDirectoryWithSpecialAccess : ActivityResultContract<Unit, Uri?>() {
        override fun createIntent(context: Context, input: Unit): Intent =
            SafManager.createAccessIntent()

        override fun parseResult(resultCode: Int, intent: Intent?): Uri? {
            val uri = intent?.data?.takeIf { resultCode == Activity.RESULT_OK }
            // Keep the URI-only launcher API; the consumer still uses the actual grant.
            lastDirectoryGrant.set(uri?.let { it to ((intent?.flags ?: 0) and ACCESS_FLAGS) })
            return uri
        }
    }
}
