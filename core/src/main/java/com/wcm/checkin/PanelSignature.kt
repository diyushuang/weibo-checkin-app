package com.wcm.checkin

import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * 面板同步请求的防重放签名（HMAC-SHA256）。
 *
 * 为什么需要：同步请求体里带着含 `SUB` 的 Cookie。面板地址走 http 局域网时，
 * 同网段可以嗅探并重放这份请求（应用层只能提示风险，挡不住嗅探）；走 https 时
 * 也仍可能被日志 / 中间层原样重放。因此给请求加「时间戳 + HMAC」：
 *
 * - 签名密钥就是面板同步令牌（`X-Panel-Token`），双方共享、不额外分发新密钥；
 * - 签名覆盖「时间戳 + 换行 + 原始请求体」，时间戳放进 `X-Wcm-Timestamp`；
 * - 面板侧校验时间戳在允许窗口内且签名一致即可拒绝重放。
 *
 * **向后兼容**：老版本面板不认识这两个头，会直接忽略；请求体与 `X-Panel-Token`
 * 保持不变，所以未升级面板时同步照常可用（只是暂时没有防重放保护）。
 */
object PanelSignature {

    const val HEADER_TIMESTAMP = "X-Wcm-Timestamp"
    const val HEADER_SIGNATURE = "X-Wcm-Signature"

    /**
     * @param token 面板同步令牌
     * @param timestamp 秒级 Unix 时间戳
     * @param body 原始请求体（UTF-8 字节必须与发送的一致）
     * @return 十六进制小写签名
     */
    fun sign(token: String, timestamp: Long, body: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(token.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        val input = "$timestamp\n$body".toByteArray(Charsets.UTF_8)
        return mac.doFinal(input).joinToString("") { "%02x".format(it) }
    }

    /** 恒定时间比较，避免通过响应时间逐字节猜签名。 */
    fun verify(token: String, timestamp: Long, body: String, signature: String): Boolean {
        val expected = sign(token, timestamp, body).toByteArray(Charsets.UTF_8)
        val actual = signature.trim().lowercase().toByteArray(Charsets.UTF_8)
        return MessageDigest.isEqual(expected, actual)
    }
}
