package com.wcm.checkin

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 超话列表解析的 fixture 契约测试。
 *
 * 真实响应（脱敏后）存到 `src/test/resources/fixtures/`，测试只断言「解析层依赖的字段」。
 * 微博一旦改字段名 / 改嵌套形态，这里会先红，而不是等到线上签到拿到 0 个超话才发现。
 */
class TopicFixtureContractTest {

    private fun fixture(name: String): String =
        checkNotNull(javaClass.classLoader?.getResourceAsStream("fixtures/$name")) {
            "缺少 fixture: $name"
        }.bufferedReader(Charsets.UTF_8).use { it.readText() }

    @Test
    fun topicPageFixture_readsExpectedFields() {
        val page = WeiboTopicApi.parseTopicPage(JSONObject(fixture("topic_page.json")))
        assertEquals("1", page.ok)
        assertEquals("P3", page.sinceId)
        assertEquals(2, page.topics.size)

        val a = page.topics[0]
        assertEquals("样例超话A", a.name)
        assertEquals("aaa000111", a.topicId)
        assertEquals(8, a.level)
        assertEquals("Lv.8", a.levelLabel)
        assertEquals("今日热度上升", a.desc2)
        assertFalse(a.done)
        assertEquals("/api/container/checkin?containerid=100808aaa000111", a.scheme)

        val b = page.topics[1]
        assertEquals("样例超话B", b.name)
        assertEquals("bbb222333", b.topicId)
        assertEquals(3, b.level)
        assertTrue(b.done)
        assertNull(b.scheme)
    }
}
