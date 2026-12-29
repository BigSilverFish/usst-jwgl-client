package cn.edu.usst.jwgl.ui.tronclass

import cn.edu.usst.jwgl.ui.BaseActivity

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.util.Log
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import cn.edu.usst.jwgl.data.local.AuthPreferences
import cn.edu.usst.jwgl.data.local.ChaoXingPreferences
import cn.edu.usst.jwgl.data.network.ChaoXingClient
import cn.edu.usst.jwgl.data.network.ChaoXingRequestGuard
import cn.edu.usst.jwgl.databinding.ActivityChaoxingLoginBinding
import cn.edu.usst.jwgl.util.CookieSyncHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * 超星学习通 (ChaoXing / Fanya) 交互式登录与账号绑定 Activity
 *
 * 功能特色：
 * 1. 采用上海理工大学专属通道 (fid=207) 官方认证网关；
 * 2. 支持手机验证码登录、学号密码登录、学习通 APP 扫码登录与第三方免密授权；
 * 3. 登录成功自动捕获与同步多域名鉴权凭据 (UID, vc3, _d, fid 等) 至加密本地存储；
 * 4. 自动预填充当前教务学号，并提供丝滑无缝的绑定完成自动关闭回调。
 */
class ChaoXingLoginActivity : BaseActivity() {

    private lateinit var binding: ActivityChaoxingLoginBinding
    private lateinit var client: ChaoXingClient
    private var isHandlingSuccess = false
    private var targetStudentId: String = ""
    private var hasStartedLoginNavigation = false

