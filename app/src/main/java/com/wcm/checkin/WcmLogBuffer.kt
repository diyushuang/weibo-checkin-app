package com.wcm.checkin

/**
 * 线程安全的定长运行日志缓冲（首页与图库页共用）。
 *
 * 抽出来的原因：两个 ViewModel 各维护一份 `ArrayDeque<String> + synchronized +
 * 超过 500 行从头部丢` 的相同逻辑，且写日志来自 IO 线程、读快照来自主线程。
 * 集中到一个小类后，线程安全与淘汰规则只有一处，并且可以直接在 JVM 单测覆盖。
 */
class WcmLogBuffer(private val maxLines: Int = 500) {

    private val lines = ArrayDeque<String>()

    /** 追加一行；超过上限时丢掉最旧的。可从任意线程调用。 */
    fun add(line: String) {
        synchronized(lines) {
            lines.addLast(line)
            while (lines.size > maxLines) lines.removeFirst()
        }
    }

    /** 当前全部日志的不可变快照，供 UI 状态整体替换。 */
    fun snapshot(): List<String> = synchronized(lines) { lines.toList() }

    /** 最后一条非空日志（日志卡收起时的摘要），没有则返回 null。 */
    fun lastNonBlank(): String? = synchronized(lines) { lines.lastOrNull { it.isNotBlank() } }

    fun clear() {
        synchronized(lines) { lines.clear() }
    }
}
