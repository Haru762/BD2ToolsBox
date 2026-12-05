package com.bd2toolsbox.core.storage

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import com.bd2toolsbox.utils.SafManager
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SafDocumentIdentityTest {
    @Test fun onlyRealDescendantsWithTheSameAuthorityAreCovered() {
        mockkStatic(DocumentsContract::class)
        try {
            val authority = "com.android.externalstorage.documents"
            val uri = mockk<Uri>()
            every { uri.authority } returns authority
            every { DocumentsContract.getTreeDocumentId(uri) } returns "primary:Mods"
            val root = requireNotNull(SafManager.treeIdentity(uri))
            assertTrue(root.contains(SafManager.DocumentIdentity(authority, "primary:Mods/costumes")))
            assertFalse(root.contains(SafManager.DocumentIdentity(authority, "primary:ModsOther")))
            assertFalse(root.contains(SafManager.DocumentIdentity("another.provider", "primary:Mods/costumes")))
        } finally {
            unmockkStatic(DocumentsContract::class)
        }
    }

    @Test fun readOnlyPickerResultDoesNotRequestWritePermissionOnPersistence() {
        val uri = mockk<Uri>()
        val intent = mockk<Intent>()
        every { intent.data } returns uri
        every { intent.flags } returns
            (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        assertEquals(uri, SafManager.PickDirectoryWithSpecialAccess().parseResult(Activity.RESULT_OK, intent))
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, SafManager.consumeDirectoryGrant(uri))
    }
}
