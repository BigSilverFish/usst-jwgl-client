package cn.edu.usst.jwgl.ui.ai

import android.content.Context
import cn.edu.usst.jwgl.data.demo.DemoModeManager
import cn.edu.usst.jwgl.data.local.AuthPreferences

// Bind each store to its owner once. Late replies must never follow an account switch.
internal fun aiAccountKey(context: Context): String? =
    if (DemoModeManager.isActive) null else aiAccountKey(AuthPreferences.currentStudentId(context))

@OptIn(ExperimentalStdlibApi::class)
internal fun aiAccountKey(studentId: String): String? =
    studentId.trim().takeIf { it.isNotEmpty() && it != DemoModeManager.DEMO_STUDENT_ID }
        ?.toByteArray(Charsets.UTF_8)?.toHexString()
