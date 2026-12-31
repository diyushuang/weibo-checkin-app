package com.wcm.checkin

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import android.util.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * 远程图片加载（v0.9.11 引入，v0.9.14 修复）。
 *
 * 与 [ThumbLoader]（本地 SAF 文件）的分工：这里的输入是微博 CDN 的 URL。
 * 内存 LruCache（上限对齐 ThumbLoader 的 maxMemory/8）+ **磁盘 LRU**（cacheDir 下
 * `remote_thumbs/`，上限 48MB、按最近访问时间淘汰）：重启 App 或隔一段时间重进
 * 浏览页时不用把所有小图重新从 CDN 拉一遍。写盘只缓存 HTTP 成功的字节，403/HTML
 * 等失败响应不会落盘；内存命中时仍要更新磁盘文件的 mtime，保证淘汰顺序按最近使用。
 *
 * ## 为什么 v0.9.13 之前是一屏空白
 *
 * sinaimg 有热链保护：**浏览器型 UA + 没有 Referer 一律 403**（实测响应体约 150 字节
 * `text/html`）。本类以前只发了 `User-Agent`（[WeiboHttp.UA]，iPhone Safari 口径），
 * 于是九宫格缩略图与长按大图 **100% 拿不到字节**：解码器拿到的是 HTML，采样解码
 * 直接返回 null，界面停在 `@color/image_placeholder` 的占位色上，长按弹「加载失败」。
 * 现在补 `Referer: https://m.weibo.cn/`（实测 200 image/jpeg；换成非浏览器 UA 也行，
 * 但 UA 保持浏览器口径更不容易被风控）。抓取内核 [Crawler] 那边一直用
 * `User-Agent: okhttp`，所以同样的图它能下、预览这边下不了 —— 差异就在 Referer 上。
 *
 * ## 分档字节上限
 *
 * 缩略图与「大图」共用一份 256KB 上限也是 v0.9.13 的 bug：CDN `large` 实测单张
 * **2MB+**（2000×3000 级别的图），修好 403 之后仍会被自己的体积闸门拦成「加载失败」。
 * 现在按请求尺寸分档：缩略图 1.5MB、大图 12MB，且用 [RemoteBytes.readBounded] 边读边卡。
 *
 * ## 并发与顺序
 *
 * [io] 用 `limitedParallelism(4)` 保持「先到先服务」的少量并发：调用方（浏览页/选图页）
 * 只在卡片进入可见区时才发起、离屏即取消，卡片内的格子按顺序逐张来 —— 滚动时是
 * 「一格一格出现」，而不是一屏几十个请求一起挤 CDN。
 *
 * 所有 URL 必须过 [WeiboHttp.weiboUrl] 白名单 —— 缩略图接口虽然在 L0 档，
 * 安全口径与原图下载完全一致（https + 微博域）。
 */
object RemoteThumb {

    private const val TAG = "wcm"

    private const val THUMB_SIZE = 360   // orj360 的尺寸段对齐，避免过度解码
    private const val FULL_SIZE = 2048

    /** 单张缩略图字节上限：orj360 实测 20~30KB，orj960 约 130KB，1.5MB 已很宽容。 */
    private const val THUMB_MAX_BYTES = 1_500_000

    /** 单张大图字节上限：CDN `large` 实测 2MB+，留足余量又挡住「重定向到原图」。 */
    private const val FULL_MAX_BYTES = 12_000_000

    /** 热链保护要求的 Referer（见类注释）。 */
    private const val REFERER = "https://m.weibo.cn/"

    /** 顺序 + 少量：固定 4 路并发，先到先服务。 */
    private val io = Dispatchers.IO.limitedParallelism(4)

    /** 大图可能是 2MB+，用比接口更宽的 callTimeout（接口那套 25s 对 2MB 偏紧）。 */
    private val client = WeiboHttp.client.newBuilder()
        .callTimeout(45, TimeUnit.SECONDS)
        .build()

    /** 磁盘缓存目录（WcmApp 启动时注入 applicationContext 后可用）；未初始化则只走内存。 */
    @Volatile private var diskDir: File? = null

    /** 磁盘缓存上限与淘汰目标：超过上限时一次淘汰到 80%，避免每写一张就扫目录。 */
    private const val DISK_MAX_BYTES = 48L * 1024 * 1024
    private const val DISK_TARGET_BYTES = 38L * 1024 * 1024
    private const val DISK_PRUNE_INTERVAL_MS = 5 * 60_000L
    @Volatile private var lastPruneAt = 0L

    /** 在 Application.onCreate 调用一次；目录在 cacheDir 下，系统清缓存时随之释放。 */
    fun init(context: Context) {
        val dir = File(context.applicationContext.cacheDir, "remote_thumbs")
        if (!dir.exists()) dir.mkdirs()
        diskDir = dir
    }

    private val cache: LruCache<String, Bitmap> by lazy {
        object : LruCache<String, Bitmap>(cacheKb()) {
            override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
        }
    }

    private fun cacheKb(): Int =
        ((Runtime.getRuntime().maxMemory() / 1024) / 8).toInt().coerceIn(8 * 1024, 64 * 1024)

    /** 网格缩略图（带内存缓存）。失败返回 null，由调用方占位。 */
    suspend fun load(url: String): Bitmap? = load(url, THUMB_SIZE, THUMB_MAX_BYTES)

