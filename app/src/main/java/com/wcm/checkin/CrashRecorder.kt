package com.wcm.checkin

import android.content.Context
import android.util.Log
import java.io.File

/**
 * 最小化崩溃留痕（替代第三方崩溃 SDK）。
 *
 * 背景：本应用处理的是微博登录态（Cookie / 密码 / ALC），不适合把设备数据交给第三方
 * 崩溃收集服务；但完全没有线上崩溃信息，发版后出问题只能等用户口头描述。折中方案是
 * **只落本地、只进诊断包**：未捕获异常写一条脱敏栈到 `filesDir/diagnostics/crash-*.txt`，
 * 最多保留最近 [KEEP] 条，用户导出诊断包时一并带出，由用户自行决定是否提供。
 *
 * 不联网、不上报、不采集设备标识；写入前统一做凭据形态脱敏（见 [scrub]）。
 */
object CrashRecorder {

    private const val TAG = "WcmCrash"
    private const val DIR = "diagnostics"
    private const val PREFIX = "crash-"
    private const val KEEP = 3
    private const val MAX_BYTES = 64 * 1024
    private const val EXCERPT_CHARS = 2000

    @Volatile private var installed = false

    /** 在 Application.onCreate 调用一次；链式转发给原 handler，不改变系统默认崩溃行为。 */
    fun install(ctx: Context) {
        if (installed) return
        installed = true
        val app = ctx.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { write(app, thread, error) }
            previous?.uncaughtException(thread, error)
        }
    }

    private fun write(ctx: Context, thread: Thread, error: Throwable) {
        val dir = File(ctx.filesDir, DIR).apply { mkdirs() }
        val at = System.currentTimeMillis()
        val name = PREFIX + CstTime.format("yyyyMMdd-HHmmss", at) + ".txt"
        val text = buildString {
            appendLine("time=${CstTime.format("yyyy-MM-dd HH:mm:ss", at)}")
            appendLine("thread=${thread.name}")
            appendLine(scrub(Log.getStackTraceString(error)))
        }
        File(dir, name).writeText(text.take(MAX_BYTES))
        // 只保留最近 KEEP 条（按修改时间）
        dir.listFiles { f -> f.name.startsWith(PREFIX) }
            ?.sortedByDescending { it.lastModified() }
            ?.drop(KEEP)
            ?.forEach { runCatching { it.delete() } }
    }

    /**
     * 凭据形态脱敏：崩溃栈一般不含值，但异常消息里可能带上响应片段或请求头。
     * 统一把 `SUB=...` / `alc=...` 这类赋值抹成 `***`。
     */
    internal fun scrub(text: String): String {
        val pattern = Regex(
            "(SUB|SUBP|SCF|ALF|SSOLoginState|XSRF-TOKEN|X-Panel-Token|" +
                "access_token|refresh_token|password|passwd|pwd|token|ticket|alc)=([^;\\s&\"']+)",
            RegexOption.IGNORE_CASE,
        )
        return pattern.replace(text) { m -> "${m.groupValues[1]}=***" }
    }

    /** 诊断包用：最近几条崩溃记录的摘要文本（已脱敏）。 */
    fun recent(ctx: Context, max: Int = KEEP): List<String> = runCatching {
        File(ctx.filesDir, DIR).listFiles { f -> f.name.startsWith(PREFIX) }
            ?.sortedByDescending { it.lastModified() }
            ?.take(max)
            ?.map { f -> "--- ${f.name} ---\n" + runCatching { f.readText().take(EXCERPT_CHARS) }.getOrDefault("") }
            .orEmpty()
    }.getOrDefault(emptyList())
}
