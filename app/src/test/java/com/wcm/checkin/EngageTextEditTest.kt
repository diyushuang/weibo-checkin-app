package com.wcm.checkin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 文案的「改 / 停用 / 恢复 / 分类」纯函数测试。
 *
 * 这一组是 0.16.0 让文案库真正可维护的部分：此前只有增和删，改一条正文只能
 * 「停用旧的、重新录一条」，使用统计与台账追溯都会断掉。
 */
class EngageTextEditTest {

    private fun text(
        id: String,
        body: String = "正文 $id",
        kind: TextKind = TextKind.COMMENT,
        category: String = "",
        deleted: Boolean = false,
        blank: Boolean = false,
    ) = EngageText(
        id = id,
        body = body,
        kind = kind,
        category = category,
        deleted = deleted,
        blank = blank,
    )

    // ---------- 编辑 ----------

    @Test
    fun `改正文后 digest 跟着重算`() {
        val pool = listOf(text("a", body = "旧正文"))
        val result = EngageTextPool.applyEdit(pool, "a", "新正文", "", "", maxLen = 140)

        assertEquals("", result.error)
        val updated = result.texts.single()
        assertEquals("新正文", updated.body)
        // 沿用旧 digest 会让「改过的条目」和「原文」在去重时被判成同一条
        assertEquals(EngageTextPool.digest("新正文"), updated.digest)
    }

    @Test
    fun `改分类与项目`() {
        val pool = listOf(text("a", category = "旧分类"))
        val result = EngageTextPool.applyEdit(pool, "a", "正文 a", "商务代言", "某品牌官宣", maxLen = 140)

        assertEquals("商务代言", result.texts.single().category)
        assertEquals("某品牌官宣", result.texts.single().project)
    }

    @Test
    fun `正文为空被拦下`() {
        val pool = listOf(text("a"))
        val result = EngageTextPool.applyEdit(pool, "a", "   ", "", "", maxLen = 140)
        assertEquals("正文不能为空", result.error)
        // 拦下时池子原样返回，调用方不会误把空正文写回去
        assertEquals(pool, result.texts)
    }

    @Test
    fun `超过上限被拦下`() {
        val result = EngageTextPool.applyEdit(
            listOf(text("a")), "a", "字".repeat(141), "", "", maxLen = 140,
        )
        assertTrue(result.error.startsWith("正文 141 字"))
    }

    @Test
    fun `与库里其他条目重复被拦下`() {
        val pool = listOf(text("a", body = "甲"), text("b", body = "乙"))
        val result = EngageTextPool.applyEdit(pool, "a", "乙", "", "", maxLen = 140)
        assertEquals("已有相同文案", result.error)
    }

    @Test
    fun `与自己重复不算冲突`() {
        // 只改分类、正文不动，是最常见的编辑方式
        val pool = listOf(text("a", body = "甲"))
        val result = EngageTextPool.applyEdit(pool, "a", "甲", "商务代言", "", maxLen = 140)
        assertEquals("", result.error)
    }

    @Test
    fun `与已停用的条目重复允许`() {
        // 已停用的条目可能永远不恢复，挡着不让改没有道理
        val pool = listOf(text("a", body = "甲"), text("b", body = "乙", deleted = true))
        val result = EngageTextPool.applyEdit(pool, "a", "乙", "", "", maxLen = 140)
        assertEquals("", result.error)
        assertEquals("乙", result.texts.first { it.id == "a" }.body)
    }

    @Test
    fun `空白条目的正文清空后仍是空白条目`() {
        // 转发库的空白条目是「这条不写附言」的显式表达，清空正文等于把它还原
        val pool = listOf(text("b", body = "", kind = TextKind.REPOST, blank = true))
        val result = EngageTextPool.applyEdit(pool, "b", "", "", "", maxLen = 140)
        assertEquals("", result.error)
        assertTrue(result.texts.single().blank)
    }

    @Test
    fun `空白条目填上正文后不再是空白条目`() {
        val pool = listOf(text("b", body = "", kind = TextKind.REPOST, blank = true))
        val result = EngageTextPool.applyEdit(pool, "b", "补一句", "", "", maxLen = 140)
        assertEquals("", result.error)
        assertEquals(false, result.texts.single().blank)
        assertEquals("补一句", result.texts.single().body)
    }

    @Test
    fun `评论库不允许把正文改成空`() {
        val pool = listOf(text("c", body = "原句"))
        val result = EngageTextPool.applyEdit(pool, "c", "", "", "", maxLen = 140)
        assertEquals("正文不能为空", result.error)
    }

    @Test
    fun `找不到 id 时返回错误而不是抛`() {
        val result = EngageTextPool.applyEdit(listOf(text("a")), "missing", "新", "", "", maxLen = 140)
        assertEquals("找不到这条文案", result.error)
    }

    @Test
    fun `编辑保留使用统计`() {
        val pool = listOf(text("a").copy(usedCount = 7, lastUsedAt = 99L, lastUsedDay = "2026-11-20"))
        val updated = EngageTextPool.applyEdit(pool, "a", "新正文", "", "", maxLen = 140).texts.single()
        assertEquals(7, updated.usedCount)
        assertEquals(99L, updated.lastUsedAt)
        assertEquals("2026-11-20", updated.lastUsedDay)
    }

    // ---------- 停用 / 恢复 ----------

    @Test
    fun `停用与恢复是互逆的`() {
        val pool = listOf(text("a"))
        val off = EngageTextPool.setDeleted(pool, "a", true)
        assertTrue(off.single().deleted)
        val on = EngageTextPool.setDeleted(off, "a", false)
        assertEquals(false, on.single().deleted)
        // 正文不动：软删只改一个标记，恢复后内容应该原样
        assertEquals("正文 a", on.single().body)
    }

    // ---------- 分类 ----------

    @Test
    fun `分类按条数从多到少 未分类排最后`() {
        val pool = listOf(
            text("1", category = "影视作品"),
            text("2", category = "商务代言"),
            text("3", category = "商务代言"),
            text("4", category = ""),
        )
        assertEquals(
            listOf("商务代言", "影视作品", EngageTextPool.CATEGORY_NONE),
            EngageTextPool.categoriesOf(pool),
        )
    }

    @Test
    fun `停用的条目不计入分类统计`() {
        val pool = listOf(
            text("1", category = "商务代言"),
            text("2", category = "影视作品", deleted = true),
        )
        assertEquals(listOf("商务代言"), EngageTextPool.categoriesOf(pool))
    }

    @Test
    fun `按分类筛选`() {
        val pool = listOf(
            text("1", category = "商务代言"),
            text("2", category = "影视作品"),
            text("3", category = ""),
        )
        // 空串 = 全部，不筛
        assertEquals(3, EngageTextPool.filterByCategory(pool, "").size)
        assertEquals(listOf("1"), EngageTextPool.filterByCategory(pool, "商务代言").map { it.id })
        // 空分类按「未分类」匹配
        assertEquals(listOf("3"), EngageTextPool.filterByCategory(pool, EngageTextPool.CATEGORY_NONE).map { it.id })
    }
}
