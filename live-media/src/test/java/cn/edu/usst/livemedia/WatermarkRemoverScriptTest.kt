package cn.edu.usst.livemedia

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class WatermarkRemoverScriptTest {

    private fun loadWatermarkScript(): String {
        val candidates = listOf(
            File("src/main/assets/live_core/watermark-remover.js"),
            File("live-media/src/main/assets/live_core/watermark-remover.js")
        )
        val file = candidates.firstOrNull { it.exists() }
            ?: error("watermark-remover.js not found from cwd=${File(".").absolutePath}")
        return file.readText(Charsets.UTF_8)
    }

    @Test
    fun ensureStyleInRoot_guardsDocumentFragmentBeforeDirectAppend() {
        val js = loadWatermarkScript()
        assertTrue(
            "watermark-remover.js must guard root.nodeType === 11 before direct root.appendChild(style)",
            js.contains("else if (root.nodeType === 11 && typeof root.appendChild === 'function')")
        )
    }

    @Test
    fun loadingInit_checksHeadOrDocumentElementBeforeInjectingStyle() {
        val js = loadWatermarkScript()
        assertTrue(
            "watermark-remover.js must check document.head || document.documentElement while loading",
            js.contains("if (document.head || document.documentElement)")
        )
    }
}
