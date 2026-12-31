package com.wcm.checkin

import android.content.Context
import android.content.SharedPreferences
import io.mockk.every
import io.mockk.mockk
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 配置备份 Store 级测试：验证键的**归属文件**（`cfg_v1` → `wcm_engage`，其余 → `wcm`）。
 *
 * 回归点：此前白名单写了 `cfg_v1`，但 Store 只读写 `wcm`，导致互动任务配置
 * 既导不出也导不进；纯编解码测试（[ConfigBackupTest]）碰不到文件归属，漏检。
 */
class ConfigBackupStoreTest {

    /** 内存版 SharedPreferences：足够覆盖 putString/putBoolean/remove/clear/apply/commit。 */
    private fun fakePrefs(store: MutableMap<String, Any>): SharedPreferences {
        val prefs = mockk<SharedPreferences>(relaxed = true)
        every { prefs.all } answers { HashMap(store) }
        every { prefs.getString(any(), any()) } answers {
            store[firstArg<String>()] as? String ?: secondArg()
        }
        every { prefs.getBoolean(any(), any()) } answers {
            store[firstArg<String>()] as? Boolean ?: secondArg()
        }
        every { prefs.contains(any()) } answers { store.containsKey(firstArg<String>()) }
        every { prefs.edit() } answers {
            val pending = HashMap<String, Any?>()
            val removed = HashSet<String>()
            val ed = mockk<SharedPreferences.Editor>(relaxed = true)
            fun commit() {
                removed.forEach { store.remove(it) }
                pending.forEach { (k, v) -> if (v == null) store.remove(k) else store[k] = v }
            }
            every { ed.putString(any(), any()) } answers {
                pending[firstArg<String>()] = secondArg<String>(); ed
            }
            every { ed.putBoolean(any(), any()) } answers {
                pending[firstArg<String>()] = secondArg<Boolean>(); ed
            }
            every { ed.remove(any()) } answers { removed.add(firstArg<String>()); ed }
            every { ed.clear() } answers { pending.clear(); removed.addAll(store.keys); ed }
            every { ed.apply() } answers { commit(); Unit }
            every { ed.commit() } answers { commit(); true }
            ed
        }
        return prefs
    }

    private inner class Fixture(initialMain: Map<String, Any> = emptyMap(), initialEngage: Map<String, Any> = emptyMap()) {
        val mainStore: MutableMap<String, Any> = HashMap(initialMain)
        val engageStore: MutableMap<String, Any> = HashMap(initialEngage)
        val ctx: Context

        init {
            val mainPrefs = fakePrefs(mainStore)
            val engagePrefs = fakePrefs(engageStore)
            val c = mockk<Context>(relaxed = true)
            every { c.applicationContext } returns c
            every { c.getSharedPreferences("wcm", Context.MODE_PRIVATE) } returns mainPrefs
            every { c.getSharedPreferences(EngageStore.PREFS, Context.MODE_PRIVATE) } returns engagePrefs
            ctx = c
        }
    }

    @Test
    fun export_includesEngageConfigFromItsOwnPrefsFile() {
        val f = Fixture(
            initialMain = mapOf(
                "crawl_targets" to """[{"uid":"1","name":"a"}]""",
                "daily_checkin_enabled" to true,
                "accounts" to """[{"uid":"1","cookie":"SUB=secret"}]""",
                "panel_token" to "secret-token",
            ),
            initialEngage = mapOf(
                "cfg_v1" to """{"v":1,"e":true,"c":4}""",
                "counter_v1_1_2026-12-31" to "{}",
            ),
        )

        val json = ConfigBackupStore.export(f.ctx, "0.18.0")
        val data = JSONObject(json).getJSONObject("data")

        assertTrue("互动配置必须来自 wcm_engage", data.has("cfg_v1"))
        assertEquals("""{"v":1,"e":true,"c":4}""", data.getString("cfg_v1"))
        assertTrue(data.has("crawl_targets"))
        assertEquals(true, data.getBoolean("daily_checkin_enabled"))
        assertFalse("凭据不能出现在导出里", json.contains("SUB=secret"))
        assertFalse(json.contains("secret-token"))
        assertFalse("wcm_engage 的计数等非白名单键不导出", data.has("counter_v1_1_2026-12-31"))
    }

    @Test
    fun import_writesEngageConfigBackToEngagePrefs_andOtherKeysToMain() {
        val f = Fixture()
        val text = """
            {"format":"wcm-config","version":1,"exportedAt":1,"appVersion":"x",
             "data":{"cfg_v1":"{\"v\":1,\"e\":true}",
                     "crawl_gif":false,"daily_checkin_enabled":true}}
        """.trimIndent()

        val count = ConfigBackupStore.import(f.ctx, text)

        assertEquals(3, count)
        assertEquals("""{"v":1,"e":true}""", f.engageStore["cfg_v1"])
        assertFalse("cfg_v1 不能落进 wcm（EngageStore 不读那里）", f.mainStore.containsKey("cfg_v1"))
        assertEquals(false, f.mainStore["crawl_gif"])
        assertEquals(true, f.mainStore["daily_checkin_enabled"])
    }

    @Test
    fun roundTrip_exportThenImportRestoresBothFiles() {
        val a = Fixture(
            initialMain = mapOf("crawl_mode" to "timeline", "crawl_targets" to "[]"),
            initialEngage = mapOf("cfg_v1" to """{"v":1,"e":true}"""),
        )
        val exported = ConfigBackupStore.export(a.ctx, "0.18.0")

        val b = Fixture()
        ConfigBackupStore.import(b.ctx, exported)

        assertEquals("timeline", b.mainStore["crawl_mode"])
        assertEquals("""{"v":1,"e":true}""", b.engageStore["cfg_v1"])
    }

    @Test
    fun import_invalidEngageConfig_isIgnoredInsteadOfOverwriting() {
        val f = Fixture(initialEngage = mapOf("cfg_v1" to """{"v":1,"e":true}"""))
        val text = """
            {"format":"wcm-config","version":1,
             "data":{"cfg_v1":"not-a-json-object","crawl_gif":true}}
        """.trimIndent()

        ConfigBackupStore.import(f.ctx, text)

        assertEquals("坏配置不能覆盖已有互动配置", """{"v":1,"e":true}""", f.engageStore["cfg_v1"])
        assertEquals(true, f.mainStore["crawl_gif"])
    }
}
