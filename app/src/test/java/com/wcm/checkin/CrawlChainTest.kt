package com.wcm.checkin

import android.content.Context
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 抓取链路与账号迁移的三组「不变式」测试（docs/testing.md §5 的前三条）。
 *
 * 1. [CrawlSaver.preDownloadDecision] / [CrawlSaver.isContentDuplicate]：三层去重判定
 *    已从 SAF / 字节流里抽成纯函数，重点钉住「Live 的 mov 与其封面静图共用 picId」
 *    这个修过一次的坑。
 * 2. [CrawlService] 单闸门：companion 的 GATE 保证全应用同一时刻只有一个抓取，
 *    所有入口（runAll / runPicked / runSingle / runRetryOnly）共享同一把锁。
 * 3. [AccountStore.verifySealedMigration]：明文 → 密文迁移的落盘前校验，
 *    任何一条不满足都必须拒绝写入。
 */
class CrawlChainTest {

    // ==================== 1. 三层去重判定 ====================

    @Test
    fun preDownload_noOwnerAndNoFilename_downloads() {
        assertEquals(
            CrawlSaver.PreDownload.DOWNLOAD,
            CrawlSaver.preDownloadDecision(
                kindOrdinal = CrawlIndex.Kind.STILL.ordinal,
                ownerKindOrdinal = null,
                ownerFileExists = false,
                filenameExists = false,
            ),
        )
    }

    @Test
    fun preDownload_sameKindOwnerFileExists_skipsByOwner() {
        assertEquals(
            CrawlSaver.PreDownload.EXISTS_BY_OWNER,
            CrawlSaver.preDownloadDecision(
                kindOrdinal = CrawlIndex.Kind.STILL.ordinal,
                ownerKindOrdinal = CrawlIndex.Kind.STILL.ordinal,
                ownerFileExists = true,
                filenameExists = false,
            ),
        )
    }

    @Test
    fun preDownload_ownerKindDiffers_stillDownloadsCoverStill() {
        // 回归：Live 的 mov 与封面静图共用同一个 picId。mov 已存（owner kind =
        // LIVE_PAIRED_MOV）时，静图（kind = STILL）不能被误判成「已存」——
        // 否则 Live 转 GIF 失败回退 mov 后，封面静图永远补不下来。
        assertEquals(
            CrawlSaver.PreDownload.DOWNLOAD,
            CrawlSaver.preDownloadDecision(
                kindOrdinal = CrawlIndex.Kind.STILL.ordinal,
                ownerKindOrdinal = CrawlIndex.Kind.LIVE_PAIRED_MOV.ordinal,
                ownerFileExists = true,
                filenameExists = false,
            ),
        )
    }

    @Test
    fun preDownload_ownerKindDiffersButFilenameExists_skipsByFilename() {
        assertEquals(
            CrawlSaver.PreDownload.EXISTS_BY_FILENAME,
            CrawlSaver.preDownloadDecision(
                kindOrdinal = CrawlIndex.Kind.STILL.ordinal,
                ownerKindOrdinal = CrawlIndex.Kind.LIVE_PAIRED_MOV.ordinal,
                ownerFileExists = true,
                filenameExists = true,
            ),
        )
    }

    @Test
    fun preDownload_ownerRecordExistsButFileGone_downloads() {
        // 索引里登记过，但目录里的文件被用户手动删了：必须重新下载，不能误判已存在
        assertEquals(
            CrawlSaver.PreDownload.DOWNLOAD,
            CrawlSaver.preDownloadDecision(
                kindOrdinal = CrawlIndex.Kind.STILL.ordinal,
                ownerKindOrdinal = CrawlIndex.Kind.STILL.ordinal,
                ownerFileExists = false,
                filenameExists = false,
            ),
        )
    }

    @Test
    fun contentDuplicate_onlyWhenHashHitFileStillExists() {
        assertTrue(CrawlSaver.isContentDuplicate(hashHitFileExists = true))
        assertFalse(CrawlSaver.isContentDuplicate(hashHitFileExists = false))
    }

    // ==================== 2. 抓取单闸门 ====================

