package com.wcm.checkin

import java.security.MessageDigest
import kotlin.random.Random

/**
 * 文案池：规范化、去重、批量拆分、占位符渲染、最终正文组装、轮换取用。
 *
 * 全部是纯函数——这是本功能里唯一「用户内容会直接变成公开帖子」的环节，
 * 所以它必须能被单测钉死，尤其是 [compose]：**预览与实发必须是同一份代码产出**，
 * 否则用户看到的和真正发出去的会悄悄漂移。
 *
 * 0.14.0 起文案分成三套库（发帖 / 评论 / 转发），[pick] 与 [ordered] 是
 * **唯一的取用出口**，顺序模式与随机模式都走它，预览也从这里取。
 */
object EngageTextPool {

    /**
     * 评论与转发的单条正文上限。
     *
     * 平台硬限制：微博返回 `20012 输入文字太长，请确认不超过140个字符`。
     * 与 [EngageConfig.maxCommentLen] 的区别：那个是历史遗留字段（不再参与判断）。
     */
    const val COMMENT_LIMIT = 140

    /** 老单池拆分时给评论 / 转发副本加的后缀，保证 id 不与发帖库冲突。 */
    const val SUFFIX_COMMENT = "~c"
    const val SUFFIX_REPOST = "~r"

    /** 批量导入的分隔策略。 */
    enum class ImportMode { BLANK_LINE, SINGLE_LINE, CUSTOM }

    /** 批量导入结果。[risky] 只提示不拦截。 */
    data class BulkResult(
        val accepted: List<String> = emptyList(),
        val duplicateCount: Int = 0,
        val tooShortCount: Int = 0,
        val tooLongCount: Int = 0,
        val risky: List<String> = emptyList(),
    ) {
        val summary: String
            get() = "接受 ${accepted.size} · 重复 $duplicateCount · 过短 $tooShortCount · 过长 $tooLongCount"
    }

    /** 一条文案最后的可读性判断。 */
    data class Verdict(val ok: Boolean, val reason: String = "")

    private val NUMBERING = Regex("^\\s*(?:\\d{1,3}\\s*[.、)）]|[-•·*]|[①-⑳])\\s*")
    private val PLACEHOLDER = Regex("\\{([a-z_]{1,16})\\}")
    private val BLANK_LINE = Regex("\\n\\s*\\n")
    private val URL_RE = Regex("(?:https?://|t\\.cn/)\\S+", RegexOption.IGNORE_CASE)
    private val MENTION_RE = Regex("@[\\w\\u4e00-\\u9fa5-]{1,20}")

    /** 导入时只提示不拦截的高风险词（本地表，不做联网审核）。 */
    private val AD_WORDS = listOf("加微信", "代购", "兼职", "返利", "优惠券", "点击链接", "私信我")

    /**
     * 规范化：统一换行、去掉行首尾的全角空格与普通空白、合并多余空行。
     *
     * 只清行首尾而不是把 `\u3000` 全替换掉——中文正文中间的间隔空格是作者
     * 有意为之，全替换会悄悄改掉用户内容。
     */
    fun normalize(raw: String): String {
        val unified = raw.replace("\r\n", "\n").replace('\r', '\n')
        val lines = unified.split('\n').map { line ->
            line.trim().trim('\u3000').trimEnd()
        }
        val joined = lines.joinToString("\n")
        return joined.replace(Regex("\\n{3,}"), "\n\n").trim()
    }

    /** 规范化正文的短哈希，用于去重。取前 16 位十六进制，碰撞概率对本场景足够低。 */
    fun digest(text: String): String {
        val md = MessageDigest.getInstance("SHA-256")
        val bytes = md.digest(normalize(text).toByteArray(Charsets.UTF_8))
        return bytes.joinToString("") { "%02x".format(it) }.take(16)
    }