    /** 全屏预览大图（长边 2048 采样，仍走同一份缓存，但字节上限放宽到 12MB）。 */
    suspend fun loadFull(url: String): Bitmap? = load(url, FULL_SIZE, FULL_MAX_BYTES)

    private suspend fun load(url: String, reqSize: Int, maxBytes: Int): Bitmap? {
        // key 必须带请求尺寸：同一个 URL 既可能按 360 加载（网格），也可能按 2048
        // 加载（全屏预览）。只按 URL 做 key 会让后到的 360 小图直接把 2048 大图
        // 顶掉，全屏打开就是一张糊图。
        val key = "$reqSize|$url"
        cache.get(key)?.let { bmp ->
            // 内存命中也刷新 mtime：LRU 淘汰要按「最近被看过」而不是「最近下载」
            withContext(io) { diskFile(key)?.setLastModified(System.currentTimeMillis()) }
            return bmp
        }

        // 磁盘缓存只存原始字节（体积小于解码后的 Bitmap），命中后重新采样解码
        val file = diskFile(key)
        if (file != null) {
            val diskBytes = withContext(io) {
                if (file.isFile && file.length() in 1..maxBytes) runCatching { file.readBytes() }.getOrNull()
                else null
            }
            if (diskBytes != null) {
                decodeSampled(diskBytes, reqSize)?.let { bmp ->
                    cache.put(key, bmp)
                    withContext(io) { file.setLastModified(System.currentTimeMillis()) }
                    return bmp
                }
            }
        }

        val bytes = withContext(io) { fetch(url, maxBytes) } ?: return null
        val bmp = decodeSampled(bytes, reqSize) ?: return null
        cache.put(key, bmp)
        // 写盘失败不影响本次展示（下次重新下载即可），所以放在 finally 之外单独吞掉
        withContext(io) { writeDisk(file, bytes) }
        return bmp
    }

    private fun diskFile(key: String): File? {
        val dir = diskDir ?: return null
        return File(dir, Hashing.sha256Hex128(key.toByteArray(Charsets.UTF_8)) + ".bin")
    }

    /** 临时文件 + rename 原子落盘，避免进程被杀留下半张图被当成有效缓存。 */
    private fun writeDisk(file: File?, bytes: ByteArray) {
        if (file == null) return
        try {
            val dir = file.parentFile ?: return
            if (!dir.exists()) dir.mkdirs()
            val tmp = File(dir, file.name + ".tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(file)) {
                file.delete()
                if (!tmp.renameTo(file)) {
                    tmp.delete()
                    return
                }
            }
            pruneDisk(dir)
        } catch (e: Exception) {
            // 磁盘满 / 缓存目录被系统清理：只是退化成无磁盘缓存，不影响功能
            Log.w(TAG, "缩略图缓存写入失败 ${e.javaClass.simpleName}")
        }
    }

    /** 周期性检查：总量超上限时按 mtime 从旧到新删到目标水位。调用方已在 io 线程。 */
    private fun pruneDisk(dir: File) {
        val now = System.currentTimeMillis()
        if (now - lastPruneAt < DISK_PRUNE_INTERVAL_MS) return
        lastPruneAt = now
        val files = dir.listFiles() ?: return
        var total = files.sumOf { it.length() }
        if (total <= DISK_MAX_BYTES) return
        for (f in files.sortedBy { it.lastModified() }) {
            if (total <= DISK_TARGET_BYTES) break
            total -= f.length()
            f.delete()
        }
    }

    /**
     * 下载字节：白名单校验 → GET（带 Referer）→ 边读边卡上限。单次尝试，
     * 失败就交给调用方占位/重试（网格图不值得 3 次重试）。
     */
    private fun fetch(rawUrl: String, maxBytes: Int): ByteArray? {
        return try {
            val req = okhttp3.Request.Builder()
                .url(WeiboHttp.weiboUrl(rawUrl))
                .header("User-Agent", WeiboHttp.UA)
                .header("Referer", REFERER)
                .header("Accept", "image/*,*/*;q=0.8")
                .build()
            // 走统一重定向校验：CDN 跨 host 跳转仍必须在微博域名白名单内
            WeiboHttp.execute(client, req).use { resp ->
                if (!resp.isSuccessful) {
                    // 403 基本就是热链保护（Referer/UA 变了），留一行日志便于下次定位
                    Log.w(TAG, "图片 HTTP ${resp.code}：$rawUrl")
                    return null
                }
                val body = resp.body ?: return null
                if (body.contentLength() > maxBytes) {
                    Log.w(TAG, "图片过大 ${body.contentLength()}B：$rawUrl")
                    return null
                }
                RemoteBytes.readBounded(body.byteStream(), maxBytes)
            }
        } catch (e: Exception) {
            Log.w(TAG, "图片加载异常 ${e.javaClass.simpleName}: ${e.message}：$rawUrl")
            null
        }
    }

    /** 字节 → 采样解码（两次解码：先边界再采样）。失败（含 OOM）返回 null。 */
    private fun decodeSampled(bytes: ByteArray, reqSize: Int): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
        val opts = BitmapFactory.Options().apply {
            inSampleSize = ThumbLoader.computeInSampleSize(bounds.outWidth, bounds.outHeight, reqSize)
        }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }.getOrNull()
}
