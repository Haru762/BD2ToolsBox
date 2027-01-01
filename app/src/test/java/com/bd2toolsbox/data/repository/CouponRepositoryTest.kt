package com.bd2toolsbox.data.repository

import android.content.Context
import com.bd2toolsbox.data.model.CdkItem
import com.bd2toolsbox.data.remote.CouponRemoteApi
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CouponRepositoryTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun parsesOfficialNoticeAndGameWithAndMergesWithCloudAndGamekeeWithoutDuplicates() = runTest {
        val filesDir = tempFolder.newFolder("files")
        val context = mockk<Context>(relaxed = true) {
            every { this@mockk.filesDir } returns filesDir
        }
        val remote = mockk<CouponRemoteApi>()
        val gamekee = mockk<GamekeeRepository>()

        // 2027-01-01 02:00:00 UTC
        val nowSec = 1_798_768_800L

        every { remote.getText(CouponRepository.CLOUD_FEED_URLS[0], any(), any(), any()) } returns """
            {
              "schemaVersion": 1,
              "updatedAt": 1798768000,
              "items": [
                {
                  "code": "BD2RADIOWOLF",
                  "reward": "抽抽乐券 ×3",
                  "rewardEn": "3 Draw Tickets",
                  "endAt": 1799000000
                }
              ]
            }
        """.trimIndent()

        every { remote.getText("${CouponRepository.OFFICIAL_WEBAPI_BASE}/notices?locale=zh-cn&page=0&limit=6", any(), any(), any()) } returns """
            {
              "items": [
                {"id": "N1", "subject": "📢 《棕色尘埃2》 2027年元旦寄语", "contentPreview": "元旦礼物"}
              ]
            }
        """.trimIndent()
        every { remote.getText("${CouponRepository.OFFICIAL_WEBAPI_BASE}/notices/N1?locale=zh-cn", any(), any(), any()) } returns """
            {
              "id": "N1",
              "subject": "📢 《棕色尘埃2》 2027年元旦寄语",
              "contentHtml": "<p>- 兑换码：2027HNYMASTER</p><p>- 礼物内容：抽抽乐券×10</p><p>- 兑换时间：2027年1月1日（五）～1月4日（一）22:59</p>"
            }
        """.trimIndent()

        every { remote.getText(CouponRepository.GAMEWITH_COUPON_URL, any(), any(), any()) } returns """
            <html><head><meta name="description" content="NEW1/1追加受付中2701BD2TYR期限"></head><body>
            <h2>使用可能なクーポンコード</h2>
            <div><span>NEW</span><span>1/1(金)追加</span><span>受付中</span><span>2701BD2TYR</span><span>期限</span><span>1/31(日) 23:59まで</span><span>報酬</span><span>1回ガチャ券x3</span></div>
            <h2>期限切れのクーポンコード</h2>
            <div><span>EXPIREDOLD</span></div>
            </body></html>
        """.trimIndent()

        coEvery { gamekee.loadCdk() } returns listOf(
            CdkItem("COFFEEWITHMASTER", "咖啡车感谢劵，600钻", 0L, expired = false),
            CdkItem("BD2RADIOWOLF", "3抽", 1_799_000_000L, expired = false),
        )

        val repo = CouponRepository(context, remote, gamekee).apply {
            nowSecondsProvider = { nowSec }
        }
        val merged = repo.loadCoupons()
        val byCode = merged.associateBy { it.code }

        assertEquals(setOf("2027HNYMASTER", "2701BD2TYR", "BD2RADIOWOLF", "COFFEEWITHMASTER"), byCode.keys)
        assertEquals("抽抽乐券×10", byCode.getValue("2027HNYMASTER").reward)
        assertFalse(byCode.getValue("2027HNYMASTER").expired)
        assertEquals("抽抽乐券 ×3", byCode.getValue("2701BD2TYR").reward)
        assertEquals("3 Draw Tickets", byCode.getValue("2701BD2TYR").rewardEn)
        assertEquals("3 Draw Tickets", byCode.getValue("BD2RADIOWOLF").rewardEn)

        // 当后续所有在线源全部离线时，自动回退磁盘缓存且按新时间戳重算 expired
        every { remote.getText(any(), any(), any(), any()) } returns null
        coEvery { gamekee.loadCdk() } throws RuntimeException("offline")

        val futureSec = 1_800_000_000L
        repo.nowSecondsProvider = { futureSec }
        val fallback = repo.loadCoupons().associateBy { it.code }
        assertTrue(fallback.getValue("BD2RADIOWOLF").expired)
        assertFalse(fallback.getValue("COFFEEWITHMASTER").expired)
    }
}