    /**
     * 批量拆分。用户在输入法圈子复制过来的文本通常带序号、空行和零散空格，
     * 这里按 [mode] 切段后逐条清理，并统计被丢掉的原因。
     */
    fun splitBulk(
        raw: String,
        mode: ImportMode = ImportMode.BLANK_LINE,
        customSeparator: String = "",
        maxLen: Int = 1000,
        limit: Int = 200,
    ): BulkResult {
        val text = normalize(raw)
        if (text.isEmpty()) return BulkResult()

        val segments = when (mode) {
            ImportMode.BLANK_LINE -> text.split(BLANK_LINE)
            ImportMode.SINGLE_LINE -> text.split('\n')
            ImportMode.CUSTOM -> if (customSeparator.isEmpty()) listOf(text) else text.split(customSeparator)
        }

        val accepted = ArrayList<String>()
        val risky = ArrayList<String>()
        val seen = HashSet<String>()
        var dup = 0
        var short = 0
        var long = 0

        for (rawSegment in segments) {
            val body = normalizeSegment(rawSegment)
            if (body.isEmpty()) continue
            if (body.length > maxLen) { long++; continue }
            if (body.length < 2) { short++; continue }
            val key = digest(body)
            if (!seen.add(key)) { dup++; continue }
            if (accepted.size >= limit) { dup++; continue }
            accepted.add(body)
            val flags = riskFlags(body)
            if (flags.isNotEmpty()) risky.add("${body.take(20)}…（${flags.joinToString("、")}）")
        }
        return BulkResult(accepted, dup, short, long, risky)
    }

    /** 段内清理：剥掉行首序号、合并段内多余空行。 */
    private fun normalizeSegment(segment: String): String {
        val trimmed = segment.trim()
        if (trimmed.isEmpty()) return ""
        val withoutNumber = NUMBERING.replace(trimmed, "")
        return normalize(withoutNumber)
    }

    /** 渲染占位符。未知占位符原样保留，避免把用户写的 `{abc}` 吃掉。 */
    fun render(body: String, ctx: RenderContext): String =
        PLACEHOLDER.replace(body) { m ->
            when (m.groupValues[1]) {
                "topic" -> ctx.topicName
                "date" -> ctx.date
                "date_cn" -> ctx.dateCn
                "seq" -> ctx.seq.toString()
                "time" -> ctx.time
                // 视频链接能力已在 0.14.0 下线；老文案里的 {video} 必须渲染成空串，
                // 否则 `else -> m.value` 会让「{video}」这四个字符被原样发到微博。
                "video" -> ""
                else -> m.value
            }
        }

    data class RenderContext(
        val topicName: String,
        val date: String,
        val dateCn: String,
        val seq: Int,
        val time: String,
    )

    /**
     * 最终提交正文的组装——**唯一出口**。
     *
     * 固定顺序：正文 → 空行 → `#超话名#`（正文已含该话题标签则不重复追加）。
     * 预览与真正发帖都调这一个函数；评论与转发**不走这里**（它们不追加超话标签）。
     */
    fun compose(topicName: String, renderedBody: String): String {
        val sb = StringBuilder(renderedBody.trim())
        if (topicName.isNotBlank() && !containsTopicTag(renderedBody, topicName)) {
            if (sb.isNotEmpty()) sb.append("\n\n")
            sb.append('#').append(topicName.trim()).append('#')
        }
        return sb.toString()
    }

    /** 正文里是否已经有这个超话的话题标签。两种写法都要认。 */
    fun containsTopicTag(body: String, topicName: String): Boolean {
        val name = topicName.trim()
        if (name.isEmpty()) return false
        return body.contains("#$name#") || body.contains("#$name[超话]#")
    }

    /** 发送前的最后校验。返回 null 表示可以发。 */
    fun validate(composed: String, maxLen: Int): String? = when {
        composed.isBlank() -> "正文为空"
        composed.length > maxLen -> "正文 ${composed.length} 字，超过上限 $maxLen"
        else -> null
    }

