package cn.edu.usst.jwgl.data.network

import android.util.Log
import cn.edu.usst.jwgl.data.model.ExamItem
import cn.edu.usst.jwgl.data.model.StudentProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import com.google.gson.Gson
import org.jsoup.Jsoup
import java.io.IOException
import java.util.concurrent.TimeUnit

object JwglClient {
    private const val TAG = "JwglClient"
    private const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
    private const val ENTRY_URL = "https://jwgl.usst.edu.cn/sso/jziotlogin"
    private const val PROFILE_URL = "https://jwgl.usst.edu.cn/jwglxt/xsxxxggl/xsgrxxwh_cxXsgrxx.html?gnmkdm=N100801"
    private const val QUICK_INFO_URL = "https://jwgl.usst.edu.cn/jwglxt/xtgl/index_cxYhxxIndex.html?xt=jw&localeKey=zh_CN&gnmkdm=index"
    private const val GRADE_URL = "https://jwgl.usst.edu.cn/jwglxt/cjcx/cjcx_cxXsfxcjIndex.html?doType=query"
    private const val TIMETABLE_URL = "https://jwgl.usst.edu.cn/jwglxt/kbcx/xskbcx_cxXsgrkb.html"
    private const val FAST_TIMETABLE_URL = "https://jwgl.usst.edu.cn/jwglxt/design/funcData_cxFuncDataList.html?func_widget_guid=9E9DD19148A270AFE0550113465EF1CF"
    private const val FAST_TIMETABLE_REFERER = "https://jwgl.usst.edu.cn/jwglxt/design/viewFunc_cxDesignFuncPageIndex.html?gnmkdm=N255077&layout=default"
    private const val EXAM_URL = "https://jwgl.usst.edu.cn/jwglxt/kwgl/kscx_cxXsksxxIndex.html?doType=query&gnmkdm=N358105"
    private const val RANKING_HISTORY_URL = "https://jwgl.usst.edu.cn/jwglxt/cjpmtj/cjpmtj_cxLnCjpmtjIndex.html?doType=query&gnmkdm=N309110"
    private const val RANKING_HISTORY_REFERER = "https://jwgl.usst.edu.cn/jwglxt/cjpmtj/cjpmtj_cxLnCjpmtjIndex.html?gnmkdm=N309110&layout=default"

    private val gson = Gson()
    private val cookieJar = MemoryCookieJar()
    private val sessionMutex = Mutex()
    @Volatile
    private var sessionOwnerStudentId: String? = null
    @Volatile
    private var lastLoginSuccessMs: Long = 0L

    // Deterministic redirect handler for CAS SSO multi-domain chains
    private val redirectInterceptor = Interceptor { chain ->
        var request = chain.request()
        var response = chain.proceed(request)
        var redirectCount = 0

        while (response.isRedirect && redirectCount < 20) {
            redirectCount++
            val location = response.header("Location")
            if (location.isNullOrEmpty()) {
                Log.w(TAG, "Redirect $redirectCount has no Location header")
                break
            }

            var resolvedUrl = response.request.url.resolve(location)
            if (resolvedUrl == null) {
                Log.e(TAG, "Cannot resolve redirect location relative to ${response.request.url.host}")
                break
            }

            // Upgrade http to https for USST internal systems
            if (resolvedUrl.scheme == "http" && (resolvedUrl.host == "usst.edu.cn" || resolvedUrl.host.endsWith(".usst.edu.cn"))) {
                resolvedUrl = resolvedUrl.newBuilder().scheme("https").build()
            }

            Log.d(TAG, "Hop $redirectCount: [${response.code}] ${request.method} -> ${resolvedUrl.scheme}://${resolvedUrl.host}${resolvedUrl.encodedPath}")

            val newRequestBuilder = request.newBuilder().url(resolvedUrl)
            if (response.code == 301 || response.code == 302 || response.code == 303) {
                newRequestBuilder.get()
            }
            request = newRequestBuilder.build()
            response.close()
            response = chain.proceed(request)
        }
        response
    }

    val client: OkHttpClient = OkHttpClient.Builder()
        .cookieJar(cookieJar)
        .followRedirects(false) // Disable OkHttp's internal follower to let our interceptor handle all hops
        .followSslRedirects(false)
        .addInterceptor(redirectInterceptor)
        .connectTimeout(40, TimeUnit.SECONDS)
        .readTimeout(40, TimeUnit.SECONDS)
        .writeTimeout(40, TimeUnit.SECONDS)
        .build()

    // Short-timeout derived client for course selection to fail fast on gateway congestion (shares pool & cookies)
    val selectionClient: OkHttpClient = client.newBuilder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .build()

    val noRedirectClient: OkHttpClient = OkHttpClient.Builder()
        .cookieJar(cookieJar)
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    fun getCasRedirectLocation(casServiceUrl: String): String? {
        val req = Request.Builder()
            .url(casServiceUrl)
            .header("User-Agent", USER_AGENT)
            .get()
            .build()
        val resp = noRedirectClient.newCall(req).execute()
        val code = resp.code
        val location = resp.header("Location")
        val resolved = if (!location.isNullOrEmpty()) {
            resp.request.url.resolve(location)?.toString() ?: location
        } else null
        resp.close()
        Log.d(TAG, "getCasRedirectLocation code=$code, location=$resolved")
        return resolved
    }

    fun clearSession() {
        sessionOwnerStudentId = null
        lastLoginSuccessMs = 0L
        cookieJar.clear()
    }

    fun getCookies(): List<okhttp3.Cookie> = cookieJar.getAllCookies()

    fun getCookiesForStudent(studentId: String?): List<okhttp3.Cookie> {
        val target = studentId?.trim().orEmpty()
        if (target.isBlank() || sessionOwnerStudentId != target) return emptyList()
        return cookieJar.getAllCookies()
    }

    fun getSessionOwnerStudentId(): String? = sessionOwnerStudentId

    fun getLastLoginSuccessMs(): Long = lastLoginSuccessMs

    fun hasJwglSessionCookie(): Boolean =
        cookieJar.getAllCookies().any {
            it.domain.contains("jwgl", ignoreCase = true) &&
                it.name.contains("JSESSIONID", ignoreCase = true)
        }

    fun markSessionOwner(studentId: String?) {
        sessionOwnerStudentId = studentId?.trim()?.takeIf { it.isNotEmpty() }
    }

    fun addCookies(cookies: List<okhttp3.Cookie>, ownerStudentId: String? = null) {
        if (!ownerStudentId.isNullOrBlank()) {
            sessionOwnerStudentId = ownerStudentId.trim()
        }
        cookieJar.addCookies(cookies)
    }

    fun hasValidSession(): Boolean {
        val cookies = cookieJar.getAllCookies()
        return cookies.any { it.name.contains("JSESSIONID", ignoreCase = true) || it.name.contains("CASTGC", ignoreCase = true) }
    }

    suspend fun ensureSessionMatchesActiveAccount(context: android.content.Context?): Boolean {
        if (context == null) return true
        val expectedId = cn.edu.usst.jwgl.data.local.AuthPreferences.currentStudentId(context).trim()
        if (expectedId.isBlank()) return true
        if (sessionOwnerStudentId == expectedId && hasValidSession()) return true
        return ensureSession(context)
    }

    suspend fun ensureSelectionSessionMatchesActiveAccount(context: android.content.Context?): Boolean {
        if (context == null) return true
        val expectedId = cn.edu.usst.jwgl.data.local.AuthPreferences.currentStudentId(context).trim()
        if (expectedId.isBlank()) return true
        if (sessionOwnerStudentId == expectedId && hasJwglSessionCookie()) return true
        return refreshSelectionSession(context, forceRefresh = false)
    }

