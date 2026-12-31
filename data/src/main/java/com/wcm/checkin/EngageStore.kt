package com.wcm.checkin

import android.content.Context
import android.content.SharedPreferences
import java.time.LocalDate
import java.time.format.DateTimeFormatter

/**
 * 互动任务的本地存储。
 *
 * **独立 prefs 文件 `wcm_engage`**——绝不写进 `wcm`。架构文档的不变量 3 要求
 * `wcm` 的文件名与既有键不得改，新功能另开文件是最省事的守法方式。
 *
 * 所有读改写都在 [LOCK] 内完成：预占是「读-判断-写」三步，一旦被并发插进来，
 * 同一个槽会被扣两次，直接后果就是重复发帖。
 *
 * 序列化交给 [EngageCodec]（纯函数、有单测），这里只负责落盘与淘汰。
 */
class EngageStore(context: Context) : EngageConfigPort, EngageRunPort {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * 三套文案库单独一个 prefs 文件。
     *
     * 0.16.0 起单库上限提到 [MAX_TEXTS]（2000）条，单库 JSON 最大可到 2MB。SharedPreferences
     * 的 `apply()` 是**整份文件重写**，而同一个文件里还有当日计数与发帖台账——执行一轮
     * 每个动作要预占 + 提交两次写入，若文案还留在 `wcm_engage` 里，每写一次计数都要把
     * 几 MB 文案顺带刷一遍磁盘。分开之后计数写入只碰几百字节，文案只在真正增删改时落盘。
     */
    private val textPrefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_TEXTS, Context.MODE_PRIVATE)

    /**
     * 文案库解析缓存（kind → (原始 JSON, 解析结果)）。
     *
     * 单库 2000 条时一次 JSON 解析并不便宜，而任务页每次 refresh 会把三套库
     * 各读一遍（进页 / 执行后 / 增删改后），预览构建还会再取一次。按原文做一层
     * 与 [AccountStore.load] 同款缓存：prefs 原文没变就直接复用，只有真正写盘
     * 之后原文变了才重新解析。所有读写都在 [LOCK] 内。
     */
    private data class TextCacheEntry(val raw: String?, val texts: List<EngageText>)

    private val textCache = HashMap<TextKind, TextCacheEntry>()

    // ---------- 配置与文案 ----------

    override fun loadConfig(): EngageConfig =
        EngageCodec.configFromJson(prefs.getString(KEY_CFG, null)) ?: EngageConfig()

    override fun saveConfig(config: EngageConfig) {
        prefs.edit().putString(KEY_CFG, EngageCodec.configToJson(config)).apply()
    }

    override fun loadTexts(kind: TextKind): List<EngageText> = synchronized(LOCK) {
        ensureTextsMigrated()
        val raw = textPrefs.getString(keyTexts(kind), null)
        val cached = textCache[kind]
        if (cached != null && cached.raw == raw) return@synchronized cached.texts
        val parsed = EngageCodec.textsFromJson(raw)
        textCache[kind] = TextCacheEntry(raw, parsed)
        parsed
    }

    override fun saveTexts(kind: TextKind, texts: List<EngageText>) = synchronized(LOCK) {
        writeTexts(kind, texts)
    }

    /**
     * 写某一套库。
     *
     * 两道防线：① 只允许写入 kind 匹配的条目（把评论列表写进发帖键不会崩，
     * 只会静默串库，是最难查的一类错）；② 每库独立上限。
     */
    private fun writeTexts(kind: TextKind, texts: List<EngageText>) {
        val sameKind = texts.filter { it.kind == kind }
        val capped = if (sameKind.size <= MAX_TEXTS) sameKind else sameKind.takeLast(MAX_TEXTS)
        val json = EngageCodec.textsToJson(capped)
        textPrefs.edit().putString(keyTexts(kind), json).apply()
        textCache[kind] = TextCacheEntry(json, capped)
    }

    override fun appendTexts(kind: TextKind, newTexts: List<EngageText>): List<EngageText> =
        synchronized(LOCK) {
            val incoming = newTexts.filter { it.kind == kind }
            val merged = loadTexts(kind) + incoming
            if (merged.size <= MAX_TEXTS) {
                writeTexts(kind, merged)
                return@synchronized merged
            }
            // 超上限时的丢弃顺序：**本次新增优先保住**（用户刚导入的东西不能悄悄消失），
            // 其余位置先给有使用统计的、再按导入时间从新到旧补满。
            val keep = ArrayList<EngageText>(MAX_TEXTS)
            incoming.forEach { if (keep.size < MAX_TEXTS) keep.add(it) }
            val older = loadTexts(kind)
                .filter { it !in incoming }
                .sortedWith(compareByDescending<EngageText> { it.usedCount > 0 }.thenByDescending { it.createdAt })
            for (t in older) {
                if (keep.size >= MAX_TEXTS) break
                keep.add(t)
            }
            writeTexts(kind, keep)
            keep
        }

    override fun mutateTexts(
        kind: TextKind,
        transform: (List<EngageText>) -> List<EngageText>,
    ): List<EngageText> = synchronized(LOCK) {
        val next = transform(loadTexts(kind))
        writeTexts(kind, next)
        next
    }

    // ---------- 内置预设 ----------

    override fun presetSeeded(): Boolean = prefs.getBoolean(KEY_PRESET_SEEDED, false)

    /**
     * 预设注入。
     *
     * 整段在同一把锁内：`loadTexts` 取三库 → [EngagePreset.toTexts] 按 digest 规划 →
     * 逐库 append。中间若被插入一次并发注入，两批会按同一份 digest 集合各算一遍，
     * 结果是每条预设各存两份——所以不能把这几步拆到锁外。
     *
     * 顺序上**先写数据、后写标记**：中途被杀最坏是「已导入但没标记」，下次进来再跑一遍，
     * 此时 digest 已在库里，一条也不会重复。
     */
    override fun seedPreset(
        items: List<EngagePreset.Item>,
        force: Boolean,
    ): Map<TextKind, List<EngageText>> = synchronized(LOCK) {
        val current = TextKind.entries.associateWith { loadTexts(it) }
        if (!force && prefs.getBoolean(KEY_PRESET_SEEDED, false)) return@synchronized current
        if (items.isEmpty()) return@synchronized current

        val planned = EngagePreset.toTexts(items, System.currentTimeMillis(), current)
        val merged = current.toMutableMap()
        planned.forEach { (kind, fresh) ->
            if (fresh.isNotEmpty()) merged[kind] = appendTexts(kind, fresh)
        }
        prefs.edit().putBoolean(KEY_PRESET_SEEDED, true).apply()
        merged
    }

    /**
     * 文案库的两级一次性迁移，一遍做完。
     *
     * ① 0.13.x 的单池（`texts_v1`）→ 三套库（0.14.0 起就有的拆分，逻辑不动）；
     * ② 0.15.x 及以前三套库存在 `wcm_engage` 里 → 0.16.0 起搬到独立的 `wcm_engage_texts`。
     *
     * 幂等靠三件事：① [KEY_TEXTS_SPLIT] 标记（现在落在新文件里）；② 新文件已有发帖库就只补标记
     * （标记丢了的兜底）；③ 整批写用 `commit()`，标记与数据同批落盘——中途被杀时「标记也没落」，
     * 下次整体重做。派生 id 是固定后缀（`~c` / `~r`），最坏情况是重复覆盖同样内容，不会长出 `~c~c`。
     *
     * 顺序上**先写新文件、再删老键**：最坏是「两边都有」（下次按标记跳过），绝不会「两边都没有」。
     * 老键不保留回滚余量——上限提到 2000 条后单库可达 2MB，留在 `wcm_engage` 里会让每次
     * 计数写入都拖着这份体积走，这正是要拆文件的原因。
     */
    private fun ensureTextsMigrated() { // 调用方已持 LOCK
        if (textPrefs.getBoolean(KEY_TEXTS_SPLIT, false)) return

        val incoming: Map<TextKind, String> = when {
            // 新文件已经有库：只补标记，不重复搬
            textPrefs.contains(keyTexts(TextKind.POST)) -> emptyMap()
            // 老文件里已经是三套库（0.14/0.15 写的）：原样搬过去
            prefs.contains(keyTexts(TextKind.POST)) -> TextKind.entries
                .mapNotNull { kind -> prefs.getString(keyTexts(kind), null)?.let { kind to it } }
                .toMap()
            // 更老的单池：先拆成三套再搬
            else -> {
                val split = EngageTextPool.splitLegacy(
                    EngageCodec.textsFromJson(prefs.getString(KEY_TEXTS_LEGACY, null)),
                )
                mapOf(
                    TextKind.POST to EngageCodec.textsToJson(split.post),
                    TextKind.COMMENT to EngageCodec.textsToJson(split.comment),
                    TextKind.REPOST to EngageCodec.textsToJson(split.repost),
                )
            }
        }

        val editor = textPrefs.edit()
        incoming.forEach { (kind, json) -> editor.putString(keyTexts(kind), json) }
        val written = editor.putBoolean(KEY_TEXTS_SPLIT, true).commit()
        if (!written) return // 落盘失败：老键原样留着，下次重试
        // 迁移直接写了新文件（绕过 writeTexts），清掉缓存避免读到迁移前的旧值
        textCache.clear()

        prefs.edit()
            .remove(keyTexts(TextKind.POST))
            .remove(keyTexts(TextKind.COMMENT))
            .remove(keyTexts(TextKind.REPOST))
            .remove(KEY_TEXTS_LEGACY)
            .commit()
    }

    // ---------- 当日计数 ----------

    override fun loadCounter(uid: String, day: String): EngageDayCounter =
        EngageCodec.counterFromJson(prefs.getString(counterKey(uid, day), null))
            ?: EngageDayCounter(accountUid = uid, day = day)

    private fun saveCounter(counter: EngageDayCounter) {
        prefs.edit()
            .putString(counterKey(counter.accountUid, counter.day), EngageCodec.counterToJson(counter))
            .apply()
    }

    /**
     * 预占。
     *
     * 判断顺序：同 key 已存在 → 拒绝（防同轮重放）；今日已完成数已到上限 → 拒绝。
     * 上限由调用方通过 [EngageConfig] 判断更合适，但这里也做一次兜底，
     * 因为并发下两次运行各自的 in-memory 计数会同时认为「还有额度」。
     */
    override fun reserveSlot(
        uid: String,
        day: String,
        action: EngageAction,
        seq: Int,
        textId: String,
        now: Long,
    ): Boolean = synchronized(LOCK) {
        val counter = loadCounter(uid, day)
        val key = slotKey(action, seq)
        if (counter.pending.any { it.key == key }) return@synchronized false
        val updated = counter.copy(
            pending = counter.pending + PendingSlot(key, action, now, textId),
        )
        saveCounter(updated)
        true
    }

    override fun commitSlot(
        uid: String,
        day: String,
        action: EngageAction,
        seq: Int,
        now: Long,
    ): EngageDayCounter = synchronized(LOCK) {
        val counter = loadCounter(uid, day)
        val key = slotKey(action, seq)
        val updated = counter.copy(
            done = counter.done + (action to counter.doneOf(action) + 1),
            lastPostAt = if (action == EngageAction.POST) now else counter.lastPostAt,
            pending = counter.pending.filterNot { it.key == key },
        )
        saveCounter(updated)
        updated
    }

    override fun releaseSlot(
        uid: String,
        day: String,
        action: EngageAction,
        seq: Int,
    ): EngageDayCounter = synchronized(LOCK) {
        val counter = loadCounter(uid, day)
        val key = slotKey(action, seq)
        val updated = counter.copy(pending = counter.pending.filterNot { it.key == key })
        saveCounter(updated)
        updated
    }

    /** 结果未知：**保留** pending，用于锁死当日发帖。 */
    override fun markUncertain(
        uid: String,
        day: String,
        action: EngageAction,
        seq: Int,
        now: Long,
    ): EngageDayCounter = synchronized(LOCK) {
        val counter = loadCounter(uid, day)
        val key = slotKey(action, seq)
        val exists = counter.pending.any { it.key == key }
        val updated = if (exists) counter else counter.copy(
            pending = counter.pending + PendingSlot(key, action, now),
        )
        saveCounter(updated)
        updated
    }

    // ---------- 运行记录 ----------

    override fun saveRun(run: EngageRun) {
        prefs.edit().putString(runKey(run.accountUid, run.runId), EngageCodec.runToJson(run)).apply()
    }

    override fun loadRuns(uid: String, limit: Int): List<EngageRun> {
        val prefix = "${RUN_PREFIX}${uid}_"
        // runKey 的 runId 是 "r<startedAt>"（见 EngageService）：先按 key 里的时间倒序取前 limit 个，
        // 再只解析这几条。此前每次都把该账号全部运行记录（含 records 与 logs）整段解析一遍。
        val keys = prefs.all.keys
            .filter { it.startsWith(prefix) }
            .sortedByDescending { key -> runStartedAtOf(key.removePrefix(prefix)) }
            .take(limit.coerceAtLeast(0))
        return keys
            .mapNotNull { key -> prefs.getString(key, null)?.let { EngageCodec.runFromJson(it) } }
            .sortedByDescending { it.startedAt }
            .take(limit)
    }

    /** 从 runId（`r<epochMs>`）里取开始时刻；老格式/异常 key 返回 0（排到最后）。 */
    private fun runStartedAtOf(runId: String): Long =
        runId.removePrefix("r").toLongOrNull() ?: 0L

    // ---------- 发帖台账 ----------

    override fun loadPosts(uid: String, day: String): List<EngagePostRecord> =
        EngageCodec.postsFromJson(prefs.getString(postKey(uid, day), null))

    override fun savePost(record: EngagePostRecord) = synchronized(LOCK) {
        val key = postKey(record.accountUid, EngageSchedule.dayKey(record.at))
        val list = EngageCodec.postsFromJson(prefs.getString(key, null)).toMutableList()
        val idx = list.indexOfFirst { it.id == record.id }
        if (idx >= 0) list[idx] = record else list.add(record)
        // 单日上限 50 条，超出丢最旧的（正常配置下不可能触达，纯属兜底）
        val capped = if (list.size <= MAX_POSTS_PER_DAY) list else list.takeLast(MAX_POSTS_PER_DAY)
        prefs.edit().putString(key, EngageCodec.postsToJson(capped)).apply()
    }

    override fun settlePost(
        uid: String,
        day: String,
        postId: String,
        state: ActionState,
        manualConfirmed: Boolean,
    ): EngagePostRecord? = synchronized(LOCK) {
        val key = postKey(uid, day)
        val list = EngageCodec.postsFromJson(prefs.getString(key, null)).toMutableList()
        val idx = list.indexOfFirst { it.id == postId }
        if (idx < 0) return@synchronized null
        val updated = list[idx].copy(state = state, manualConfirmed = manualConfirmed)
        list[idx] = updated
        prefs.edit().putString(key, EngageCodec.postsToJson(list)).apply()
        updated
    }

    // ---------- 淘汰 ----------

    override fun prune(uid: String, today: String) = synchronized(LOCK) {
        val todayDate = runCatching { LocalDate.parse(today, DAY) }.getOrNull() ?: return@synchronized
        val counterCutoff = todayDate.minusDays(KEEP_COUNTER_DAYS).format(DAY)
        val postCutoff = todayDate.minusDays(KEEP_POST_DAYS).format(DAY)

        val toRemove = prefs.all.keys.filter { key ->
            when {
                key.startsWith("${COUNTER_PREFIX}${uid}_") -> {
                    val day = key.removePrefix("${COUNTER_PREFIX}${uid}_")
                    day.isNotEmpty() && day < counterCutoff
                }
                key.startsWith("${POST_PREFIX}${uid}_") -> {
                    val day = key.removePrefix("${POST_PREFIX}${uid}_")
                    day.isNotEmpty() && day < postCutoff
                }
                else -> false
            }
        }
        if (toRemove.isNotEmpty()) {
            val editor = prefs.edit()
            toRemove.forEach { editor.remove(it) }
            editor.apply()
        }

        // 运行记录：每账号只留最近 KEEP_RUNS 条
        val runKeys = prefs.all.keys
            .filter { it.startsWith("${RUN_PREFIX}${uid}_") }
            .mapNotNull { key -> EngageCodec.runFromJson(prefs.getString(key, null))?.let { it to key } }
            .sortedByDescending { it.first.startedAt }
        if (runKeys.size > KEEP_RUNS) {
            val editor = prefs.edit()
            runKeys.drop(KEEP_RUNS).forEach { editor.remove(it.second) }
            editor.apply()
        }
    }

    override fun clearAll() = synchronized(LOCK) {
        // 文案在新文件里：两个文件都要清，否则「清除任务数据」后文案会原地复活。
        // 连拆分标记一起清掉，下次读取会重新走一遍迁移（此时源数据已空，结果是三套空库）。
        textPrefs.edit().clear().commit()
        textCache.clear()
        // 配置 + 所有账号的当日计数 / 发帖台账 / 运行记录一并清掉：此前只清配置与文案，
        // 其它账号的孤儿键会永久残留，重新建任务后又被读出来。
        val editor = prefs.edit()
        val prefixes = listOf(COUNTER_PREFIX, POST_PREFIX, RUN_PREFIX)
        prefs.all.keys
            .filter { key -> prefixes.any { key.startsWith(it) } }
            .forEach { editor.remove(it) }
        editor
            .remove(KEY_CFG)
            .remove(keyTexts(TextKind.POST))
            .remove(keyTexts(TextKind.COMMENT))
            .remove(keyTexts(TextKind.REPOST))
            .remove(KEY_TEXTS_LEGACY)
            .remove(KEY_TEXTS_SPLIT)
            .remove(KEY_PRESET_SEEDED)
            .apply()
    }

    override fun clearAll(uid: String) = synchronized(LOCK) {
        val prefixes = listOf(
            "${COUNTER_PREFIX}${uid}_",
            "${POST_PREFIX}${uid}_",
            "${RUN_PREFIX}${uid}_",
        )
        val keys = prefs.all.keys.filter { key -> prefixes.any { key.startsWith(it) } }
        if (keys.isNotEmpty()) {
            val editor = prefs.edit()
            keys.forEach { editor.remove(it) }
            editor.apply()
        }
    }

    // ---------- 键 ----------

    private fun counterKey(uid: String, day: String) = "$COUNTER_PREFIX${uid}_$day"

    /** 三套库各自的键。后缀用 [TextKind.key]，与路由参数同一套名字。 */
    private fun keyTexts(kind: TextKind) = "$KEY_TEXTS_PREFIX${kind.key}_v1"

    private fun postKey(uid: String, day: String) = "$POST_PREFIX${uid}_$day"

    private fun runKey(uid: String, runId: String) = "$RUN_PREFIX${uid}_$runId"

    private fun slotKey(action: EngageAction, seq: Int) = "${action.name}#$seq"

    companion object {
        /** 独立文件，绝不写进 `wcm`（架构不变量 3）。配置 / 计数 / 台账 / 运行记录在这里。 */
        const val PREFS = "wcm_engage"

        /**
         * 三套文案库的独立文件（0.16.0 起）。
         *
         * 与 [PREFS] 分开的理由见 [textPrefs]：文案体积大、写得少；
         * 计数与台账体积小、写得多。混在一个文件里每次计数都要连带重写整份文案。
         */
        const val PREFS_TEXTS = "wcm_engage_texts"

        const val KEY_CFG = "cfg_v1"

        /** 三套文案库：`texts_post_v1` / `texts_comment_v1` / `texts_repost_v1`。 */
        const val KEY_TEXTS_PREFIX = "texts_"

        /** 0.13.x 及以前的单池键。**只读不删**（留作回滚余量），由 [KEY_TEXTS_SPLIT] 保证只拆一次。 */
        const val KEY_TEXTS_LEGACY = "texts_v1"

        /** 拆分完成标记。 */
        const val KEY_TEXTS_SPLIT = "texts_split_v1"

        const val COUNTER_PREFIX = "counter_v1_"
        const val POST_PREFIX = "post_v1_"
        const val RUN_PREFIX = "run_v1_"

        /** 内置预设包的注入标记。清数据时一并清掉，下次进文案页可重新导入。 */
        const val KEY_PRESET_SEEDED = "preset_seeded_v1"

        /**
         * 每套库的条数上限（不是三库合计）。
         *
         * 0.16.0 从 500 提到 2000：内置预设一次就占掉评论 280 条 / 发帖 97 条 / 转发 19 条，
         * 500 条只够再导一批素材。上限抬高后单库 JSON 最大约 2MB（发帖库正文可达 1000 字），
         * 因此文案必须搬出 `wcm_engage`（见 [PREFS_TEXTS]），否则计数写入会拖着它走。
         *
         * 超过上限时的丢弃顺序见 [appendTexts]：**本次新增优先保住**。
         */
        const val MAX_TEXTS = 2000
        const val MAX_POSTS_PER_DAY = 50
        const val KEEP_RUNS = 20
        const val KEEP_COUNTER_DAYS = 30L
        const val KEEP_POST_DAYS = 90L

        private val DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd")
        private val LOCK = Any()
    }
}
