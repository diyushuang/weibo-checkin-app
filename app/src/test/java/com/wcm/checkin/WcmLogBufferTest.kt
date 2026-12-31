package com.wcm.checkin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WcmLogBufferTest {

    @Test
    fun add_evictsOldestWhenOverCapacity() {
        val buf = WcmLogBuffer(maxLines = 3)
        (1..5).forEach { buf.add("line$it") }
        assertEquals(listOf("line3", "line4", "line5"), buf.snapshot())
    }

    @Test
    fun snapshot_isIndependentCopy() {
        val buf = WcmLogBuffer(maxLines = 5)
        buf.add("a")
        val snap = buf.snapshot()
        buf.add("b")
        // 旧快照不能被后续写入污染（UI 线程可能正在遍历它）
        assertEquals(listOf("a"), snap)
        assertEquals(listOf("a", "b"), buf.snapshot())
    }

    @Test
    fun lastNonBlank_skipsBlankLines() {
        val buf = WcmLogBuffer(maxLines = 10)
        assertNull(buf.lastNonBlank())
        buf.add("first")
        buf.add("   ")
        assertEquals("first", buf.lastNonBlank())
        buf.add("last")
        assertEquals("last", buf.lastNonBlank())
    }

    @Test
    fun clear_removesAllLines() {
        val buf = WcmLogBuffer(maxLines = 10)
        buf.add("a")
        buf.clear()
        assertEquals(emptyList<String>(), buf.snapshot())
        assertNull(buf.lastNonBlank())
    }
}
