package com.wcm.checkin

import android.content.Context
import androidx.core.content.edit

/**
 * 配置备份的读写（白名单键见 [ConfigBackup.ALLOWED_KEYS]）。
 *
 * 凭据（账号表 `accounts`、面板令牌 `panel_token`、凭证库）**不在白名单内**，
 * 导出文件里不会出现任何 Cookie / 密码 / 令牌。
 *
 * 键的归属分两个 prefs 文件：互动任务配置 `cfg_v1` 存在 `wcm_engage`（[EngageStore.PREFS]），
 * 其余抓取/自动化开关在 `wcm`（[StorePrefs]）。按 [ConfigBackup.ENGAGE_KEYS] 分文件读写，
 * 不能只读写 `wcm` —— 那会让互动配置永远导不出、导入也落进没人读的键。
 */
object ConfigBackupStore {

    private val LOCK = Any()

    private fun engagePrefs(ctx: Context) =
        ctx.applicationContext.getSharedPreferences(EngageStore.PREFS, Context.MODE_PRIVATE)

    /** 收集白名单内且类型为 String / Boolean 的现值，编码为 JSON 文本。 */
    fun export(ctx: Context, appVersion: String): String = synchronized(LOCK) {
        val main = StorePrefs.get(ctx).all
        val engage = engagePrefs(ctx).all
        ConfigBackup.encodeFrom(main, engage, System.currentTimeMillis(), appVersion)
    }

    /**
     * 导入：只写入白名单内且类型合法的键，其它键忽略；`cfg_v1` 写回 `wcm_engage`。
     *
     * @return 实际写入的键数量
     * @throws IllegalArgumentException 文件格式 / 版本不对，消息可直接展示
     */
    fun import(ctx: Context, text: String): Int {
        val payload = ConfigBackup.decode(text)
        if (payload.prefs.isEmpty()) {
            throw IllegalArgumentException("配置文件里没有可导入的设置")
        }
        val (main, engage) = ConfigBackup.splitForWrite(payload)
        synchronized(LOCK) {
            if (main.isNotEmpty()) {
                StorePrefs.get(ctx).edit {
                    main.forEach { (key, value) ->
                        when (value) {
                            is Boolean -> putBoolean(key, value)
                            is String -> putString(key, value)
                        }
                    }
                }
            }
            if (engage.isNotEmpty()) {
                engagePrefs(ctx).edit {
                    engage.forEach { (key, value) ->
                        when (value) {
                            is Boolean -> putBoolean(key, value)
                            is String -> putString(key, value)
                        }
                    }
                }
            }
        }
        return payload.prefs.size
    }
}
