package cn.edu.usst.jwgl.util

import android.content.Context
import android.os.Looper
import android.util.Log
import android.webkit.CookieManager
import cn.edu.usst.jwgl.data.local.ChaoXingPreferences
import cn.edu.usst.jwgl.data.local.TronClassPreferences
import cn.edu.usst.jwgl.data.network.ChaoXingClient
import cn.edu.usst.jwgl.data.network.JwglClient
import okhttp3.Cookie
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

object CookieSyncHelper {
    private const val TAG = "CookieSyncHelper"

    /**
     * 清理 Android WebView CookieManager 中的全部 Cookie。
     * 在后台线程调用时等待异步回调完成后 flush，避免旧站点 Cookie 立即回流。
     */
    fun clearWebViewCookiesBlocking(timeoutMs: Long = 1500L) {
        try {
            val cookieManager = CookieManager.getInstance()
            if (Looper.myLooper() == Looper.getMainLooper()) {
                cookieManager.removeAllCookies(null)
                cookieManager.flush()
                return
            }
            val latch = CountDownLatch(1)
            cookieManager.removeAllCookies { latch.countDown() }
            latch.await(timeoutMs, TimeUnit.MILLISECONDS)
            cookieManager.flush()
            Log.d(TAG, "Cleared Android WebView CookieManager cookies")
        } catch (e: Exception) {
            Log.w(TAG, "Failed to clear WebView cookies", e)
        }
    }

    internal fun shouldMirrorCookieToRootPath(
        cleanDomain: String,
        cookiePath: String,
        cookieName: String
    ): Boolean {
        if (cookiePath == "/") return false
        val lowerDomain = cleanDomain.trimStart('.').lowercase()
        if (lowerDomain == "live.usst.edu.cn") return false
        val isCasHost = lowerDomain == "ids6.usst.edu.cn" ||
            lowerDomain == "ids.usst.edu.cn" ||
            lowerDomain == "cas.usst.edu.cn" ||
            lowerDomain.endsWith("webvpn.usst.edu.cn")
        val isGlobalSso = cookieName.equals("CASTGC", ignoreCase = true) ||
            cookieName.equals("iPlanetDirectoryPro", ignoreCase = true) ||
            cookieName.contains("SSO", ignoreCase = true)
        return isCasHost || isGlobalSso
    }

    /**
     * 清理旧版本误写入 live.usst.edu.cn 根路径的 jy-application-resourcemanage 会话 Cookie，
     * 防止 WebView 同时携带两份同名 Cookie 导致 /authority/me 返回 500。
     */
    fun clearStaleLiveRootSessionCookies() {
        try {
            val cookieManager = CookieManager.getInstance()
            cookieManager.setAcceptCookie(true)
            cookieManager.setCookie(
                "https://live.usst.edu.cn/",
                "jy-application-resourcemanage=; Path=/; Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT"
            )
            cookieManager.flush()
        } catch (e: Exception) {
            Log.w(TAG, "Failed to clear stale live root session cookie", e)
        }
    }