    /**
     * 评论 / 转发的正文校验。
     *
     * 与发帖分开是因为两者上限不同（评论与转发 140 字，发帖可到 2000）。超限**拒绝**
     * 而不是截断：悄悄砍掉用户内容比直接跳过更糟。
     *
     * 注意：这里校验的是**渲染后**的正文（占位符替换完），长度可能与库里存的原文不同。
     */
    fun validateComment(composed: String, maxLen: Int = COMMENT_LIMIT): String? = when {
        composed.isBlank() -> "正文为空"
        composed.length > maxLen -> "正文 ${composed.length} 字，超过上限 $maxLen"
        else -> null
    }

    /** 本地风险提示：只提示，不拦截（是否真的有风险，本 App 判断不了）。 */
    fun riskFlags(text: String): List<String> {
        val flags = ArrayList<String>(3)
        if (URL_RE.findAll(text).count() > 2) flags.add("链接较多")
        if (MENTION_RE.findAll(text).count() > 3) flags.add("提及过多")
        val ad = AD_WORDS.firstOrNull { text.contains(it) }
        if (ad != null) flags.add("疑似广告词：$ad")
        return flags
    }

    /**
     * 候选文案的完整排序——**取用的唯一出口**。
     *
     * [forbiddenDays] 里出现的日期不会再被取用（通常传 `{今天}`，
     * `strictTextGapDays > 0` 时再加上前面若干天）。
     *
     * 两段式，顺序与随机模式共用：
     * 1. `fresh`：没在 [forbiddenDays] 用过的，按最久未用优先（同序按 id，保证结果确定）；
     * 2. `rest`：已在禁用日期用过的，同样按最久未用优先，接在后面兜底。
     *
     * 「候选不足时从最旧的开始循环复用」是刻意的：**宁可用旧文案，也不空发**。
     *
     * [mode] 只改变排序方式，不改变候选集合与兜底规则，所以预览与实发永远一致。
     * [offset] 在排好的序列上整体轮转，供预览的「换一条看看」使用（顺序模式=下一条，
     * 随机模式=同一排列里的下一条，不会连点几次都撞到同一条）。
     */
    fun ordered(
        pool: List<EngageText>,
        forbiddenDays: Set<String>,
        mode: TextPickMode = TextPickMode.SEQUENTIAL,
        random: Random = Random.Default,
        offset: Int = 0,
    ): List<EngageText> {
        val available = pool.filter { !it.deleted }
        if (available.isEmpty()) return emptyList()

        val fresh = available
            .filter { it.lastUsedDay !in forbiddenDays }
            .sortedWith(compareBy({ it.lastUsedAt }, { it.id }))
        val rest = available
            .filter { it.lastUsedDay in forbiddenDays }
            .sortedWith(compareBy({ it.lastUsedAt }, { it.id }))

        val base = if (mode == TextPickMode.RANDOM) (fresh + rest).shuffled(random) else fresh + rest
        if (offset <= 0 || base.isEmpty()) return base
        val shift = offset.mod(base.size)
        return base.drop(shift) + base.take(shift)
    }

    /** 取 [count] 条。[pick] 与预览都从这里走，内部就是 [ordered] 加一次截断。 */
    fun pick(
        pool: List<EngageText>,
        count: Int,
        forbiddenDays: Set<String>,
        mode: TextPickMode = TextPickMode.SEQUENTIAL,
        random: Random = Random.Default,
        offset: Int = 0,
    ): List<EngageText> {
        if (count <= 0) return emptyList()
        return ordered(pool, forbiddenDays, mode, random, offset).take(count)
    }

    /**
     * 预览与实发共用的确定性随机源。
     *
     * 种子只由「日期 + 库」决定，因此同一天同一库的随机排列是稳定的：
     * 服务端实发第一次取的就是预览看到的第 1 条。用 `Random.Default` 会让
     * 「预览看到 A、实际发出 B」，破坏这一条既有不变量。
     */
    fun randomFor(day: String, kind: TextKind): Random = Random("$day|${kind.key}".hashCode())

