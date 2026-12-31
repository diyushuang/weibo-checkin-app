package com.wcm.checkin

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** 配置备份：只导出白名单键、绝不带凭据、坏文件与未知键有明确处理。 */
class ConfigBackupTest {

    @Test
    fun encode_onlyWhitelistedKeysAndNoSecrets() {
        val json = ConfigBackup.encode(
            mapOf(
                "crawl_targets" to """[{"uid":"1","name":"a"}]""",
                "crawl_gif" to false,
                "daily_checkin_enabled" to true,
                // 以下都不在白名单内（或不是 String/Boolean）：绝不能出现在导出里
                "accounts" to "[]",
                "panel_token" to "secret-token",
                "panel_url" to "http://192.168.1.2",
                "auto_relogin_max_per_day" to 3,
            ),
            exportedAt = 123L,
            appVersion = "0.18.0",
        )
        val root = JSONObject(json)
        assertEquals(ConfigBackup.FORMAT, root.optString("format"))
        assertEquals(ConfigBackup.VERSION, root.optInt("version"))
        val data = root.getJSONObject("data")
        assertEquals(setOf("crawl_targets", "crawl_gif", "daily_checkin_enabled"), data.keys().asSequence().toSet())
        assertFalse(json.contains("secret-token"))
        assertFalse(json.contains("accounts"))
        assertFalse(json.contains("panel_url"))
    }

    @Test
    fun decode_roundTripKeepsTypesAndIgnoresUnknownKeys() {
        val text = """
            {"format":"wcm-config","version":1,"exportedAt":5,"appVersion":"x",
             "data":{"crawl_gif":false,"crawl_mode":"timeline","daily_checkin_enabled":true,
                     "unknown_key":"x","panel_token":"must-be-ignored","num":3}}
        """.trimIndent()
        val payload = ConfigBackup.decode(text)
        assertEquals(mapOf("crawl_gif" to false, "crawl_mode" to "timeline", "daily_checkin_enabled" to true), payload.prefs)
        assertEquals(5L, payload.exportedAt)
        assertFalse(payload.prefs.containsKey("panel_token"))
        assertFalse(payload.prefs.containsKey("unknown_key"))
    }

    @Test
    fun decode_rejectsWrongFormatVersionOrGarbage() {
        assertThrows(IllegalArgumentException::class.java) { ConfigBackup.decode("not json") }
        assertThrows(IllegalArgumentException::class.java) { ConfigBackup.decode("""{"format":"other","version":1}""") }
        assertThrows(IllegalArgumentException::class.java) {
            ConfigBackup.decode("""{"format":"wcm-config","version":99,"data":{}}""")
        }
        assertThrows(IllegalArgumentException::class.java) {
            ConfigBackup.decode("""{"format":"wcm-config","version":1}""")
        }
    }

    @Test
    fun decode_emptyDataIsAllowedAtCodecLevel() {
        // 是否允许「空配置导入」由 Store 决定（它会拒绝），编解码层只负责格式正确
        assertTrue(ConfigBackup.decode("""{"format":"wcm-config","version":1,"data":{}}""").prefs.isEmpty())
    }
}
