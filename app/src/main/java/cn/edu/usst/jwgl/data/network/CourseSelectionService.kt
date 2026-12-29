package cn.edu.usst.jwgl.data.network

import android.content.Context
import android.util.Log
import cn.edu.usst.jwgl.data.model.SelectedCourseItem
import cn.edu.usst.jwgl.data.model.SelectionCategoryTab
import cn.edu.usst.jwgl.data.model.SelectionContext
import cn.edu.usst.jwgl.data.model.SelectionCourse
import cn.edu.usst.jwgl.data.model.SelectionFilterOption
import cn.edu.usst.jwgl.data.model.SelectionOperationResult
import cn.edu.usst.jwgl.data.model.TeachingClass
import cn.edu.usst.jwgl.util.SelectionScheduleFormatter
import cn.edu.usst.jwgl.util.SemesterHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

object CourseSelectionService {
    private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

    private const val TAG = "CourseSelectionService"

    // 全局教学班缓存 (courseUniqueId -> List<TeachingClass>)
    private val classCache = ConcurrentHashMap<String, List<TeachingClass>>()

    // 教学班ID -> 真实教学班名称(jxbmc)映射缓存（正方展开教学班接口常缺失 jxbmc，但外层 PartDisplay 会下发）
    private val jxbNameCache = ConcurrentHashMap<String, String>()

    fun cacheJxbName(jxbId: String, jxbmc: String) {
        val id = jxbId.trim()
        val name = jxbmc.trim()
        if (id.isNotEmpty() && name.isNotEmpty()) {
            jxbNameCache[id] = name
        }
    }

    fun getCachedJxbName(jxbId: String): String = jxbNameCache[jxbId.trim()].orEmpty()

    fun getCachedClasses(courseUniqueId: String): List<TeachingClass>? = classCache[courseUniqueId]

    fun cacheClasses(courseUniqueId: String, classes: List<TeachingClass>) {
        classCache[courseUniqueId] = classes
    }

    fun clearClassesCache() {
        classCache.clear()
    }

    fun removeCachedClasses(courseUniqueId: String) {
        classCache.remove(courseUniqueId)
    }
    private const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
    private const val GNMKDM = "N253512"

    private const val INDEX_URL = "https://jwgl.usst.edu.cn/jwglxt/xsxk/zzxkyzb_cxZzxkYzbIndex.html?gnmkdm=$GNMKDM&layout=default"
    private const val DISPLAY_URL = "https://jwgl.usst.edu.cn/jwglxt/xsxk/zzxkyzb_cxZzxkYzbDisplay.html?gnmkdm=$GNMKDM"
    private const val LIST_URL = "https://jwgl.usst.edu.cn/jwglxt/xsxk/zzxkyzb_cxZzxkYzbPartDisplay.html?gnmkdm=$GNMKDM"
    private const val JXB_URL = "https://jwgl.usst.edu.cn/jwglxt/xsxk/zzxkyzbjk_cxJxbWithKchZzxkYzb.html?gnmkdm=$GNMKDM"
    private const val SELECT_URL = "https://jwgl.usst.edu.cn/jwglxt/xsxk/zzxkyzbjk_xkBcZyZzxkYzb.html?gnmkdm=$GNMKDM"
    private const val DROP_URL = "https://jwgl.usst.edu.cn/jwglxt/xsxk/zzxkyzb_tuikBcZzxkYzb.html?gnmkdm=$GNMKDM"
    private const val CHOOSED_URL = "https://jwgl.usst.edu.cn/jwglxt/xsxk/zzxkyzb_cxZzxkYzbChoosedDisplay.html?gnmkdm=$GNMKDM"

    // 精确正方教务字段白名单（避免多余隐藏字段触发防火墙安全拦截）
    private val COMMON_KEYS = "rwlx xklc xkly bklx_id sfkkjyxdxnxq kzkcgs xqh_id jg_id njdm_id zyh_id zyfx_id bh_id xbm xslbdm mzm xz ccdm xsbj gnjkxdnj sfkknj sfkkzy kzybkxy sfznkx zdkxms sfkxq sfkcfx kkbk kkbkdj bklbkcj xkxnm xkxqm kklxdm bbhzxjxb zxgbxkkg rlkz".split(" ")
    private val LIST_KEYS = COMMON_KEYS + "njdm_id_1 zyh_id_1 njdm_id_xs zyh_id_xs bjgkczxbbjwcx bhbcyxkjxb sfkgbcx sfrxtgkcxd tykczgxdcs xkzgbj jxbzb zh kspage jspage".split(" ")
    private val SECTION_KEYS = COMMON_KEYS + "kch_id bhbcyxkjxb jxbzcxskg xkxskcgskg cxbj fxbj cxcykclxxskg rlzlkz txbsfrl cdrlkz".split(" ")
    private val SELECTION_KEYS = "jxb_ids kch_id kcmc rwlx rlkz cdrlkz rlzlkz sxbj xxkbj qz cxbj njdm_id zyh_id kklxdm xklc xkxnm xkxqm jcxx_id xkly sfkxq".split(" ")
    private val SELECTED_KEYS = "xkxnm xkxqm xqh_id jg_id njdm_id zyh_id zyfx_id bh_id xz ccdm xkly".split(" ")

    private val indexWarmMutex = Mutex()
    @Volatile
    private var lastIndexWarmMs: Long = 0L

    private val SESSION_EXPIRED_KEYWORDS = listOf(
        "会话超时",
        "会话已过期",
        "会话失效",
        "会话已失效",
        "登录超时",
        "登录已失效",
        "请重新登录",
        "您尚未登录",
        "用户未登录",
        "未登录或登录已超时",
        "session已过期",
        "session超时"
    )

    private val LOGIN_FORM_ACTION_REGEX = Regex(
        """<form[^>]+login_slogin|action\s*=\s*["'][^"']*login_slogin""",
        RegexOption.IGNORE_CASE
    )

    internal fun isSessionExpiredResponse(respCode: Int, finalUrl: String, body: String): Boolean {
        if (respCode == 901 || respCode == 401 || respCode == 403) return true
        if (finalUrl.contains("authserver", ignoreCase = true) ||
            finalUrl.contains("/cas/login", ignoreCase = true) ||
            finalUrl.contains("login_slogin", ignoreCase = true)
        ) {
            return true
        }
        val hasValidSelectionContent = body.contains("name=\"xkxnm\"") ||
            body.contains("id=\"xkxnm\"") ||
            body.contains("name=\"xkkz_id\"") ||
            body.contains("id=\"xkkz_id\"") ||
            body.contains("queryCourse(") ||
            body.contains("\"tmpList\"") ||
            body.contains("\"jxb_id\"") ||
            body.contains("\"do_jxb_id\"") ||
            body.contains("\"kch_id\"")
        if (hasValidSelectionContent) {
            return false
        }
        if (body.contains("userNamePasswordLogin") ||
            body.contains("统一身份认证") ||
            LOGIN_FORM_ACTION_REGEX.containsMatchIn(body) ||
            (body.length < 4_000 && body.contains("login_slogin", ignoreCase = true))
        ) {
            return true
        }
        val lower = body.lowercase()
        val hasKeyword = SESSION_EXPIRED_KEYWORDS.any { lower.contains(it) }
        return hasKeyword && (body.length < 4_000 || (!lower.contains("zzxkyzb") && !lower.contains("xsxk")))
    }

    /**
     * 选课会话掉线恢复：强制走轻量化两段式续签（绕过 5s 复用窗口），并按需回访 INDEX_URL 激活服务端 xsxk 会话态。
     */
    suspend fun recoverSelectionSession(context: Context?, warmIndex: Boolean = true): Boolean {
        if (context == null) return false
        val refreshed = JwglClient.refreshSelectionSession(context, forceRefresh = true)
        if (!refreshed) return false
        if (!warmIndex) return true
        return warmSelectionIndexSession()
    }

