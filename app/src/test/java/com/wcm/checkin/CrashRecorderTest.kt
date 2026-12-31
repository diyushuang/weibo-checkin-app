package com.wcm.checkin

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 崩溃留痕的脱敏规则：栈与异常消息里可能带凭据片段，落盘前必须抹掉。 */
class CrashRecorderTest {

    @Test
    fun scrub_masksCookieAndTokenAssignments() {
        val raw = "java.io.IOException: HTTP 403 Cookie: SUB=abc123; SUBP=xyz789; ALF=9999\n" +
            "X-Panel-Token: X-Panel-Token=pt-secret\n" +
            "alc=alc-secret; SCF=scf-secret"
        val out = CrashRecorder.scrub(raw)

        assertFalse(out.contains("abc123"))
        assertFalse(out.contains("xyz789"))
        assertFalse(out.contains("pt-secret"))
        assertFalse(out.contains("alc-secret"))
        assertFalse(out.contains("scf-secret"))
        assertTrue(out.contains("SUB=***"))
        assertTrue(out.contains("X-Panel-Token=***"))
        assertTrue(out.contains("alc=***"))
    }

    @Test
    fun scrub_masksPasswordTokenAndTicketAssignments() {
        val raw = "java.io.IOException: login failed password=hunter2&access_token=at-secret; " +
            "ticket=tk-secret; token=plain-token"

        val out = CrashRecorder.scrub(raw)

        assertFalse(out.contains("hunter2"))
        assertFalse(out.contains("at-secret"))
        assertFalse(out.contains("tk-secret"))
        assertFalse(out.contains("plain-token"))
        assertTrue(out.contains("password=***"))
        assertTrue(out.contains("ticket=***"))
    }

    @Test
    fun scrub_keepsOrdinaryStackText() {
        val raw = "java.lang.IllegalStateException: boom\n\tat com.wcm.checkin.Foo.bar(Foo.kt:12)"
        val out = CrashRecorder.scrub(raw)
        assertTrue(out.contains("IllegalStateException: boom"))
        assertTrue(out.contains("com.wcm.checkin.Foo.bar"))
    }
}
