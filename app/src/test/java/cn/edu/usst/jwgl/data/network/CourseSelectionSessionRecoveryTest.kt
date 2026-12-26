package cn.edu.usst.jwgl.data.network

import okhttp3.Cookie
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CourseSelectionSessionRecoveryTest {

    @Test
    fun `isSessionExpiredResponse detects HTTP 901 401 403 auth URLs and Zhengfang timeout texts`() {
        assertTrue(CourseSelectionService.isSessionExpiredResponse(901, "https://jwgl.usst.edu.cn/jwglxt/xsxk/api", ""))
        assertTrue(CourseSelectionService.isSessionExpiredResponse(401, "https://jwgl.usst.edu.cn/jwglxt/xsxk/api", ""))
        assertTrue(CourseSelectionService.isSessionExpiredResponse(403, "https://jwgl.usst.edu.cn/jwglxt/xsxk/api", ""))

        assertTrue(CourseSelectionService.isSessionExpiredResponse(200, "https://ids6.usst.edu.cn/authserver/login", ""))
        assertTrue(CourseSelectionService.isSessionExpiredResponse(200, "https://jwgl.usst.edu.cn/cas/login", ""))
        assertTrue(CourseSelectionService.isSessionExpiredResponse(200, "https://jwgl.usst.edu.cn/jwglxt/xtgl/login_slogin.html", ""))

        assertTrue(CourseSelectionService.isSessionExpiredResponse(200, "https://jwgl.usst.edu.cn/jwglxt/xsxk/api", "<input name=\"dllt\" value=\"userNamePasswordLogin\">"))
        assertTrue(CourseSelectionService.isSessionExpiredResponse(200, "https://jwgl.usst.edu.cn/jwglxt/xsxk/api", "<div>统一身份认证</div>"))
        assertTrue(CourseSelectionService.isSessionExpiredResponse(200, "https://jwgl.usst.edu.cn/jwglxt/xsxk/api", "{\"msg\":\"会话超时，请重新登录\"}"))
        assertTrue(CourseSelectionService.isSessionExpiredResponse(200, "https://jwgl.usst.edu.cn/jwglxt/xsxk/api", "{\"msg\":\"登录已失效\"}"))
        assertTrue(CourseSelectionService.isSessionExpiredResponse(200, "https://jwgl.usst.edu.cn/jwglxt/xsxk/api", "未登录或登录已超时"))
    }

    @Test
    fun `isSessionExpiredResponse ignores normal pages HTTP 502 and definitive business rejections`() {
        assertFalse(CourseSelectionService.isSessionExpiredResponse(200, "https://jwgl.usst.edu.cn/jwglxt/xsxk/zzxkyzb_cxZzxkYzbIndex.html", "<a href=\"logout\">退出登录</a>"))
        assertFalse(CourseSelectionService.isSessionExpiredResponse(200, "https://jwgl.usst.edu.cn/jwglxt/xsxk/zzxkyzb_cxZzxkYzbPartDisplay.html", "{\"tmpList\":[]}"))
        assertFalse(CourseSelectionService.isSessionExpiredResponse(502, "https://jwgl.usst.edu.cn/jwglxt/xsxk/api", "<html>502 Bad Gateway</html>"))
        assertFalse(CourseSelectionService.isSessionExpiredResponse(200, "https://jwgl.usst.edu.cn/jwglxt/xsxk/api", "{\"flag\":\"-1\",\"msg\":\"人数已满\"}"))
        val validIndexHtml = """
            <html><body>
            <input type="hidden" name="xkxnm" value="2026" />
            <a onclick="queryCourse(this,'01','XKKZ_01','1','2024','1208')">学科基础</a>
            <script>if(status==901){alert("会话超时，请重新登录");location.href="/jwglxt/xtgl/login_slogin.html";}</script>
            </body></html>
        """.trimIndent()
        assertFalse(
            CourseSelectionService.isSessionExpiredResponse(
                200,
                "https://jwgl.usst.edu.cn/jwglxt/xsxk/zzxkyzb_cxZzxkYzbIndex.html",
                validIndexHtml
            )
        )
    }

    @Test
    fun `MemoryCookieJar clearForHost clears jwgl cookies while preserving ids6 CASTGC`() {
        val jar = MemoryCookieJar()
        val jwglCookie = Cookie.Builder()
            .name("JSESSIONID")
            .value("stale_jwgl")
            .domain("jwgl.usst.edu.cn")
            .path("/")
            .build()
        val jwglSubCookie = Cookie.Builder()
            .name("route")
            .value("node2")
            .domain("sub.jwgl.usst.edu.cn")
            .path("/")
            .build()
        val casCookie = Cookie.Builder()
            .name("CASTGC")
            .value("TGT-valid-123")
            .domain("ids6.usst.edu.cn")
            .path("/authserver")
            .build()

        jar.addCookies(listOf(jwglCookie, jwglSubCookie, casCookie))
        assertEquals(3, jar.getAllCookies().size)

        jar.clearForHost("jwgl.usst.edu.cn")

        val remaining = jar.getAllCookies()
        assertEquals(1, remaining.size)
        assertEquals("CASTGC", remaining.first().name)
        assertEquals("ids6.usst.edu.cn", remaining.first().domain)
        assertTrue(jar.loadForRequest("https://jwgl.usst.edu.cn/jwglxt/".toHttpUrl()).isEmpty())
        assertEquals(1, jar.loadForRequest("https://ids6.usst.edu.cn/authserver/login".toHttpUrl()).size)
    }
}
