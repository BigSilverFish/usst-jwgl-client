package cn.edu.usst.jwgl.ui

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class AndroidCompatibilityTest {
    @Test fun nextCourseLayoutUsesOnlySupportedRemoteViews() {
        val layout = File("src/main/res/layout/widget_next_course.xml")
        val xml = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(layout)
        val nodes = xml.getElementsByTagName("*")
        val supported = setOf("LinearLayout", "RelativeLayout", "FrameLayout", "ImageView", "ImageButton",
            "TextView", "Button", "ProgressBar", "TextClock", "Chronometer")
        for (i in 0 until nodes.length) {
            val tag = nodes.item(i).nodeName
            assertTrue("Unsupported RemoteViews tag: $tag", tag in supported)
        }
    }

    @Test fun fullscreenBackAndDestroyDoNotLinkApi26Getter() {
        // Check compiled references, including the generated back-press callback, on the JVM.
        val activity = JwglWebActivity::class.java
        val getter = "getWebChromeClient"
        val classes = listOf(activity) + activity.declaredClasses
        for (type in classes) {
            val bytes = type.getResourceAsStream("/" + type.name.replace('.', '/') + ".class")!!.use { it.readBytes() }
            assertFalse(type.name, bytes.toString(Charsets.ISO_8859_1).contains(getter))
        }
    }
}
