package com.wcm.checkin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 内置预设包的纯函数测试。
 *
 * 钉住三件事：
 * 1. **分流规则**——396 条素材按什么判据进哪个库，判错会让评论库塞满 200 字长文
 *    （平台直接拒），或让转发库空着（转发被整条跳过）；
 * 2. **去重口径**——重复点「导入预设」不能长副本，**已停用的条目也算已有**
 *    （否则用户删掉的预设下次进页面就复活）；
 * 3. **资产读不懂时不崩**——预设包是随包资源，坏了最多没有内置文案，不该让页面炸。
 */
class EngagePresetTest {

    private fun item(body: String, category: String = "", project: String = "") =
        EngagePreset.Item(body = body, category = category, project = project)

    // ---------- parse ----------

    @Test
    fun `parse 读得出正文与出处`() {
        val json = """
            {"v":1,"items":[
              {"b":"第一条","c":"商务代言","p":"某品牌官宣"},
              {"b":"第二条"}
            ]}
        """.trimIndent()
        val items = EngagePreset.parse(json)
        assertEquals(2, items.size)
        assertEquals("第一条", items[0].body)
        assertEquals("商务代言", items[0].category)
        assertEquals("某品牌官宣", items[0].project)
        // 缺字段的条目按空串读，不当坏数据丢掉
        assertEquals("", items[1].category)
    }

    @Test
    fun `parse 对坏数据一律返回空而不抛`() {
        assertTrue(EngagePreset.parse(null).isEmpty())
        assertTrue(EngagePreset.parse("").isEmpty())
        assertTrue(EngagePreset.parse("不是 json").isEmpty())
        assertTrue(EngagePreset.parse("""{"items":"不是数组"}""").isEmpty())
        // 版本比当前高：按读不懂处理，而不是猜着读
        assertTrue(EngagePreset.parse("""{"v":99,"items":[{"b":"x"}]}""").isEmpty())
    }

    @Test
    fun `parse 跳过空正文条目`() {
        val items = EngagePreset.parse("""{"v":1,"items":[{"b":"  "},{"b":"有内容"}]}""")
        assertEquals(listOf("有内容"), items.map { it.body })
    }

    // ---------- 分流 ----------

    @Test
    fun `超过140字的进发帖库`() {
        assertEquals(TextKind.POST, EngagePreset.kindOf(item("字".repeat(141), "商务代言")))
        // 边界：正好 140 字仍然可以当评论发
        assertEquals(TextKind.COMMENT, EngagePreset.kindOf(item("字".repeat(140), "商务代言")))
    }

    @Test
    fun `日常水帖进发帖库 万能短评进转发库 其余进评论库`() {
        assertEquals(TextKind.POST, EngagePreset.kindOf(item("鸡汤", EngagePreset.CATEGORY_DAILY)))
        assertEquals(TextKind.REPOST, EngagePreset.kindOf(item("彩虹屁", EngagePreset.CATEGORY_VERBATIM)))
        assertEquals(TextKind.COMMENT, EngagePreset.kindOf(item("官宣控评", "商务代言")))
        // 没有分类的素材默认按评论处理：它是三库里唯一「什么都能放」的一个
        assertEquals(TextKind.COMMENT, EngagePreset.kindOf(item("无分类")))
    }

    @Test
    fun `counts 按分流结果统计`() {
        val items = listOf(
            item("a", "商务代言"),
            item("b", "影视作品"),
            item("c", EngagePreset.CATEGORY_DAILY),
            item("d", EngagePreset.CATEGORY_VERBATIM),
            item("字".repeat(200), "杂志与时尚"),
        )
        val counts = EngagePreset.counts(items)
        assertEquals(2, counts[TextKind.COMMENT])
        assertEquals(2, counts[TextKind.POST])
        assertEquals(1, counts[TextKind.REPOST])
    }

    // ---------- 生成待落库条目 ----------