    /**
     * 选课专用轻量化两段式静默续签（全程走 selectionClient，跳过拉取学生档案）：
     * - Stage A：保留 ids6 CASTGC，仅清理 jwgl 域 Cookie 后单跳 ENTRY_URL 免密换新 JSESSIONID；
     * - Stage B：仅当 CASTGC 也失效时再走账密 CAS POST，并在确认掉线(forceRefresh=true)时绕过 5s 复用窗口。
     */
    suspend fun refreshSelectionSession(
        context: android.content.Context,
        forceRefresh: Boolean = false
    ): Boolean = withContext(Dispatchers.IO) {
        val requestedAt = System.currentTimeMillis()
        sessionMutex.withLock {
            val auth = cn.edu.usst.jwgl.data.local.AuthPreferences(context)
            val id = auth.getStudentId().trim()
            val pwd = auth.getPassword()
            if (id.isEmpty() || pwd.isEmpty()) return@withLock false

            val elapsed = System.currentTimeMillis() - lastLoginSuccessMs
            val canReuse = sessionOwnerStudentId == id &&
                hasJwglSessionCookie() &&
                if (forceRefresh) {
                    lastLoginSuccessMs >= requestedAt
                } else {
                    lastLoginSuccessMs >= requestedAt || elapsed in 0..5_000L
                }
            if (canReuse) {
                Log.d(TAG, "refreshSelectionSession: reusing fresh jwgl session for $id")
                return@withLock true
            }

            if (sessionOwnerStudentId != null && sessionOwnerStudentId != id) {
                clearSession()
            }

            val refreshStartMs = System.currentTimeMillis()
            try {
                val hasCasTgc = sessionOwnerStudentId == id &&
                    cookieJar.getAllCookies().any { it.name.contains("CASTGC", ignoreCase = true) }
                if (hasCasTgc) {
                    cookieJar.clearForHost("jwgl.usst.edu.cn")
                } else {
                    clearSession()
                }

                val entryReq = Request.Builder()
                    .url(ENTRY_URL)
                    .header("User-Agent", USER_AGENT)
                    .get()
                    .build()
                var (entryCode, entryOk, casUrl, casHtml, resolvedBaseUrl) = selectionClient.newCall(entryReq).execute().use { resp ->
                    SelectionResp(resp.code, resp.isSuccessful, resp.request.url.toString(), resp.body?.string() ?: "", resp.request.url)
                }

                if (entryCode == 429 || entryCode >= 500) {
                    val cost = System.currentTimeMillis() - refreshStartMs
                    cn.edu.usst.jwgl.util.SelectionDiagnosticLogger.record(
                        context, "SESSION", "轻量续签入口繁忙 HTTP $entryCode costMs=$cost hasCasTgc=$hasCasTgc"
                    )
                    Log.w(TAG, "refreshSelectionSession entry busy: HTTP $entryCode")
                    return@withLock false
                }

                if (entryOk &&
                    (casUrl.contains("jwglxt") || casUrl.contains("index_initMenu")) &&
                    !casUrl.contains("authserver") &&
                    !casHtml.contains("userNamePasswordLogin")
                ) {
                    sessionOwnerStudentId = id
                    lastLoginSuccessMs = System.currentTimeMillis()
                    val cost = lastLoginSuccessMs - refreshStartMs
                    cn.edu.usst.jwgl.util.SelectionDiagnosticLogger.record(
                        context, "SESSION", "CASTGC 单跳免密续签成功 costMs=$cost forceRefresh=$forceRefresh"
                    )
                    Log.d(TAG, "refreshSelectionSession: fast CASTGC single-hop succeeded for $id")
                    return@withLock true
                }

                var doc = Jsoup.parse(casHtml)
                var lt = doc.select("input[name=lt]").`val`()
                var execution = doc.select("input[name=execution]").`val`()

                if ((lt.isEmpty() || execution.isEmpty()) && hasCasTgc) {
                    clearSession()
                    val retry = selectionClient.newCall(entryReq).execute().use { resp ->
                        SelectionResp(resp.code, resp.isSuccessful, resp.request.url.toString(), resp.body?.string() ?: "", resp.request.url)
                    }
                    entryCode = retry.code
                    entryOk = retry.isSuccessful
                    casUrl = retry.url
                    casHtml = retry.body
                    resolvedBaseUrl = retry.httpUrl
                    if (entryCode == 429 || entryCode >= 500) {
                        Log.w(TAG, "refreshSelectionSession clean entry busy: HTTP $entryCode")
                        return@withLock false
                    }
                    if (entryOk &&
                        (casUrl.contains("jwglxt") || casUrl.contains("index_initMenu")) &&
                        !casUrl.contains("authserver") &&
                        !casHtml.contains("userNamePasswordLogin")
                    ) {
                        sessionOwnerStudentId = id
                        lastLoginSuccessMs = System.currentTimeMillis()
                        return@withLock true
                    }
                    doc = Jsoup.parse(casHtml)
                    lt = doc.select("input[name=lt]").`val`()
                    execution = doc.select("input[name=execution]").`val`()
                }

                if (lt.isEmpty() || execution.isEmpty()) {
                    Log.w(TAG, "refreshSelectionSession: missing CAS tokens at $casUrl")
                    return@withLock false
                }

                val form = doc.select("form").first()
                val formAction = form?.attr("action").orEmpty()
                val eventId = doc.select("input[name=_eventId]").`val`().ifEmpty { "submit" }
                val casPostUrl = if (formAction.isNotEmpty()) {
                    resolvedBaseUrl.resolve(formAction)?.toString() ?: casUrl
                } else {
                    casUrl
                }

                val formBody = FormBody.Builder()
                    .add("username", id)
                    .add("password", pwd.trim())
                    .add("lt", lt)
                    .add("dllt", "userNamePasswordLogin")
                    .add("execution", execution)
                    .add("_eventId", eventId)
                    .add("rmShown", "1")
                    .build()

                val loginReq = Request.Builder()
                    .url(casPostUrl)
                    .header("User-Agent", USER_AGENT)
                    .header("Referer", casUrl)
                    .post(formBody)
                    .build()

                val (_, loginOk, finalUrl, respBody, _) = selectionClient.newCall(loginReq).execute().use { resp ->
                    SelectionResp(resp.code, resp.isSuccessful, resp.request.url.toString(), resp.body?.string() ?: "", resp.request.url)
                }

                val validTarget = loginOk && (
                    finalUrl.contains("jwglxt") ||
                        finalUrl.contains("index_initMenu") ||
                        (finalUrl.contains("jwgl.usst.edu.cn") &&
                            !finalUrl.contains("authserver") &&
                            !respBody.contains("userNamePasswordLogin"))
                    )
                if (validTarget) {
                    sessionOwnerStudentId = id
                    lastLoginSuccessMs = System.currentTimeMillis()
                    val cost = lastLoginSuccessMs - refreshStartMs
                    cn.edu.usst.jwgl.util.SelectionDiagnosticLogger.record(
                        context, "SESSION", "CAS 账密轻量续签成功 costMs=$cost forceRefresh=$forceRefresh"
                    )
                    Log.d(TAG, "refreshSelectionSession: lightweight CAS POST succeeded for $id")
                    return@withLock true
                }

                val errTip = Jsoup.parse(respBody)
                    .select("#showErrorTip, .auth_error, #msg, .error-message, #errorMsg")
                    .text()
                    .trim()
                val cost = System.currentTimeMillis() - refreshStartMs
                cn.edu.usst.jwgl.util.SelectionDiagnosticLogger.record(
                    context, "SESSION_FAIL", "CAS 轻量续签失败 costMs=$cost tip=${errTip.ifBlank { "停留在认证页" }}"
                )
                Log.w(TAG, "refreshSelectionSession failed at $finalUrl tip=$errTip")
                false
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (e: Exception) {
                val cost = System.currentTimeMillis() - refreshStartMs
                cn.edu.usst.jwgl.util.SelectionDiagnosticLogger.record(
                    context, "SESSION_FAIL", "轻量续签异常 costMs=$cost err=${e.javaClass.simpleName}: ${e.message}"
                )
                Log.e(TAG, "refreshSelectionSession exception", e)
                false
            }
        }
    }

    private data class SelectionResp(
        val code: Int,
        val isSuccessful: Boolean,
        val url: String,
        val body: String,
        val httpUrl: okhttp3.HttpUrl
    )

    suspend fun login(studentId: String, password: String): Result<StudentProfile> = withContext(Dispatchers.IO) {
        try {
            clearSession()
            Log.d(TAG, "--- Starting USST CAS SSO login flow for $studentId ---")

            // 1. 发起 SSO 入口请求，自动跟踪重定向至学校统一身份认证 (ids6 CAS) 页面
            val entryReq = Request.Builder()
                .url(ENTRY_URL)
                .header("User-Agent", USER_AGENT)
                .get()
                .build()

            val entryResp = client.newCall(entryReq).execute()
            val casUrl = entryResp.request.url.toString()
            val casHtml = entryResp.body?.string() ?: ""
            Log.d(TAG, "Entry reached page: $casUrl (HTML len: ${casHtml.length})")

            // 2. 解析 CAS 登录表单与令牌 (lt, execution, action)
            val doc = Jsoup.parse(casHtml)
            val form = doc.select("form").first()
            val formAction = form?.attr("action") ?: ""
            val lt = doc.select("input[name=lt]").`val`()
            val execution = doc.select("input[name=execution]").`val`()
            val eventId = doc.select("input[name=_eventId]").`val`().ifEmpty { "submit" }

            val casPostUrl = if (formAction.isNotEmpty()) {
                entryResp.request.url.resolve(formAction)?.toString() ?: casUrl
            } else {
                casUrl
            }

            Log.d(TAG, "Parsed CAS tokens: ltPresent=${lt.isNotEmpty()}, executionPresent=${execution.isNotEmpty()}, _eventId=$eventId, postUrl=$casPostUrl")

            if (lt.isEmpty() || execution.isEmpty()) {
                if (casUrl.contains("jwglxt") || casUrl.contains("index_initMenu")) {
                    val profile = fetchStudentProfile(studentId)
                    sessionOwnerStudentId = profile.studentId.ifBlank { studentId.trim() }
                    lastLoginSuccessMs = System.currentTimeMillis()
                    return@withContext Result.success(profile)
                }
                return@withContext Result.failure(IOException("无法解析 CAS 认证令牌"))
            }

            // 3. 提交学号与学校统一身份认证密码
            val formBody = FormBody.Builder()
                .add("username", studentId.trim())
                .add("password", password.trim())
                .add("lt", lt)
                .add("dllt", "userNamePasswordLogin")
                .add("execution", execution)
                .add("_eventId", eventId)
                .add("rmShown", "1")
                .build()

            val loginReq = Request.Builder()
                .url(casPostUrl)
                .header("User-Agent", USER_AGENT)
                .header("Referer", casUrl)
                .post(formBody)
                .build()

            val loginResp = client.newCall(loginReq).execute()
            val finalUrl = loginResp.request.url.toString()
            val respCode = loginResp.code
            val respBody = loginResp.body?.string() ?: ""
            Log.d(TAG, "SSO login completed. Status: $respCode, Final URL: $finalUrl")

            // 4. 验证是否成功到达教务系统
            if (!finalUrl.contains("jwglxt") && !finalUrl.contains("index_initMenu") && !finalUrl.contains("jwgl.usst.edu.cn")) {
                val errDoc = Jsoup.parse(respBody)
                val errMsg = errDoc.select("#showErrorTip, .auth_error, #msg, .error-message, #errorMsg").text().trim()
                val failReason = if (errMsg.isNotEmpty()) {
                    errMsg
                } else if (finalUrl.contains("authserver/login")) {
                    "统一身份认证账号或密码错误，请核对后重试"
                } else {
                    "登录失败，停留在未知地址: ${loginResp.request.url.host}"
                }
                Log.e(TAG, "Login check failed: $failReason")
                return@withContext Result.failure(IOException(failReason))
            }

            // 5. 校验获取学生档案
            Log.d(TAG, "Fetching student profile...")
            val profile = fetchStudentProfile(studentId)
            sessionOwnerStudentId = profile.studentId.ifBlank { studentId.trim() }
            lastLoginSuccessMs = System.currentTimeMillis()
            Log.d(TAG, "Fetched student profile successfully for ${profile.name}")
            Result.success(profile)
        } catch (e: Exception) {
            Log.e(TAG, "Login exception", e)
            Result.failure(e)
        }
    }

    suspend fun preAuthCasService(
        serviceUrl: String,
        studentId: String,
        password: String
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            Log.d(TAG, "--- Starting CAS SSO pre-auth for $serviceUrl ---")
            val entryReq = Request.Builder()
                .url(serviceUrl)
                .header("User-Agent", USER_AGENT)
                .get()
                .build()

            val entryResp = client.newCall(entryReq).execute()
            val currentUrl = entryResp.request.url.toString()
            val respHtml = entryResp.body?.string().orEmpty()

            // 如果已经被重定向或直接到达目标页面（非登录页）
            if (!currentUrl.contains("authserver/login") && !currentUrl.contains("/cas/login")) {
                Log.d(TAG, "Already authenticated or no login required: $currentUrl")
                return@withContext Result.success(currentUrl)
            }

            // 解析 CAS 登录表单与隐藏域
            val doc = Jsoup.parse(respHtml)
            val form = doc.select("form").first()
            val formAction = form?.attr("action").orEmpty()
            val lt = doc.select("input[name=lt]").`val`()
            val execution = doc.select("input[name=execution]").`val`()
            val eventId = doc.select("input[name=_eventId]").`val`().ifEmpty { "submit" }

            val casPostUrl = if (formAction.isNotEmpty()) {
                entryResp.request.url.resolve(formAction)?.toString() ?: currentUrl
            } else {
                currentUrl
            }

            if (lt.isEmpty() || execution.isEmpty()) {
                Log.w(TAG, "Cannot find lt/execution in CAS page: $currentUrl")
                return@withContext Result.failure(IOException("无法解析 CAS 认证令牌"))
            }

            val formBody = FormBody.Builder()
                .add("username", studentId.trim())
                .add("password", password.trim())
                .add("lt", lt)
                .add("dllt", "userNamePasswordLogin")
                .add("execution", execution)
                .add("_eventId", eventId)
                .add("rmShown", "1")
                .build()

            val loginReq = Request.Builder()
                .url(casPostUrl)
                .header("User-Agent", USER_AGENT)
                .header("Referer", currentUrl)
                .post(formBody)
                .build()

            val loginResp = client.newCall(loginReq).execute()
            val finalUrl = loginResp.request.url.toString()
            val finalHtml = loginResp.body?.string().orEmpty()
            Log.d(TAG, "Pre-auth finished with status ${loginResp.code}, finalUrl: $finalUrl")

            if (finalUrl.contains("authserver/login") || finalUrl.contains("/cas/login")) {
                val errDoc = Jsoup.parse(finalHtml)
                val errMsg = errDoc.select("#showErrorTip, .auth_error, #msg, .error-message, #errorMsg").text().trim()
                val failReason = if (errMsg.isNotEmpty()) errMsg else "统一身份认证账号或密码错误"
                return@withContext Result.failure(IOException(failReason))
            }

            Result.success(finalUrl)
        } catch (e: Exception) {
            Log.e(TAG, "preAuthCasService failed for $serviceUrl", e)
            Result.failure(e)
        }
    }

