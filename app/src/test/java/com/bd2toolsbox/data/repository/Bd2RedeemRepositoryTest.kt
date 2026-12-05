package com.bd2toolsbox.data.repository

import android.content.Context
import android.content.SharedPreferences
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class Bd2RedeemRepositoryTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun terminalCodesDoNotRepeatAndInvalidNicknameDoesNotAffectOtherAccounts() = runBlocking {
        val repo = repository()
        val requests = mutableListOf<Pair<String, String>>()
        repo.postCoupon = { raw ->
            val submission = requireNotNull(parseObject(raw))
            val account = requireNotNull(submission.text("userId"))
            val code = requireNotNull(submission.text("code"))
            requests += account to code
            val error = if (account == "badNick") "InvalidNickname" else when (code) {
                "INVALID" -> "InvalidCode"
                "EXPIRED" -> "Expired"
                "QUOTA" -> "QuotaExhausted"
                else -> null
            }
            Bd2RedeemRepository.HttpResult(200,
                if (error == null) """{"success":true,"error":null}""" else """{"success":false,"error":null,"errorCode":"$error"}""")
        }
        val input = " invalid，expired;Quota\nvalid、 INVALID "
        val first = repo.redeemManualCodes(input).perAccount.associateBy { it.accountId }
        assertEquals(listOf("badNick" to "INVALID", "goodNick" to "INVALID", "goodNick" to "EXPIRED", "goodNick" to "QUOTA", "goodNick" to "VALID"), requests)
        assertEquals(4, first.getValue("badNick").summary.pendingCount)
        assertEquals(3, first.getValue("goodNick").summary.terminalFailureCount)
        assertEquals(1, first.getValue("goodNick").summary.successCount)
        assertTrue(repo.autoDoneCodes("badNick").isEmpty())
        assertEquals(setOf("VALID"), repo.historyCodes("goodNick"))

        // The second instance checks disk persistence rather than a mutable in-memory set.
        val restored = repository().apply { postCoupon = repo.postCoupon }
        requests.clear()
        val second = restored.redeemManualCodes(input)
        assertEquals(listOf("badNick" to "INVALID"), requests)
        assertEquals(3, second.aggregate.terminalFailureCount)
        assertEquals(1, second.aggregate.alreadyRedeemedCount)
    }

    @Test fun jsonNullIsNotSuccessOrAnErrorMessage() {
        val repo = repository()
        val unknown = repo.parseOutcome("CODE", """{"success":null,"error":null,"errorCode":null,"message":null}""")
        assertFalse(unknown.success)
        assertEquals("UnknownResult", unknown.errorCode)
        val failure = repo.parseOutcome("CODE", """{"success":false,"message":null}""")
        assertFalse(failure.success)
        assertFalse(failure.message.contains("null"))
        assertEquals(listOf("badNick", "goodNick"), repo.savedUserIds())
        assertEquals(listOf("A", "B", "C", "D"), Bd2RedeemRepository.splitManualCodes(" a　B；c\nD, A "))
    }

    private fun repository(): Bd2RedeemRepository {
        val prefs = mockk<SharedPreferences>()
        every { prefs.getBoolean("user_migrated", false) } returns true
        every { prefs.getString("user_ids", "[]") } returns """[null,"badNick","goodNick","null"," "]"""
        val context = mockk<Context>()
        every { context.filesDir } returns temp.root
        every { context.getSharedPreferences("bd2_redeem", Context.MODE_PRIVATE) } returns prefs
        return Bd2RedeemRepository(context)
    }
}
