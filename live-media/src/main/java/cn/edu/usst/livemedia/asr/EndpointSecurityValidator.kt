package cn.edu.usst.livemedia.asr

import java.net.URI
import java.util.Locale

data class EndpointValidationResult(
    val isValid: Boolean,
    val isPrivateOrLoopback: Boolean,
    val normalizedUrl: String,
    val errorMessage: String? = null
)

/**
 * Enforces Choice B security policy:
 * - https:// and wss:// allowed for all hosts
 * - http:// and ws:// allowed ONLY for loopback (127.0.0.1, localhost, ::1) and RFC1918 private LAN IPs
 * - Cleartext traffic to public hosts/IPs is rejected in code
 */
object EndpointSecurityValidator {
    fun validate(rawUrl: String?): EndpointValidationResult {
        val trimmed = rawUrl?.trim().orEmpty()
        if (trimmed.isEmpty()) {
            return EndpointValidationResult(false, false, "", "请输入识别服务地址 (Endpoint)")
        }

        val uri = try {
            URI(trimmed)
        } catch (t: Throwable) {
            return EndpointValidationResult(false, false, trimmed, "服务地址格式无效: ${t.message}")
        }

        val scheme = uri.scheme?.lowercase(Locale.ROOT)
            ?: return EndpointValidationResult(false, false, trimmed, "地址缺少协议头 (http:// / https:// / wss://)")
        val rawHost = uri.host?.trim().orEmpty()
        if (rawHost.isEmpty()) {
            return EndpointValidationResult(false, false, trimmed, "服务地址缺少主机名或 IP")
        }

        val host = rawHost.removePrefix("[").removeSuffix("]").lowercase(Locale.ROOT)
        val isPrivate = isLoopbackOrRfc1918Host(host)

        return when (scheme) {
            "https", "wss" -> EndpointValidationResult(true, isPrivate, trimmed)
            "http", "ws" -> {
                if (isPrivate) {
                    EndpointValidationResult(true, true, trimmed)
                } else {
                    EndpointValidationResult(
                        false,
                        false,
                        trimmed,
                        "安全策略限制：公网地址仅允许使用 https:// 或 wss://，明文 $scheme:// 仅限本机或局域网私有 IP (192.168.x.x / 10.x.x.x / 172.16-31.x.x)"
                    )
                }
            }
            else -> EndpointValidationResult(false, false, trimmed, "不支持的协议类型: $scheme")
        }
    }

    fun isLoopbackOrRfc1918Host(rawHost: String): Boolean {
        val host = rawHost.trim().removePrefix("[").removeSuffix("]").lowercase(Locale.ROOT)
        if (host == "localhost" || host == "127.0.0.1" || host == "::1" || host == "0:0:0:0:0:0:0:1") {
            return true
        }
        val ipv4 = parseIpv4Octets(host) ?: return false
        val a = ipv4[0]
        val b = ipv4[1]
        if (a == 127) return true
        if (a == 10) return true
        if (a == 192 && b == 168) return true
        if (a == 172 && b in 16..31) return true
        return false
    }

    private fun parseIpv4Octets(host: String): IntArray? {
        val parts = host.split('.')
        if (parts.size != 4) return null
        val out = IntArray(4)
        for (i in 0 until 4) {
            val part = parts[i]
            if (part.isEmpty() || !part.all { it.isDigit() }) return null
            val v = part.toIntOrNull() ?: return null
            if (v !in 0..255) return null
            out[i] = v
        }
        return out
    }
}