    private suspend fun warmSelectionIndexSession(): Boolean = indexWarmMutex.withLock {
        val loginMs = JwglClient.getLastLoginSuccessMs()
        if (lastIndexWarmMs > 0L && lastIndexWarmMs >= loginMs) {
            return@withLock true
        }
        return@withLock try {
            val startMs = System.currentTimeMillis()
            val req = Request.Builder()
                .url(INDEX_URL)
                .header("User-Agent", USER_AGENT)
                .header("Referer", "https://jwgl.usst.edu.cn/jwglxt/xtgl/index_initMenu.html")
                .get()
                .build()
            val (code, ok, url, html) = JwglClient.selectionClient.newCall(req).execute().use { resp ->
                Quad(resp.code, resp.isSuccessful, resp.request.url.toString(), resp.body?.string() ?: "")
            }
            val costMs = System.currentTimeMillis() - startMs
            if (ok && !isSessionExpiredResponse(code, url, html) && html.isNotBlank()) {
                lastIndexWarmMs = System.currentTimeMillis()
                cn.edu.usst.jwgl.util.SelectionDiagnosticLogger.record("SESSION", "INDEX_URL 重激活成功 code=$code costMs=$costMs")
                true
            } else {
                cn.edu.usst.jwgl.util.SelectionDiagnosticLogger.record("SESSION_FAIL", "INDEX_URL 重激活失败 code=$code costMs=$costMs len=${html.length}")
                Log.w(TAG, "warmSelectionIndexSession failed: code=$code, url=$url, len=${html.length}")
                false
            }
        } catch (e: Exception) {
            cn.edu.usst.jwgl.util.SelectionDiagnosticLogger.record("SESSION_FAIL", "INDEX_URL 重激活异常 err=${e.message}")
            Log.w(TAG, "warmSelectionIndexSession error: ${e.message}")
            false
        }
    }

    private suspend fun executeWithSessionRecovery(
        req: Request,
        context: Context?,
        warmIndexOnRecover: Boolean = true,
        stillOwner: () -> Boolean = { true }
    ): Quad<Int, Boolean, String, String> {
        check(stillOwner()) { "账号已变更，已停止提交" }
        val first = JwglClient.selectionClient.newCall(req).execute().use { resp ->
            Quad(resp.code, resp.isSuccessful, resp.request.url.toString(), resp.body?.string() ?: "")
        }
        if (context != null &&
            isSessionExpiredResponse(first.first, first.third, first.fourth)
        ) {
            val path = req.url.encodedPath.substringAfterLast('/')
            cn.edu.usst.jwgl.util.SelectionDiagnosticLogger.record(
                context, "SESSION_DROP", "检测到掉登录 path=$path code=${first.first}，触发自动续签"
            )
            if (stillOwner() && recoverSelectionSession(context, warmIndex = warmIndexOnRecover) && stillOwner()) {
                return JwglClient.selectionClient.newCall(req).execute().use { resp ->
                    Quad(resp.code, resp.isSuccessful, resp.request.url.toString(), resp.body?.string() ?: "")
                }
            }
        }
        return first
    }

