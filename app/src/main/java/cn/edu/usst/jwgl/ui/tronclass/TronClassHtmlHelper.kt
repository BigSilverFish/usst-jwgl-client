package cn.edu.usst.jwgl.ui.tronclass

import org.jsoup.Jsoup
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

object TronClassHtmlHelper {

    private const val TRONCLASS_BASE = "https://1906.usst.edu.cn"

    private val UI_ICON_PATH_MARKERS = listOf(
        "/mooc-ans/images/",
        "/mooc2-ans/images/",
        "/work/images/",
        "/phone/images/",
        "/mobile/images/",
        "/images/work/",
        "/images/phone/",
        "/images/mobile/",
        "/images/exam/",
        "/images/common/",
        "/ueditor/",
        "/static/images/",
        "/static/assets/images/",
        "/res/images/",
        "/assets/images/"
    )

    private val UI_ICON_BASENAME_REGEX = Regex(
        """^(?:add|plus|camera|photo|voice|mic|audio|record|ocr|shibie|formula|delete|del|close|cancel|loading|spinner|arrow|back|edit|pen|upload)(?:[_-]?\d+)?$""",
        RegexOption.IGNORE_CASE
    )

    private val UI_ICON_PREFIX_SUFFIX_REGEX = Regex(
        """^(?:btn_|icon_|ic_).*|.*(?:_icon|_btn)$""",
        RegexOption.IGNORE_CASE
    )

    private val NOISE_TOKEN_REGEX = Regex(
        """^(?:识别中(?:\.\.\.|…)?|识别结果|公式预览|重新拍照|识别|拍照识别|公式识别|语音输入|上传附件|添加附件|添加图片|点击上传|确定|取消|提交|保存|暂存|草稿|取消拍照)$"""
    )

    private val PROTECTED_CONTENT_SELECTORS =
        ".singleQuesId, div[class*='singleQues'], .questionLi, .questionBlock, .TiMu, .qtContent, .editor-iframe, iframe.attach-iframe, iframe[objectid]"

    private val NOISE_CONTAINER_KEYWORDS = listOf(
        "ocr", "shibie", "recognize", "formulapop", "formulamask", "formulabox",
        "formuladialog", "formulapreview", "formulaocr", "takephoto", "camera",
        "voice", "record", "toolbar", "edui-", "popbox", "popup", "modal",
        "dialog", "mask", "toast", "loading", "submitbtn", "subbtn", "bottombtn",
        "btnbox", "answerarea", "writeanswer", "subjectiveeditor", "addimg",
        "addattach", "uploadbtn"
    )

    fun normalizeImageUrlForFilter(rawSrc: String): String {
        val s = rawSrc.trim()
        return when {
            s.startsWith("//") -> "https:$s"
            s.startsWith("/ananas/") || s.startsWith("/star3/") -> "https://p.ananas.chaoxing.com$s"
            s.startsWith("/") -> "$TRONCLASS_BASE$s"
            !s.startsWith("http://", ignoreCase = true) &&
                !s.startsWith("https://", ignoreCase = true) &&
                !s.startsWith("data:", ignoreCase = true) -> "$TRONCLASS_BASE/$s"
            else -> s
        }
    }

    /**
     * 判断图片 URL 是否为超星网页端静态 UI 图标（如 +、相机、麦克风、关闭、加载指示等），避免被当成作业附图渲染
     */
    fun isUiIconImageUrl(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val normalized = normalizeImageUrlForFilter(url).lowercase(Locale.ROOT)
        if (normalized.startsWith("data:image/svg")) return true

        // 放行用户上传的真实题目/解答图片与公式服务接口
        if (normalized.contains("/star3/") ||
            normalized.contains("cldisk.com") ||
            normalized.contains("/api/uploads/") ||
            normalized.contains("/latex") ||
            normalized.contains("mimetex") ||
            normalized.contains("mathtex")
        ) {
            return false
        }

        if (UI_ICON_PATH_MARKERS.any { normalized.contains(it) }) {
            return true
        }

        val cleanPath = normalized.substringBefore('?').substringBefore('#')
        val fileName = cleanPath.substringAfterLast('/', "")
        val baseName = fileName.substringBeforeLast('.', fileName).trim()
        if (baseName.isNotBlank() &&
            (UI_ICON_BASENAME_REGEX.matches(baseName) || UI_ICON_PREFIX_SUFFIX_REGEX.matches(baseName))
        ) {
            return true
        }
        return false
    }