    /**
     * 将 JwglClient (OkHttp) 中的 CAS SSO 与教务会话 Cookie 同步至 Android 系统的 WebView CookieManager
     */
    fun syncJwglCookiesToWebView() {
        try {
            val cookieManager = CookieManager.getInstance()
            cookieManager.setAcceptCookie(true)
            clearStaleLiveRootSessionCookies()

            val cookies = JwglClient.getCookies()
            if (cookies.isEmpty()) {
                Log.d(TAG, "No Jwgl cookies to sync")
                return
            }

            for (cookie in cookies) {
                val cleanDomain = cookie.domain.trimStart('.')
                val secureAttr = if (cookie.secure) "; Secure" else ""
                val httpOnlyAttr = if (cookie.httpOnly) "; HttpOnly" else ""

                // 1. 针对具体域名和路径注入
                val originUrl = "https://$cleanDomain${cookie.path}"
                val exactCookieStr = "${cookie.name}=${cookie.value}; Path=${cookie.path}$secureAttr$httpOnlyAttr"
                cookieManager.setCookie(originUrl, exactCookieStr)

                // 2. 仅对 CAS/SSO 认证域或全局 SSO 凭证镜像至根路径，避免污染 live 等子系统的子路径会话 Cookie
                if (shouldMirrorCookieToRootPath(cleanDomain, cookie.path, cookie.name)) {
                    val rootCookieStr = "${cookie.name}=${cookie.value}; Path=/$secureAttr$httpOnlyAttr"
                    cookieManager.setCookie("https://$cleanDomain/", rootCookieStr)
                }

                // 3. 只有全局 SSO 凭证（如 CASTGC、iPlanetDirectoryPro）或原域本就是根域通配的 Cookie 才允许跨子域广播
                // 严禁将 ids6/jwgl/live 专用的 JSESSIONID 等局部 Session 覆盖到其他子域，否则会破坏各子系统的登录态
                val isSsoGlobalCookie = cookie.name.equals("CASTGC", ignoreCase = true) ||
                                       cookie.name.equals("iPlanetDirectoryPro", ignoreCase = true) ||
                                       cookie.domain.startsWith(".") ||
                                       cookie.name.contains("SSO", ignoreCase = true)

                if (isSsoGlobalCookie) {
                    if (cleanDomain.endsWith("webvpn.usst.edu.cn")) {
                        val webvpnCookieStr = "${cookie.name}=${cookie.value}; Domain=.webvpn.usst.edu.cn; Path=/$secureAttr$httpOnlyAttr"
                        cookieManager.setCookie("https://webvpn.usst.edu.cn/", webvpnCookieStr)
                        cookieManager.setCookie("https://new2017.webvpn.usst.edu.cn/", webvpnCookieStr)
                        cookieManager.setCookie("https://ids6-443.webvpn.usst.edu.cn/", webvpnCookieStr)
                    }
                    if (cleanDomain.endsWith("usst.edu.cn")) {
                        val domainCookieStr = "${cookie.name}=${cookie.value}; Domain=.usst.edu.cn; Path=/$secureAttr$httpOnlyAttr"
                        cookieManager.setCookie("https://usst.edu.cn/", domainCookieStr)
                        cookieManager.setCookie("https://ids6.usst.edu.cn/", domainCookieStr)
                        cookieManager.setCookie("https://ids.usst.edu.cn/", domainCookieStr)
                        cookieManager.setCookie("https://cas.usst.edu.cn/", domainCookieStr)
                        cookieManager.setCookie("https://jwgl.usst.edu.cn/", domainCookieStr)
                        cookieManager.setCookie("https://live.usst.edu.cn/", domainCookieStr)
                        cookieManager.setCookie("https://ehall.usst.edu.cn/", domainCookieStr)
                        cookieManager.setCookie("https://new2017.usst.edu.cn/", domainCookieStr)
                        cookieManager.setCookie("https://new2017.webvpn.usst.edu.cn/", domainCookieStr)
                        cookieManager.setCookie("https://ids6-443.webvpn.usst.edu.cn/", domainCookieStr)
                        cookieManager.setCookie("https://webvpn.usst.edu.cn/", domainCookieStr)
                        cookieManager.setCookie("https://1906.usst.edu.cn/", domainCookieStr)
                    }
                }

                if (cookie.name.equals("ASP.NET_SessionId", ignoreCase = true)) {
                    cookieManager.setCookie("https://new2017.webvpn.usst.edu.cn/", exactCookieStr)
                    cookieManager.setCookie("https://new2017.usst.edu.cn/", exactCookieStr)
                }
            }

            // 预配置 LOCALE，避免 CAS 语言重载循环
            val localeCookie = "org.springframework.web.servlet.i18n.CookieLocaleResolver.LOCALE=zh_CN; Path=/; Secure"
            cookieManager.setCookie("https://ids6.usst.edu.cn/", localeCookie)
            cookieManager.setCookie("https://ids6-443.webvpn.usst.edu.cn/", localeCookie)
            cookieManager.setCookie("https://webvpn.usst.edu.cn/", localeCookie)
            cookieManager.setCookie("https://cas.usst.edu.cn/", localeCookie)
            cookieManager.flush()
            Log.d(TAG, "Successfully synced ${cookies.size} cookies to Android WebView CookieManager")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to sync cookies to WebView", e)
        }
    }