    @Test
    fun `toTexts 按库分组并带上分类与项目`() {
        val items = listOf(
            item("控评一句", "商务代言", "奈丝公主｜品牌代言人官宣"),
            item("彩虹屁一句", EngagePreset.CATEGORY_VERBATIM),
        )
        val planned = EngagePreset.toTexts(items, now = 1000L, existing = emptyMap())

        val comment = planned.getValue(TextKind.COMMENT).single()
        assertEquals("控评一句", comment.body)
        assertEquals("商务代言", comment.category)
        assertEquals("奈丝公主｜品牌代言人官宣", comment.project)
        assertEquals(TextKind.COMMENT, comment.kind)
        assertEquals(TextSource.IMPORT, comment.source)
        // 预设是新条目，不该继承任何使用记录
        assertEquals(0, comment.usedCount)
        assertEquals(0L, comment.lastUsedAt)

        assertEquals(1, planned.getValue(TextKind.REPOST).size)
        assertTrue(planned.getValue(TextKind.POST).isEmpty())
    }

    @Test
    fun `toTexts 跳过库里已有的正文`() {
        val existing = mapOf(
            TextKind.COMMENT to listOf(EngageText(id = "old", body = "控评一句", kind = TextKind.COMMENT)),
        )
        val planned = EngagePreset.toTexts(
            listOf(item("控评一句", "商务代言"), item("新的一句", "商务代言")),
            now = 1L,
            existing = existing,
        )
        assertEquals(listOf("新的一句"), planned.getValue(TextKind.COMMENT).map { it.body })
    }

    @Test
    fun `toTexts 已停用的条目也算已有`() {
        // 用户删掉的预设不该在下次导入时复活——这是「停用」与「删除」的语义差别所在
        val existing = mapOf(
            TextKind.COMMENT to listOf(
                EngageText(id = "gone", body = "控评一句", kind = TextKind.COMMENT, deleted = true),
            ),
        )
        val planned = EngagePreset.toTexts(listOf(item("控评一句", "商务代言")), 1L, existing)
        assertTrue(planned.getValue(TextKind.COMMENT).isEmpty())
    }

    @Test
    fun `toTexts 资产内部的重复正文只进一条`() {
        val planned = EngagePreset.toTexts(
            listOf(item("同一句", "商务代言"), item("同一句 ", "影视作品")),
            now = 1L,
            existing = emptyMap(),
        )
        val comment = planned.getValue(TextKind.COMMENT)
        // 规范化后是同一条：去重按 normalize 之后的 digest，尾随空格不算差异
        assertEquals(1, comment.size)
        assertEquals("同一句", comment.single().body)
    }

    @Test
    fun `toTexts 的 id 在同一时刻导入时也不重复`() {
        val planned = EngagePreset.toTexts(
            listOf(item("甲", "商务代言"), item("乙", "商务代言"), item("丙", EngagePreset.CATEGORY_VERBATIM)),
            now = 1000L,
            existing = emptyMap(),
        )
        val ids = planned.values.flatten().map { it.id }
        assertEquals(ids.size, ids.toSet().size)
    }

    // ---------- 存储 ----------

    @Test
    fun `分类与项目能存能读`() {
        val origin = EngageText(
            id = "1",
            body = "正文",
            kind = TextKind.COMMENT,
            category = "商务代言",
            project = "某品牌官宣",
        )
        val restored = EngageCodec.textsFromJson(EngageCodec.textsToJson(listOf(origin))).single()
        assertEquals("商务代言", restored.category)
        assertEquals("某品牌官宣", restored.project)
    }

    @Test
    fun `老数据的 JSON 没有分类字段时读成空串`() {
        // 0.15.x 及以前存下来的条目没有 cat / pj 两个键
        val legacy = """[{"i":"1","b":"老文案","k":"COMMENT","dg":"abc"}]"""
        val restored = EngageCodec.textsFromJson(legacy).single()
        assertEquals("", restored.category)
        assertEquals("", restored.project)
        assertEquals("老文案", restored.body)
    }
}
