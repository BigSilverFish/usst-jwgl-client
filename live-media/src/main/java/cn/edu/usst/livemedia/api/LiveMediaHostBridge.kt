package cn.edu.usst.livemedia.api

import android.webkit.WebView
import android.widget.FrameLayout

/**
 * Thin contract implemented by host Activity (JwglWebActivity) so :live-media has zero dependency on :app.
 */
interface LiveMediaHostBridge {
    fun getOverlayRoot(): FrameLayout
    fun getWebView(): WebView
    fun getCookiesForUrl(url: String): String
    suspend fun getJwtToken(): String?
    fun isDesktopMode(): Boolean
}