    /**
     * 将 Android 系统 WebView CookieManager 中的 Cookie 同步至 JwglClient (OkHttp)
     */
    fun syncWebViewCookiesToJwgl() {
        try {
            val cookieManager = CookieManager.getInstance()
            cookieManager.flush()

            val targets = listOf(
                Triple("https://jwgl.usst.edu.cn/jwglxt/", "jwgl.usst.edu.cn", "/"),
                Triple("https://jwgl.usst.edu.cn/", "jwgl.usst.edu.cn", "/"),
                Triple("https://ids6.usst.edu.cn/authserver/", "ids6.usst.edu.cn", "/"),
                Triple("https://ids6.usst.edu.cn/", "ids6.usst.edu.cn", "/"),
                Triple("https://cas.usst.edu.cn/authserver/", "cas.usst.edu.cn", "/"),
                Triple("https://cas.usst.edu.cn/", "cas.usst.edu.cn", "/"),
                Triple("https://live.usst.edu.cn/jy-application-resourcemanage/", "live.usst.edu.cn", "/jy-application-resourcemanage/"),
                Triple("https://live.usst.edu.cn/", "live.usst.edu.cn", "/"),
                Triple("https://new2017.usst.edu.cn/", "new2017.usst.edu.cn", "/"),
                Triple("https://new2017.webvpn.usst.edu.cn/", "new2017.webvpn.usst.edu.cn", "/"),
                Triple("https://ids6-443.webvpn.usst.edu.cn/", "ids6-443.webvpn.usst.edu.cn", "/"),
                Triple("https://webvpn.usst.edu.cn/", "webvpn.usst.edu.cn", "/"),
                Triple("https://ehall.usst.edu.cn/", "ehall.usst.edu.cn", "/"),
                Triple("https://usst.edu.cn/", "usst.edu.cn", "/")
            )

            val cookiesToAdd = mutableListOf<Cookie>()
            for ((url, domain, cookiePath) in targets) {
                val cookieHeader = cookieManager.getCookie(url) ?: continue
                val parts = cookieHeader.split(";")
                for (part in parts) {
                    val trimmed = part.trim()
                    if (trimmed.isEmpty()) continue
                    val eqIdx = trimmed.indexOf('=')
                    if (eqIdx > 0) {
                        val name = trimmed.substring(0, eqIdx).trim()
                        val value = trimmed.substring(eqIdx + 1).trim()
                        // 防止 live.usst.edu.cn 根路径残留的同名会话 Cookie 重新回流到 MemoryCookieJar
                        if (cookiePath == "/" &&
                            domain == "live.usst.edu.cn" &&
                            name.equals("jy-application-resourcemanage", ignoreCase = true)
                        ) {
                            continue
                        }
                        try {
                            val cookie = Cookie.Builder()
                                .name(name)
                                .value(value)
                                .domain(domain)
                                .path(cookiePath)
                                .build()
                            cookiesToAdd.add(cookie)
                        } catch (e: Exception) {
                            Log.w(TAG, "Skipping invalid cookie format: $name", e)
                        }
                    }
                }
            }

            if (cookiesToAdd.isNotEmpty()) {
                JwglClient.addCookies(cookiesToAdd)
                Log.d(TAG, "Successfully synced ${cookiesToAdd.size} cookies from WebView to JwglClient")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to sync cookies from WebView to JwglClient", e)
        }
    }

    /**
     * 将 ChaoXingPreferences 中保存的超星 Cookie 注入至 Android WebView CookieManager
     */
    fun syncChaoXingCookiesToWebView(context: Context, studentId: String? = null) {
        try {
            val prefs = ChaoXingPreferences(context)
            val rawCookies = prefs.getCookies(studentId)
            if (rawCookies.isNullOrBlank()) {
                Log.d(TAG, "No ChaoXing cookies found to sync")
                return
            }
            val cookieManager = CookieManager.getInstance()
            cookieManager.setAcceptCookie(true)

            val pairs = rawCookies.split(";")
            val endpoints = listOf(
                "https://chaoxing.com/",
                "https://mooc1.chaoxing.com/",
                "https://mooc2-ans.chaoxing.com/",
                "https://mobilelearn.chaoxing.com/",
                "https://passport2.chaoxing.com/",
                "https://captcha.chaoxing.com/",
                "https://pan-yz.chaoxing.com/",
                "http://usst.fanya.chaoxing.com/",
                "https://fanya.chaoxing.com/"
            )

            for (pair in pairs) {
                val trimmed = pair.trim()
                if (trimmed.isEmpty()) continue
                val idx = trimmed.indexOf('=')
                if (idx <= 0) continue
                val key = trimmed.substring(0, idx).trim()
                val value = trimmed.substring(idx + 1).trim()

                // 1. 全局通配根域广播
                val domainCookie = "$key=$value; Domain=.chaoxing.com; Path=/"
                cookieManager.setCookie("https://chaoxing.com/", domainCookie)

                // 2. 核心子域显式注入 (不带 Secure 属性以兼容 HTTP 泛雅端点)
                val exactCookie = "$key=$value; Path=/"
                for (ep in endpoints) {
                    cookieManager.setCookie(ep, exactCookie)
                }
            }

            // 补充兜底 fid=207，确保上理泛雅与机构认证绝对生效
            val fidCookie = "fid=207; Domain=.chaoxing.com; Path=/"
            cookieManager.setCookie("https://chaoxing.com/", fidCookie)

            cookieManager.flush()
            Log.d(TAG, "Successfully synced ChaoXing cookies to WebView CookieManager")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to sync ChaoXing cookies to WebView", e)
        }
    }

    /**
     * 将 WebView 中的超星最新 Cookie 反向同步回 ChaoXingPreferences 与 ChaoXingClient
     */
    fun syncWebViewCookiesToChaoXing(context: Context, studentId: String? = null) {
        try {
            val cookieManager = CookieManager.getInstance()
            cookieManager.flush()
            val endpoints = listOf(
                "https://passport2.chaoxing.com/",
                "https://i.chaoxing.com/",
                "https://mooc1.chaoxing.com/",
                "https://mooc1-api.chaoxing.com/",
                "https://mobilelearn.chaoxing.com/",
                "https://captcha.chaoxing.com/",
                "https://chaoxing.com/",
                "http://usst.fanya.chaoxing.com/"
            )
            val cookieMap = LinkedHashMap<String, String>()
            val existingCookies = ChaoXingPreferences(context).getCookies(studentId)
            if (!existingCookies.isNullOrBlank()) {
                for (part in existingCookies.split(";")) {
                    val trimmed = part.trim()
                    val eq = trimmed.indexOf('=')
                    if (eq > 0) {
                        val k = trimmed.substring(0, eq).trim()
                        val v = trimmed.substring(eq + 1).trim()
                        if (k.isNotEmpty()) {
                            cookieMap[k] = v
                        }
                    }
                }
            }
            for (ep in endpoints) {
                val header = cookieManager.getCookie(ep) ?: continue
                val parts = header.split(";")
                for (part in parts) {
                    val trimmed = part.trim()
                    val eq = trimmed.indexOf('=')
                    if (eq > 0) {
                        val k = trimmed.substring(0, eq).trim()
                        val v = trimmed.substring(eq + 1).trim()
                        cookieMap[k] = v
                    }
                }
            }
            val hasUid = !cookieMap["UID"].isNullOrBlank() || !cookieMap["_uid"].isNullOrBlank()
            if (cookieMap.isNotEmpty() && hasUid) {
                val merged = cookieMap.entries.joinToString("; ") { "${it.key}=${it.value}" }
                ChaoXingClient(context).injectCookies(merged, studentId)
                Log.d(TAG, "Successfully updated ChaoXing cookies (${cookieMap.size} items) from WebView back to preferences")
            } else {
                Log.d(TAG, "Skipped syncing WebView ChaoXing cookies back: missing UID/_uid")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to sync WebView cookies back to ChaoXing", e)
        }
    }

    /**
     * 将 TronClassPreferences 中保存的一网畅学 session_id 同步至 Android WebView CookieManager
     */
    fun syncTronClassSessionToWebView(context: Context, studentId: String? = null) {
        try {
            val sessionId = TronClassPreferences(context).getSessionId(studentId)?.trim()
            if (sessionId.isNullOrBlank()) {
                Log.d(TAG, "No TronClass session_id found to sync")
                return
            }
            val cookieManager = CookieManager.getInstance()
            cookieManager.setAcceptCookie(true)
            val cookieStr = "session_id=$sessionId; Path=/; Secure"
            val domainCookieStr = "session_id=$sessionId; Domain=1906.usst.edu.cn; Path=/; Secure"
            cookieManager.setCookie("https://1906.usst.edu.cn/", cookieStr)
            cookieManager.setCookie("https://1906.usst.edu.cn/", domainCookieStr)
            cookieManager.setCookie("https://tronclass.usst.edu.cn/", cookieStr)
            cookieManager.flush()
            Log.d(TAG, "Successfully synced TronClass session_id to WebView CookieManager")
        } catch (e: Exception) {
            Log.e(TAG, "Failed to sync TronClass session_id to WebView", e)
        }
    }
}