    suspend fun ensureSession(
        context: android.content.Context,
        forceRefresh: Boolean = false
    ): Boolean = withContext(Dispatchers.IO) {
        val requestedAt = System.currentTimeMillis()
        sessionMutex.withLock {
            val auth = cn.edu.usst.jwgl.data.local.AuthPreferences(context)
            val id = auth.getStudentId()
            val pwd = auth.getPassword()
            if (id.isEmpty() || pwd.isEmpty()) return@withLock false

            val trimmedId = id.trim()
            val elapsed = System.currentTimeMillis() - lastLoginSuccessMs
            val canReuseFresh = sessionOwnerStudentId == trimmedId &&
                hasValidSession() &&
                if (forceRefresh) {
                    lastLoginSuccessMs >= requestedAt
                } else {
                    lastLoginSuccessMs >= requestedAt || elapsed in 0..5_000L
                }
            if (canReuseFresh) {
                Log.d(TAG, "Ensuring session: reusing fresh CAS session for $trimmedId")
                return@withLock true
            }

            Log.d(TAG, "Ensuring session: performing silent CAS re-login (forceRefresh=$forceRefresh)...")
            val loginRes = login(id, pwd)
            loginRes.isSuccess
        }
    }

    suspend fun fetchStudentProfile(
        fallbackStudentId: String = "",
        context: android.content.Context? = null
    ): StudentProfile = withContext(Dispatchers.IO) {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) {
            return@withContext cn.edu.usst.jwgl.data.demo.DemoModeManager.demoProfile()
        }
        val profileReq = Request.Builder()
            .url(PROFILE_URL)
            .header("User-Agent", USER_AGENT)
            .header("Referer", "https://jwgl.usst.edu.cn/jwglxt/xtgl/index_initMenu.html")
            .get()
            .build()

        val resp = client.newCall(profileReq).execute()
        val finalProfileUrl = resp.request.url.toString()
        val html = resp.body?.string() ?: ""
        Log.d(TAG, "Profile url: $finalProfileUrl, response len: ${html.length}")

        // 会话失效与 302 登录重定向检测
        val isLoginRedirect = finalProfileUrl.contains("login_slogin") ||
                finalProfileUrl.contains("authserver") ||
                html.contains("用户登录") ||
                html.contains("统一身份认证")

        if (isLoginRedirect) {
            if (context != null && ensureSession(context)) {
                Log.d(TAG, "Profile session restored via CAS login, re-fetching profile...")
                return@withContext fetchStudentProfile(fallbackStudentId, null)
            }
            throw IOException("教务系统会话失效或未登录")
        }

        val doc = Jsoup.parse(html)

        fun extractFieldValue(labelText: String): String {
            val labelElem = doc.select("label:matchesOwn(^\\s*${Regex.escape(labelText)}[：:]?\\s*$)").first()
            if (labelElem != null) {
                val formGroup = labelElem.closest(".form-group")
                if (formGroup != null) {
                    val p = formGroup.select("p.form-control-static, span.form-control-static, input").first()
                    if (p != null) {
                        return if (p.tagName() == "input") p.`val`().trim() else p.text().trim()
                    }
                }
            }
            return ""
        }

