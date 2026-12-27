package cn.edu.usst.jwgl.util

import cn.edu.usst.jwgl.ui.JwglWebActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveWebAuthHelperTest {

    @Test
    fun shouldMirrorCookieToRootPath_blocksLiveSubpathAndRootCookies() {
        assertFalse(
            CookieSyncHelper.shouldMirrorCookieToRootPath(
                cleanDomain = "live.usst.edu.cn",
                cookiePath = "/jy-application-resourcemanage/",
                cookieName = "jy-application-resourcemanage"
            )
        )
        assertFalse(
            CookieSyncHelper.shouldMirrorCookieToRootPath(
                cleanDomain = "live.usst.edu.cn",
                cookiePath = "/",
                cookieName = "route"
            )
        )
    }

    @Test
    fun shouldMirrorCookieToRootPath_allowsCasAndGlobalSsoCookies() {
        assertTrue(
            CookieSyncHelper.shouldMirrorCookieToRootPath(
                cleanDomain = "ids6.usst.edu.cn",
                cookiePath = "/authserver",
                cookieName = "CASTGC"
            )
        )
        assertTrue(
            CookieSyncHelper.shouldMirrorCookieToRootPath(
                cleanDomain = "ids6.usst.edu.cn",
                cookiePath = "/authserver/",
                cookieName = "JSESSIONID"
            )
        )
        assertFalse(
            CookieSyncHelper.shouldMirrorCookieToRootPath(
                cleanDomain = "jwgl.usst.edu.cn",
                cookiePath = "/jwglxt/",
                cookieName = "JSESSIONID"
            )
        )
    }

    @Test
    fun sanitizeExternalBrowserUrl_stripsDeadlockingTypeCasOnLiveEntries() {
        assertEquals(
            "https://live.usst.edu.cn/jy-application-resourcemanage-ui/",
            JwglWebActivity.sanitizeExternalBrowserUrl(
                "https://live.usst.edu.cn/jy-application-resourcemanage-ui/?type=cas"
            )
        )
        assertEquals(
            "https://live.usst.edu.cn/jy-application-resourcemanage-ui/",
            JwglWebActivity.sanitizeExternalBrowserUrl(
                "https://live.usst.edu.cn/jy-application-resourcemanage-ui/?type=cas#/login"
            )
        )
        assertEquals(
            "https://live.usst.edu.cn/jy-mobile-resourcemanage-ui/",
            JwglWebActivity.sanitizeExternalBrowserUrl(
                "https://live.usst.edu.cn/jy-mobile-resourcemanage-ui/#/liveList?type=cas"
            )
        )
    }

    @Test
    fun sanitizeExternalBrowserUrl_preservesPlaybackAndNonLiveUrls() {
        val playbackUrl = "https://live.usst.edu.cn/jy-application-resourcemanage-ui/#/play-video?id=123"
        assertEquals(playbackUrl, JwglWebActivity.sanitizeExternalBrowserUrl(playbackUrl))

        val jwglUrl = "https://jwgl.usst.edu.cn/jwglxt/index"
        assertEquals(jwglUrl, JwglWebActivity.sanitizeExternalBrowserUrl(jwglUrl))
    }

    @Test
    fun resolveDesktopToggleTargetUrl_returnsModeSpecificLiveOAuthUrl() {
        assertEquals(
            JwglWebActivity.LIVE_TARGET_URL,
            JwglWebActivity.resolveDesktopToggleTargetUrl(
                currentUrl = "https://live.usst.edu.cn/jy-application-resourcemanage-ui/?type=cas",
                fallbackTargetUrl = JwglWebActivity.LIVE_DESKTOP_TARGET_URL,
                isDesktopMode = false
            )
        )
        assertEquals(
            JwglWebActivity.LIVE_DESKTOP_TARGET_URL,
            JwglWebActivity.resolveDesktopToggleTargetUrl(
                currentUrl = "https://live.usst.edu.cn/jy-mobile-resourcemanage-ui/#/liveList",
                fallbackTargetUrl = JwglWebActivity.LIVE_TARGET_URL,
                isDesktopMode = true
            )
        )
        assertNull(
            JwglWebActivity.resolveDesktopToggleTargetUrl(
                currentUrl = "https://jwgl.usst.edu.cn/jwglxt/index_initMenu.html",
                fallbackTargetUrl = JwglWebActivity.DEFAULT_TARGET_URL,
                isDesktopMode = true
            )
        )
    }
}
