package com.wcm.checkin

import android.content.Context
import android.util.Log
import androidx.core.content.edit

/** 面板地址/令牌与「打开 App 自动签到」开关。 */
object PanelSettings {

    private const val KEY_PANEL_URL = "panel_url"
    private const val KEY_PANEL_TOKEN = "panel_token"
    private const val KEY_AUTO_ON_OPEN = "auto_on_open"
    private const val KEY_LAST_AUTO_AT = "last_auto_at"

    /**
     * 令牌明文缓存：`panelToken()` 会在首页 render、同步、诊断包、设置页里反复调用，
     * 每次走一次 Keystore 解密既贵又会拖慢主线程。按「prefs 里的原始串」做键：
     * 原文没变就复用，改了（包括外部写入）就重新解。
     */
    @Volatile private var cachedTokenRaw: String? = null
    @Volatile private var cachedToken: String = ""

    fun panelUrl(ctx: Context): String =
        SafePrefs.string(StorePrefs.get(ctx), KEY_PANEL_URL)

    /**
     * 面板同步令牌（明文）。
     *
     * 磁盘上以 Keystore 密文存放（与 cookie / 密码 / ALC 同一口径：它同时是
     * `X-Panel-Token` 与 HMAC 签名密钥）。历史明文由 [SecretBox.open] 原样返回，
     * 下次保存自动改写为密文。
     */
    fun panelToken(ctx: Context): String {
        val raw = SafePrefs.string(StorePrefs.get(ctx), KEY_PANEL_TOKEN)
        if (raw.isEmpty()) return ""
        if (cachedTokenRaw == raw) return cachedToken
        val plain = SecretBox.openOrNull(raw) ?: ""
        // 先发布明文再发布与之对应的原始串：反过来会出现「新 raw + 旧 token」的短暂错配。
        cachedToken = plain
        cachedTokenRaw = raw
        return plain
    }

    fun savePanel(ctx: Context, url: String, token: String) {
        val plainToken = token.trim()
        val storedToken = SecretBox.sealOrPlain(ctx, plainToken)
        StorePrefs.get(ctx).edit {
            putString(KEY_PANEL_URL, url.trim())
            putString(KEY_PANEL_TOKEN, storedToken)
        }
        cachedToken = plainToken
        cachedTokenRaw = storedToken
    }

    /**
     * 把旧版本留下的明文面板令牌改写成 Keystore 密文（启动时由 app 层的 WcmApp 调用）。
     *
     * 0.16.x 及更早版本把令牌明文存在 `wcm` 里；读取路径 [SecretBox.open] 兼容明文，
     * 但若用户不再点「保存」，明文会一直留在磁盘上。这里在启动迁移阶段主动封存。
     *
     * @return true = 没有明文或改写成功；false = 仍有明文（下次启动再试）
     */
    fun resealIfNeeded(ctx: Context): Boolean = try {
        val raw = SafePrefs.string(StorePrefs.get(ctx), KEY_PANEL_TOKEN)
        if (!SecretBox.needsSeal(raw)) {
            true
        } else {
            val sealed = SecretBox.seal(raw)
            StorePrefs.get(ctx).edit { putString(KEY_PANEL_TOKEN, sealed) }
            cachedToken = raw
            cachedTokenRaw = sealed
            true
        }
    } catch (e: Exception) {
        Log.w("PanelSettings", "面板令牌重封失败：${e.javaClass.simpleName}")
        false
    }

    fun autoOnOpen(ctx: Context): Boolean =
        SafePrefs.bool(StorePrefs.get(ctx), KEY_AUTO_ON_OPEN, true)

    fun setAutoOnOpen(ctx: Context, value: Boolean) {
        StorePrefs.get(ctx).edit { putBoolean(KEY_AUTO_ON_OPEN, value) }
    }

    fun lastAutoAt(ctx: Context): Long =
        SafePrefs.long(StorePrefs.get(ctx), KEY_LAST_AUTO_AT, 0L)

    fun setLastAutoAt(ctx: Context, at: Long) {
        StorePrefs.get(ctx).edit { putLong(KEY_LAST_AUTO_AT, at) }
    }
}