        var studentId = extractFieldValue("学号")
        var name = extractFieldValue("姓名")
        val pinyin = extractFieldValue("姓名拼音")
        val gender = extractFieldValue("性别")
        var college = extractFieldValue("学院名称")
        val major = extractFieldValue("专业名称")
        var className = extractFieldValue("班级名称")
        val grade = extractFieldValue("年级")
        val status = extractFieldValue("学籍状态").ifEmpty { "在读" }
        val duration = extractFieldValue("学制").ifEmpty { "4" }
        val educationLevel = extractFieldValue("培养层次").ifEmpty { "本科" }
        val studentCategory = extractFieldValue("学生类别")
        val phone = extractFieldValue("手机号码")

        val maskedId = if (studentId.length > 4) studentId.take(3) + "****" + studentId.takeLast(2) else studentId
        Log.d(TAG, "Extracted profile from PROFILE_URL: id=$maskedId, college=$college, major=$major")

        // If primary profile is incomplete, complement with quick dashboard info
        if (name.isEmpty() || college.isEmpty()) {
            Log.d(TAG, "Profile name/college empty, fetching quick info...")
            val quickReq = Request.Builder()
                .url(QUICK_INFO_URL)
                .header("User-Agent", USER_AGENT)
                .header("Referer", "https://jwgl.usst.edu.cn/jwglxt/xtgl/index_initMenu.html")
                .get()
                .build()

            val quickResp = client.newCall(quickReq).execute()
            val quickFinalUrl = quickResp.request.url.toString()
            val quickHtml = quickResp.body?.string() ?: ""
            Log.d(TAG, "Quick info url: $quickFinalUrl, len: ${quickHtml.length}")
            val quickDoc = Jsoup.parse(quickHtml)

            val heading = quickDoc.select("h4.media-heading").text().trim()
            if (heading.isNotEmpty()) {
                val parsedName = heading.split("\\s+".toRegex()).firstOrNull() ?: ""
                if (name.isEmpty()) name = parsedName
            }
            val deptClass = quickDoc.select("div.media-body p").text().trim()
            if (deptClass.isNotEmpty()) {
                val parts = deptClass.split("\\s+".toRegex())
                if (college.isEmpty() && parts.isNotEmpty()) college = parts[0]
                if (className.isEmpty() && parts.size > 1) className = parts[1]
            }
        }

        if (name.isEmpty() && college.isEmpty() && major.isEmpty()) {
            if (context != null && ensureSession(context)) {
                Log.d(TAG, "Profile extracted empty, re-logging in and re-fetching...")
                return@withContext fetchStudentProfile(fallbackStudentId, null)
            }
            throw IOException("未能从教务系统解析到有效的学籍档案信息")
        }

        if (studentId.isEmpty()) {
            studentId = fallbackStudentId
        }

