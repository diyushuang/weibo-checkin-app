package com.wcm.checkin

import org.json.JSONObject

/**
 * 配置备份的纯编解码（不含凭据）。
 *
 * 换设备或重装时，抓取目标、抓取开关、互动任务配置、定时签到开关这类「非敏感设置」
 * 需要有导出 / 导入通道 —— 应用把 `allowBackup` 关掉了（正确，Cookie 不能跟着云备份走），
 * 于是换机就全丢。这里只收**白名单内的键**：
 *
 * - 永不包含账号表、Cookie、ALC、账号密码、面板令牌（凭据只能重新登录 / 重新填写）；
 * - 未知键一律忽略（导入旧备份或他人文件不会把脏键写进 prefs）；
 * - 格式与版本不对直接报错，消息可直接展示给用户。
 */
object ConfigBackup {

    const val FORMAT = "wcm-config"
    const val VERSION = 1

    /** 可导出 / 导入的 prefs 键白名单（除 [ENGAGE_KEYS] 外都在 `wcm` 文件）。 */
    val ALLOWED_KEYS: Set<String> = setOf(
        "crawl_targets",
        "crawl_gif",
        "crawl_mode",
        "crawl_auto",
        "crawl_since",
        "auto_on_open",
        "auto_relogin_enabled",
        "daily_checkin_enabled",
        "cfg_v1",
    )

    /**
     * 落在 `wcm_engage` 文件里的白名单键。
     *
     * `cfg_v1` 是互动任务配置，`EngageStore` 把它存在独立文件 `wcm_engage`（不写 `wcm`，
     * 见 `EngageStore.PREFS`）。备份必须按这个归属分文件读写：只读 `wcm` 会永远导不出
     * 互动配置，导入写进 `wcm` 也没人读。
     */
    val ENGAGE_KEYS: Set<String> = setOf("cfg_v1")

    data class Payload(
        val prefs: Map<String, Any>,
        val exportedAt: Long = 0L,
        val appVersion: String = "",
    )

    fun encode(prefs: Map<String, Any>, exportedAt: Long, appVersion: String): String {
        val data = JSONObject()
        prefs.forEach { (key, value) ->
            if (key in ALLOWED_KEYS && (value is String || value is Boolean)) {
                data.put(key, value)
            }
        }
        return JSONObject()
            .put("format", FORMAT)
            .put("version", VERSION)
            .put("exportedAt", exportedAt)
            .put("appVersion", appVersion)
            .put("data", data)
            .toString(2)
    }

    /**
     * 从两个 prefs 快照里挑出白名单键并编码：`main` 是 `wcm`，`engage` 是 `wcm_engage`。
     *
     * 纯函数，Store 层只负责把两份 `all` 取出来；归属规则（[ENGAGE_KEYS]）与类型过滤
     * 都在这里，单测直接覆盖，避免再出现「白名单写了键、Store 却读错文件」的漏检。
     */
    fun encodeFrom(
        main: Map<String, Any?>,
        engage: Map<String, Any?>,
        exportedAt: Long,
        appVersion: String,
    ): String {
        val values = HashMap<String, Any>()
        main.forEach { (key, value) ->
            if (key in ALLOWED_KEYS && key !in ENGAGE_KEYS && (value is String || value is Boolean)) {
                values[key] = value
            }
        }
        engage.forEach { (key, value) ->
            if (key in ENGAGE_KEYS && (value is String || value is Boolean)) {
                values[key] = value
            }
        }
        return encode(values, exportedAt, appVersion)
    }

    /** 导入时按键的归属拆成「写 `wcm`」与「写 `wcm_engage`」两组。 */
    fun splitForWrite(payload: Payload): Pair<Map<String, Any>, Map<String, Any>> {
        val main = LinkedHashMap<String, Any>()
        val engage = LinkedHashMap<String, Any>()
        payload.prefs.forEach { (key, value) ->
            if (key in ENGAGE_KEYS) engage[key] = value else main[key] = value
        }
        return main to engage
    }

    /** @throws IllegalArgumentException 消息可直接展示给用户 */
    fun decode(text: String): Payload {
        val root = try {
            JSONObject(text)
        } catch (e: Exception) {
            throw IllegalArgumentException("不是有效的配置文件")
        }
        if (root.optString("format") != FORMAT) {
            throw IllegalArgumentException("不是本应用的配置文件")
        }
        val version = root.optInt("version", 0)
        if (version != VERSION) {
            throw IllegalArgumentException("不支持的配置文件版本：$version")
        }
        val data = root.optJSONObject("data") ?: throw IllegalArgumentException("配置文件缺少设置内容")
        val prefs = LinkedHashMap<String, Any>()
        data.keys().forEach { key ->
            if (key !in ALLOWED_KEYS) return@forEach
            when (val value = data.opt(key)) {
                is Boolean -> prefs[key] = value
                is String -> {
                    // 互动配置必须是能解析的配置 JSON：坏内容跳过，避免导入后任务页读出空配置
                    if (key == "cfg_v1" && EngageCodec.configFromJson(value) == null) return@forEach
                    prefs[key] = value
                }
                // 其它类型（数字 / 对象 / null）不在白名单语义里，直接忽略
            }
        }
        return Payload(
            prefs = prefs,
            exportedAt = root.optLong("exportedAt", 0L),
            appVersion = root.optString("appVersion", ""),
        )
    }
}
