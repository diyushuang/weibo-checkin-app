package com.wcm.checkin

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.util.TimeZone

/** [CstTime]：界面时间固定按北京时间显示，与设备时区无关。 */
class CstTimeTest {

    private lateinit var originalZone: TimeZone

    @Before
    fun saveZone() {
        originalZone = TimeZone.getDefault()
    }

    @After
    fun restoreZone() {
        TimeZone.setDefault(originalZone)
    }

    @Test
    fun format_isIndependentOfDeviceTimeZone() {
        // 2026-12-29 12:45:15 UTC = 北京时间 20:45:15
        val at = 1_798_548_315_000L
        for (zone in listOf("GMT", "America/New_York", "Asia/Shanghai", "Asia/Tokyo")) {
            TimeZone.setDefault(TimeZone.getTimeZone(zone))
            assertEquals("设备时区 $zone", "20:45:15", CstTime.format("HH:mm:ss", at))
            assertEquals("设备时区 $zone", "12月29日 20:45", CstTime.format("M月d日 HH:mm", at))
        }
    }

    @Test
    fun hourOfDay_usesBeijingClock() {
        TimeZone.setDefault(TimeZone.getTimeZone("GMT"))
        // UTC 16:30 = 北京时间次日 00:30
        val utc1630 = 1_798_561_800_000L
        assertEquals(0, CstTime.hourOfDay(utc1630))
        // UTC 01:00 = 北京时间 09:00
        val utc0100 = utc1630 - 15 * 3_600_000L
        assertEquals(9, CstTime.hourOfDay(utc0100))
    }

    @Test
    fun newFormat_canBeReused() {
        TimeZone.setDefault(TimeZone.getTimeZone("GMT"))
        val fmt = CstTime.newFormat("HH:mm")
        assertEquals("08:00", fmt.format(java.util.Date(1_798_502_400_000L)))
    }
}