    /**
     * 判断文本是否仅为超星编辑器/公式识别弹窗/底部提交栏中的 UI 占位文本
     */
    fun isChaoXingNoiseText(text: String?): Boolean {
        if (text.isNullOrBlank()) return false
        val collapsed = text.replace('\u00A0', ' ')
            .replace(Regex("""[|/,、:：·•\s]+"""), " ")
            .trim()
        if (collapsed.isBlank()) return false
        if (NOISE_TOKEN_REGEX.matches(collapsed)) return true
        val tokens = collapsed.split(' ').filter { it.isNotBlank() }
        return tokens.isNotEmpty() && tokens.all { NOISE_TOKEN_REGEX.matches(it) }
    }

    /**
     * 从解析后的 DOM 容器中剔除超星隐藏弹窗、编辑器工具栏、按钮组及静态 UI 图标，同时保护题目正文与附件 iframe
     */
    fun stripNonContentFromElement(root: org.jsoup.nodes.Element) {
        root.select("script, style, noscript, template, textarea, input, select, button").remove()

        root.select("[hidden], .hide, .hidden, .dn, [style]").forEach { el ->
            if (el === root || el.selectFirst(PROTECTED_CONTENT_SELECTORS) != null) return@forEach
            val isHiddenAttrOrClass = el.hasAttr("hidden") ||
                el.hasClass("hide") || el.hasClass("hidden") || el.hasClass("dn")
            val style = el.attr("style")
            val isDisplayNone = style.contains(Regex("""(?i)display\s*:\s*none"""))
            if (isHiddenAttrOrClass || isDisplayNone) {
                el.remove()
            }
        }

        val candidates = root.select("[class], [id]").toList()
        for (el in candidates) {
            if (el === root || el.parent() == null) continue
            if (el.selectFirst(PROTECTED_CONTENT_SELECTORS) != null) continue
            val classIdLower = (el.className() + " " + el.id()).lowercase(Locale.ROOT)
            if (NOISE_CONTAINER_KEYWORDS.any { classIdLower.contains(it) }) {
                el.remove()
            }
        }

        root.select("img").forEach { img ->
            val src = img.attr("src").ifBlank { img.attr("data-src") }.ifBlank { img.attr("data-original") }
            if (src.isBlank() || isUiIconImageUrl(src)) {
                img.remove()
            }
        }

        val textNodes = root.select("div, p, span, a, li, h1, h2, h3, h4, h5, h6, label").reversed()
        for (el in textNodes) {
            if (el === root || el.parent() == null) continue
            if (el.selectFirst("img, iframe") != null) continue
            if (el.selectFirst(PROTECTED_CONTENT_SELECTORS) != null) continue
            if (isChaoXingNoiseText(el.text())) {
                el.remove()
            }
        }
    }

    /**
     * 清理超星作业/题目 HTML 中的隐藏识别弹窗、工具栏按钮与图标
     */
    fun cleanChaoXingNoiseHtml(rawHtml: String?): String {
        if (rawHtml.isNullOrBlank()) return ""
        return try {
            val doc = Jsoup.parseBodyFragment(rawHtml)
            stripNonContentFromElement(doc.body())
            val remainingText = doc.body().text().trim()
            val hasMedia = doc.body().selectFirst("img, iframe") != null
            if (!hasMedia && (remainingText.isBlank() || isChaoXingNoiseText(remainingText))) {
                ""
            } else {
                doc.body().html().trim()
            }
        } catch (_: Exception) {
            if (isChaoXingNoiseText(rawHtml)) "" else rawHtml
        }
    }

    /**
     * 从富文本 HTML 中提取所有的图片直连 URL 列表
     */
    fun extractImageUrls(html: String?): List<String> {
        if (html.isNullOrBlank()) return emptyList()
        return try {
            val doc = Jsoup.parseBodyFragment(html)
            stripNonContentFromElement(doc.body())
            val imgElements = doc.select("img")
            imgElements.mapNotNull { img ->
                val rawSrc = img.attr("src").ifBlank { img.attr("data-src") }.ifBlank { img.attr("data-original") }.trim()
                if (rawSrc.isEmpty()) return@mapNotNull null
                val resolved = normalizeImageUrlForFilter(rawSrc)
                if (isUiIconImageUrl(resolved)) return@mapNotNull null
                resolved
            }.distinct()
        } catch (e: Exception) {
            emptyList()
        }
    }

    /**
     * 清理 HTML 获得纯文本摘要，剔除 img 标签、空行及特殊替换符号 \uFFFC
     */
    fun getCleanText(html: String?): String {
        if (html.isNullOrBlank()) return ""
        return try {
            val doc = Jsoup.parse(html)
            // 移除所有 img 标签
            doc.select("img").remove()
            // 将 br 和 p 转换为标准换行
            doc.select("br").append("\\n")
            doc.select("p").prepend("\\n\\n")

            val rawText = doc.text().replace("\\n", "\n")
            // 剔除 Object Replacement Character \uFFFC 及其他不可见字符
            val clean = rawText
                .replace("\uFFFC", "")
                .replace("\u00A0", " ") // non-breaking space
                .replace(Regex("""\n{3,}"""), "\n\n")
                .trim()
            clean
        } catch (e: Exception) {
            html.replace(Regex("<[^>]*>"), "").replace("\uFFFC", "").trim()
        }
    }