    /**
     * 老单池 → 三套库的一次性拆分（纯函数，便于单测「跑两次结果一致」）。
     *
     * 规则：
     * - 老条目**全部**进发帖库，且 **id 原样保留**——历史台账/运行记录里的 `textId`
     *   存的是老 id，换 id 会让「当时用的哪条文案」全部断链；
     * - 其中「未删除且正文 ≤140 字」的再复制一份进评论库与转发库（加 `~c` / `~r` 后缀）。
     *   超长文案不进短库：它们 100% 会被发送前校验拦下，属于「看着有货、其实发不出去」的假库存；
     * - 派生副本清空使用统计：它们是全新条目，不该继承「今天已经用过」。
     */
    data class LegacySplit(
        val post: List<EngageText> = emptyList(),
        val comment: List<EngageText> = emptyList(),
        val repost: List<EngageText> = emptyList(),
    )

    fun splitLegacy(legacy: List<EngageText>): LegacySplit {
        if (legacy.isEmpty()) return LegacySplit()
        val short = legacy
            .filter { !it.deleted && it.body.length <= COMMENT_LIMIT }
            .distinctBy { it.digest }

        fun copyAs(kind: TextKind, suffix: String): List<EngageText> = short.map {
            it.copy(
                id = "${it.id}$suffix",
                kind = kind,
                usedCount = 0,
                lastUsedAt = 0L,
                lastUsedDay = "",
            )
        }

        return LegacySplit(
            post = legacy.map { it.copy(kind = TextKind.POST) },
            comment = copyAs(TextKind.COMMENT, SUFFIX_COMMENT),
            repost = copyAs(TextKind.REPOST, SUFFIX_REPOST),
        )
    }

    /** 池内可用条数（软删不计）。 */
    fun availableCount(pool: List<EngageText>): Int = pool.count { !it.deleted }

    // ---------- 空白条目（空转发） ----------

    /**
     * 库里是否已经有一条可用的空白条目。
     *
     * 空白条目的「正文」都是空串，[digest] 因此也全都相同——不去重的话，用户连点几次
     * 「添加空白」就会得到一堆一模一样、只会把顺序轮转拉长的条目。
     */
    fun hasBlank(pool: List<EngageText>): Boolean = pool.any { it.blank && !it.deleted }

    /**
     * 构造一条空白条目（取到它时执行空转发）。
     *
     * 只有 [TextKind.REPOST] 能构造：评论与发帖的正文为空会被平台直接拒绝，
     * 放进库里只会变成「有库存却永远发不出去」。返回 null 表示该库不支持。
     */
    fun blankEntry(id: String, kind: TextKind, now: Long): EngageText? = when (kind) {
        TextKind.REPOST -> EngageText(
            id = id,
            body = "",
            kind = kind,
            createdAt = now,
            source = TextSource.MANUAL,
            blank = true,
        )
        else -> null
    }

    // ---------- 跨库导入 ----------

    /**
     * 跨库导入的候选：从 [source] 里挑出能放进 [target] 库的条目。
     *
     * 规则只有两条：
     * 1. 软删的不导；
     * 2. 正文长度必须 ≤ [maxLen]（超出目标库上限的条目导过去也发不出去，属于假库存）。
     *    空白条目只有转发库收——评论库里放一条空的，发送前校验必然判「正文为空」。
     *
     * 去重（按 digest）不在这里做：调用方要区分「筛掉了」与「已经有了」，两处口径不同。
     */
    fun importCandidates(
        source: List<EngageText>,
        target: TextKind,
        maxLen: Int = COMMENT_LIMIT,
    ): List<EngageText> = source.filter { text ->
        if (text.deleted) return@filter false
        if (text.blank) return@filter target == TextKind.REPOST && text.kind == TextKind.REPOST
        text.body.length <= maxLen
    }

    // ---------- 分类 ----------

