package com.wcm.checkin

import android.content.Context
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
        cachedTokenRaw = raw
        cachedToken = plain
        return plain
    }

    fun savePanel(ctx: Context, url: String, token: String) {
        val plainToken = token.trim()
        val storedToken = SecretBox.sealOrPlain(ctx, plainToken)
        StorePrefs.get(ctx).edit {
            putString(KEY_PANEL_URL, url.trim())
            putString(KEY_PANEL_TOKEN, storedToken)
        }
        cachedTokenRaw = storedToken
        cachedToken = plainToken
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