    companion object {
        private const val TAG = "ChaoXingLoginActivity"
        const val SSO_URL = "https://tyrzfw.chaoxing.com/auth3/usst/cas/init?isLogout=0&refer=https%3A%2F%2Fi.chaoxing.com&casinfo=&casenc=&casfrom=login"
        const val FALLBACK_LOGIN_URL = "https://passport2.chaoxing.com/login?fid=207&refer=https://i.chaoxing.com/base"

        fun start(context: Context) {
            val intent = Intent(context, ChaoXingLoginActivity::class.java)
            context.startActivity(intent)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityChaoxingLoginBinding.inflate(layoutInflater)
        setContentView(binding.root)

        client = ChaoXingClient(this)

        setupToolbar()
        setupWebView()
        loadLoginPage()
    }

    private fun setupToolbar() {
        binding.toolbar.setNavigationOnClickListener {
            finish()
        }
    }

    private fun loadLoginPage() {
        targetStudentId = AuthPreferences.currentStudentId(this).trim()
        hasStartedLoginNavigation = false
        binding.layoutLoading.visibility = View.VISIBLE
        binding.tvLoadingMsg.text = "正在清理旧会话并接入超星学习通..."

        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                // 必须先彻底清除 WebView 中遗留的旧账号 .chaoxing.com 与 ids6 Cookie
                CookieSyncHelper.clearWebViewCookiesBlocking()
                // 仅当 JwglClient 当前内存会话确实属于当前目标学号时才注入 CASTGC
                if (targetStudentId.isNotBlank() &&
                    cn.edu.usst.jwgl.data.network.JwglClient.getSessionOwnerStudentId() == targetStudentId
                ) {
                    CookieSyncHelper.syncJwglCookiesToWebView()
                }
            }
            if (isFinishing || isDestroyed) return@launch
            hasStartedLoginNavigation = true
            binding.tvLoadingMsg.text = "正在通过学校统一身份认证 (SSO) 接入超星学习通..."
            binding.webView.loadUrl(SSO_URL)

            // 6秒兜底：若网络较慢未自动触发隐藏加载框，确保 WebView 展现
            binding.root.postDelayed({
                if (!isFinishing && !isDestroyed && !isHandlingSuccess) {
                    binding.layoutLoading.visibility = View.GONE
                    binding.webView.visibility = View.VISIBLE
                }
            }, 6000)
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun setupWebView() {
        val ws = binding.webView.settings
        ws.javaScriptEnabled = true
        ws.domStorageEnabled = true
        ws.useWideViewPort = true
        ws.loadWithOverviewMode = true
        ws.mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
        ws.cacheMode = WebSettings.LOAD_DEFAULT

        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(binding.webView, true)

        binding.webView.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                binding.progressBar.visibility = View.VISIBLE
                super.onPageStarted(view, url, favicon)
                url?.let { checkAndHandleLoginSuccess(it) }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                binding.progressBar.visibility = View.GONE
                if (!isHandlingSuccess) {
                    binding.layoutLoading.visibility = View.GONE
                    binding.webView.visibility = View.VISIBLE
                }
                super.onPageFinished(view, url)

                url?.let {
                    checkAndHandleLoginSuccess(it)
                    autoFillCredentials(it)
                }
            }

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val nextUrl = request?.url?.toString() ?: return false
                if (checkAndHandleLoginSuccess(nextUrl)) {
                    return true
                }
                return super.shouldOverrideUrlLoading(view, request)
            }
        }
    }

    private fun autoFillCredentials(url: String) {
        val authPrefs = AuthPreferences(this)
        val currentSid = authPrefs.getStudentId().trim()
        val currentPwd = authPrefs.getPassword().trim()
        if (currentSid.isEmpty()) return

        val quotedSid = JSONObject.quote(currentSid)
        val quotedPwd = JSONObject.quote(currentPwd)

        if (url.contains("ids6.usst.edu.cn/authserver/login") || url.contains("cas/login")) {
            // CAS 统一身份认证登录页自动填入学校学号和密码并自动点击提交
            val js = """
                (function() {
                    try {
                        var u = document.querySelector("#username");
                        var p = document.querySelector("#password");
                        var btn = document.querySelector("#login_submit") || document.querySelector("button[type='submit']") || document.querySelector(".auth_login_btn");
                        if (u && (!u.value || u.value.trim().length === 0)) {
                            u.value = $quotedSid;
                            u.dispatchEvent(new Event('input', { bubbles: true }));
                            u.dispatchEvent(new Event('change', { bubbles: true }));
                        }
                        if (p && (!p.value || p.value.trim().length === 0) && $quotedPwd.length > 0) {
                            p.value = $quotedPwd;
                            p.dispatchEvent(new Event('input', { bubbles: true }));
                            p.dispatchEvent(new Event('change', { bubbles: true }));
                        }
                        if (btn && u && u.value && p && p.value) {
                            btn.click();
                        }
                    } catch(e) {}
                })();
            """.trimIndent()
            binding.webView.evaluateJavascript(js, null)
        } else if (url.contains("passport2.chaoxing.com/login")) {
            val js = """
                (function() {
                    try {
                        var u = document.querySelector("#uname") || document.querySelector("#phone") || document.querySelector("input[name='uname']");
                        if (u && (!u.value || u.value.trim().length === 0)) {
                            u.value = $quotedSid;
                            u.dispatchEvent(new Event('input', { bubbles: true }));
                            u.dispatchEvent(new Event('change', { bubbles: true }));
                        }
                    } catch(e) {}
                })();
            """.trimIndent()
            binding.webView.evaluateJavascript(js, null)
        }
    }

    /**
     * 实时检测是否已成功完成超星账号鉴权并捕获 Session
     */
    private fun checkAndHandleLoginSuccess(url: String): Boolean {
        if (isHandlingSuccess || !hasStartedLoginNavigation) return isHandlingSuccess

        val cookieManager = CookieManager.getInstance()
        val passportCookie = cookieManager.getCookie("https://passport2.chaoxing.com/") ?: ""
        val iCookie = cookieManager.getCookie("https://i.chaoxing.com/") ?: ""
        val tyrzfwCookie = cookieManager.getCookie("https://tyrzfw.chaoxing.com/") ?: ""
        val rootCookie = cookieManager.getCookie("https://chaoxing.com/") ?: ""
        val allCookies = "$passportCookie; $iCookie; $tyrzfwCookie; $rootCookie"

        val uid = extractUid(allCookies)
        val isTargetUrl = looksLoggedIn(url) ||
                url.contains("i.chaoxing.com") ||
                url.contains("/base") ||
                url.contains("mooc1.chaoxing.com") ||
                (url.contains("passport2.chaoxing.com") && !url.contains("/login"))

        if (!uid.isNullOrBlank() && (isTargetUrl || passportCookie.contains("UID="))) {
            val activeSid = targetStudentId.ifBlank { AuthPreferences.currentStudentId(this).trim() }
            val conflictOwner = ChaoXingPreferences(this).findConflictingStudentForUid(activeSid, uid)
            if (conflictOwner != null) {
                Log.w(TAG, "Detected stale ChaoXing WebView UID=$uid belonging to $conflictOwner, clearing and reloading for $activeSid")
                hasStartedLoginNavigation = false
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        CookieSyncHelper.clearWebViewCookiesBlocking()
                    }
                    if (!isFinishing && !isDestroyed) {
                        hasStartedLoginNavigation = true
                        binding.webView.loadUrl(FALLBACK_LOGIN_URL)
                    }
                }
                return true
            }

            isHandlingSuccess = true
            binding.layoutLoading.visibility = View.VISIBLE
            binding.tvLoadingMsg.text = "超星学习通 SSO 验证成功，正在同步课程数据..."
            binding.webView.visibility = View.GONE

            lifecycleScope.launch {
                withContext(Dispatchers.IO) {
                    ChaoXingRequestGuard.clearCooldown(this@ChaoXingLoginActivity)
                    CookieSyncHelper.syncWebViewCookiesToChaoXing(this@ChaoXingLoginActivity, activeSid)
                    client.fetchCourses(activeSid)
                }

                setResult(RESULT_OK)
                finish()
            }
            return true
        }

        return false
    }

    private fun looksLoggedIn(url: String): Boolean {
        val uri = android.net.Uri.parse(url) ?: return false
        val host = uri.host?.lowercase() ?: return false
        if (host == "passport2.chaoxing.com" || host.endsWith(".passport2.chaoxing.com")) {
            return false
        }
        if (host == "i.chaoxing.com" || host == "mooc1.chaoxing.com" || host == "mooc2-ans.chaoxing.com") {
            return true
        }
        return host.endsWith(".chaoxing.com") && !host.contains("passport") && !host.contains("auth") && !uri.path.orEmpty().contains("/cas/")
    }

    private fun extractUid(cookieStr: String): String? {
        val regex = Regex("""(?:^|;\s*)(?:UID|_uid)=([0-9a-zA-Z_-]+)""")
        val found = regex.find(cookieStr)?.groupValues?.get(1)?.trim()
        return if (!found.isNullOrBlank() && found != "0" && !found.equals("null", ignoreCase = true)) {
            found
        } else null
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onBackPressed() {
        if (binding.webView.canGoBack() && !isHandlingSuccess) {
            binding.webView.goBack()
        } else {
            super.onBackPressed()
        }
    }
}
