package com.wcm.checkin

import android.content.Context

/**
 * 内置预设文案包的读取入口。
 *
 * 资产 116KB / 396 条，用 org.json 解析一次约十几毫秒。但文案库页面每次刷新都要回答
 * 「本库还有多少条预设没导入」（筛选用），如果每次都重新解析，进页面就会卡一下。
 * 预设包随 APK 发布、运行期不可能改变，因此进程内缓存一份即可。
 *
 * 读不到或解析失败一律当「没有预设」：素材缺失不影响任何既有功能，
 * 界面上的预设卡片会因为条数为 0 自动隐藏。**不重试**——资产是安装包的一部分，
 * 不会在运行期被修好。
 */
object PresetLibrary {

    @Volatile
    private var cache: List<EngagePreset.Item>? = null

    fun items(context: Context): List<EngagePreset.Item> {
        cache?.let { return it }
        synchronized(this) {
            cache?.let { return it }
            val parsed = runCatching {
                context.applicationContext.assets.open(EngagePreset.ASSET)
                    .bufferedReader(Charsets.UTF_8)
                    .use { it.readText() }
            }.map(EngagePreset::parse).getOrDefault(emptyList())
            cache = parsed
            return parsed
        }
    }

    /** 仅测试用：清掉进程内缓存。 */
    fun clearCache() {
        cache = null
    }
}
