package com.wcm.checkin

import okhttp3.Cookie
import okhttp3.HttpUrl

/**
 * `Set-Cookie` 到期属性解析（纯函数，无 Android 依赖，JVM 单测覆盖）。
 *
 * 为什么不用 `Cookie.parse(resp.request.url, header)` 一把梭（线上实测踩坑）：
 * 1. **会话 Cookie 的伪到期**：无 `Expires`/`Max-Age` 的会话 Cookie 在 OkHttp 里 `expiresAt`
 *    是 `253402300799999`（9999-12-31）。旧代码只判 `> 0` 就收进到期表，一旦没有 ALF 兜底
 *    就会把账号到期显示成 **9999 年**。
 * 2. **Domain 匹配拒绝**：请求 `m.weibo.cn` 时服务端下发 `Domain=.weibo.com` 的 Cookie，
 *    `Cookie.parse(请求 URL, header)` 因域不匹配直接返回 `null`，漏掉真实到期。
 * 3. **删除型 Cookie**：`Max-Age=0` 的 Set-Cookie 里 value 仍可能非空（实测 XSRF-TOKEN），
 *    不能当成换发的新值写回 Cookie 串。
 */
object SetCookieExpiry {

    /** OkHttp 会话 Cookie 的 expiresAt 默认值（9999-12-31T23:59:59.999Z）。 */
    private const val SESSION_SENTINEL_MS = 253_402_300_799_999L
    private const val DAY_MS = 86_400_000L

    /** 只认显式且合理的到期；9999 年伪到期一律过滤。 */
    fun isPlausibleExpiry(epochMs: Long): Boolean =
        epochMs > 0L && epochMs < SESSION_SENTINEL_MS - 10 * DAY_MS

    private fun attrOf(header: String, key: String): String? {
        val parts = header.split(';')
        for (i in 1 until parts.size) {
            val kv = parts[i].trim()
            val eq = kv.indexOf('=')
            if (eq <= 0) continue
            if (kv.substring(0, eq).trim().equals(key, ignoreCase = true)) {
                return kv.substring(eq + 1).trim()
            }
        }
        return null
    }

    private fun nameOf(header: String): String =
        header.substringBefore(';').substringBefore('=').trim()

    /** `Max-Age <= 0` = 服务端明确删除该 Cookie。 */
    fun isDeletion(header: String): Boolean =
        attrOf(header, "Max-Age")?.toLongOrNull()?.let { it <= 0L } ?: false

    /**
     * 把单条 Set-Cookie 合进扁平 Cookie map（供 [WeiboHttp.mergeSetCookies] 复用）。
     * `Max-Age <= 0` 删除已有同名键；普通非空值覆盖；空值/脏键忽略。
     */
    fun mergeSetCookieInto(base: LinkedHashMap<String, String>, header: String) {
        val kv = header.substringBefore(';')
        val key = kv.substringBefore('=').trim()
        val value = kv.substringAfter('=', "").trim()
        if (key.isEmpty()) return
        if (isDeletion(header)) {
            base.remove(key)
            return
        }
        if (value.isNotEmpty()) base[key] = value
    }

    /**
     * 单条 Set-Cookie 的显式到期时刻（epoch ms）。
     *
     * - 会话 Cookie（无 Expires 且无 Max-Age）→ 0；
     * - `Max-Age` 优先于 `Expires`，按传入 [nowMs] 计算（单测可精确复现）；
     * - 已过期、删除型或 9999 年伪值 → 0。
     */
    fun explicitExpiryOf(
        header: String,
        nowMs: Long = System.currentTimeMillis(),
    ): Long {
        if (header.isBlank()) return 0L
        val maxAgeRaw = attrOf(header, "Max-Age")
        if (maxAgeRaw != null) {
            val sec = maxAgeRaw.toLongOrNull() ?: return 0L
            if (sec <= 0L || sec > (Long.MAX_VALUE - nowMs) / 1000L) return 0L
            val exp = nowMs + sec * 1000L
            return if (isPlausibleExpiry(exp)) exp else 0L
        }
        if (attrOf(header, "Expires") == null) return 0L
        // 用 Set-Cookie 自带的 Domain 构造解析基址，避免 m 站请求丢掉 Domain=.weibo.com 的 cookie。
        val domain = attrOf(header, "Domain")?.trimStart('.')?.lowercase().orEmpty()
            .ifEmpty { "m.weibo.cn" }
        val baseUrl = runCatching { HttpUrl.Builder().scheme("https").host(domain).build() }.getOrNull()
            ?: return 0L
        val parsed = runCatching { Cookie.parse(baseUrl, header) }.getOrNull() ?: return 0L
        if (!parsed.persistent || !isPlausibleExpiry(parsed.expiresAt) || parsed.expiresAt <= nowMs) return 0L
        return parsed.expiresAt
    }

    /**
     * 从响应的 Set-Cookie 列表收集到期：只看 `SUB`/`SUBP`/`ALF`。
     * 不收 `SSOLoginState`（登录时刻戳，Cookie 寿命常很短）和 `SCF`（标记位）——它们会把 30 天寿命拉短成几小时。
     */
    fun collectHeaderExpiries(
        headers: List<String>,
        nowMs: Long = System.currentTimeMillis(),
    ): Map<String, Long> {
        val out = LinkedHashMap<String, Long>()
        for (h in headers) {
            val name = nameOf(h)
            if (name != "SUB" && name != "SUBP" && name != "ALF") continue
            val exp = explicitExpiryOf(h, nowMs)
            if (exp > 0L) out[name] = exp
        }
        return out
    }
}
