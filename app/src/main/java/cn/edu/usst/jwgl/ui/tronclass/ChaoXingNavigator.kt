package cn.edu.usst.jwgl.ui.tronclass

import android.content.Context
import android.content.Intent
import cn.edu.usst.jwgl.ui.JwglWebActivity
import java.net.URI
import java.net.URLEncoder

/**
 * 超星学习通免密直通车导航助手
 *
 * 核心功能：
 * 1. 统一课程章节主页调度 (visit/stucoursemiddle)：服务端根据 UID 自动派发至最新章节
 * 2. 统一移动端作业做题界面调度 (work/phone/work)：自适应手机端做题与富文本公式提交
 * 3. 自动结合 CookieSyncHelper 进行免密 Cookie 灌入
 */
object ChaoXingNavigator {

    /**
     * 打开超星任意 Web 页面（课程、作业、公告等），全自动注入免密 Cookie
     */
    fun openChaoXingWebPage(context: Context, url: String, title: String? = null) {
        val safeUrl = if (url.startsWith("http://") || url.startsWith("https://")) {
            url
        } else {
            "https://mooc1.chaoxing.com" + if (url.startsWith("/")) url else "/$url"
        }
        JwglWebActivity.start(
            context = context,
            url = safeUrl,
            title = title
        )
    }

    /**
     * 直达超星课程章节与学习主页
     */
    fun openCourse(context: Context, courseId: String, classId: String, courseName: String) {
        // 利用 stucoursemiddle 中间调度入口，服务端根据 Cookie 自动派发至最新章节
        val url = "https://mooc1.chaoxing.com/visit/stucoursemiddle?courseid=$courseId&clazzid=$classId&vc=1"
        openChaoXingWebPage(context, url, courseName)
    }

    /**
     * 直达超星作业做题界面 (优先移动端 phone/work，兼容 detailUrl)
     */
    fun openHomework(
        context: Context,
        courseId: String,
        classId: String?,
        workId: String,
        title: String,
        detailUrl: String? = null
    ) {
        val targetUrl = when {
            !detailUrl.isNullOrBlank() -> detailUrl
            else -> "https://mooc1.chaoxing.com/work/phone/work?courseId=$courseId&classId=${classId ?: ""}&workId=$workId"
        }
        openChaoXingWebPage(context, targetUrl, title)
    }

    private val HTTPS_UPGRADE_SIGN_HOSTS = setOf(
        "mobilelearn.chaoxing.com",
        "mooc1.chaoxing.com",
        "mooc2-ans.chaoxing.com",
        "passport2.chaoxing.com",
        "chaoxing.com"
    )

    private val SIGN_SUBFRAME_TRUSTED_ROOTS = listOf(
        "chaoxing.com",
        "cldisk.com",
        "126.net",
        "127.net",
        "163.com",
        "geetest.com",
        "amap.com",
        "baidu.com",
        "bdimg.com",
        "qq.com",
        "gtimg.com",
        "alicdn.com"
    )

    private val SIGN_NEGATIVE_TEXT_MARKERS = listOf(
        "缺勤",
        "未签到",
        "已过教师设置的截止时间",
        "下次早点哦",
        "签到已结束",
        "活动已结束",
        "签到失败",
        "验证失败"
    )

    private val SIGN_POSITIVE_TEXT_MARKERS = listOf(
        "签到成功",
        "您已签到过了",
        "您已完成过该签到",
        "已签到",
        "签到已完成"
    )

    fun buildPreSignUrl(
        courseId: String,
        classId: String,
        activeId: Long,
        uid: String? = null
    ): String {
        val encCourseId = URLEncoder.encode(courseId, "UTF-8")
        val encClassId = URLEncoder.encode(classId, "UTF-8")
        val base = "https://mobilelearn.chaoxing.com/newsign/preSign" +
            "?courseId=$encCourseId" +
            "&classId=$encClassId" +
            "&activePrimaryId=$activeId" +
            "&general=1&sys=1&ls=1&appType=15&ut=s"
        val cleanUid = uid?.trim().orEmpty()
        return if (cleanUid.isNotEmpty()) {
            "$base&uid=${URLEncoder.encode(cleanUid, "UTF-8")}"
        } else {
            base
        }
    }

    fun normalizeChaoXingSignUrl(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return trimmed
        val uri = try {
            URI(trimmed)
        } catch (_: Exception) {
            return trimmed
        }
        val scheme = uri.scheme?.lowercase() ?: return trimmed
        val host = uri.host?.lowercase() ?: return trimmed
        return if (scheme == "http" && host in HTTPS_UPGRADE_SIGN_HOSTS) {
            trimmed.replaceFirst(Regex("^http://", RegexOption.IGNORE_CASE), "https://")
        } else {
            trimmed
        }
    }

    fun ensureUidInPreSignUrl(url: String, uid: String?): String {
        val cleanUid = uid?.trim().orEmpty()
        if (cleanUid.isEmpty() || !url.contains("/newsign/preSign", ignoreCase = true)) {
            return url
        }
        if (Regex("""[?&]uid=[^&#]+""").containsMatchIn(url)) {
            return url
        }
        val encodedUid = URLEncoder.encode(cleanUid, "UTF-8")
        val emptyUidRegex = Regex("""([?&])uid=(?=&|#|$)""")
        if (emptyUidRegex.containsMatchIn(url)) {
            return emptyUidRegex.replaceFirst(url, "$1uid=$encodedUid")
        }
        val hashIndex = url.indexOf('#')
        val base = if (hashIndex >= 0) url.substring(0, hashIndex) else url
        val fragment = if (hashIndex >= 0) url.substring(hashIndex) else ""
        val separator = if ('?' in base) '&' else '?'
        return "${base}${separator}uid=$encodedUid$fragment"
    }

    fun isSignSuccessUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val trimmed = url.trim()
        val host = try {
            URI(trimmed).host?.lowercase().orEmpty()
        } catch (_: Exception) {
            ""
        }
        if (host != "chaoxing.com" && !host.endsWith(".chaoxing.com")) {
            return false
        }
        val lower = trimmed.lowercase()
        return lower.contains("tiaozhuansuc") ||
            lower.contains("/sign/success") ||
            lower.contains("signsuccess") ||
            (host == "mobilelearn.chaoxing.com" && lower.contains("success"))
    }

    fun isSignSuccessPageText(text: String?): Boolean {
        if (text.isNullOrBlank()) return false
        if (SIGN_NEGATIVE_TEXT_MARKERS.any { text.contains(it) }) {
            return false
        }
        return SIGN_POSITIVE_TEXT_MARKERS.any { text.contains(it) }
    }

    fun isAllowedChaoXingSignSubframeHost(host: String?): Boolean {
        if (host.isNullOrBlank()) return false
        val lower = host.trim().lowercase()
        return SIGN_SUBFRAME_TRUSTED_ROOTS.any { lower == it || lower.endsWith(".$it") }
    }

    fun createSignIntent(
        context: Context,
        url: String,
        title: String,
        activeId: Long,
        courseId: String? = null,
        classId: String? = null
    ): Intent {
        return JwglWebActivity.createChaoXingSignIntent(
            context = context,
            url = normalizeChaoXingSignUrl(url),
            title = title,
            activeId = activeId,
            courseId = courseId,
            classId = classId
        )
    }
}