    /**
     * 清理 HTML 并在深色主题下正确展示，同时保留 <img> 标签以供 ImageGetter 加载：
     * 1. 清除内联的黑色/深灰色文字颜色（如 color: black, color: #000000），使文字颜色自动继承 TextView 的浅色；
     * 2. 清除背景色与内联字体；
     * 3. 完整保留 <img> 标签与公式图片。
     */
    fun cleanHtmlStylesPreservingImages(rawHtml: String?): String {
        if (rawHtml.isNullOrBlank()) return ""
        return try {
            val doc = Jsoup.parse(rawHtml)
            doc.select("[style]").forEach { el ->
                var style = el.attr("style")
                style = style.replace(Regex("""(?i)color\s*:\s*[^;]+;?"""), "")
                style = style.replace(Regex("""(?i)background(-color)?\s*:\s*[^;]+;?"""), "")
                style = style.replace(Regex("""(?i)font-family\s*:\s*[^;]+;?"""), "")
                if (style.isBlank()) {
                    el.removeAttr("style")
                } else {
                    el.attr("style", style.trim())
                }
            }
            doc.select("font[color]").forEach { el ->
                val colorVal = el.attr("color").lowercase()
                if (colorVal in listOf("#000", "#000000", "black", "#333", "#333333", "#111", "#222", "#444", "#444444")) {
                    el.removeAttr("color")
                }
            }
            doc.body().html()
        } catch (_: Exception) {
            rawHtml
        }
    }

    /**
     * 清理 HTML 获得纯文本别名
     */
    fun htmlToPlainText(html: String?): String = getCleanText(html)

    /**
     * 清理 HTML 并在深色主题下正确展示：
     * 1. 移除 <img> 标签（避免原生 TextView 显示异常绿块，图片单独提取为原生控件加载）；
     * 2. 清除所有 style 中的 color 属性（如 color: black, color: #000000），使文字颜色自动跟随 TextView 的 text_primary（高亮浅色）；
     * 3. 清除所有 background, background-color, font-family 等强制内联样式；
     * 4. 移除 font[color] 属性；
     * 5. 过滤 \uFFFC。
     */
    fun cleanHtmlForDarkTheme(rawHtml: String?): String {
        if (rawHtml.isNullOrBlank()) return ""
        return try {
            val doc = Jsoup.parse(rawHtml)
            doc.select("img").remove()
            doc.select("[style]").forEach { el ->
                var style = el.attr("style")
                style = style.replace(Regex("""(?i)color\s*:\s*[^;]+;?"""), "")
                style = style.replace(Regex("""(?i)background(-color)?\s*:\s*[^;]+;?"""), "")
                style = style.replace(Regex("""(?i)font-family\s*:\s*[^;]+;?"""), "")
                if (style.isBlank()) {
                    el.removeAttr("style")
                } else {
                    el.attr("style", style.trim())
                }
            }
            doc.select("font[color]").removeAttr("color")
            val html = doc.body().html()
            html.replace("\uFFFC", "").trim()
        } catch (e: Exception) {
            rawHtml.replace(Regex("""(?i)color\s*:\s*[^;"]+;?"""), "").replace("\uFFFC", "").trim()
        }
    }

    /**
     * 包装生成适合夜间深色主题的高清响应式 HTML5 页面，用于 WebView 渲染（向后兼容）
     */
    fun buildDarkHtmlDocument(title: String, rawHtml: String?): String {
        return buildThemedHtmlDocument(title, rawHtml, isDark = true)
    }

