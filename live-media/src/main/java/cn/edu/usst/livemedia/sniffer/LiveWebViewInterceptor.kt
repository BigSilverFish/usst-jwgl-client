package cn.edu.usst.livemedia.sniffer

import android.webkit.WebResourceRequest
import cn.edu.usst.livemedia.model.MediaKind
import java.util.Locale

/**
 * Passive observer invoked from WebViewClient.shouldInterceptRequest.
 * Never blocks or alters WebView requests; only inspects media URLs on *.usst.edu.cn.
 */
class LiveWebViewInterceptor(
    private val stateStore: LiveSessionStateStore
) {
    fun onRequest(request: WebResourceRequest?) {
        val uri = request?.url ?: return
        val host = uri.host?.lowercase(Locale.ROOT) ?: return
        if (!host.endsWith("usst.edu.cn")) return

        val urlStr = uri.toString()
        val kind = MediaKind.classifyUrl(urlStr)
        val isCloudIpc = urlStr.contains("CloudIPC-", ignoreCase = true)
        if (kind == MediaKind.UNKNOWN && !isCloudIpc) return

        stateStore.addOrMergeStream(
            fullUrl = urlStr,
            viewNum = 0,
            explicitLabel = null,
            kindHint = if (kind == MediaKind.UNKNOWN && isCloudIpc) MediaKind.MP4 else kind,
            source = "webRequest"
        )
    }
}