    /** 空分类在界面上的名字。统一成一个常量，免得列表 chip 与卡片副标题各写一份。 */
    const val CATEGORY_NONE = "未分类"

    /** 把空串分类归一成 [CATEGORY_NONE]；其余原样返回（已 trim）。 */
    fun displayCategory(raw: String): String = raw.trim().ifEmpty { CATEGORY_NONE }

    /**
     * 某个库里出现过的分类，按「条数从多到少、同数按名称」排，「未分类」永远排最后。
     *
     * 只统计未停用的条目：用户停用了某个项目的全部文案后，那个分类的 chip 不该还留着，
     * 点进去空空如也。
     */
    fun categoriesOf(pool: List<EngageText>): List<String> {
        val counts = HashMap<String, Int>()
        pool.forEach { text ->
            if (text.deleted) return@forEach
            val key = displayCategory(text.category)
            counts[key] = (counts[key] ?: 0) + 1
        }
        return counts.entries
            .sortedWith(compareBy({ it.key == CATEGORY_NONE }, { -it.value }, { it.key }))
            .map { it.key }
    }

    /** 按分类筛选。[category] 为空串表示「全部」，不筛。 */
    fun filterByCategory(pool: List<EngageText>, category: String): List<EngageText> =
        if (category.isEmpty()) pool else pool.filter { displayCategory(it.category) == category }

    // ---------- 编辑 / 恢复 ----------

    /** 编辑结果。[error] 非空表示这次没改动，[texts] 是原样返回的池子。 */
    data class EditResult(val texts: List<EngageText>, val error: String = "")

    /**
     * 改一条文案的正文与分类。
     *
     * 校验顺序与 [validate] 一致（先非空、再长度），最后查去重——这样用户拿到的是
     * 「该改哪个问题」里最靠前的那条，而不是改完长度才被告知与别人重复。
     *
     * 空白条目（空转发）允许正文留空：它是「这条不写附言」的显式表达，清空正文
     * 等于把它还原成空白条目。**只有转发库允许**——评论、发帖正文为空会被平台拒绝。
     *
     * 正文变了必须重算 [EngageText.digest]：去重、`ordered` 的稳定排序都读它，
     * 沿用旧值会让「改过正文的条目」和「原文」在去重时被判成同一条。
     */
    fun applyEdit(
        pool: List<EngageText>,
        id: String,
        body: String,
        category: String,
        project: String,
        maxLen: Int,
    ): EditResult {
        val index = pool.indexOfFirst { it.id == id }
        if (index < 0) return EditResult(pool, "找不到这条文案")
        val target = pool[index]

        val normalized = normalize(body)
        val blank = normalized.isEmpty()
        if (blank && !(target.blank && target.kind == TextKind.REPOST)) {
            return EditResult(pool, "正文不能为空")
        }
        if (!blank && normalized.length > maxLen) {
            return EditResult(pool, "正文 ${normalized.length} 字，超过上限 $maxLen")
        }
        val digest = digest(normalized)
        // 已停用的条目不算「已存在」：它可能一直不会被恢复，挡着不让改没有道理
        if (pool.any { it.id != id && !it.deleted && it.digest == digest }) {
            return EditResult(pool, "已有相同文案")
        }

        val updated = target.copy(
            body = normalized,
            category = category.trim(),
            project = project.trim(),
            blank = blank,
            digest = digest,
        )
        val next = pool.toMutableList()
        next[index] = updated
        return EditResult(next)
    }

    /**
     * 停用 / 恢复一条文案。
     *
     * 软删而不是真删：使用统计与「当时用的是哪条」的追溯都挂在条目上，
     * 真删会让历史台账里的 `textId` 变成悬空引用。恢复是软删的反向操作。
     */
    fun setDeleted(pool: List<EngageText>, id: String, deleted: Boolean): List<EngageText> =
        pool.map { if (it.id == id) it.copy(deleted = deleted) else it }
}
