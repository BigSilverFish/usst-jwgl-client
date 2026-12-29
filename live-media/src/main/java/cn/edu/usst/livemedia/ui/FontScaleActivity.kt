package cn.edu.usst.livemedia.ui

import android.content.Context
import androidx.appcompat.app.AppCompatActivity

/**
 * 共享字体缩放基类 Activity：在 attachBaseContext 阶段按用户策略收敛 fontScale，
 * 并在返回前台时检测策略是否变更，变更则自动重建。
 */
open class FontScaleActivity : AppCompatActivity() {

    private var appliedFontScaleMode: Int = FontScaleConfig.MODE_CLAMPED

    override fun attachBaseContext(newBase: Context) {
        appliedFontScaleMode = FontScaleConfig.getMode(newBase)
        super.attachBaseContext(FontScaleConfig.wrapContext(newBase))
    }

    override fun onResume() {
        super.onResume()
        if (FontScaleConfig.getMode(this) != appliedFontScaleMode && !isFinishing && !isDestroyed) {
            recreate()
        }
    }
}
