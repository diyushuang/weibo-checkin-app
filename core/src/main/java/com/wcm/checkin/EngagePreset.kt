package com.wcm.checkin

import org.json.JSONArray
import org.json.JSONObject

/**
 * 内置预设文案包。
 *
 * 素材来自应援站整理的控评文案总表（396 条），生成期编译成 `assets/preset_texts.json`，
 * 首次启动自动注入三套库。分层刻意做成这样：
 *
 * - **资产文件只存正文与出处**（`b` / `c` / `p`），不存「该进哪个库」——
 *   分流规则是代码，写在这里的 [kindOf]；资产里再存一份 kind 就成了两处真相，
 *   改规则时总有一边忘了改，表现是「同一批文案分流结果不一致」；
 * - **全部是纯函数**，`parse` 与 `toTexts` 能在 JVM 单测里直接跑，
 *   不必把 121KB 资产读进 Android 运行时。
 *
 * 去重口径与手工导入一致：按 [EngageTextPool.digest]。已停用的条目也算「已有」，
 * 否则用户删掉的预设会在下次进页面时原地复活。
 */
object EngagePreset {

    /** 资产文件名。与 `tools/gen_preset_texts.py` 的输出路径对应，改名两处都要动。 */
    const val ASSET = "preset_texts.json"

    /** 资产格式版本。结构不兼容时 +1，[parse] 按此拒绝读不懂的包。 */
    const val CURRENT_VERSION = 1

    /** 预设正文的保留上限：超过它的条目本就不是给人发的内容，不入库。 */
    const val MAX_BODY = 2000

    /** 分流用的分类名，必须与来源 CSV 的「分类」列逐字一致。 */
    const val CATEGORY_DAILY = "日常水帖/养号文案"
    const val CATEGORY_VERBATIM = "万能短评"

    /** 预设包的一条。 */
    data class Item(
        val body: String,
        /** 分类（商务代言 / 影视作品 / …），进库后作为 [EngageText.category]。 */
        val category: String = "",
        /** 项目（如「奈丝公主｜品牌代言人官宣」），进库后作为 [EngageText.project]。 */
        val project: String = "",
    )

    /**
     * 解析资产。任何结构性错误都返回空列表而不是抛异常——
     * 预设包坏了最多是「首次启动没有内置文案」，不该让页面崩掉。
     */
    fun parse(raw: String?): List<Item> {
        if (raw.isNullOrBlank()) return emptyList()
        val root = runCatching { JSONObject(raw) }.getOrNull() ?: return emptyList()
        if (root.optInt("v", 0) > CURRENT_VERSION) return emptyList()
        val arr = root.optJSONArray("items") ?: return emptyList()
        return parseItems(arr)
    }

    private fun parseItems(arr: JSONArray): List<Item> {
        val out = ArrayList<Item>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val body = o.optString("b", "").trim()
            if (body.isEmpty()) continue
            out.add(
                Item(
                    body = body,
                    category = o.optString("c", "").trim(),
                    project = o.optString("p", "").trim(),
                ),
            )
        }
        return out
    }

    /**
     * 这条预设该进哪个库——**分流的唯一判据**，生成脚本与本函数必须保持一致。
     *
     * 判定顺序即优先级，三条都源于「发不出去的内容不该占库存」：
     * 1. 超过 140 字 → 发帖库。评论与转发有平台硬限（`20012 输入文字太长`），
     *    放进短库只会变成「看着有货、其实永远发不出去」的假库存；
     * 2. 日常水帖 / 养号文案 → 发帖库。这类是通用散文，用在评论里既不应援也不像人话；
     * 3. 万能短评 → 转发库。短句配转发刚好，且转发库原本没有素材可用；
     * 4. 其余（商务代言 / 影视作品 / 杂志与时尚 / 晚会活动与综艺 / 话术参考）→ 评论库。
     */
    fun kindOf(item: Item): TextKind = when {
        item.body.length > EngageTextPool.COMMENT_LIMIT -> TextKind.POST
        item.category == CATEGORY_DAILY -> TextKind.POST
        item.category == CATEGORY_VERBATIM -> TextKind.REPOST
        else -> TextKind.COMMENT
    }

    /** 各库将有多少条（只算分流结果，不含去重与长度过滤）。界面用它显示「预计导入 N 条」。 */
    fun counts(items: List<Item>): Map<TextKind, Int> {
        val out = TextKind.entries.associateWith { 0 }.toMutableMap()
        items.forEach { item ->
            val kind = kindOf(item)
            out[kind] = (out[kind] ?: 0) + 1
        }
        return out
    }

    /**
     * 生成待落库的条目，按库分组。
     *
     * [existing] 传三套库的当前内容（含已停用条目）：按 digest 去重后只返回真正新增的那些，
     * 所以「重复导入」与「重新导入」都只是幂等追加，不会长出一堆副本。
     *
     * 返回的列表可能全是空列表（全部已存在），调用方据此判断「没有新内容」。
     */
    fun toTexts(
        items: List<Item>,
        now: Long,
        existing: Map<TextKind, List<EngageText>>,
    ): Map<TextKind, List<EngageText>> {
        val out = TextKind.entries.associateWith { ArrayList<EngageText>() }.toMutableMap()
        // 去重集合按库各一份：同一条正文允许分别出现在两个库（转发库的短句可能也适合评论）
        val seen = TextKind.entries.associateWith { kind ->
            existing[kind].orEmpty().mapTo(HashSet()) { it.digest }
        }

        for (item in items) {
            val body = EngageTextPool.normalize(item.body)
            if (body.isEmpty() || body.length > MAX_BODY) continue
            val kind = kindOf(item.copy(body = body))
            val bucket = out.getValue(kind)
            // 同库内 new 出来的也不重复：资产里万一有两条一样的正文也只进一条
            val digest = EngageTextPool.digest(body)
            if (!seen.getValue(kind).add(digest)) continue
            bucket.add(
                EngageText(
                    id = "p${now}_${kind.key}_$digest",
                    body = body,
                    kind = kind,
                    createdAt = now,
                    source = TextSource.IMPORT,
                    digest = digest,
                    category = item.category,
                    project = item.project,
                ),
            )
        }
        return out
    }
}