    /**
     * 加载选课入口，解析可用分类标签与控制参数
     */
    suspend fun fetchSelectionContext(context: Context? = null): Result<SelectionContext> = withContext(Dispatchers.IO) {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) {
            return@withContext Result.success(cn.edu.usst.jwgl.data.demo.DemoModeManager.demoSelectionContext())
        }
        try {
            if (context != null && !JwglClient.ensureSelectionSessionMatchesActiveAccount(context)) {
                return@withContext Result.failure(IOException("登录已失效，请重新登录教务系统"))
            }
            val req = Request.Builder()
                .url(INDEX_URL)
                .header("User-Agent", USER_AGENT)
                .header("Referer", "https://jwgl.usst.edu.cn/jwglxt/xtgl/index_initMenu.html")
                .get()
                .build()

            val (respCode, isSuccessful, finalUrl, html) = executeWithSessionRecovery(
                req = req,
                context = context,
                warmIndexOnRecover = false
            )

            if (isSessionExpiredResponse(respCode, finalUrl, html)) {
                return@withContext Result.failure(IOException("登录已失效，请重新登录教务系统"))
            }
            if (respCode == 429 || respCode >= 500) {
                return@withContext Result.failure(IOException("教务选课入口繁忙 (HTTP $respCode)"))
            }
            if (!isSuccessful) {
                return@withContext Result.failure(IOException("教务选课入口响应异常 (HTTP $respCode)"))
            }
            if (html.isBlank()) {
                return@withContext Result.failure(IOException("教务选课入口返回空响应"))
            }
            lastIndexWarmMs = System.currentTimeMillis()

            val doc = Jsoup.parse(html)
            val indexParams = mutableMapOf<String, String>()
            doc.select("input[type=hidden]").forEach { elem ->
                val name = elem.attr("name").ifEmpty { elem.id() }
                if (name.isNotEmpty()) {
                    indexParams[name] = elem.`val`()
                }
            }

            Log.d(TAG, "fetchSelectionContext indexParams: $indexParams")
            val choosedMatches = Regex("""[a-zA-Z0-9_/]+[cC]hoosed[a-zA-Z0-9_/.]*""").findAll(html).map { it.value }.toList()
            Log.d(TAG, "Choosed regex matches in INDEX_URL: $choosedMatches")
            doc.select("a, button, li").forEach { elem ->
                if (elem.text().contains("已选") || elem.attr("onclick").contains("Choosed") || elem.attr("onclick").contains("choosed")) {
                    Log.d(TAG, "Found element related to chosen: tag=${elem.tagName()}, text=${elem.text()}, onclick=${elem.attr("onclick")}, href=${elem.attr("href")}")
                }
            }

            val (curXnm, curXqm) = SemesterHelper.getCurrentSemester()
            val xkxnm = indexParams["xkxnm"]?.takeIf { it.isNotBlank() } ?: curXnm
            val xkxqm = indexParams["xkxqm"]?.takeIf { it.isNotBlank() } ?: curXqm

            // 解析 queryCourse 标签（兼容空参数 ''、双引号、4~6 参数及未带 onclick 的首 Tab）
            val categories = parseCategoryTabsFromHtml(html, indexParams, doc)
            Log.d(TAG, "Parsed category tabs: ${categories.map { "${it.id}:${it.name}(xkkz=${it.xkkzId})" }}")

            // 解析选课轮次与起止时间
            var roundName = indexParams["xklcmc"].orEmpty()
            if (roundName.isEmpty()) {
                val lc = indexParams["xklc"].orEmpty()
                if (lc.isNotEmpty()) {
                    roundName = if (lc.contains("轮")) lc else "第${lc}轮选课"
                }
            }

            var timeRange = indexParams["qzsj"].orEmpty()
            if (timeRange.isEmpty() && indexParams.containsKey("kssj") && indexParams.containsKey("jssj")) {
                timeRange = "${indexParams["kssj"]} ~ ${indexParams["jssj"]}"
            }

            // 从页面文本或 alert/notice 提示栏抓取轮次和起止时间
            val noticeText = doc.select(".alert, .notice-con, .panel-body, .panel-heading, #msg, .col-md-12, .col-sm-12").text()
            Log.d(TAG, "fetchSelectionContext noticeText: $noticeText")
            if (roundName.isEmpty()) {
                val roundMatch = Regex("""(第[0-9一二三四1-4]轮[^\s，,、；;（(]*)""").find(noticeText)
                if (roundMatch != null) {
                    roundName = roundMatch.groupValues[1]
                }
            }
            if (timeRange.isEmpty()) {
                val timeMatch = Regex("""(\d{4}[-/]\d{1,2}[-/]\d{1,2}(?:\s+\d{1,2}:\d{2}(?::\d{2})?)?\s*(?:至|~|-)\s*\d{4}[-/]\d{1,2}[-/]\d{1,2}(?:\s+\d{1,2}:\d{2}(?::\d{2})?)?)""").find(noticeText)
                if (timeMatch != null) {
                    timeRange = timeMatch.groupValues[1]
                }
            }

            val (indexColleges, indexAffs) = parseOfficialFilterOptions(html)
            val selCtx = SelectionContext(
                xkxnm = xkxnm,
                xkxqm = xkxqm,
                roundName = roundName,
                timeRange = timeRange,
                indexParams = indexParams,
                categories = categories,
                collegeOptions = indexColleges,
                affiliationOptions = indexAffs
            )
            if (categories.isNotEmpty() && (selCtx.timeRange.isBlank() || selCtx.roundName.isBlank())) {
                runCatching { loadCategoryDisplay(categories.first(), selCtx, context) }
            }
            Log.d(
                TAG,
                "Parsed selection context: xkxnm=$xkxnm, xkxqm=$xkxqm, round=${selCtx.roundName}, timeRange=${selCtx.timeRange}, categories=${categories.size}, colleges=${selCtx.collegeOptions.size}, affs=${selCtx.affiliationOptions.size}"
            )
            Result.success(selCtx)
        } catch (e: Exception) {
            Log.e(TAG, "fetchSelectionContext failed", e)
            Result.failure(e)
        }
    }

    internal fun parseCategoryTabsFromHtml(
        html: String,
        indexParams: Map<String, String>,
        parsedDoc: org.jsoup.nodes.Document? = null
    ): List<SelectionCategoryTab> {
        val doc = parsedDoc ?: Jsoup.parse(html)
        val callBlockRegex = Regex("""queryCourse\s*\(\s*this\s*,([^)]*)\)""")
        val argLiteralRegex = Regex("""['"]([^'"]*)['"]""")

        fun extractArgs(rawCallSource: String): List<String>? {
            val callMatch = callBlockRegex.find(rawCallSource) ?: return null
            val args = argLiteralRegex.findAll(callMatch.groupValues[1])
                .map { it.groupValues[1].trim() }
                .toList()
            return args.takeIf { it.size >= 2 && it[0].isNotEmpty() }
        }

        fun defaultTabName(kklxdm: String): String = when (kklxdm) {
            "01" -> "学科基础专业课程"
            "10" -> "通识课程"
            "05" -> "体育分项"
            "06" -> "主修课程"
            "09" -> "特殊课程"
            else -> "选课分类 $kklxdm"
        }

        val fallbackNj = indexParams["njdm_id"].orEmpty().ifEmpty { indexParams["firstNjdmId"].orEmpty() }
        val fallbackZy = indexParams["zyh_id"].orEmpty().ifEmpty { indexParams["firstZyhId"].orEmpty() }

        val categories = mutableListOf<SelectionCategoryTab>()
        val tabTitleByKey = mutableMapOf<String, String>()

        fun addTabIfAbsent(args: List<String>, explicitTitle: String = "") {
            val kklxdm = args[0]
            val xkkzId = args[1]
            val njdmId = args.getOrNull(2).orEmpty().ifEmpty { fallbackNj }
            val zyhId = args.getOrNull(3).orEmpty().ifEmpty { fallbackZy }
            val xkkzXh = args.getOrNull(4).orEmpty()
            val key = "$kklxdm|$xkkzId"
            if (explicitTitle.isNotEmpty()) {
                tabTitleByKey[key] = explicitTitle
                tabTitleByKey.putIfAbsent(kklxdm, explicitTitle)
            }
            val exists = categories.any { existing ->
                existing.id == kklxdm &&
                    (existing.xkkzId == xkkzId || existing.xkkzId.isEmpty() || xkkzId.isEmpty())
            }
            if (!exists) {
                val name = explicitTitle.ifEmpty {
                    tabTitleByKey[key]
                        ?: tabTitleByKey[kklxdm]
                        ?: if (kklxdm == indexParams["firstKklxdm"]) indexParams["firstKklxmc"].orEmpty() else ""
                }.ifEmpty { defaultTabName(kklxdm) }
                categories.add(
                    SelectionCategoryTab(
                        id = kklxdm,
                        name = name,
                        xkkzId = xkkzId,
                        xkkzXh = xkkzXh,
                        grade = njdmId,
                        major = zyhId
                    )
                )
            }
        }

        // 1. 先按 DOM 顺序解析所有带 onclick*="queryCourse" 的元素（自动解码 HTML 实体并拿到准确标签文字）
        doc.select("[onclick*=queryCourse]").forEach { elem ->
            val args = extractArgs(elem.attr("onclick")) ?: return@forEach
            val title = elem.text().trim()
            addTabIfAbsent(args, title)
        }

        // 2. 再扫描原始 HTML 兜底任何写在 <script> 内的 queryCourse(this, ...)
        callBlockRegex.findAll(html).forEach { match ->
            val args = argLiteralRegex.findAll(match.groupValues[1])
                .map { it.groupValues[1].trim() }
                .toList()
            if (args.size >= 2 && args[0].isNotEmpty()) {
                addTabIfAbsent(args)
            }
        }

        // 3. 确保 firstKklxdm 即使在部分皮肤下未渲染 onclick 也不会丢失（插到首位）
        val firstId = indexParams["firstKklxdm"].orEmpty().trim()
        if (firstId.isNotEmpty()) {
            val firstXkkzId = indexParams["firstXkkzId"].orEmpty().trim()
            val alreadyHasFirst = categories.any {
                it.id == firstId && (it.xkkzId == firstXkkzId || it.xkkzId.isEmpty() || firstXkkzId.isEmpty())
            }
            if (!alreadyHasFirst) {
                val firstName = indexParams["firstKklxmc"].orEmpty().trim().ifEmpty { defaultTabName(firstId) }
                val firstXkkzXh = indexParams["firstXkkzXh"].orEmpty().trim()
                val firstNj = indexParams["firstNjdmId"].orEmpty().trim().ifEmpty { fallbackNj }
                val firstZy = indexParams["firstZyhId"].orEmpty().trim().ifEmpty { fallbackZy }
                categories.add(
                    0,
                    SelectionCategoryTab(
                        id = firstId,
                        name = firstName,
                        xkkzId = firstXkkzId,
                        xkkzXh = firstXkkzXh,
                        grade = firstNj,
                        major = firstZy
                    )
                )
            }
        }

        return categories
    }

    /**
     * 加载并缓存分类对应的 Display 隐藏字段
     */
    suspend fun loadCategoryDisplay(
        tab: SelectionCategoryTab,
        selectionContext: SelectionContext,
        context: Context? = null
    ): Result<Unit> = withContext(Dispatchers.IO) {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) {
            return@withContext Result.success(Unit)
        }
        if (tab.displayParams.isNotEmpty()) {
            return@withContext Result.success(Unit)
        }
        try {
            val formBuilder = FormBody.Builder()
                .add("xkkz_id", tab.xkkzId)
                .add("xszxzt", selectionContext.indexParams["xszxzt"] ?: "1")
                .add("kspage", "0")
                .add("jspage", "0")
                .add("kklxdm", tab.id)
                .add("njdm_id", tab.grade)
                .add("zyh_id", tab.major)

            val req = Request.Builder()
                .url(DISPLAY_URL)
                .header("User-Agent", USER_AGENT)
                .header("X-Requested-With", "XMLHttpRequest")
                .header("Referer", INDEX_URL)
                .post(formBuilder.build())
                .build()

            val (respCode, isSuccessful, finalUrl, html) = executeWithSessionRecovery(req, context, warmIndexOnRecover = true)
            if (isSessionExpiredResponse(respCode, finalUrl, html)) {
                return@withContext Result.failure(IOException("教务会话已失效，请重新登录"))
            }
            if (!isSuccessful) {
                return@withContext Result.failure(IOException("加载选课分类参数失败 (HTTP $respCode)"))
            }
            if (html.isBlank()) {
                return@withContext Result.failure(IOException("选课分类参数返回空响应"))
            }

            val doc = Jsoup.parse(html)
            doc.select("input[type=hidden]").forEach { elem ->
                val name = elem.attr("name").ifEmpty { elem.id() }
                if (name.isNotEmpty()) {
                    tab.displayParams[name] = elem.`val`()
                }
            }
            Log.d(TAG, "Loaded display params for tab ${tab.id}: ${tab.displayParams.size} fields: ${tab.displayParams}")

            // Log all select dropdowns in DISPLAY_URL & extract college / affiliation filter options
            doc.select("select").forEach { sel ->
                val selName = sel.attr("name").ifEmpty { sel.id() }
                val options = sel.select("option").map { "${it.`val`()}:${it.text()}" }
                Log.d(TAG, "DISPLAY_URL select [$selName]: $options")
            }

            val (displayColleges, displayAffs) = parseOfficialFilterOptions(html)
            if (displayColleges.size > selectionContext.collegeOptions.size) {
                selectionContext.collegeOptions = displayColleges
            }
            if (displayAffs.size > selectionContext.affiliationOptions.size) {
                selectionContext.affiliationOptions = displayAffs
            }

            if (selectionContext.roundName.isEmpty()) {
                val lc = tab.displayParams["xklcmc"]?.ifEmpty { null }
                    ?: tab.displayParams["xklc"]?.let { if (it.contains("轮")) it else "第${it}轮选课" }
                if (!lc.isNullOrEmpty()) {
                    selectionContext.roundName = lc
                }
            }
            val kssj = tab.displayParams["xkkssj"] ?: tab.displayParams["kssj"] ?: ""
            val jssj = tab.displayParams["xkjssj"] ?: tab.displayParams["jssj"] ?: ""
            if (kssj.isNotEmpty() && jssj.isNotEmpty()) {
                val start = if (kssj.length >= 16) kssj.substring(0, 16) else kssj
                val end = if (jssj.length >= 16) jssj.substring(0, 16) else jssj
                selectionContext.timeRange = "$start - $end"
            }
            Result.success(Unit)
        } catch (e: Exception) {
            Log.e(TAG, "loadCategoryDisplay failed for tab ${tab.id}", e)
            Result.failure(e)
        }
    }

    /**
     * 解析正方选课页面（INDEX / DISPLAY）中的高级筛选标签（开课学院与课程归属）
     */
    internal fun parseOfficialFilterOptions(html: String): Pair<List<SelectionFilterOption>, List<SelectionFilterOption>> {
        if (html.isBlank()) return emptyList<SelectionFilterOption>() to emptyList()
        val doc = Jsoup.parse(html)
        val colleges = linkedMapOf<String, SelectionFilterOption>()
        val affiliations = linkedMapOf<String, SelectionFilterOption>()

        val skipLabels = setOf("全部", "不限", "更多", "收起", "选择", "请选择", "全部学院", "全部归属")

        fun extractOption(elem: org.jsoup.nodes.Element, prefixToStrip: String): SelectionFilterOption? {
            val rawName = elem.text().replace(Regex("\\s+"), " ").trim()
            if (rawName.isEmpty() || rawName in skipLabels || rawName.startsWith("更多") || rawName.startsWith("收起")) {
                return null
            }
            val onclick = elem.attr("onclick")
            val onclickCode = Regex("""['"]([^'"]+)['"]""").findAll(onclick)
                .map { it.groupValues[1].trim() }
                .firstOrNull { it.isNotEmpty() && it != rawName }
                .orEmpty()
            val rawCode = elem.attr("data-value")
                .ifBlank { elem.attr("value") }
                .ifBlank { elem.attr("data-dm") }
                .ifBlank { elem.attr("dm") }
                .ifBlank { elem.attr("data-id") }
                .ifBlank {
                    val idVal = elem.id().trim()
                    if (idVal.startsWith(prefixToStrip)) idVal.removePrefix(prefixToStrip) else idVal
                }
                .ifBlank { onclickCode }
                .ifBlank { rawName }
            return SelectionFilterOption(code = rawCode.trim(), name = rawName)
        }

        fun addCollege(opt: SelectionFilterOption?) {
            if (opt != null && !colleges.containsKey(opt.name)) {
                colleges[opt.name] = opt
            }
        }

        fun addAffiliation(opt: SelectionFilterOption?) {
            if (opt != null && !affiliations.containsKey(opt.name)) {
                affiliations[opt.name] = opt
            }
        }

        // 1. 常见正方筛选锚点：a[name="kkxy_list"] / ul[id*="kkxy"] a / select[name*="kkxy"]
        doc.select("a[name='kkxy_list'], a[name='xy_list'], ul[id*='kkxy'] a, ul[id*='xy_list'] a, div[id*='kkxy'] a").forEach { a ->
            addCollege(extractOption(a, "kkxy_list_"))
        }
        doc.select("select[name*='kkxy'] option, select[name*='jg_id'] option, select[id*='kkxy'] option").forEach { opt ->
            val label = opt.text().trim()
            val v = opt.`val`().trim()
            if (label.isNotEmpty() && label !in skipLabels && !label.startsWith("---")) {
                addCollege(SelectionFilterOption(code = v.ifBlank { label }, name = label))
            }
        }

        doc.select("a[name='kcgs_list'], ul[id*='kcgs'] a, div[id*='kcgs'] a").forEach { a ->
            addAffiliation(extractOption(a, "kcgs_list_"))
        }
        doc.select("select[name*='kcgs'] option, select[id*='kcgs'] option").forEach { opt ->
            val label = opt.text().trim()
            val v = opt.`val`().trim()
            if (label.isNotEmpty() && label !in skipLabels && !label.startsWith("---")) {
                addAffiliation(SelectionFilterOption(code = v.ifBlank { label }, name = label))
            }
        }

        // 2. 按筛选行标题语义兜底提取（兼容“开课学院：”、“课程归属：”所在容器）
        doc.select(".search-item, tr, .tj-row, .form-group, dl").forEach { row ->
            val ownText = row.select("th, dt, label, .title, span, strong").firstOrNull()?.text().orEmpty().trim()
            when {
                ownText.contains("开课学院") || ownText == "学院" || ownText == "学院：" -> {
                    row.select("a").forEach { a -> addCollege(extractOption(a, "kkxy_list_")) }
                }
                ownText.contains("课程归属") || ownText == "归属" || ownText == "归属：" -> {
                    row.select("a").forEach { a -> addAffiliation(extractOption(a, "kcgs_list_")) }
                }
            }
        }

        return colleges.values.toList() to affiliations.values.toList()
    }

    /**
     * 检索课程列表（支持关键词搜索、分页、可选开课学院与课程归属参数）
     */
    suspend fun queryCourses(
        tab: SelectionCategoryTab,
        selectionContext: SelectionContext,
        keyword: String = "",
        page: Int = 1,
        pageSize: Int = 15,
        context: Context? = null,
        kkxyCode: String = "",
        kcgsCode: String = ""
    ): Result<List<SelectionCourse>> = withContext(Dispatchers.IO) {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) {
            val all = cn.edu.usst.jwgl.data.demo.DemoModeManager.demoSelectionCourses(tab.id)
            val kw = keyword.trim()
            val filtered = if (kw.isEmpty()) all else all.filter {
                it.courseName.contains(kw, ignoreCase = true) ||
                    it.courseId.contains(kw, ignoreCase = true)
            }
            return@withContext Result.success(filtered)
        }
        try {
            val displayRes = loadCategoryDisplay(tab, selectionContext, context)
            if (tab.displayParams.isEmpty() && displayRes.isFailure) {
                return@withContext Result.failure(
                    displayRes.exceptionOrNull() ?: IOException("加载选课分类参数失败")
                )
            }

            val source = mutableMapOf<String, String>()
            source.putAll(selectionContext.indexParams)
            source.putAll(tab.displayParams)
            source["kklxdm"] = tab.id
            source["xkkz_id"] = tab.xkkzId
            source["xkkz_xh"] = tab.xkkzXh
            source["njdm_id"] = tab.grade
            source["zyh_id"] = tab.major
            if (source.containsKey("jg_id_1")) {
                source["jg_id"] = source["jg_id_1"].orEmpty()
            }

            val kspage = ((page - 1) * pageSize + 1).toString()
            val jspage = (page * pageSize).toString()
            source["kspage"] = kspage
            source["jspage"] = jspage
            source["xkkz_id"] = tab.xkkzId
            source["xkkz_xh"] = tab.xkkzXh
            if (keyword.isNotBlank()) {
                source["filter_list[0]"] = keyword.trim()
            }
            if (kkxyCode.isNotBlank()) {
                source["kkxy_list[0]"] = kkxyCode.trim()
            }
            if (kcgsCode.isNotBlank()) {
                source["kcgs_list[0]"] = kcgsCode.trim()
            }

            val formBuilder = FormBody.Builder()
            val keysToSubmit = linkedSetOf<String>()
            keysToSubmit.addAll(LIST_KEYS)
            keysToSubmit.add("xkkz_id")
            keysToSubmit.add("xkkz_xh")
            if (keyword.isNotBlank()) {
                keysToSubmit.add("filter_list[0]")
            }
            if (kkxyCode.isNotBlank()) {
                keysToSubmit.add("kkxy_list[0]")
            }
            if (kcgsCode.isNotBlank()) {
                keysToSubmit.add("kcgs_list[0]")
            }

            keysToSubmit.forEach { key ->
                val v = source[key]
                if (v != null) {
                    formBuilder.add(key, v)
                }
            }

            val form = formBuilder.build()
            Log.d(TAG, "queryCourses: tab=${tab.id}, page=$page, paramsCount=${form.size}")

            val req = Request.Builder()
                .url(LIST_URL)
                .header("User-Agent", USER_AGENT)
                .header("X-Requested-With", "XMLHttpRequest")
                .header("Referer", INDEX_URL)
                .post(form)
                .build()

            val startMs = System.currentTimeMillis()
            val (respCode, isSuccessful, finalUrl, jsonStr) = executeWithSessionRecovery(req, context, warmIndexOnRecover = true)
            val costMs = System.currentTimeMillis() - startMs
            Log.d(TAG, "queryCourses: code=$respCode, len=${jsonStr.length}, costMs=$costMs")

            if (isSessionExpiredResponse(respCode, finalUrl, jsonStr)) {
                return@withContext Result.failure(IOException("教务会话已失效，请重新登录"))
            }
            if (!isSuccessful) {
                return@withContext Result.failure(IOException("查询课程列表失败 (HTTP $respCode)"))
            }
            if (!jsonStr.trimStart().startsWith("{")) {
                Log.e(TAG, "Non-JSON response from PartDisplay: code=$respCode, len=${jsonStr.length}")
                return@withContext Result.failure(IOException("教务系统返回了非JSON响应，可能需要重新刷新入口"))
            }

            val jsonObj = JSONObject(jsonStr)
            val tmpList = jsonObj.optJSONArray("tmpList") ?: JSONArray()
            val result = mutableListOf<SelectionCourse>()

            for (i in 0 until tmpList.length()) {
                val item = tmpList.optJSONObject(i) ?: continue
                val rowJxbId = item.optString("jxb_id", "").trim()
                val rowJxbmc = item.optString("jxbmc", "").trim()
                if (rowJxbId.isNotEmpty() && rowJxbmc.isNotEmpty()) {
                    jxbNameCache[rowJxbId] = rowJxbmc
                }
                val courseId = item.optString("kch", "")
                val courseUniqueId = item.optString("kch_id", "")
                val courseName = item.optString("kcmc", "")
                val credit = item.optDouble("xf", 0.0)
                val hours = item.optString("rwzxs", "")
                val categoryCode = item.optString("kklxdm", tab.id)
                val rawType = item.optString("kkgsmc")
                    .ifEmpty { item.optString("kcxzmc") }
                    .ifEmpty { item.optString("kcxz") }
                    .ifEmpty { item.optString("kklxmc") }
                    .ifEmpty { item.optString("kclbmc") }
                    .ifEmpty { item.optString("kcgs") }
                    .ifEmpty { item.optString("kkgxmc") }

                val isGeneralTab = tab.id == "10" || tab.name.contains("通识")
                val isMajorTab = tab.id == "01" || tab.name.contains("学科") || tab.name.contains("专业")
                val isPeTab = tab.id == "05" || tab.name.contains("体育")

                val courseTypeName = when {
                    rawType.isNotEmpty() && rawType != "通识课程" && !rawType.contains("选课") -> rawType
                    isPeTab -> tab.name.ifBlank { "体育分项" }
                    isMajorTab -> {
                        // 在学科基础专业课程中，xxkbj == "0" 为学科基础课程（必修），xxkbj == "1" 为专业课程（选修）
                        if (item.optString("xxkbj") == "0") "学科基础课程" else "专业课程"
                    }
                    isGeneralTab -> {
                        val cachedAff = CourseCatalogService.getAffiliation(courseId, courseName)
                        if (cachedAff.isNotEmpty()) cachedAff
                        else {
                            val h = CourseCatalogService.heuristicAffiliation(courseId, courseName)
                            if (h.isNotEmpty()) h else "通识课程"
                        }
                    }
                    else -> "专业课程"
                }
                val selectedCount = item.optInt("yxzrs", 0)
                val isRetake = item.optString("cxbj", "0") == "1"
                val collegeName = item.optString("kkxymc")
                    .ifEmpty { item.optString("jgmc") }
                    .ifEmpty { item.optString("kkbm") }
                    .ifEmpty { item.optString("kkbmmc") }
                    .ifEmpty { item.optString("xy") }
                val rawAttr = item.optString("kcgsmc")
                    .ifEmpty { item.optString("kkgsmc") }
                    .ifEmpty { item.optString("kcgs") }
                    .trim()
                val attribution = when {
                    rawAttr.isNotEmpty() && !rawAttr.contains(",") && !rawAttr.contains("，") -> rawAttr
                    else -> CourseCatalogService.getAffiliation(courseId, courseName).ifBlank {
                        if (isPeTab) "通识-军体类" else ""
                    }
                }

                result.add(
                    SelectionCourse(
                        courseId = courseId,
                        courseUniqueId = courseUniqueId,
                        courseName = courseName,
                        credit = credit,
                        hours = hours,
                        categoryCode = categoryCode,
                        courseTypeName = courseTypeName,
                        selectedCount = selectedCount,
                        isRetake = isRetake,
                        collegeName = collegeName,
                        attribution = attribution
                    )
                )
            }

            val distinctResult = result.distinctBy { it.courseId.ifEmpty { it.courseUniqueId } }.toMutableList()

            // 如果是通识课程，自动向教务系统课程库查询权威的 kcgsmc（课程归属分类），如“创新思维与创业实践”、“全球视野与文明对话”等
            val isGeneralTab = tab.id == "10" || tab.name.contains("通识")
            if (isGeneralTab && context != null) {
                val coursesToFetch = distinctResult.filter { !CourseCatalogService.hasAuthoritativeAffiliation(it.courseId) }
                val fetchedDeptByCode = ConcurrentHashMap<String, String>()
                if (coursesToFetch.isNotEmpty()) {
                    coroutineScope {
                        coursesToFetch.chunked(8).forEach { batch ->
                            batch.map { c ->
                                async {
                                    try {
                                        val catRes = CourseCatalogService.queryCourses(context, courseCode = c.courseId)
                                        val match = catRes.getOrNull()?.firstOrNull { it.courseCode == c.courseId }
                                        if (match != null) {
                                            if (match.courseAffiliation.isNotEmpty()) {
                                                CourseCatalogService.cacheAffiliation(c.courseId, match.courseAffiliation, c.courseName, context)
                                            }
                                            if (match.department.isNotBlank()) {
                                                fetchedDeptByCode[c.courseId] = match.department.trim()
                                            }
                                        }
                                    } catch (e: Exception) {
                                        Log.w(TAG, "Failed to resolve affiliation for ${c.courseId}", e)
                                    }
                                }
                            }.awaitAll()
                        }
                    }
                    // 用最新获取的权威课程归属与开课学院更新列表项
                    for (idx in distinctResult.indices) {
                        val c = distinctResult[idx]
                        val aff = CourseCatalogService.getAffiliation(c.courseId, c.courseName)
                        val dept = fetchedDeptByCode[c.courseId].orEmpty()
                        val newType = if (aff.isNotEmpty()) aff else c.courseTypeName
                        val newAttr = if (aff.isNotEmpty()) aff else c.attribution
                        val newCollege = c.collegeName.ifBlank { dept }
                        if (newType != c.courseTypeName || newAttr != c.attribution || newCollege != c.collegeName) {
                            distinctResult[idx] = c.copy(
                                courseTypeName = newType,
                                attribution = newAttr,
                                collegeName = newCollege
                            )
                        }
                    }
                }
            }

            Log.d(TAG, "Queried courses for tab ${tab.id} (kw='$keyword', p=$page): ${distinctResult.size} distinct courses (from ${result.size} raw)")
            Result.success(distinctResult)
        } catch (e: Exception) {
            Log.e(TAG, "queryCourses failed", e)
            Result.failure(e)
        }
    }

    /**
     * 分页拉取某选课分类下的全部可见课程（避免单页截断遗漏通识/专业池）
     */
    suspend fun queryAllCoursesInTab(
        tab: SelectionCategoryTab,
        selectionContext: SelectionContext,
        pageSize: Int = 100,
        maxPages: Int = 10,
        context: Context? = null,
        kkxyCode: String = "",
        kcgsCode: String = "",
        keyword: String = ""
    ): Result<List<SelectionCourse>> = withContext(Dispatchers.IO) {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) {
            val all = cn.edu.usst.jwgl.data.demo.DemoModeManager.demoSelectionCourses(tab.id)
            val kw = keyword.trim()
            val filtered = if (kw.isEmpty()) all else all.filter {
                it.courseName.contains(kw, ignoreCase = true) ||
                    it.courseId.contains(kw, ignoreCase = true)
            }
            return@withContext Result.success(filtered)
        }
        val merged = linkedMapOf<String, SelectionCourse>()
        for (page in 1..maxPages) {
            val res = queryCourses(
                tab = tab,
                selectionContext = selectionContext,
                keyword = keyword,
                page = page,
                pageSize = pageSize,
                context = context,
                kkxyCode = kkxyCode,
                kcgsCode = kcgsCode
            )
            if (res.isFailure) {
                if (page == 1) return@withContext res
                break
            }
            val batch = res.getOrDefault(emptyList())
            if (batch.isEmpty()) break
            var added = 0
            for (c in batch) {
                val key = c.courseId.ifEmpty { c.courseUniqueId }
                if (key.isNotEmpty() && merged.putIfAbsent(key, c) == null) {
                    added++
                }
            }
            if (batch.size < pageSize || added == 0) break
        }
        Result.success(merged.values.toList())
    }

    /**
     * 查询指定课程的教学班列表及名额余量
     */
    suspend fun queryTeachingClasses(
        tab: SelectionCategoryTab,
        selectionContext: SelectionContext,
        course: SelectionCourse,
        context: Context? = null,
        forceRefresh: Boolean = false
    ): Result<List<TeachingClass>> = withContext(Dispatchers.IO) {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) {
            val list = cn.edu.usst.jwgl.data.demo.DemoModeManager.demoTeachingClasses(course.courseUniqueId)
            classCache[course.courseUniqueId] = list
            return@withContext Result.success(list)
        }
        if (!forceRefresh) {
            val cached = classCache[course.courseUniqueId]
            if (cached != null) {
                return@withContext Result.success(cached)
            }
        }
        try {
            val displayRes = loadCategoryDisplay(tab, selectionContext, context)
            if (tab.displayParams.isEmpty() && displayRes.isFailure) {
                return@withContext Result.failure(
                    displayRes.exceptionOrNull() ?: IOException("加载选课分类参数失败")
                )
            }

            val source = mutableMapOf<String, String>()
            source.putAll(selectionContext.indexParams)
            source.putAll(tab.displayParams)
            source["kklxdm"] = tab.id
            source["xkkz_id"] = tab.xkkzId
            source["xkkz_xh"] = tab.xkkzXh
            source["njdm_id"] = tab.grade
            source["zyh_id"] = tab.major
            if (source.containsKey("jg_id_1")) {
                source["jg_id"] = source["jg_id_1"].orEmpty()
            }

            val formBuilder = FormBody.Builder()
            SECTION_KEYS.forEach { key ->
                val v = source[key]
                if (!v.isNullOrEmpty()) {
                    formBuilder.add(key, v)
                }
            }
            formBuilder.add("kch_id", course.courseUniqueId)
            formBuilder.add("xkkz_id", tab.xkkzId)
            formBuilder.add("xkkz_xh", tab.xkkzXh)

            val req = Request.Builder()
                .url(JXB_URL)
                .header("User-Agent", USER_AGENT)
                .header("X-Requested-With", "XMLHttpRequest")
                .header("Referer", INDEX_URL)
                .post(formBuilder.build())
                .build()

            val (respCode, isSuccessful, finalUrl, respText) = executeWithSessionRecovery(req, context, warmIndexOnRecover = true)
            if (isSessionExpiredResponse(respCode, finalUrl, respText)) {
                return@withContext Result.failure(IOException("教务会话已失效，请重新登录"))
            }
            if (!isSuccessful) {
                return@withContext Result.failure(IOException("查询教学班繁忙 (HTTP $respCode)"))
            }
            val trimmedText = respText.trimStart()
            if (!trimmedText.startsWith("[") && !trimmedText.startsWith("{")) {
                return@withContext Result.failure(IOException("教学班列表返回非JSON响应 (HTTP $respCode)"))
            }

            val list = mutableListOf<TeachingClass>()
            if (trimmedText.startsWith("[")) {
                val jsonArr = JSONArray(trimmedText)
                for (i in 0 until jsonArr.length()) {
                    val item = jsonArr.optJSONObject(i) ?: continue
                    list.add(parseTeachingClass(item, course))
                }
            } else {
                val jsonObj = JSONObject(trimmedText)
                val jsonArr = jsonObj.optJSONArray("tmpList")
                    ?: jsonObj.optJSONArray("data")
                    ?: jsonObj.optJSONArray("jxbList")
                    ?: JSONArray()
                for (i in 0 until jsonArr.length()) {
                    val item = jsonArr.optJSONObject(i) ?: continue
                    list.add(parseTeachingClass(item, course))
                }
            }

            Log.d(TAG, "Queried ${list.size} classes for course ${course.courseId} (${course.courseName})")
            classCache[course.courseUniqueId] = list
            Result.success(list)
        } catch (e: Exception) {
            Log.e(TAG, "queryTeachingClasses failed", e)
            Result.failure(e)
        }
    }

    /**
     * 批量并发预拉取教学班信息（受限并发度 5）
     */
    suspend fun prefetchTeachingClasses(
        tab: SelectionCategoryTab,
        selectionContext: SelectionContext,
        courses: List<SelectionCourse>,
        context: Context? = null,
        onCourseFinished: ((SelectionCourse) -> Unit)? = null
    ) = withContext(Dispatchers.IO) {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) {
            for (course in courses) {
                if (!classCache.containsKey(course.courseUniqueId)) {
                    classCache[course.courseUniqueId] =
                        cn.edu.usst.jwgl.data.demo.DemoModeManager.demoTeachingClasses(course.courseUniqueId)
                    onCourseFinished?.invoke(course)
                }
            }
            return@withContext
        }
        val uncached = courses.filter { !classCache.containsKey(it.courseUniqueId) }
        if (uncached.isEmpty()) return@withContext
        val sem = Semaphore(5)
        coroutineScope {
            uncached.map { course ->
                async {
                    sem.withPermit {
                        try {
                            queryTeachingClasses(tab, selectionContext, course, context)
                        } catch (e: Exception) {
                            Log.w(TAG, "Prefetch classes error for ${course.courseId}", e)
                        }
                        onCourseFinished?.invoke(course)
                    }
                }
            }.awaitAll()
        }
    }

    internal fun parseTeachingClass(item: JSONObject, course: SelectionCourse): TeachingClass {
        Log.d(TAG, "TeachingClass raw JSON: $item")
        val jxbId = item.optString("jxb_id", "")
        val doJxbId = item.optString("do_jxb_id", jxbId)
        val rawClassName = item.optString("jxbmc", "")
            .ifEmpty { item.optString("bjmc", "") }
            .ifEmpty { item.optString("bj", "") }
            .ifEmpty { item.optString("fzmc", "") }
            .trim()
        val className = rawClassName.ifEmpty {
            if (jxbId.isNotBlank()) jxbNameCache[jxbId].orEmpty() else ""
        }
        if (jxbId.isNotBlank() && rawClassName.isNotEmpty()) {
            jxbNameCache[jxbId] = rawClassName
        }
        val rawJxbbh = item.optString("jxbbh", "").ifEmpty { item.optString("bh", "") }.trim()
        val jxbbh = rawJxbbh.ifEmpty {
            Regex("""[-_](\d{1,3})$""").find(className)?.groupValues?.get(1).orEmpty()
        }
        val teacherRaw = item.optString("jsxx", item.optString("jsxm", ""))
        val scheduleTime = SelectionScheduleFormatter.sanitizeScheduleTime(item.optString("sksj", ""))
        val location = SelectionScheduleFormatter.sanitizeLocation(item.optString("jxdd", ""))
        val campus = item.optString("xqumc", "")
        val capacity = item.optInt("jxbrl", 0)
        val selectedCount = item.optString("yxzrs").trim().toIntOrNull()?.takeIf { it >= 0 } ?: -1
        val remaining = if (capacity > 0 && selectedCount >= 0) (capacity - selectedCount).coerceAtLeast(0) else 0
        val credit = item.optDouble("xf", course.credit)
        val college = item.optString("kkxymc", "")
        val mode = item.optString("jxms", "")

        val czOper = item.optString("czOper", "")
        val isAlreadyChosen = czOper.contains("退选") || czOper.contains("tuik") ||
                item.optString("xkbj") == "1" || item.optString("sfyx") == "1" ||
                item.optString("isSlct") == "1"

        return TeachingClass(
            jxbId = jxbId,
            doJxbId = doJxbId,
            className = className,
            jxbbh = jxbbh,
            teacherInfo = teacherRaw,
            scheduleTime = scheduleTime,
            location = location,
            campus = campus,
            capacity = capacity,
            selectedCount = selectedCount,
            remainingCapacity = remaining,
            credit = credit,
            collegeName = college,
            teachingMode = mode,
            isChosenByStudent = isAlreadyChosen
        )
    }

    /**
     * 提交选课
     */
    suspend fun selectCourse(
        tab: SelectionCategoryTab,
        selectionContext: SelectionContext,
        course: SelectionCourse,
        section: TeachingClass,
        context: Context? = null,
        stillOwner: () -> Boolean = { true }
    ): Result<SelectionOperationResult> = withContext(Dispatchers.IO) {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) {
            return@withContext Result.success(
                SelectionOperationResult(
                    isSuccess = false,
                    message = "演示模式处于选课预览阶段，仅支持自主规划，不支持实盘选/退课"
                )
            )
        }
        try {
            val displayRes = loadCategoryDisplay(tab, selectionContext, context)
            if (tab.displayParams.isEmpty() && displayRes.isFailure) {
                return@withContext Result.failure(
                    displayRes.exceptionOrNull() ?: IOException("加载选课分类参数失败")
                )
            }

            val source = mutableMapOf<String, String>()
            source.putAll(selectionContext.indexParams)
            source.putAll(tab.displayParams)

            val formBuilder = FormBody.Builder()
            SELECTION_KEYS.forEach { key ->
                val v = source[key]
                if (!v.isNullOrEmpty()) {
                    formBuilder.add(key, v)
                }
            }

            formBuilder.add("jxb_ids", section.doJxbId)
            formBuilder.add("kch_id", course.courseUniqueId)
            formBuilder.add("kcmc", course.courseName)
            formBuilder.add("kklxdm", tab.id)
            formBuilder.add("qz", "0")
            formBuilder.add("xkkz_id", tab.xkkzId)
            formBuilder.add("xkkz_xh", tab.xkkzXh)

            val req = Request.Builder()
                .url(SELECT_URL)
                .header("User-Agent", USER_AGENT)
                .header("X-Requested-With", "XMLHttpRequest")
                .header("Referer", INDEX_URL)
                .post(formBuilder.build())
                .build()

            val startMs = System.currentTimeMillis()
            val (respCode, isSuccessful, finalUrl, body) = executeWithSessionRecovery(req, context, stillOwner = stillOwner)
            val costMs = System.currentTimeMillis() - startMs
            Log.d(TAG, "selectCourse: code=$respCode, len=${body.length}, costMs=$costMs")

            if (isSessionExpiredResponse(respCode, finalUrl, body)) {
                return@withContext Result.failure(IOException("教务会话已失效，请重新登录"))
            }
            if (!isSuccessful) {
                return@withContext Result.failure(IOException("选课提交繁忙 (HTTP $respCode)"))
            }
            if (body.trim().isEmpty()) {
                return@withContext Result.failure(IOException("选课接口返回空响应 (HTTP $respCode)"))
            }

            if (body.trimStart().startsWith("{")) {
                val json = JSONObject(body)
                val flag = json.optString("flag", "")
                val msg = json.optString("msg", json.optString("message", ""))
                cn.edu.usst.jwgl.util.SelectionDiagnosticLogger.record(
                    context,
                    "SUBMIT_HTTP",
                    "selectCourse 《${course.courseName}》(${course.courseId}) code=$respCode costMs=$costMs flag=$flag msg=${msg.take(60)}"
                )
                if (flag == "1") {
                    Result.success(SelectionOperationResult(true, "选课成功！", flag))
                } else {
                    val displayMsg = if (msg.isNotEmpty()) msg else if (flag == "-1") "名额已满或选课冲突" else "选课失败 (错误代码: $flag)"
                    Result.success(SelectionOperationResult(false, displayMsg, flag))
                }
            } else if (body.trim() == "1" || body.contains("\"flag\":\"1\"")) {
                Result.success(SelectionOperationResult(true, "选课成功！", "1"))
            } else {
                val doc = Jsoup.parse(body)
                val alert = doc.select(".alert, #msg, p").text().trim()
                Result.success(SelectionOperationResult(false, alert.ifEmpty { "选课异常，未获得成功确认" }))
            }
        } catch (e: Exception) {
            Log.e(TAG, "selectCourse failed", e)
            Result.failure(e)
        }
    }

    /**
     * 查询已选课程清单
     */
    /**
     * 查询已选课程清单
     */
    suspend fun querySelectedCourses(
        selectionContext: SelectionContext? = null,
        tab: SelectionCategoryTab? = null,
        context: Context? = null
    ): Result<List<SelectedCourseItem>> = withContext(Dispatchers.IO) {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) {
            return@withContext Result.success(cn.edu.usst.jwgl.data.demo.DemoModeManager.demoSelectedCourses())
        }
        try {
            val (curXnm, curXqm) = SemesterHelper.getCurrentSemester()
            val xkxnm = selectionContext?.xkxnm?.takeIf { it.isNotBlank() } ?: curXnm
            val xkxqm = selectionContext?.xkxqm?.takeIf { it.isNotBlank() } ?: curXqm

            val source = mutableMapOf<String, String>()
            if (selectionContext != null) {
                source.putAll(selectionContext.indexParams)
                selectionContext.categories.forEach { source.putAll(it.displayParams) }
            }
            tab?.let { source.putAll(it.displayParams) }

            val activeTab = tab ?: selectionContext?.categories?.firstOrNull()
            if (activeTab != null && selectionContext != null && activeTab.displayParams.isEmpty()) {
                loadCategoryDisplay(activeTab, selectionContext, context)
                source.putAll(activeTab.displayParams)
            }

            val formBuilder = FormBody.Builder()
            val sentKeys = mutableSetOf<String>()
            fun addParam(k: String, v: String) {
                if (v.isNotEmpty() && sentKeys.add(k)) {
                    formBuilder.add(k, v)
                }
            }

            addParam("xkxnm", xkxnm)
            addParam("xkxqm", xkxqm)

            SELECTED_KEYS.forEach { k ->
                val v = source[k]
                if (!v.isNullOrEmpty()) {
                    addParam(k, v)
                }
            }
            val jgId1 = source["jg_id_1"]
            if (!jgId1.isNullOrEmpty() && !sentKeys.contains("jg_id")) {
                addParam("jg_id", jgId1)
            }

            val form = formBuilder.build()
            Log.d(TAG, "querySelectedCourses: paramsCount=${form.size}")

            val req = Request.Builder()
                .url(CHOOSED_URL)
                .header("User-Agent", USER_AGENT)
                .header("X-Requested-With", "XMLHttpRequest")
                .header("Referer", INDEX_URL)
                .post(form)
                .build()

            val startMs = System.currentTimeMillis()
            val primary = executeWithSessionRecovery(req, context, warmIndexOnRecover = true)
            var finalCode = primary.first
            var finalSuccessful = primary.second
            val finalUrl = primary.third
            var respText = primary.fourth
            val elapsedMs = System.currentTimeMillis() - startMs
            Log.d(TAG, "querySelectedCourses: code=$finalCode, len=${respText.length}, costMs=$elapsedMs")

            if (isSessionExpiredResponse(finalCode, finalUrl, respText)) {
                return@withContext Result.failure(IOException("教务会话已失效，请重新登录"))
            }

            if (respText.trim() == "[]" || respText.trim().isEmpty()) {
                // Minimal params fallback (as in ZfAcademicAdapterCourseTest)
                val minForm = FormBody.Builder()
                    .add("xkxnm", xkxnm)
                    .add("xkxqm", xkxqm)
                    .build()
                val minReq = Request.Builder()
                    .url(CHOOSED_URL)
                    .header("User-Agent", USER_AGENT)
                    .header("X-Requested-With", "XMLHttpRequest")
                    .header("Referer", INDEX_URL)
                    .post(minForm)
                    .build()
                val fallbackStartMs = System.currentTimeMillis()
                val fallback = executeWithSessionRecovery(minReq, context, warmIndexOnRecover = true)
                val minCode = fallback.first
                val minSuccessful = fallback.second
                val minUrl = fallback.third
                val minText = fallback.fourth
                val fallbackElapsedMs = System.currentTimeMillis() - fallbackStartMs
                Log.d(TAG, "querySelectedCourses(fallback): code=$minCode, len=${minText.length}, costMs=$fallbackElapsedMs")
                if (isSessionExpiredResponse(minCode, minUrl, minText)) {
                    return@withContext Result.failure(IOException("教务会话已失效，请重新登录"))
                }
                val minTrimmed = minText.trim()
                if (minSuccessful && minTrimmed != "[]" && minTrimmed.isNotEmpty() &&
                    (minTrimmed.startsWith("[") || minTrimmed.startsWith("{"))
                ) {
                    finalCode = minCode
                    finalSuccessful = true
                    respText = minText
                }
            }

            if (!finalSuccessful) {
                return@withContext Result.failure(IOException("查询已选课程失败 (HTTP $finalCode)"))
            }

            val trimmedResp = respText.trim()
            if (trimmedResp.isEmpty()) {
                return@withContext Result.failure(IOException("查询已选课程返回空响应，无法核实已选状态"))
            }

            val list = mutableListOf<SelectedCourseItem>()
            val jsonArr = if (trimmedResp.startsWith("[")) {
                JSONArray(trimmedResp)
            } else if (trimmedResp.startsWith("{")) {
                val obj = JSONObject(trimmedResp)
                obj.optJSONArray("tmpList")
                    ?: obj.optJSONArray("courses")
                    ?: obj.optJSONArray("items")
                    ?: obj.optJSONArray("data")
                    ?: obj.optJSONArray("rows")
                    ?: return@withContext Result.failure(IOException("教务系统返回了无法识别的已选课程结构"))
            } else {
                return@withContext Result.failure(IOException("教务系统返回了非JSON响应，无法核实已选状态"))
            }

            for (i in 0 until jsonArr.length()) {
                val it = jsonArr.optJSONObject(i) ?: continue
                val courseId = it.optString("kch", "")
                val courseUniqueId = it.optString("kch_id", courseId)
                val courseName = it.optString("kcmc", "")
                val jxbId = it.optString("jxb_id", "")
                val doJxbId = it.optString("do_jxb_id", jxbId)
                val className = it.optString("jxbmc", "")
                val teacher = it.optString("jsxm", it.optString("jsxx", it.optString("skls", "")))
                val time = SelectionScheduleFormatter.sanitizeScheduleTime(it.optString("sksj", ""))
                val loc = SelectionScheduleFormatter.sanitizeLocation(it.optString("jxdd", ""))
                val credit = it.optDouble("xf", 0.0)

                list.add(
                    SelectedCourseItem(
                        courseId = courseId,
                        courseUniqueId = courseUniqueId,
                        courseName = courseName,
                        jxbId = jxbId,
                        doJxbId = doJxbId,
                        className = className,
                        teacherInfo = teacher,
                        scheduleTime = time,
                        location = loc,
                        credit = credit,
                        xkxnm = xkxnm,
                        xkxqm = xkxqm
                    )
                )
            }

            Log.d(TAG, "Queried ${list.size} selected courses")
            Result.success(list)
        } catch (e: Exception) {
            Log.e(TAG, "querySelectedCourses failed", e)
            Result.failure(e)
        }
    }

    /**
     * 提交退选
     */
    suspend fun dropCourse(
        item: SelectedCourseItem,
        context: Context? = null,
        stillOwner: () -> Boolean = { true }
    ): Result<SelectionOperationResult> = withContext(Dispatchers.IO) {
        if (cn.edu.usst.jwgl.data.demo.DemoModeManager.isActive) {
            return@withContext Result.success(
                SelectionOperationResult(
                    isSuccess = false,
                    message = "演示模式处于选课预览阶段，仅支持自主规划，不支持实盘选/退课"
                )
            )
        }
        try {
            val formBuilder = FormBody.Builder()
                .add("kch_id", item.courseUniqueId)
                .add("jxb_ids", item.doJxbId)
                .add("xkxnm", item.xkxnm)
                .add("xkxqm", item.xkxqm)
                .add("txbsfrl", "0")

            val req = Request.Builder()
                .url(DROP_URL)
                .header("User-Agent", USER_AGENT)
                .header("X-Requested-With", "XMLHttpRequest")
                .header("Referer", INDEX_URL)
                .post(formBuilder.build())
                .build()

            val startMs = System.currentTimeMillis()
            val (respCode, isSuccessful, finalUrl, body) = executeWithSessionRecovery(req, context, stillOwner = stillOwner)
            val costMs = System.currentTimeMillis() - startMs
            Log.d(TAG, "dropCourse: code=$respCode, len=${body.length}, costMs=$costMs")
            cn.edu.usst.jwgl.util.SelectionDiagnosticLogger.record(
                context,
                "SWITCH_HTTP",
                "dropCourse 《${item.courseName}》(${item.courseId}) code=$respCode costMs=$costMs ok=$isSuccessful"
            )

            if (isSessionExpiredResponse(respCode, finalUrl, body)) {
                return@withContext Result.failure(IOException("教务会话已失效，请重新登录"))
            }
            if (!isSuccessful) {
                return@withContext Result.failure(IOException("退选接口繁忙 (HTTP $respCode)"))
            }
            if (body.trim().isEmpty()) {
                return@withContext Result.failure(IOException("退选接口返回空响应 (HTTP $respCode)"))
            }

            if (body.trim() == "1" || body.contains("\"flag\":\"1\"") || body.trim() == "\"1\"") {
                Result.success(SelectionOperationResult(true, "退选成功", "1"))
            } else if (body.trimStart().startsWith("{")) {
                val json = JSONObject(body)
                val flag = json.optString("flag", "")
                val msg = json.optString("msg", json.optString("message", ""))
                if (flag == "1") {
                    Result.success(SelectionOperationResult(true, "退选成功", flag))
                } else {
                    Result.success(SelectionOperationResult(false, msg.ifEmpty { "退选失败 (代码: $flag)" }, flag))
                }
            } else {
                val doc = Jsoup.parse(body)
                val alert = doc.select(".alert, #msg, p").text().trim()
                Result.success(SelectionOperationResult(false, alert.ifEmpty { "退选未成功，教务系统返回了异常响应" }))
            }
        } catch (e: Exception) {
            Log.e(TAG, "dropCourse failed", e)
            Result.failure(e)
        }
    }
}