        StudentProfile(
            studentId = studentId,
            name = name,
            pinyin = pinyin,
            gender = gender,
            college = college,
            major = major,
            className = className,
            grade = grade,
            status = status,
            durationYears = duration,
            educationLevel = educationLevel,
            studentCategory = studentCategory,
            phone = phone
        )
    }

    suspend fun fetchGrades(context: android.content.Context? = null): Result<cn.edu.usst.jwgl.data.model.GradeReport> = withContext(Dispatchers.IO) {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) {
            return@withContext Result.success(cn.edu.usst.jwgl.data.demo.DemoModeManager.demoGrades())
        }
        try {
            Log.d(TAG, "Fetching grades from $GRADE_URL...")
            val formBody = FormBody.Builder()
                .add("xnm", "")
                .add("xqm", "")
                .add("_search", "false")
                .add("nd", System.currentTimeMillis().toString())
                .add("queryModel.showCount", "500")
                .add("queryModel.currentPage", "1")
                .add("queryModel.sortName", "")
                .add("queryModel.sortOrder", "asc")
                .build()

            val req = Request.Builder()
                .url(GRADE_URL)
                .header("User-Agent", USER_AGENT)
                .header("Referer", "https://jwgl.usst.edu.cn/jwglxt/xtgl/index_initMenu.html")
                .post(formBody)
                .build()

            val resp = client.newCall(req).execute()
            val body = resp.body?.string() ?: ""
            Log.d(TAG, "Grades response status: ${resp.code}, len: ${body.length}")

            if (body.contains("authserver") || !body.trimStart().startsWith("{")) {
                if (context != null && ensureSession(context)) {
                    return@withContext fetchGrades(null)
                }
                return@withContext Result.failure(IOException("未获取到有效的成绩数据，会话可能已失效"))
            }

            val json = org.json.JSONObject(body)
            val itemsArray = json.optJSONArray("items") ?: org.json.JSONArray()

            val allCourses = mutableListOf<cn.edu.usst.jwgl.data.model.CourseGrade>()
            val semesterGroups = linkedMapOf<String, MutableList<cn.edu.usst.jwgl.data.model.CourseGrade>>()

            for (i in 0 until itemsArray.length()) {
                val item = itemsArray.optJSONObject(i) ?: continue
                val courseName = item.optString("kcmc", "")
                val courseId = item.optString("kch", "")
                val examType = item.optString("khfsmc", "").trim()
                val ksxz = item.optString("ksxz", item.optString("ksxzmc", "")).trim()
                val credit = item.optString("xf", "0").toDoubleOrNull() ?: 0.0
                val regularScore = item.optString("pscj", "")
                val regularRatio = item.optString("psbl", "")
                val finalScore = item.optString("qmcj", "")
                val finalRatio = item.optString("qmbl", "")
                val overallScore = item.optString("bfzcj", item.optString("cj", ""))
                val gpa = item.optString("jd", "0").toDoubleOrNull() ?: 0.0
                val yearName = item.optString("xnmmc", "")
                val semesterName = item.optString("xqmmc", "")
                val semTitle = if (yearName.isNotEmpty() && semesterName.isNotEmpty()) {
                    "${yearName}学年 第${semesterName}学期"
                } else {
                    "其他学期"
                }

                val courseGrade = cn.edu.usst.jwgl.data.model.CourseGrade(
                    courseId = courseId,
                    courseName = courseName,
                    credit = credit,
                    regularScore = regularScore,
                    regularRatio = regularRatio,
                    finalScore = finalScore,
                    finalRatio = finalRatio,
                    overallScore = overallScore,
                    gpa = gpa,
                    yearName = yearName,
                    semesterName = semesterName,
                    semesterTitle = semTitle,
                    examType = examType,
                    ksxz = ksxz
                )
                allCourses.add(courseGrade)

                val semList = semesterGroups.getOrPut(semTitle) { mutableListOf() }
                semList.add(courseGrade)
            }

            val (totalCredit, cumulativeWeightedScore, cumulativeGpa) = calculateCumulativeGrades(allCourses)

            val semesterSummaries = semesterGroups.map { (semTitle, courses) ->
                var semCredits = 0.0
                var semScoreWeighted = 0.0
                var semGpaWeighted = 0.0
                for (c in courses) {
                    semCredits += c.credit
                    val sVal = c.overallScore.toDoubleOrNull() ?: 0.0
                    semScoreWeighted += sVal * c.credit
                    semGpaWeighted += c.gpa * c.credit
                }
                val semAvgScore = if (semCredits > 0) semScoreWeighted / semCredits else 0.0
                val semAvgGpa = if (semCredits > 0) semGpaWeighted / semCredits else 0.0

                cn.edu.usst.jwgl.data.model.SemesterGradeSummary(
                    semesterTitle = semTitle,
                    totalCredits = semCredits,
                    weightedAverageScore = semAvgScore,
                    weightedGpa = semAvgGpa,
                    courses = courses
                )
            }.sortedWith { a, b ->
                // 按学年数值与学期序号数值精确降序排序，杜绝纯中文字符串字典序导致的跨年或短学期排序错乱（AC-GRD-04-1）
                val semA = cn.edu.usst.jwgl.util.SemesterHelper.parseSemesterFromTableName(a.semesterTitle)
                val semB = cn.edu.usst.jwgl.util.SemesterHelper.parseSemesterFromTableName(b.semesterTitle)
                if (semA != null && semB != null) {
                    val yearA = semA.first.toIntOrNull() ?: 0
                    val yearB = semB.first.toIntOrNull() ?: 0
                    if (yearA != yearB) {
                        yearB.compareTo(yearA)
                    } else {
                        val termA = when (semA.second) { "3" -> 1; "12" -> 2; "16" -> 3; else -> 1 }
                        val termB = when (semB.second) { "3" -> 1; "12" -> 2; "16" -> 3; else -> 1 }
                        termB.compareTo(termA)
                    }
                } else {
                    b.semesterTitle.compareTo(a.semesterTitle)
                }
            }

            val report = cn.edu.usst.jwgl.data.model.GradeReport(
                totalCredits = totalCredit,
                cumulativeWeightedScore = cumulativeWeightedScore,
                cumulativeGpa = cumulativeGpa,
                semesters = semesterSummaries
            )

            Log.d(TAG, "Processed grade report: credits=$totalCredit, avgScore=$cumulativeWeightedScore, gpa=$cumulativeGpa, semesters=${semesterSummaries.size}")
            Result.success(report)
        } catch (e: Exception) {
            Log.e(TAG, "Error fetching grades", e)
            Result.failure(e)
        }
    }

    /**
     * 计算累计修读学分、加权平均分与累计平均学分绩点（GPA）。
     * 针对同一门课程可能存在首修挂科、补考、重修等多次记录的情况：
     * 1. 同一门课程（以 courseId 或 courseName 标识）仅计入一次，避免学分重复累加与挂科拖拽。
     * 2. 优先选取重修通过/最高成绩的有效记录作为计算依据。
     */
    internal fun calculateCumulativeGrades(
        allCourses: List<cn.edu.usst.jwgl.data.model.CourseGrade>
    ): Triple<Double, Double, Double> = JwglAcademicParser.calculateCumulativeGrades(allCourses)

    /**
     * 拉取「学业情况 / 学分节点培养方案进展」
     * 对应正方教务系统功能 N105515: xsxyqk_cxXsxyqkIndex.html
     */
    suspend fun fetchAcademicProgress(context: android.content.Context? = null): Result<cn.edu.usst.jwgl.data.model.AcademicProgress> = withContext(Dispatchers.IO) {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) {
            return@withContext Result.success(cn.edu.usst.jwgl.data.demo.DemoModeManager.demoAcademicProgress())
        }
        try {
            if (context != null && !ensureSessionMatchesActiveAccount(context)) {
                return@withContext Result.failure(IOException("教务会话与当前账号不匹配，请重新登录"))
            }
            val url = "https://jwgl.usst.edu.cn/jwglxt/xsxy/xsxyqk_cxXsxyqkIndex.html?gnmkdm=N105515&layout=default"
            Log.d(TAG, "Fetching academic progress from $url...")
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", USER_AGENT)
                .header("Referer", "https://jwgl.usst.edu.cn/jwglxt/xtgl/index_initMenu.html")
                .get()
                .build()

            val resp = client.newCall(req).execute()
            val body = resp.body?.string() ?: ""
            Log.d(TAG, "Academic progress response code: ${resp.code}, len: ${body.length}")

            if (body.contains("authserver") || !body.contains("xsxyqk_cxXsxyqkIndex")) {
                if (context != null && ensureSession(context)) {
                    return@withContext fetchAcademicProgress(null)
                }
                return@withContext Result.failure(IOException("未获取到有效的学业情况数据，会话可能已失效"))
            }

            val progress = parseAcademicProgress(body)
            Result.success(progress)
        } catch (e: Exception) {
            Log.e(TAG, "Error fetching academic progress", e)
            Result.failure(e)
        }
    }

    /**
     * 解析培养方案树形节点
     */
    internal fun parseAcademicProgress(html: String): cn.edu.usst.jwgl.data.model.AcademicProgress =
        JwglAcademicParser.parseAcademicProgress(html)

    /**
     * 拉取指定学分节点下的课程明细（双接口自动回退：优先 Kcxx，为空时回退至 FKcxx）
     */
    suspend fun fetchCreditCategoryCourses(
        categoryId: String,
        studentId: String,
        context: android.content.Context? = null
    ): Result<List<cn.edu.usst.jwgl.data.model.AcademicCourse>> = withContext(Dispatchers.IO) {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) {
            return@withContext Result.success(cn.edu.usst.jwgl.data.demo.DemoModeManager.demoCategoryCourses(categoryId))
        }
        try {
            if (categoryId.isBlank()) return@withContext Result.success(emptyList())
            var courses = fetchCategoryCourseList("/jwglxt/xsxy/xsxyqk_cxJxzxjhxfyqKcxx.html?gnmkdm=N105515", categoryId, studentId, context)
            if (courses.isEmpty()) {
                courses = fetchCategoryCourseList("/jwglxt/xsxy/xsxyqk_cxJxzxjhxfyqFKcxx.html?gnmkdm=N105515", categoryId, studentId, context)
            }
            Result.success(courses)
        } catch (e: Exception) {
            Log.e(TAG, "Error fetching category courses for $categoryId", e)
            Result.failure(e)
        }
    }

    private suspend fun fetchCategoryCourseList(
        path: String,
        categoryId: String,
        studentId: String,
        context: android.content.Context?
    ): List<cn.edu.usst.jwgl.data.model.AcademicCourse> {
        val formBody = FormBody.Builder()
            .add("fromXh_id", "")
            .add("xfyqjd_id", categoryId)
            .add("xh_id", studentId)
            .build()

        val req = Request.Builder()
            .url("https://jwgl.usst.edu.cn$path")
            .header("User-Agent", USER_AGENT)
            .header("X-Requested-With", "XMLHttpRequest")
            .header("Accept", "application/json, text/javascript, */*; q=0.01")
            .header("Referer", "https://jwgl.usst.edu.cn/jwglxt/xsxy/xsxyqk_cxXsxyqkIndex.html?echarts=1&gnmkdm=N105515&layout=default")
            .post(formBody)
            .build()

        val resp = client.newCall(req).execute()
        val raw = resp.body?.string() ?: ""
        val trimmed = raw.trim()
        Log.d(TAG, "Category $categoryId courses from $path: HTTP ${resp.code}, length ${raw.length}, preview: ${trimmed.take(120)}")

        val isSessionExpired = resp.code == 901 ||
                trimmed.contains("authserver") ||
                trimmed.contains("统一身份认证") ||
                trimmed.contains("login_slogin.html")

        if (isSessionExpired || (resp.code != 200 && trimmed.isEmpty())) {
            if (context != null && ensureSession(context)) {
                return fetchCategoryCourseList(path, categoryId, studentId, null)
            }
            throw IOException("登录会话已失效")
        }

        if (!trimmed.startsWith("[") && !trimmed.startsWith("{")) {
            return emptyList()
        }

        if (trimmed.startsWith("{") && (trimmed.contains("\"error\"") || trimmed.contains("\"status\":false"))) {
            return emptyList()
        }

        return parseAcademicCourses(raw, categoryId)
    }

    internal fun parseAcademicCourses(raw: String, categoryId: String = "", categoryName: String = ""): List<cn.edu.usst.jwgl.data.model.AcademicCourse> =
        JwglAcademicParser.parseAcademicCourses(raw, categoryId, categoryName)

    suspend fun fetchTimetable(
        xnm: String = "2025",
        xqm: String = "3",
        context: android.content.Context? = null
    ): Result<cn.edu.usst.jwgl.data.model.TimetableData> = withContext(Dispatchers.IO) {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) {
            return@withContext Result.success(cn.edu.usst.jwgl.data.demo.DemoModeManager.demoTimetable(xnm, xqm))
        }
        Log.d(TAG, "Fetching timetable for xnm=$xnm, xqm=$xqm. Attempting fast timetable API first...")
        val fastResult = fetchTimetableFast(xnm, xqm, context)
        if (fastResult.isSuccess) {
            val data = fastResult.getOrNull()
            if (data != null && data.courses.isNotEmpty()) {
                Log.d(TAG, "Fast timetable succeeded with ${data.courses.size} courses.")
                return@withContext fastResult
            }
        }
        val err = fastResult.exceptionOrNull()?.message
        Log.w(TAG, "Fast timetable returned empty or failed: $err. Falling back to standard timetable API...")
        fetchTimetableStandard(xnm, xqm, context)
    }

    suspend fun fetchTimetableFast(
        xnm: String = "2025",
        xqm: String = "3",
        context: android.content.Context? = null
    ): Result<cn.edu.usst.jwgl.data.model.TimetableData> = withContext(Dispatchers.IO) {
        try {
            if (context != null && !ensureSessionMatchesActiveAccount(context)) {
                return@withContext Result.failure(IOException("教务会话与当前账号不匹配，请重新登录"))
            }
            Log.d(TAG, "Fetching fast timetable for xnm=$xnm, xqm=$xqm from $FAST_TIMETABLE_URL...")
            val formBody = FormBody.Builder()
                .add("_search", "false")
                .add("nd", System.currentTimeMillis().toString())
                .add("queryModel.showCount", "500")
                .add("queryModel.currentPage", "1")
                .add("time", "0")
                .add("xnm", xnm)
                .add("xqm", xqm)
                .build()

            val req = Request.Builder()
                .url(FAST_TIMETABLE_URL)
                .header("User-Agent", USER_AGENT)
                .header("Referer", FAST_TIMETABLE_REFERER)
                .header("X-Requested-With", "XMLHttpRequest")
                .post(formBody)
                .build()

            val resp = client.newCall(req).execute()
            val body = resp.body?.string() ?: ""
            Log.d(TAG, "Fast timetable response status: ${resp.code}, len: ${body.length}")

            if (!body.trimStart().startsWith("{")) {
                if (context != null && ensureSession(context)) {
                    return@withContext fetchTimetableFast(xnm, xqm, null)
                }
                return@withContext Result.failure(IOException("未获取到有效的课表数据，会话可能已失效"))
            }

            val cachedProfile = context?.let {
                try { cn.edu.usst.jwgl.data.local.DataCacheManager(it).getProfile() } catch (e: Exception) { null }
            }
            val studentName = cachedProfile?.name.orEmpty()
            val className = cachedProfile?.className.orEmpty()
            val currentWeek = cn.edu.usst.jwgl.data.remote.RemoteConfigManager.getCurrentWeek()

            try {
                val rootObj = com.google.gson.JsonParser.parseString(body).asJsonObject
                val firstItem = rootObj.getAsJsonArray("items")?.firstOrNull()?.asJsonObject
                if (firstItem != null) {
                    Log.d(TAG, "Fast timetable sample keys: ${firstItem.keySet()}, jxbmc=${firstItem.optStr("jxbmc")}, jxb=${firstItem.optStr("jxb")}, khfs=${firstItem.optStr("khfs")}")
                }
            } catch (_: Exception) {}

            val timetableData = parseFastTimetableJson(body, xnm, xqm, studentName, className, currentWeek)
            Log.d(TAG, "Successfully parsed ${timetableData.courses.size} fast timetable courses for ${timetableData.semesterTitle}")
            Result.success(timetableData)
        } catch (e: Exception) {
            Log.e(TAG, "Error fetching fast timetable", e)
            Result.failure(e)
        }
    }

    private fun com.google.gson.JsonObject.optStr(key: String): String {
        val el = this.get(key) ?: return ""
        return if (el.isJsonNull) "" else el.asString.trim()
    }

    fun parseFastTimetableJson(
        body: String,
        xnm: String,
        xqm: String,
        studentName: String = "",
        className: String = "",
        currentWeek: Int = 1
    ): cn.edu.usst.jwgl.data.model.TimetableData =
        JwglTimetableParser.parseFastTimetableJson(body, xnm, xqm, studentName, className, currentWeek)

    suspend fun fetchTimetableStandard(
        xnm: String = "2025",
        xqm: String = "3",
        context: android.content.Context? = null
    ): Result<cn.edu.usst.jwgl.data.model.TimetableData> = withContext(Dispatchers.IO) {
        try {
            if (context != null && !ensureSessionMatchesActiveAccount(context)) {
                return@withContext Result.failure(IOException("教务会话与当前账号不匹配，请重新登录"))
            }
            Log.d(TAG, "Fetching standard timetable for xnm=$xnm, xqm=$xqm from $TIMETABLE_URL...")
            val formBody = FormBody.Builder()
                .add("xnm", xnm)
                .add("xqm", xqm)
                .add("kzlx", "ck")
                .build()

            val req = Request.Builder()
                .url(TIMETABLE_URL)
                .header("User-Agent", USER_AGENT)
                .header("Referer", "https://jwgl.usst.edu.cn/jwglxt/kbcx/xskbcx_cxXskbcxIndex.html?gnmkdm=N2151")
                .post(formBody)
                .build()

            // Extended readTimeout to 180 seconds for slow backend queries
            val timetableClient = client.newBuilder()
                .readTimeout(180, TimeUnit.SECONDS)
                .build()

            val resp = timetableClient.newCall(req).execute()
            val body = resp.body?.string() ?: ""
            Log.d(TAG, "Timetable response status: ${resp.code}, len: ${body.length}")

            if (!body.trimStart().startsWith("{")) {
                if (context != null && ensureSession(context)) {
                    return@withContext fetchTimetableStandard(xnm, xqm, null)
                }
                return@withContext Result.failure(IOException("未获取到有效的课表数据，会话可能已失效"))
            }

            val timetableData = JwglTimetableParser.parseStandardTimetableJson(
                body = body,
                xnm = xnm,
                xqm = xqm,
                currentWeek = cn.edu.usst.jwgl.data.remote.RemoteConfigManager.getCurrentWeek()
            )
            Log.d(TAG, "Successfully parsed ${timetableData.courses.size} timetable courses for ${timetableData.semesterTitle}")
            Result.success(timetableData)
        } catch (e: Exception) {
            Log.e(TAG, "Error fetching timetable", e)
            Result.failure(e)
        }
    }

    fun parseWeeks(zcd: String): List<Int> = JwglTimetableParser.parseWeeks(zcd)

    /**
     * 查询学生考试日程列表
     * @param xnm 学年，如 "2026"，空字符串表示所有或当前
     * @param xqm 学期，如 "3" (第1学期) / "12" (第2学期)，空字符串表示所有
     */
    suspend fun fetchExams(
        xnm: String = "",
        xqm: String = "",
        context: android.content.Context? = null
    ): Result<List<ExamItem>> = withContext(Dispatchers.IO) {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) {
            return@withContext Result.success(cn.edu.usst.jwgl.data.demo.DemoModeManager.demoExams(xnm, xqm))
        }
        try {
            Log.d(TAG, "Fetching exams for xnm=$xnm, xqm=$xqm from $EXAM_URL...")
            val formBody = FormBody.Builder()
                .add("xnm", xnm)
                .add("xqm", xqm)
                .add("ksmcdm", "")
                .add("kspmc", "")
                .add("_search", "false")
                .add("nd", System.currentTimeMillis().toString())
                .add("queryModel.showCount", "500")
                .add("queryModel.currentPage", "1")
                .add("queryModel.sortName", "kssj")
                .add("queryModel.sortOrder", "asc")
                .add("time", "0")
                .build()

            val req = Request.Builder()
                .url(EXAM_URL)
                .header("User-Agent", USER_AGENT)
                .header("Referer", "https://jwgl.usst.edu.cn/jwglxt/kwgl/kscx_cxXsksxxIndex.html?gnmkdm=N358105")
                .post(formBody)
                .build()

            val resp = client.newCall(req).execute()
            val body = resp.body?.string() ?: ""
            Log.d(TAG, "Exams response status: ${resp.code}, len: ${body.length}")

            // 会话失效检测与静默自动重连
            if (body.contains("authserver") || !body.trimStart().startsWith("{")) {
                if (context != null && ensureSession(context)) {
                    return@withContext fetchExams(xnm, xqm, null)
                }
                return@withContext Result.failure(IOException("未获取到有效的考试数据，会话可能已失效"))
            }

            val json = org.json.JSONObject(body)
            val itemsArray = json.optJSONArray("items") ?: org.json.JSONArray()
            val examList = mutableListOf<ExamItem>()

            for (i in 0 until itemsArray.length()) {
                val item = itemsArray.optJSONObject(i) ?: continue
                val courseName = item.optString("kcmc", "").trim()
                if (courseName.isEmpty()) continue

                val courseCode = item.optString("kch", item.optString("kch_id", "")).trim()
                val examName = item.optString("ksmc", "").trim()
                val examTime = item.optString("kssj", item.optString("kssj_str", "")).trim()
                val location = item.optString("cdmc", item.optString("jsmc", "")).trim()
                val building = item.optString("jzwmc", "").trim()
                val seatNumber = item.optString("zwh", item.optString("zw", "")).trim()
                val session = item.optString("ccmc", item.optString("kccc", "")).trim()
                val examNature = item.optString("ksxz", "").trim()
                val examMethod = item.optString("khfs", item.optString("ksfs", "")).trim()
                val credit = item.optString("xf", "0").toDoubleOrNull() ?: 0.0
                val yearName = item.optString("xnmmc", "")
                val semesterName = item.optString("xqmmc", "")
                val remarks = item.optString("bz", "").trim()

                val semTitle = if (yearName.isNotEmpty() && semesterName.isNotEmpty()) {
                    "${yearName}学年 第${semesterName}学期"
                } else {
                    ""
                }

                examList.add(
                    ExamItem(
                        courseName = courseName,
                        courseCode = courseCode,
                        examName = examName,
                        examTime = examTime,
                        location = location,
                        building = building,
                        seatNumber = seatNumber,
                        session = session,
                        examNature = examNature,
                        examMethod = examMethod,
                        credit = credit,
                        yearName = yearName,
                        semesterName = semesterName,
                        semesterTitle = semTitle,
                        remarks = remarks
                    )
                )
            }

            Log.d(TAG, "Successfully parsed ${examList.size} exam items")
            Result.success(examList)
        } catch (e: Exception) {
            Log.e(TAG, "Error fetching exams", e)
            Result.failure(e)
        }
    }

    /**
     * 拉取历年成绩排名统计接口数据（cjpmtj_cxLnCjpmtjIndex.html）
     * 优先请求 tjlx=1（结果查询），若返回空数组则回退请求 tjlx=2（临时查看）。
     */
    suspend fun fetchRankingHistory(
        context: android.content.Context? = null,
        retried: Boolean = false
    ): Result<cn.edu.usst.jwgl.data.model.RankingHistoryReport> = withContext(Dispatchers.IO) {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) {
            return@withContext Result.success(cn.edu.usst.jwgl.data.demo.DemoModeManager.demoRankingHistory())
        }
        try {
            if (context != null) {
                ensureSessionMatchesActiveAccount(context)
            }

            suspend fun queryByType(tjlx: String): Result<Pair<Int, String>> {
                val formBody = FormBody.Builder()
                    .add("xnm", "")
                    .add("xqm", "")
                    .add("tjlx", tjlx)
                    .add("tjkssj", "")
                    .add("sfzx", "")
                    .add("xjzt", "")
                    .add("zyfx_id", "")
                    .add("_search", "false")
                    .add("nd", System.currentTimeMillis().toString())
                    .add("queryModel.showCount", "100")
                    .add("queryModel.currentPage", "1")
                    .add("queryModel.sortName", "czsj")
                    .add("queryModel.sortOrder", "desc")
                    .add("time", "0")
                    .build()

                val req = Request.Builder()
                    .url(RANKING_HISTORY_URL)
                    .header("User-Agent", USER_AGENT)
                    .header("Referer", RANKING_HISTORY_REFERER)
                    .header("X-Requested-With", "XMLHttpRequest")
                    .header("Accept", "application/json, text/javascript, */*; q=0.01")
                    .post(formBody)
                    .build()

                client.newCall(req).execute().use { resp ->
                    val body = resp.body?.string() ?: ""
                    Log.d(TAG, "Ranking history (tjlx=$tjlx) status=${resp.code}, len=${body.length}")
                    return Result.success(resp.code to body)
                }
            }

            val officialResult = queryByType("1").getOrThrow()
            val officialCode = officialResult.first
            val officialBody = officialResult.second
            if (officialCode == 901 || officialBody.contains("authserver") || !officialBody.trimStart().startsWith("{")) {
                if (context != null && !retried && ensureSession(context, forceRefresh = true)) {
                    return@withContext fetchRankingHistory(context, retried = true)
                }
                return@withContext Result.failure(IOException("未获取到有效的排名统计数据，会话可能已失效"))
            }

            val officialReport = parseRankingHistoryJson(
                jsonBody = officialBody,
                source = cn.edu.usst.jwgl.data.model.RankingDataSource.OFFICIAL_API
            )
            if (officialReport.snapshots.isNotEmpty()) {
                return@withContext Result.success(officialReport)
            }

            // 结果查询为空时尝试读取临时查看（tjlx=2）
            val tempResult = queryByType("2").getOrThrow()
            val tempCode = tempResult.first
            val tempBody = tempResult.second
            if (tempCode != 901 && tempBody.trimStart().startsWith("{") && !tempBody.contains("authserver")) {
                val tempReport = parseRankingHistoryJson(
                    jsonBody = tempBody,
                    source = cn.edu.usst.jwgl.data.model.RankingDataSource.TEMP_API
                )
                if (tempReport.snapshots.isNotEmpty()) {
                    return@withContext Result.success(tempReport)
                }
            }

            Result.failure(IOException("教务系统暂无历年成绩排名统计记录"))
        } catch (e: Exception) {
            Log.e(TAG, "Error fetching ranking history", e)
            Result.failure(e)
        }
    }

    /**
     * 解析历年成绩排名统计 JSON 响应，按统计时间升序返回（末尾为最新快照）。
     * 过滤掉算术平均分/算术平均绩点字段，仅保留加权绩点与加权平均分及三级排名。
     */
    internal fun parseRankingHistoryJson(
        jsonBody: String,
        source: cn.edu.usst.jwgl.data.model.RankingDataSource = cn.edu.usst.jwgl.data.model.RankingDataSource.OFFICIAL_API,
        fetchedAt: Long = System.currentTimeMillis()
    ): cn.edu.usst.jwgl.data.model.RankingHistoryReport {
        val json = org.json.JSONObject(jsonBody)
        val items = json.optJSONArray("items") ?: org.json.JSONArray()
        val parsed = mutableListOf<cn.edu.usst.jwgl.data.model.RankingSnapshot>()

        fun org.json.JSONObject.optCleanString(key: String): String {
            if (!has(key) || isNull(key)) return ""
            return optString(key, "").trim().let { if (it.equals("null", ignoreCase = true)) "" else it }
        }

        fun org.json.JSONObject.optCleanInt(key: String): Int {
            if (!has(key) || isNull(key)) return 0
            return optString(key, "").trim().toIntOrNull() ?: optString(key, "").trim().toDoubleOrNull()?.toInt() ?: 0
        }

        fun org.json.JSONObject.optCleanDouble(key: String): Double? {
            if (!has(key) || isNull(key)) return null
            val raw = optString(key, "").trim().removeSuffix("%")
            if (raw.isEmpty() || raw.equals("null", ignoreCase = true)) return null
            return raw.toDoubleOrNull()
        }

        for (i in 0 until items.length()) {
            val item = items.optJSONObject(i) ?: continue
            val majorTotal = item.optCleanInt("NJZYRS")
            val gpaRank = item.optCleanInt("JQJDPM")
            val scoreRank = item.optCleanInt("PM")
            if (majorTotal <= 0 && gpaRank <= 0 && scoreRank <= 0) continue

            val statType = item.optCleanString("TJLX")
            val statTypeName = item.optCleanString("TJLXMC").ifEmpty {
                when (statType) {
                    "1" -> "结果查询"
                    "2" -> "临时查看"
                    else -> "统计结果"
                }
            }

            parsed.add(
                cn.edu.usst.jwgl.data.model.RankingSnapshot(
                    id = item.optCleanString("ID"),
                    statType = statType,
                    statTypeName = statTypeName,
                    yearName = item.optCleanString("XNMC"),
                    termName = item.optCleanString("XQMC"),
                    statTime = item.optCleanString("CZSJ"),
                    college = item.optCleanString("JGMC"),
                    majorCode = item.optCleanString("ZYH_ID"),
                    major = item.optCleanString("ZYMC"),
                    grade = item.optCleanString("NJMC"),
                    className = item.optCleanString("BJ"),
                    majorTotal = majorTotal,
                    classTotal = item.optCleanInt("BJRS"),
                    collegeTotal = item.optCleanInt("XYRS"),
                    weightedGpa = item.optCleanDouble("JQJD"),
                    weightedGpaText = item.optCleanString("JQJD1"),
                    gpaMajorRank = gpaRank,
                    gpaMajorPct = item.optCleanDouble("JQJDPMBFB1") ?: item.optCleanDouble("JQJDPMBFB"),
                    gpaClassRank = item.optCleanInt("BJJQJDPM"),
                    gpaCollegeRank = item.optCleanInt("XYJQJDPM"),
                    weightedScore = item.optCleanDouble("JQCJ"),
                    weightedScoreText = item.optCleanString("JQCJ1"),
                    scoreMajorRank = scoreRank,
                    scoreMajorPct = item.optCleanDouble("JQPMBFB1") ?: item.optCleanDouble("JQPMBFB"),
                    scoreClassRank = item.optCleanInt("BJJQCJPM"),
                    scoreCollegeRank = item.optCleanInt("XYJQCJPM")
                )
            )
        }

        // 去重（按 ID 或 统计时间+专业）并按统计时间升序排序
        val sorted = parsed
            .distinctBy { it.id.ifEmpty { "${it.statTime}_${it.major}_${it.statType}" } }
            .sortedWith(compareBy<cn.edu.usst.jwgl.data.model.RankingSnapshot>(
                { it.statTime },
                { it.yearName },
                { it.termName.toIntOrNull() ?: 0 }
            ))

        return cn.edu.usst.jwgl.data.model.RankingHistoryReport(
            snapshots = sorted,
            source = source,
            fetchedAt = fetchedAt
        )
    }

    suspend fun downloadGradeDocument(
        context: android.content.Context,
        docType: cn.edu.usst.jwgl.data.model.GradeDocumentType,
        destinationFile: java.io.File,
        studentId: String = ""
    ): Result<java.io.File> = withContext(Dispatchers.IO) {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) {
            return@withContext Result.failure(IOException("演示模式不支持联网下载官方证明"))
        }
        try {
            Log.d(TAG, "Requesting grade document download: ${docType.displayName}")
            val effectiveStudentId = studentId.ifEmpty {
                val auth = cn.edu.usst.jwgl.data.local.AuthPreferences(context)
                auth.getStudentId()
            }

            if (docType == cn.edu.usst.jwgl.data.model.GradeDocumentType.CHINESE_TRANSCRIPT) {
                val cacheManager = cn.edu.usst.jwgl.data.local.DataCacheManager(context)
                val profile = cacheManager.getProfile() ?: cn.edu.usst.jwgl.data.model.StudentProfile(studentId = effectiveStudentId)
                val grades = cacheManager.getGrades() ?: fetchGrades(context).getOrNull()
                val generatedFile = cn.edu.usst.jwgl.util.DocumentPdfGenerator.generate(
                    context = context,
                    docType = docType,
                    profile = profile,
                    grades = grades,
                    destinationFile = destinationFile
                )
                return@withContext Result.success(generatedFile)
            }

            // 1. Determine endpoints and form parameters according to document type
            // USST (code 10252) uses two distinct endpoints:
            // - N109835 for official certificates (weighted average score, ranking)
            // - N558020 for academic transcripts (grades archive)
            val isCertificate = when (docType) {
                cn.edu.usst.jwgl.data.model.GradeDocumentType.CHINESE_WEIGHTED_SCORE,
                cn.edu.usst.jwgl.data.model.GradeDocumentType.ENGLISH_WEIGHTED_SCORE,
                cn.edu.usst.jwgl.data.model.GradeDocumentType.RANKING_CERTIFICATE -> true
                else -> false
            }

            val endpoint = if (isCertificate) {
                "/bysxxcx/xscjzbdy_dyList.html?gnmkdm=N109835"
            } else {
                "/bysxxcx/xscjzbdy_dyList.html?gnmkdm=N558020"
            }

            val referer = if (isCertificate) {
                "https://jwgl.usst.edu.cn/jwglxt/xszsdy/xszsdy_cxXszsdyIndex.html?gnmkdm=N109835"
            } else {
                "https://jwgl.usst.edu.cn/jwglxt/bysxxcx/xscjzbdy_cxXscjzbdyIndex.html?gnmkdm=N558020"
            }

            val formParams = mutableMapOf(
                "xh_id" to effectiveStudentId,
                "ids" to effectiveStudentId,
                "dyfs" to "1",
                "wjlx" to "pdf"
            )

            when (docType) {
                cn.edu.usst.jwgl.data.model.GradeDocumentType.CHINESE_WEIGHTED_SCORE -> {
                    formParams["gsdygx"] = "10252-xsxxwh-jqpjfzm"
                    formParams["lx"] = "xsxxwh"
                }
                cn.edu.usst.jwgl.data.model.GradeDocumentType.ENGLISH_WEIGHTED_SCORE -> {
                    formParams["gsdygx"] = "10252-xsxxwh-ywjqpjfzm"
                    formParams["lx"] = "xsxxwh"
                }
                cn.edu.usst.jwgl.data.model.GradeDocumentType.RANKING_CERTIFICATE -> {
                    formParams["gsdygx"] = "10252-xsxxwh-zypmzm"
                    formParams["lx"] = "xsxxwh"
                }
                cn.edu.usst.jwgl.data.model.GradeDocumentType.ENGLISH_TRANSCRIPT -> {
                    formParams["gsdygx"] = "10252-yw-gdcjd"
                    formParams["cjdylx"] = "2"
                    formParams["sfgz"] = "1"
                    formParams["whetherTheProfessionalShows"] = "1"
                    formParams["whetherTheClassIsDisplayed"] = "1"
                    formParams["whetherTheCreditsAreDisplayed"] = "1"
                    formParams["whetherTheGradePointIsDisplayed"] = "1"
                    formParams["whetherTheIDNumberIsDisplayed"] = "1"
                    formParams["showAllGradeControl"] = "1"
                    formParams["sfzx"] = "1"
                    formParams["sfby_dm"] = "0"
                }
                cn.edu.usst.jwgl.data.model.GradeDocumentType.CHINESE_TRANSCRIPT -> {
                    // Handled above
                }
            }

            // 2. Perform POST request
            val formBuilder = FormBody.Builder()
            for ((k, v) in formParams) {
                formBuilder.add(k, v)
            }

            val request = Request.Builder()
                .url("https://jwgl.usst.edu.cn/jwglxt$endpoint")
                .header("User-Agent", USER_AGENT)
                .header("Referer", referer)
                .header("Accept", "application/pdf,application/octet-stream,text/html,application/json,*/*")
                .post(formBuilder.build())
                .build()

            var response = client.newCall(request).execute()
            var bodyBytes = response.body?.bytes()

            fun isValidPdfResponse(bytes: ByteArray?): Boolean {
                if (bytes == null || bytes.isEmpty()) return false
                if (bytes.size > 4 && bytes[0] == '%'.code.toByte() && bytes[1] == 'P'.code.toByte() && bytes[2] == 'D'.code.toByte() && bytes[3] == 'F'.code.toByte()) {
                    return true
                }
                val str = String(bytes, Charsets.UTF_8)
                return str.contains(".pdf") && !str.contains("<html", ignoreCase = true)
            }

            // 3. Check for session expiration / re-login if response was not a PDF or PDF link
            if (!isValidPdfResponse(bodyBytes)) {
                val auth = cn.edu.usst.jwgl.data.local.AuthPreferences(context)
                val id = auth.getStudentId().ifEmpty { effectiveStudentId }
                val pwd = auth.getPassword()
                if (id.isNotEmpty() && pwd.isNotEmpty()) {
                    Log.d(TAG, "Response was not a PDF (redirected to login or session expired), re-authenticating...")
                    val lRes = login(id, pwd)
                    if (lRes.isSuccess) {
                        response = client.newCall(request).execute()
                        bodyBytes = response.body?.bytes()
                    }
                }
            }

            if (bodyBytes != null && bodyBytes.isNotEmpty()) {
                // If the response is directly a binary PDF (starts with "%PDF")
                if (bodyBytes.size > 4 && bodyBytes[0] == '%'.code.toByte() && bodyBytes[1] == 'P'.code.toByte() && bodyBytes[2] == 'D'.code.toByte() && bodyBytes[3] == 'F'.code.toByte()) {
                    destinationFile.outputStream().use { it.write(bodyBytes) }
                    Log.d(TAG, "Successfully downloaded binary PDF from server (${bodyBytes.size} bytes)")
                    return@withContext Result.success(destinationFile)
                }

                // If the server returns a path (e.g. "\/jwglxt\/templete\/scorePrint\/\/sign_...pdf#成功")
                val resString = String(bodyBytes, Charsets.UTF_8).trim()
                if (resString.contains(".pdf")) {
                    var remoteFilePath = ""
                    if (resString.startsWith("{")) {
                        try {
                            val jsonObj = org.json.JSONObject(resString)
                            remoteFilePath = jsonObj.optString("filePath", jsonObj.optString("url", ""))
                        } catch (_: Exception) {}
                    }
                    if (remoteFilePath.isEmpty()) {
                        val clean = resString.trim('"', '\'', ' ', '\r', '\n')
                        val part = clean.split("#")[0].replace("\\/", "/")
                        if (part.contains(".pdf")) {
                            remoteFilePath = part
                        }
                    }

                    if (remoteFilePath.isNotEmpty()) {
                        val normalizedPath = if (remoteFilePath.startsWith("/")) remoteFilePath else "/$remoteFilePath"
                        val fullUrl = when {
                            remoteFilePath.startsWith("https://") -> remoteFilePath
                            remoteFilePath.startsWith("http://") -> "https://" + remoteFilePath.removePrefix("http://")
                            else -> "https://jwgl.usst.edu.cn$normalizedPath"
                        }
                        Log.d(TAG, "Fetching official generated PDF from server...")
                        kotlinx.coroutines.delay(800) // Allow server report compiler to finish writing file
                        val getReq = Request.Builder()
                            .url(fullUrl)
                            .header("User-Agent", USER_AGENT)
                            .header("Referer", referer)
                            .build()
                        val getResp = client.newCall(getReq).execute()
                        val pdfBytes = getResp.body?.bytes()
                        if (pdfBytes != null && pdfBytes.size > 1000 && pdfBytes[0] == '%'.code.toByte() && pdfBytes[1] == 'P'.code.toByte()) {
                            destinationFile.outputStream().use { it.write(pdfBytes) }
                            Log.d(TAG, "Successfully downloaded official USST PDF (${pdfBytes.size} bytes)")
                            return@withContext Result.success(destinationFile)
                        } else {
                            Log.w(TAG, "Official PDF fetch returned non-PDF or empty: size=${pdfBytes?.size}")
                        }
                    }
                }
            }

            // 官方证明类文档必须由学校教务系统权威生成并返回；未成功获取时严禁在客户端本地伪造生成
            val errorMsg = when (docType) {
                cn.edu.usst.jwgl.data.model.GradeDocumentType.RANKING_CERTIFICATE -> "教务系统暂未生成您的专业排名证明或当前不在开放期"
                cn.edu.usst.jwgl.data.model.GradeDocumentType.ENGLISH_TRANSCRIPT -> "教务系统暂未生成官方盖章版英文成绩单或当前不在开放期"
                else -> "教务系统暂未生成官方证明文件或当前不在开放期，请确保在校园网环境下重试"
            }
            Result.failure(java.io.IOException(errorMsg))
        } catch (e: Exception) {
            Log.e(TAG, "Error downloading grade document", e)
            Result.failure(e)
        }
    }
}

