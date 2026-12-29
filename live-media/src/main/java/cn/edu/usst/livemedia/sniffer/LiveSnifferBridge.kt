package cn.edu.usst.livemedia.sniffer

import android.util.Log
import android.webkit.JavascriptInterface
import cn.edu.usst.livemedia.model.CourseEpisode
import cn.edu.usst.livemedia.model.MediaKind
import cn.edu.usst.livemedia.model.PlatformCaptionItem
import org.json.JSONObject

/**
 * Matches window.AndroidLiveSniffer.onEvent(json) in shared/usst-live-core/src/inject/main-world-sniffer.js.
 */
class LiveSnifferBridge(
    private val stateStore: LiveSessionStateStore
) {
    companion object {
        private const val TAG = "LiveSnifferBridge"
    }

    @JavascriptInterface
    fun onEvent(rawJson: String?) {
        if (rawJson.isNullOrBlank()) return
        try {
            val root = JSONObject(rawJson)
            val type = root.optString("type")
            val payload = root.optJSONObject("payload") ?: return
            when (type) {
                "STREAM_FOUND" -> {
                    val url = payload.optString("fullUrl")
                    val viewNum = payload.optInt("viewNum", 0)
                    val label = payload.optString("viewName")
                    val kind = MediaKind.fromString(payload.optString("kind"))
                    val source = payload.optString("source", "sniffer")
                    stateStore.addOrMergeStream(
                        fullUrl = url,
                        viewNum = viewNum,
                        explicitLabel = label,
                        kindHint = kind,
                        source = source
                    )
                }

                "API_CAMERA_VIEWS" -> {
                    val views = payload.optJSONArray("views") ?: return
                    for (i in 0 until views.length()) {
                        val v = views.optJSONObject(i) ?: continue
                        stateStore.addOrMergeStream(
                            fullUrl = v.optString("fullUrl"),
                            viewNum = v.optInt("viewNum", 0),
                            explicitLabel = v.optString("viewName"),
                            kindHint = MediaKind.fromString(v.optString("kind")),
                            source = "api"
                        )
                    }
                }

                "CAPTION_TEXT_FOUND" -> {
                    val url = payload.optString("url")
                    val kind = payload.optString("kind", "vtt")
                    val rawText = payload.optString("rawText")
                    stateStore.addPlatformCaption(PlatformCaptionItem(url = url, kind = kind, rawText = rawText))
                }

                "META_UPDATE" -> {
                    stateStore.updateMeta(
                        courseTitle = payload.optString("courseTitle").takeIf { it.isNotBlank() },
                        episodeLabel = payload.optString("episodeLabel").takeIf { it.isNotBlank() },
                        teacher = payload.optString("teacher").takeIf { it.isNotBlank() },
                        classroom = payload.optString("classroom").takeIf { it.isNotBlank() }
                    )
                }

                "EPISODES_UPDATED" -> {
                    val arr = payload.optJSONArray("episodes") ?: return
                    val list = mutableListOf<CourseEpisode>()
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val title = obj.optString("title").trim()
                        if (title.isEmpty()) continue
                        list.add(
                            CourseEpisode(
                                index = obj.optInt("index", i),
                                title = title,
                                isActive = obj.optBoolean("isActive", false)
                            )
                        )
                    }
                    stateStore.updateEpisodes(list)
                }

                "ROUTE_CHANGED" -> {
                    val url = payload.optString("url")
                    if (url.isNotBlank()) stateStore.onRouteChanged(url)
                }

                "STATE_SNAPSHOT" -> {
                    val courseTitle = payload.optString("courseTitle").takeIf { it.isNotBlank() }
                        ?: payload.optString("documentTitle").takeIf { it.isNotBlank() }
                    stateStore.updateMeta(
                        courseTitle = courseTitle,
                        episodeLabel = payload.optString("episodeLabel").takeIf { it.isNotBlank() },
                        pageMode = payload.optString("mode").takeIf { it.isNotBlank() },
                        pageUrl = payload.optString("url").takeIf { it.isNotBlank() }
                    )
                }

                "PLAYBACK_TIME_TICK" -> {
                    val currentTimeMs = payload.optLong("currentTimeMs", 0L)
                    val durationMs = payload.optLong("durationMs", 0L)
                    val paused = payload.optBoolean("paused", false)
                    val rate = payload.optDouble("playbackRate", 1.0).toFloat()
                    val source = payload.optString("source", "video")
                    stateStore.updatePlaybackClock(
                        currentTimeMs = currentTimeMs,
                        durationMs = durationMs,
                        paused = paused,
                        playbackRate = rate,
                        source = source
                    )
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to parse sniffer event: ${t.message}")
        }
    }
}