    @Test
    fun singleGate_concurrentRunAllReturnsBusy_thenReleasesAfterDone() = runBlocking {
        val settings = mockk<CrawlSettingsPort>()
        every { settings.crawlMode(any()) } returns CrawlModes.TIMELINE
        val timeline = mockk<TimelineCrawler>()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        coEvery {
            timeline.runIncremental(any(), any(), any(), any(), any(), any(), any(), any())
        } coAnswers {
            started.complete(Unit)
            release.await()
        }
        val service = CrawlService(
            settings = settings,
            timeline = timeline,
            albumCrawler = mockk(relaxed = true),
            engine = mockk(relaxed = true),
        )
        val ctx = mockk<Context>(relaxed = true)

        val first = async { service.runAll(ctx, {}) }
        started.await()
        try {
            // 第一轮还占着闸门：第二轮的入口必须立刻 Busy，而不是排队或并行写目录
            assertEquals(CrawlService.RunResult.Busy, service.runAll(ctx, {}))
            assertTrue(service.isRunning)
        } finally {
            release.complete(Unit)
            assertEquals(CrawlService.RunResult.Done, first.await())
        }
        assertFalse(service.isRunning)
    }

    @Test
    fun singleGate_runAllSeesBusyWhileRunPickedHoldsTheSameGate() = runBlocking {
        val settings = mockk<CrawlSettingsPort>()
        every { settings.crawlMode(any()) } returns CrawlModes.TIMELINE
        val engine = mockk<CrawlEngine>()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        coEvery {
            engine.crawlPicked(any(), any(), any(), any(), any())
        } coAnswers {
            started.complete(Unit)
            release.await()
            CrawlEngine.PickedSummary()
        }
        val service = CrawlService(
            settings = settings,
            timeline = mockk(relaxed = true),
            albumCrawler = mockk(relaxed = true),
            engine = engine,
        )
        val ctx = mockk<Context>(relaxed = true)

        val picked = async { service.runPicked(ctx, emptyList(), {}) }
        started.await()
        try {
            // 勾选抓取与整轮抓取共用同一把锁（否则两者会同时写同一 SAF 目录）
            assertEquals(CrawlService.RunResult.Busy, service.runAll(ctx, {}))
        } finally {
            release.complete(Unit)
            picked.await()
        }
    }

    // ==================== 3. 明文 → 密文迁移校验 ====================

    private val plain = "SUB=plain-cookie"
    private val sealedValue = "v1:iv:cipher"
    private val needsSeal: (String) -> Boolean = { it == plain }
    private val isSealed: (String) -> Boolean = { it == sealedValue }
    private val open: (String) -> String? = { if (it == sealedValue) plain else null }

    @Test
    fun verifyMigration_plainBecomesSealedAndDecryptsBack() {
        assertTrue(
            AccountStore.verifySealedMigration(
                before = mapOf("1001" to plain),
                after = mapOf("1001" to sealedValue),
                needsSeal = needsSeal, isSealed = isSealed, open = open,
            ),
        )
    }

    @Test
    fun verifyMigration_plainLeftAsPlainOrWrongCipherRejected() {
        assertFalse(
            AccountStore.verifySealedMigration(
                before = mapOf("1001" to plain),
                after = mapOf("1001" to plain),
                needsSeal = needsSeal, isSealed = isSealed, open = open,
            ),
        )
        assertFalse(
            AccountStore.verifySealedMigration(
                before = mapOf("1001" to plain),
                after = mapOf("1001" to "v1:iv:other"),
                needsSeal = needsSeal, isSealed = isSealed, open = open,
            ),
        )
    }

    @Test
    fun verifyMigration_existingCipherMustRemainByteIdentical() {
        val already = "v1:iv:old-cipher"
        assertTrue(
            AccountStore.verifySealedMigration(
                before = mapOf("1001" to already),
                after = mapOf("1001" to already),
                needsSeal = needsSeal, isSealed = isSealed, open = open,
            ),
        )
        assertFalse(
            AccountStore.verifySealedMigration(
                before = mapOf("1001" to already),
                after = mapOf("1001" to "v1:iv:changed"),
                needsSeal = needsSeal, isSealed = isSealed, open = open,
            ),
        )
    }

    @Test
    fun verifyMigration_uidSetMustMatch() {
        assertFalse(
            AccountStore.verifySealedMigration(
                before = mapOf("1001" to plain, "1002" to plain),
                after = mapOf("1001" to sealedValue),
                needsSeal = needsSeal, isSealed = isSealed, open = open,
            ),
        )
        assertFalse(
            AccountStore.verifySealedMigration(
                before = mapOf("1001" to plain),
                after = mapOf("1001" to sealedValue, "1002" to sealedValue),
                needsSeal = needsSeal, isSealed = isSealed, open = open,
            ),
        )
    }
}