    /**
     * 包装生成自适应当前深色/浅色主题的高清响应式 HTML5 页面，用于 WebView 渲染
     */
    fun buildThemedHtmlDocument(title: String, rawHtml: String?, isDark: Boolean): String {
        val safeContent = rawHtml ?: "<p>暂无内容</p>"

        // 颜色参数根据浅色/深色模式自适应
        val bgColor = if (isDark) "#1B1C20" else "#FFFFFF"
        val textColor = if (isDark) "#F1F5F9" else "#1D2939"
        val linkColor = if (isDark) "#60A5FA" else "#1E40AF"
        val imgBg = if (isDark) "#24262C" else "#F8F9FA"
        val imgShadow = if (isDark) "rgba(0, 0, 0, 0.45)" else "rgba(0, 0, 0, 0.08)"
        val tableBorder = if (isDark) "#2E333D" else "#E4E7EC"
        val tableCellBg = if (isDark) "#24262C" else "#FFFFFF"
        val tableHeaderBg = if (isDark) "#1B1C20" else "#F8F9FA"
        val tableHeaderColor = if (isDark) "#93C5FD" else "#1D2939"
        val quoteBorder = if (isDark) "#FFB4AB" else "#8C1D27"
        val quoteBg = if (isDark) "#24262C" else "#F8F9FA"
        val quoteColor = if (isDark) "#CBD5E1" else "#475467"

        return """
            <!DOCTYPE html>
            <html>
            <head>
                <meta charset="utf-8">
                <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=3.0, user-scalable=yes">
                <style>
                    * {
                        box-sizing: border-box;
                        -webkit-tap-highlight-color: transparent;
                    }
                    body {
                        background-color: $bgColor;
                        color: $textColor;
                        font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, "PingFang SC", "Hiragino Sans GB", "Microsoft YaHei", sans-serif;
                        font-size: 15px;
                        line-height: 1.7;
                        padding: 16px;
                        margin: 0;
                        word-break: break-word;
                    }
                    p, div, span {
                        margin-top: 0;
                        margin-bottom: 12px;
                        color: inherit !important;
                        background-color: transparent !important;
                        font-family: inherit !important;
                    }
                    img {
                        max-width: 100% !important;
                        height: auto !important;
                        display: block;
                        margin: 12px auto;
                        border-radius: 10px;
                        box-shadow: 0 4px 14px $imgShadow;
                        background-color: $imgBg;
                        cursor: pointer;
                        transition: transform 0.15s ease;
                    }
                    img:active {
                        transform: scale(0.98);
                        opacity: 0.9;
                    }
                    a {
                        color: $linkColor;
                        text-decoration: underline;
                    }
                    table {
                        width: 100% !important;
                        border-collapse: collapse;
                        margin: 14px 0;
                        border-radius: 8px;
                        overflow: hidden;
                    }
                    th, td {
                        border: 1px solid $tableBorder;
                        padding: 10px 12px;
                        text-align: left;
                        background-color: $tableCellBg;
                        color: inherit;
                    }
                    th {
                        background-color: $tableHeaderBg;
                        color: $tableHeaderColor;
                        font-weight: 600;
                    }
                    blockquote {
                        border-left: 4px solid $quoteBorder;
                        margin: 12px 0;
                        padding: 8px 16px;
                        background-color: $quoteBg;
                        color: $quoteColor;
                        border-radius: 0 8px 8px 0;
                    }
                </style>
                <script>
                    function onImageClick(url) {
                        if (window.AndroidBridge && window.AndroidBridge.openImage) {
                            window.AndroidBridge.openImage(url);
                        }
                    }
                    document.addEventListener("DOMContentLoaded", function() {
                        var imgs = document.querySelectorAll("img");
                        for (var i = 0; i < imgs.length; i++) {
                            imgs[i].onclick = function() {
                                onImageClick(this.src);
                            };
                        }
                    });
                </script>
            </head>
            <body>
                $safeContent
            </body>
            </html>
        """.trimIndent()
    }

    /**
     * 格式化 ISO 8601 时间字符串
     */
    fun formatIsoDate(iso: String?): String {
        if (iso.isNullOrBlank()) return ""
        return try {
            val inFormat = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
            val date = inFormat.parse(iso)
            if (date != null) {
                val outFormat = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA)
                outFormat.format(date)
            } else {
                iso.substringBefore("T")
            }
        } catch (e: Exception) {
            try {
                iso.substringBefore("T")
            } catch (ex: Exception) {
                ""
            }
        }
    }

    /**
     * 从富文本 HTML 中解析可能以超链接形式内嵌的附件文件
     * 例如 <a href="/api/uploads/12345/blob">预习报告格式.docx</a>
     */
    fun extractEmbeddedUploads(html: String?): List<cn.edu.usst.jwgl.data.model.TronClassUpload> {
        if (html.isNullOrBlank()) return emptyList()
        val list = mutableListOf<cn.edu.usst.jwgl.data.model.TronClassUpload>()
        try {
            val doc = Jsoup.parse(html)
            val links = doc.select("a[href]")
            val uploadRegex = Regex("""/(?:api/)?(?:uploads|attachments)/(\d+)(?:/blob)?""")
            for (a in links) {
                val href = a.attr("href").trim()
                val match = uploadRegex.find(href)
                if (match != null) {
                    val id = match.groupValues[1].toLongOrNull() ?: continue
                    val text = a.text().trim()
                    val name = if (text.isNotBlank() && text.contains(".")) {
                        text
                    } else {
                        href.substringAfterLast("/").takeIf { it.contains(".") } ?: "附件_$id"
                    }
                    list.add(
                        cn.edu.usst.jwgl.data.model.TronClassUpload(
                            id = id,
                            name = name,
                            size = 0L,
                            type = "document"
                        )
                    )
                }
            }
        } catch (_: Exception) {}
        return list.distinctBy { it.id }
    }
}
