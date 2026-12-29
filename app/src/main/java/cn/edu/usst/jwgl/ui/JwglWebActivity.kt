package cn.edu.usst.jwgl.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.os.Bundle
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import android.Manifest
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.webkit.PermissionRequest
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.MenuItemCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import android.content.res.Configuration
import android.util.Base64
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.view.ViewCompat
import androidx.core.view.updatePadding
import android.graphics.Color
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.MediaStore
import androidx.core.content.FileProvider
import cn.edu.usst.jwgl.BuildConfig
import cn.edu.usst.jwgl.R
import cn.edu.usst.jwgl.data.local.AuthPreferences
import cn.edu.usst.jwgl.data.local.ChaoXingPreferences
import cn.edu.usst.jwgl.data.model.TronClassRollcall
import cn.edu.usst.jwgl.data.network.JwglClient
import cn.edu.usst.jwgl.data.network.LiveUsstClient
import cn.edu.usst.jwgl.data.network.TronClassClient
import cn.edu.usst.jwgl.databinding.ActivityWebViewBinding
import cn.edu.usst.jwgl.ui.tronclass.ChaoXingNavigator
import cn.edu.usst.jwgl.util.CookieSyncHelper
import cn.edu.usst.livemedia.R as LiveMediaR
import cn.edu.usst.livemedia.api.LiveMediaController
import cn.edu.usst.livemedia.api.LiveMediaHostBridge
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import android.view.Menu
import android.view.MenuItem
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URI

class JwglWebActivity : BaseActivity() {

    companion object {
        private const val TAG = "JwglWebActivity"
        const val DEFAULT_TARGET_URL = "https://jwgl.usst.edu.cn/sso/jziotlogin"
        const val COURSE_SELECTION_TARGET_URL = "https://jwgl.usst.edu.cn/jwglxt/xsxk/zzxkyzb_cxZzxkYzbIndex.html?gnmkdm=N253512&layout=default"
        const val XG_TARGET_URL = "https://new2017.webvpn.usst.edu.cn/default.aspx"
        const val LIVE_TARGET_URL = "https://live.usst.edu.cn/jy-application-resourcemanage/oauth2/authorize?json=0&returnUri=https%3A%2F%2Flive.usst.edu.cn%2Fjy-mobile-resourcemanage-ui%2F%23%2FliveList%3Ftype%3Dcas"
        const val LIVE_DESKTOP_TARGET_URL = "https://live.usst.edu.cn/jy-application-resourcemanage/oauth2/authorize?json=0&returnUri=https%3A%2F%2Flive.usst.edu.cn%2Fjy-application-resourcemanage-ui%2F%3Ftype%3Dcas"
        const val EXTRA_URL = "extra_target_url"
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_SEARCH_QUERY = "extra_search_query"
        const val EXTRA_TARGET_DATE = "extra_target_date"
        const val EXTRA_TARGET_NODE = "extra_target_node"
        const val EXTRA_ENABLE_LIVE_NUMBER_FAB = "extra_enable_live_number_fab"
        const val EXTRA_ROLLCALL_ID = "extra_rollcall_id"
        const val EXTRA_COURSE_NAME = "extra_course_name"
        const val EXTRA_NAVIGATE_TO_LIVE = "extra_navigate_to_live"
        const val EXTRA_CHAOXING_SIGN_MODE = "extra_chaoxing_sign_mode"
        const val EXTRA_CHAOXING_SIGN_ACTIVE_ID = "extra_chaoxing_sign_active_id"
        const val EXTRA_CHAOXING_SIGN_COURSE_ID = "extra_chaoxing_sign_course_id"
        const val EXTRA_CHAOXING_SIGN_CLASS_ID = "extra_chaoxing_sign_class_id"

        const val RESULT_EXTRA_CHAOXING_SIGN_ACTIVE_ID = "result_cx_sign_active_id"
        const val RESULT_EXTRA_CHAOXING_SIGN_COMPLETED = "result_cx_sign_completed"
        const val RESULT_EXTRA_CHAOXING_SIGN_COURSE_ID = "result_cx_sign_course_id"
        const val RESULT_EXTRA_CHAOXING_SIGN_CLASS_ID = "result_cx_sign_class_id"

        private const val MENU_LIVE_MEDIA_PANEL = Menu.FIRST + 110

        internal fun sanitizeExternalBrowserUrl(rawUrl: String): String {
            val host = runCatching { URI(rawUrl).host?.lowercase() }.getOrNull()
                ?: return rawUrl
            if (host != "live.usst.edu.cn") return rawUrl
            val lower = rawUrl.lowercase()
            if (!lower.contains("type=cas")) return rawUrl
            return when {
                lower.contains("jy-application-resourcemanage-ui") ->
                    "https://live.usst.edu.cn/jy-application-resourcemanage-ui/"
                lower.contains("jy-mobile-resourcemanage-ui") ->
                    "https://live.usst.edu.cn/jy-mobile-resourcemanage-ui/"
                else -> rawUrl
            }
        }

        internal fun resolveDesktopToggleTargetUrl(
            currentUrl: String?,
            fallbackTargetUrl: String,
            isDesktopMode: Boolean
        ): String? {
            val effective = (currentUrl ?: fallbackTargetUrl).lowercase()
            if (!effective.contains("live.usst.edu.cn")) return null
            return if (isDesktopMode) LIVE_DESKTOP_TARGET_URL else LIVE_TARGET_URL
        }

        internal fun isAuthOrBootstrapHistoryUrl(rawUrl: String?): Boolean {
            val u = rawUrl?.trim()?.lowercase().orEmpty()
            if (u.isEmpty() || u == "about:blank") return true
            return u.contains("/authserver/") ||
                u.contains("login") ||
                u.contains("ticket=") ||
                (u.contains("cas") && u.contains("service=")) ||
                u.contains("/oauth2/authorize") ||
                u.contains("type=cas")
        }

        internal fun isLivePlaybackHistoryUrl(rawUrl: String?): Boolean {
            val u = rawUrl?.lowercase().orEmpty()
            if (!u.contains("live.usst.edu.cn")) return false
            return u.contains("/play-video") || u.contains("/play-live") || u.contains("/play-center")
        }

        internal fun isLiveResourceManagementUrl(rawUrl: String?): Boolean {
            val u = rawUrl?.lowercase().orEmpty()
            if (!u.contains("live.usst.edu.cn")) return false
            if (isLivePlaybackHistoryUrl(u) || isAuthOrBootstrapHistoryUrl(u)) return false
            return u.contains("jy-application-resourcemanage-ui") || u.contains("jy-mobile-resourcemanage-ui")
        }

        internal fun computeSafeBackSteps(historyUrls: List<String>, currentIndex: Int): Int {
            if (currentIndex !in 1 until historyUrls.size) return 0
            val currentUrl = historyUrls[currentIndex]
            val onLiveResourceHome = isLiveResourceManagementUrl(currentUrl)
            val onLivePlayback = isLivePlaybackHistoryUrl(currentUrl)
            for (i in currentIndex - 1 downTo 0) {
                val itemUrl = historyUrls[i]
                if (isAuthOrBootstrapHistoryUrl(itemUrl)) continue
                if (onLiveResourceHome && itemUrl.lowercase().contains("live.usst.edu.cn")) continue
                if (onLivePlayback && isLivePlaybackHistoryUrl(itemUrl)) continue
                if (itemUrl.equals(currentUrl, ignoreCase = true)) continue
                return i - currentIndex
            }
            return 0
        }

        fun createChaoXingSignIntent(
            context: Context,
            url: String,
            title: String,
            activeId: Long,
            courseId: String? = null,
            classId: String? = null
        ): Intent {
            return Intent(context, JwglWebActivity::class.java).apply {
                putExtra(EXTRA_URL, url)
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_CHAOXING_SIGN_MODE, true)
                putExtra(EXTRA_CHAOXING_SIGN_ACTIVE_ID, activeId)
                if (!courseId.isNullOrBlank()) {
                    putExtra(EXTRA_CHAOXING_SIGN_COURSE_ID, courseId)
                }
                if (!classId.isNullOrBlank()) {
                    putExtra(EXTRA_CHAOXING_SIGN_CLASS_ID, classId)
                }
            }
        }

        fun start(
            context: Context,
            url: String = DEFAULT_TARGET_URL,
            title: String? = null,
            searchQuery: String? = null,
            targetDate: String? = null,
            targetNode: Int = -1
        ) {
            val intent = Intent(context, JwglWebActivity::class.java).apply {
                putExtra(EXTRA_URL, url)
                if (title != null) {
                    putExtra(EXTRA_TITLE, title)
                }
                if (searchQuery != null) {
                    putExtra(EXTRA_SEARCH_QUERY, searchQuery)
                }
                if (targetDate != null) {
                    putExtra(EXTRA_TARGET_DATE, targetDate)
                }
                if (targetNode > 0) {
                    putExtra(EXTRA_TARGET_NODE, targetNode)
                }
            }
            context.startActivity(intent)
        }

        fun startForNumberRollcall(
            context: Context,
            rollcallId: Long,
            courseName: String? = null
        ) {
            val intent = Intent(context, JwglWebActivity::class.java).apply {
                putExtra(EXTRA_URL, LIVE_TARGET_URL)
                putExtra(EXTRA_TITLE, "课堂直播 · ${courseName ?: "签到口令"}")
                if (!courseName.isNullOrBlank()) {
                    putExtra(EXTRA_SEARCH_QUERY, courseName)
                }
                putExtra(EXTRA_ENABLE_LIVE_NUMBER_FAB, true)
                putExtra(EXTRA_NAVIGATE_TO_LIVE, true)
                putExtra(EXTRA_ROLLCALL_ID, rollcallId)
                putExtra(EXTRA_COURSE_NAME, courseName)
            }
            context.startActivity(intent)
        }
    }

    private lateinit var binding: ActivityWebViewBinding
    private var customVideoView: View? = null
    // WebView.getWebChromeClient() is unavailable on Android 7.
    private lateinit var videoChromeClient: WebChromeClient
    private var customVideoCallback: WebChromeClient.CustomViewCallback? = null
    private var casAttemptCount = 0
    private var searchQuery: String? = null
    private var targetDate: String? = null
    private var targetNode: Int = -1
    private var isDesktopMode = false
    private var isLiveNavigation = false
    private var isChaoXingSignMode = false
    private var chaoXingSignActiveId: Long = 0L
    private var chaoXingSignCourseId: String? = null
    private var chaoXingSignClassId: String? = null
    private var chaoXingSignDetectedSuccess = false
    private var chaoXingSignProbeJob: Job? = null
    private var filePathCallback: android.webkit.ValueCallback<Array<Uri>>? = null
    private var pendingCameraPhotoUri: Uri? = null
    private var pendingCameraPhotoFile: File? = null

    private var liveMediaController: LiveMediaController? = null
    private var itemLiveMediaPanel: MenuItem? = null

    private val fileChooserLauncher = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            val intentData = result.data
            val results = when {
                intentData?.data != null -> arrayOf(intentData.data!!)
                intentData?.clipData != null -> {
                    val clip = intentData.clipData!!
                    Array(clip.itemCount) { clip.getItemAt(it).uri }
                }
                pendingCameraPhotoFile?.let { it.exists() && it.length() > 0L } == true -> {
                    pendingCameraPhotoUri?.let { arrayOf(it) }
                }
                else -> null
            }
            filePathCallback?.onReceiveValue(results)
        } else {
            filePathCallback?.onReceiveValue(null)
        }
        pendingCameraPhotoUri = null
        pendingCameraPhotoFile = null
        filePathCallback = null
    }

    private var pendingPermissionRequest: PermissionRequest? = null



    private val cameraPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (isGranted) {
            pendingPermissionRequest?.grant(pendingPermissionRequest?.resources)
            pendingPermissionRequest = null
        } else {
            pendingPermissionRequest?.deny()
            pendingPermissionRequest = null
            Toast.makeText(this, "需要相机权限以进行扫码", Toast.LENGTH_SHORT).show()
        }
    }

    private var pendingGeolocationCallback: android.webkit.GeolocationPermissions.Callback? = null
    private var pendingGeolocationOrigin: String? = null

    private val locationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val fineGranted = permissions[Manifest.permission.ACCESS_FINE_LOCATION] == true
        val coarseGranted = permissions[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        val granted = fineGranted || coarseGranted
        if (granted) {
            pendingGeolocationCallback?.invoke(pendingGeolocationOrigin, true, false)
        } else {
            pendingGeolocationCallback?.invoke(pendingGeolocationOrigin, false, false)
            Toast.makeText(this, "需要定位权限以完成课堂签到", Toast.LENGTH_SHORT).show()
        }
        pendingGeolocationCallback = null
        pendingGeolocationOrigin = null
    }

    inner class LiveNavInterface {
        @android.webkit.JavascriptInterface
        fun onEpisodeFound(episodeInfo: String) {
            runOnUiThread {
                Toast.makeText(this@JwglWebActivity, "已自动跳转至：$episodeInfo", Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)

        val isDarkMode = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        window.navigationBarColor = if (!isDarkMode && Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            Color.parseColor("#55000000")
        } else {
            Color.TRANSPARENT
        }

        binding = ActivityWebViewBinding.inflate(layoutInflater)
        setContentView(binding.root)

        val insetsController = WindowCompat.getInsetsController(window, window.decorView)
        insetsController.isAppearanceLightStatusBars = !isDarkMode
        insetsController.isAppearanceLightNavigationBars = !isDarkMode

        val density = resources.displayMetrics.density
        val resId = resources.getIdentifier("status_bar_height", "dimen", "android")
        val fallbackStatusTop = if (resId > 0) maxOf(resources.getDimensionPixelSize(resId), (36 * density).toInt()) else (36 * density).toInt()
        binding.viewStatusBarSpacer.layoutParams.height = fallbackStatusTop

        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { _, insets ->
            val statusBar = insets.getInsets(WindowInsetsCompat.Type.statusBars())
            val navBar = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
            val topPad = if (statusBar.top > 0) statusBar.top else fallbackStatusTop
            binding.viewStatusBarSpacer.layoutParams.height = topPad
            binding.viewStatusBarSpacer.requestLayout()
            binding.layoutNormalWeb.updatePadding(bottom = navBar.bottom)
            insets
        }

        val rawTargetUrl = intent.getStringExtra(EXTRA_URL) ?: DEFAULT_TARGET_URL
        val targetUrl = sanitizeAndValidateUrl(rawTargetUrl)
        val customTitle = intent.getStringExtra(EXTRA_TITLE)
        searchQuery = intent.getStringExtra(EXTRA_SEARCH_QUERY)
        targetDate = intent.getStringExtra(EXTRA_TARGET_DATE)
        targetNode = intent.getIntExtra(EXTRA_TARGET_NODE, -1)
        isChaoXingSignMode = intent.getBooleanExtra(EXTRA_CHAOXING_SIGN_MODE, false)
        chaoXingSignActiveId = intent.getLongExtra(EXTRA_CHAOXING_SIGN_ACTIVE_ID, 0L)
        chaoXingSignCourseId = intent.getStringExtra(EXTRA_CHAOXING_SIGN_COURSE_ID)
        chaoXingSignClassId = intent.getStringExtra(EXTRA_CHAOXING_SIGN_CLASS_ID)

        // Responsively select UA based on screen size:
        // Phones (< 600dp) default to Mobile UA for optimal touch and mobile layout
        // Tablets/Desktops (>= 600dp) default to Desktop UA (disabled in Chaoxing sign mode)
        val smallestWidthDp = resources.configuration.smallestScreenWidthDp
        isDesktopMode = if (isChaoXingSignMode) false else smallestWidthDp >= 600

        if (!customTitle.isNullOrBlank()) {
            binding.toolbar.title = customTitle
        }

        setupToolbar(targetUrl)
        if (isChaoXingSignMode) {
            publishChaoXingSignResult(completed = false)
            binding.cardRollcallBanner.visibility = View.VISIBLE
            binding.pbRollcallScanning.visibility = View.GONE
            binding.ivRollcallStatusIcon.visibility = View.VISIBLE
            binding.ivRollcallStatusIcon.setImageResource(R.drawable.ic_check_circle)
            binding.tvRollcallBannerTitle.text = "请在网页内完成签到及人机验证，完成后返回即可"
        }
        initWebView(targetUrl)
        handleBackPress()
        prepareAndLoad(targetUrl)

        val isNumberFabEnabled = intent.getBooleanExtra(EXTRA_ENABLE_LIVE_NUMBER_FAB, false)
        isLiveNavigation = intent.getBooleanExtra(EXTRA_NAVIGATE_TO_LIVE, false) || isNumberFabEnabled
        val rollcallId = intent.getLongExtra(EXTRA_ROLLCALL_ID, 0L)
        val rollcallCourseName = intent.getStringExtra(EXTRA_COURSE_NAME)
        if (isNumberFabEnabled) {
            setupNumberRollcallFab(rollcallId, rollcallCourseName)
        }
    }

    /**
     * 🎯 数字口令签到联动悬浮按键
     * 点击弹出轻量数字输入面板，成功后自动关闭直播页
     */
    private fun setupNumberRollcallFab(rollcallId: Long, courseName: String?) {
        binding.fabNumberRollcall.visibility = View.VISIBLE
        binding.fabNumberRollcall.bringToFront()

        // 展开友好提示横幅，并确保绝对不尝试扫描二维码
        binding.cardRollcallBanner.visibility = View.VISIBLE
        binding.pbRollcallScanning.visibility = View.GONE
        binding.ivRollcallStatusIcon.visibility = View.VISIBLE
        binding.ivRollcallStatusIcon.setImageResource(R.drawable.ic_dialpad)
        binding.tvRollcallBannerTitle.text = "请关注大屏展示的 4 位数字口令，点击右下角按钮直接输入"

        binding.fabNumberRollcall.setOnClickListener {
            val dialog = cn.edu.usst.jwgl.ui.tronclass.NumberRollcallBottomSheetDialog.newInstance(rollcallId, courseName)
            dialog.setOnSignSuccessListener {
                cn.edu.usst.jwgl.ui.tronclass.TronClassFragment.onRollcallCompleted(rollcallId)
                Toast.makeText(this, "数字口令签到成功，已自动返回！", Toast.LENGTH_SHORT).show()
                binding.fabNumberRollcall.postDelayed({
                    finish()
                }, 300)
            }
            dialog.show(supportFragmentManager, "live_number_rollcall")
        }
    }

    private fun isAllowedTargetHost(host: String?): Boolean {
        if (host.isNullOrBlank()) return false
        val lower = host.lowercase()
        return lower == "usst.edu.cn" || lower.endsWith(".usst.edu.cn") ||
               lower == "chaoxing.com" || lower.endsWith(".chaoxing.com") ||
               lower == "cldisk.com" || lower.endsWith(".cldisk.com")
    }

    private fun isAllowedUsstHost(host: String?): Boolean = isAllowedTargetHost(host)

    private fun isTrustedCasLoginUrl(rawUrl: String?): Boolean {
        if (rawUrl.isNullOrBlank()) return false
        return try {
            val lower = rawUrl.lowercase()
            (lower.contains("ids6.usst.edu.cn") || lower.contains("ids6-443.webvpn.usst.edu.cn") || lower.contains("webvpn.usst.edu.cn") || lower.contains("cas.usst.edu.cn") || lower.contains("ids.usst.edu.cn")) &&
                (lower.contains("/authserver/login") || lower.contains("/cas/login"))
        } catch (_: Exception) {
            false
        }
    }

    private fun sanitizeAndValidateUrl(url: String): String {
        val uri = try {
            Uri.parse(url)
        } catch (_: Exception) {
            null
        } ?: return DEFAULT_TARGET_URL

        val host = uri.host ?: return DEFAULT_TARGET_URL
        if (!isAllowedTargetHost(host)) {
            Log.w(TAG, "Blocked non-target URL host: $host")
            return DEFAULT_TARGET_URL
        }
        return when (uri.scheme?.lowercase()) {
            "https" -> uri.toString()
            "http" -> {
                val lowerHost = host.lowercase()
                if (lowerHost == "chaoxing.com" || lowerHost.endsWith(".chaoxing.com") ||
                    lowerHost == "cldisk.com" || lowerHost.endsWith(".cldisk.com")
                ) {
                    uri.toString()
                } else {
                    uri.buildUpon().scheme("https").build().toString()
                }
            }
            else -> DEFAULT_TARGET_URL
        }
    }

    private fun setupToolbar(targetUrl: String) {
        val textPrimaryColor = ContextCompat.getColor(this, R.color.text_primary)
        binding.toolbar.setTitleTextColor(textPrimaryColor)
        binding.toolbar.setNavigationIconTint(textPrimaryColor)
        binding.toolbar.overflowIcon?.setTint(textPrimaryColor)

        binding.toolbar.setNavigationOnClickListener {
            if (customVideoView != null) {
                videoChromeClient.onHideCustomView()
                return@setNavigationOnClickListener
            }
            performSafeBack()
        }

        binding.toolbar.inflateMenu(R.menu.menu_web_activity)
        binding.toolbar.menu.findItem(R.id.action_refresh)?.icon?.let {
            it.setTint(textPrimaryColor)
        }
        updateDesktopMenuItemTitle()

        if (!isChaoXingSignMode) {
            val mediaCtrl = LiveMediaController(
                context = this,
                scope = lifecycleScope,
                hostBridge = object : LiveMediaHostBridge {
                    override fun getOverlayRoot() = binding.root
                    override fun getWebView() = binding.webView
                    override fun getCookiesForUrl(url: String): String {
                        val webCookie = CookieManager.getInstance().getCookie(url).orEmpty()
                        if (webCookie.isNotBlank()) return webCookie
                        val parsed = url.toHttpUrlOrNull() ?: return ""
                        return JwglClient.getCookies()
                            .filter { it.matches(parsed) }
                            .joinToString("; ") { "${it.name}=${it.value}" }
                    }
                    override suspend fun getJwtToken(): String? = LiveUsstClient(this@JwglWebActivity).ensureJwtToken()
                    override fun isDesktopMode(): Boolean = this@JwglWebActivity.isDesktopMode
                }
            )
            liveMediaController = mediaCtrl
            binding.webView.addJavascriptInterface(mediaCtrl.createJsBridge(), "AndroidLiveSniffer")
            itemLiveMediaPanel = binding.toolbar.menu.add(
                Menu.NONE,
                MENU_LIVE_MEDIA_PANEL,
                90,
                getString(LiveMediaR.string.live_media_menu_entry)
            ).apply {
                setIcon(LiveMediaR.drawable.live_media_ic_subtitles)
                MenuItemCompat.setIconTintList(
                    this,
                    ContextCompat.getColorStateList(this@JwglWebActivity, R.color.text_primary)
                )
                setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM)
                isVisible = false
            }
        }

        if (!isChaoXingSignMode) {
            updateLiveSessionForPage(targetUrl.contains("live.usst.edu.cn"))
        }

        // 悬浮横幅关闭按钮
        binding.btnRollcallBannerClose.setOnClickListener {
            binding.cardRollcallBanner.visibility = View.GONE
        }

        binding.toolbar.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                R.id.action_refresh -> {
                    binding.webView.reload()
                    true
                }
                R.id.action_toggle_desktop -> {
                    isDesktopMode = !isDesktopMode
                    applyUserAgent(binding.webView.url ?: targetUrl)
                    updateDesktopMenuItemTitle()
                    val nextLiveUrl = resolveDesktopToggleTargetUrl(binding.webView.url, targetUrl, isDesktopMode)
                    if (nextLiveUrl != null) {
                        CookieSyncHelper.clearStaleLiveRootSessionCookies()
                        binding.webView.stopLoading()
                        binding.webView.loadUrl(nextLiveUrl)
                    } else {
                        binding.webView.stopLoading()
                        binding.webView.reload()
                    }
                    val toastText = if (isDesktopMode) "已切换至电脑版视图" else "已切换至手机版视图"
                    Toast.makeText(this, toastText, Toast.LENGTH_SHORT).show()
                    true
                }
                R.id.action_open_external -> {
                    val currentUrl = sanitizeExternalBrowserUrl(binding.webView.url ?: targetUrl)
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(currentUrl)))
                    } catch (e: Exception) {
                        Toast.makeText(this, "无法调用外部浏览器打开", Toast.LENGTH_SHORT).show()
                    }
                    true
                }
                MENU_LIVE_MEDIA_PANEL -> {
                    liveMediaController?.openPanel(supportFragmentManager) ?: return@setOnMenuItemClickListener false
                    true
                }
                else -> false
            }
        }
    }

    private fun updateLiveSessionForPage(isLiveUrl: Boolean) {
        itemLiveMediaPanel?.isVisible = isLiveUrl
    }



    private fun updateDesktopMenuItemTitle() {
        val menuItem = binding.toolbar.menu.findItem(R.id.action_toggle_desktop) ?: return
        menuItem.title = if (isDesktopMode) "切换为手机版" else "切换为电脑版"
    }

    private fun handleBackPress() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (customVideoView != null) {
                    videoChromeClient.onHideCustomView()
                    return
                }
                performSafeBack()
            }
        })
    }

    private fun performSafeBack() {
        if (!binding.webView.canGoBack()) {
            finish()
            return
        }
        val list = binding.webView.copyBackForwardList()
        val urls = List(list.size) { list.getItemAtIndex(it)?.url.orEmpty() }
        val targetSteps = computeSafeBackSteps(urls, list.currentIndex)
        if (targetSteps < 0) {
            binding.webView.goBackOrForward(targetSteps)
        } else {
            finish()
        }
    }

    private fun applyUserAgent(url: String) {
        val mobileChromeUa = "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36"
        val desktopChromeUa = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

        val baseUa = if (isDesktopMode) desktopChromeUa else mobileChromeUa
        val finalUa = if (url.contains("chaoxing.com") && !isChaoXingSignMode) {
            "$baseUa ChaoXingStudy/ChaoXingStudy_5.2.4"
        } else {
            baseUa
        }
        binding.webView.settings.userAgentString = finalUa
        Log.d(TAG, "Selected UA (desktopMode=$isDesktopMode) for $url: ${binding.webView.settings.userAgentString}")
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun initWebView(targetUrl: String) {
        binding.webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            setGeolocationEnabled(true)
            allowFileAccess = false
            allowContentAccess = true
            useWideViewPort = true
            loadWithOverviewMode = true
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
            mixedContentMode = if (isChaoXingSignMode || targetUrl.contains("chaoxing.com", ignoreCase = true)) {
                WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            } else {
                WebSettings.MIXED_CONTENT_NEVER_ALLOW
            }
            mediaPlaybackRequiresUserGesture = false
            textZoom = 100
        }

        if (BuildConfig.DEBUG) {
            WebView.setWebContentsDebuggingEnabled(true)
        }
        applyUserAgent(targetUrl)

        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        cookieManager.setAcceptThirdPartyCookies(binding.webView, true)

        binding.webView.addJavascriptInterface(LiveNavInterface(), "AndroidLiveNav")

        videoChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest?) {
                if (request == null) return
                val resources = request.resources
                val hasVideo = resources.contains(PermissionRequest.RESOURCE_VIDEO_CAPTURE)
                if (hasVideo) {
                    if (ContextCompat.checkSelfPermission(this@JwglWebActivity, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                        request.grant(resources)
                    } else {
                        pendingPermissionRequest = request
                        cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                    }
                } else {
                    request.grant(resources)
                }
            }

            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: android.webkit.ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?
            ): Boolean {
                this@JwglWebActivity.filePathCallback?.onReceiveValue(null)
                this@JwglWebActivity.filePathCallback = filePathCallback
                pendingCameraPhotoUri = null
                pendingCameraPhotoFile = null
                try {
                    val wantsImageCapture = isChaoXingSignMode ||
                        fileChooserParams?.acceptTypes?.any { it.startsWith("image/", ignoreCase = true) } == true ||
                        fileChooserParams?.isCaptureEnabled == true

                    val baseIntent = fileChooserParams?.createIntent() ?: Intent(Intent.ACTION_GET_CONTENT).apply {
                        type = if (wantsImageCapture) "image/*" else "*/*"
                        addCategory(Intent.CATEGORY_OPENABLE)
                    }
                    if (wantsImageCapture && baseIntent.type.isNullOrBlank()) {
                        baseIntent.type = "image/*"
                    }

                    val launchIntent = if (
                        wantsImageCapture &&
                        ContextCompat.checkSelfPermission(this@JwglWebActivity, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
                    ) {
                        val photoDir = File(cacheDir, "pending_uploads").apply { mkdirs() }
                        val photoFile = File(photoDir, "cx_sign_${System.currentTimeMillis()}.jpg")
                        val photoUri = FileProvider.getUriForFile(
                            this@JwglWebActivity,
                            "${packageName}.fileprovider",
                            photoFile
                        )
                        pendingCameraPhotoFile = photoFile
                        pendingCameraPhotoUri = photoUri

                        val cameraIntent = Intent(MediaStore.ACTION_IMAGE_CAPTURE).apply {
                            putExtra(MediaStore.EXTRA_OUTPUT, photoUri)
                            addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        Intent.createChooser(baseIntent, "选择照片或拍照").apply {
                            putExtra(Intent.EXTRA_INITIAL_INTENTS, arrayOf(cameraIntent))
                        }
                    } else {
                        baseIntent
                    }

                    fileChooserLauncher.launch(launchIntent)
                    return true
                } catch (e: Exception) {
                    this@JwglWebActivity.filePathCallback = null
                    pendingCameraPhotoUri = null
                    pendingCameraPhotoFile = null
                    return false
                }
            }

            override fun onGeolocationPermissionsShowPrompt(
                origin: String?,
                callback: android.webkit.GeolocationPermissions.Callback?
            ) {
                if (callback == null) return
                val fineGranted = ContextCompat.checkSelfPermission(
                    this@JwglWebActivity,
                    Manifest.permission.ACCESS_FINE_LOCATION
                ) == PackageManager.PERMISSION_GRANTED
                val coarseGranted = ContextCompat.checkSelfPermission(
                    this@JwglWebActivity,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                ) == PackageManager.PERMISSION_GRANTED

                if (fineGranted || coarseGranted) {
                    callback.invoke(origin, true, false)
                } else {
                    pendingGeolocationCallback = callback
                    pendingGeolocationOrigin = origin
                    locationPermissionLauncher.launch(
                        arrayOf(
                            Manifest.permission.ACCESS_FINE_LOCATION,
                            Manifest.permission.ACCESS_COARSE_LOCATION
                        )
                    )
                }
            }

            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                if (newProgress < 100) {
                    binding.progressBar.visibility = View.VISIBLE
                    binding.progressBar.progress = newProgress
                } else {
                    binding.progressBar.visibility = View.GONE
                }
            }

            override fun onReceivedTitle(view: WebView?, title: String?) {
                super.onReceivedTitle(view, title)
                if (!title.isNullOrBlank() && !title.startsWith("http") && !title.contains("统一身份认证") && !title.contains("登录")) {
                    binding.toolbar.title = title
                    val textPrimaryColor = ContextCompat.getColor(this@JwglWebActivity, R.color.text_primary)
                    binding.toolbar.setTitleTextColor(textPrimaryColor)
                }
            }

            override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                Log.w("WebViewConsole", "[${consoleMessage?.messageLevel()}] ${consoleMessage?.message()} (${consoleMessage?.sourceId()}:${consoleMessage?.lineNumber()})")
                return super.onConsoleMessage(consoleMessage)
            }

            override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
                if (customVideoView != null) {
                    callback?.onCustomViewHidden()
                    return
                }
                customVideoView = view
                customVideoCallback = callback

                binding.layoutNormalWeb.visibility = View.GONE
                binding.videoContainer.apply {
                    visibility = View.VISIBLE
                    removeAllViews()
                    addView(view)
                }

                // Hide status bar & navigation bar for immersive video playback
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    hide(WindowInsetsCompat.Type.systemBars())
                    systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                }
                requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                liveMediaController?.onFullscreenChanged(true)
                if (binding.fabNumberRollcall.visibility == View.VISIBLE) {
                    binding.fabNumberRollcall.bringToFront()
                }
            }

            override fun onHideCustomView() {
                if (customVideoView == null) return

                binding.videoContainer.apply {
                    removeAllViews()
                    visibility = View.GONE
                }
                binding.layoutNormalWeb.visibility = View.VISIBLE
                if (binding.fabNumberRollcall.visibility == View.VISIBLE) {
                    binding.fabNumberRollcall.bringToFront()
                }

                val callback = customVideoCallback
                customVideoView = null
                customVideoCallback = null
                callback?.onCustomViewHidden()

                // Restore status bar and normal orientation
                WindowCompat.getInsetsController(window, window.decorView).apply {
                    show(WindowInsetsCompat.Type.systemBars())
                }
                requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                liveMediaController?.onFullscreenChanged(false)
            }
        }

        binding.webView.webChromeClient = videoChromeClient
        binding.webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                liveMediaController?.onPassiveRequestSniffed(request)
                return super.shouldInterceptRequest(view, request)
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                liveMediaController?.onPageStarted(url)
                val host = url?.let { runCatching { Uri.parse(it).host }.getOrNull() }
                Log.w(TAG, "onPageStarted: host=$host, url=$url")
                if (!isTrustedCasLoginUrl(url)) {
                    casAttemptCount = 0
                }
            }

            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                super.doUpdateVisitedHistory(view, url, isReload)
                if (!isChaoXingSignMode) {
                    liveMediaController?.onUrlChanged(url)
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                binding.layoutLoading.visibility = View.GONE
                val host = url?.let { runCatching { Uri.parse(it).host }.getOrNull() }
                Log.w(TAG, "onPageFinished: host=$host, url=$url")

                // If on a successful destination page, sync fresh cookies back to JwglClient / ChaoXingClient
                if (url != null && (url.contains("jwglxt") || url.contains("index_initMenu") || url.contains("live.usst.edu.cn") || url.contains("new2017.usst.edu.cn") || url.contains("new2017.webvpn.usst.edu.cn"))) {
                    CookieSyncHelper.syncWebViewCookiesToJwgl()
                } else if (url != null && url.contains("chaoxing.com")) {
                    CookieSyncHelper.syncWebViewCookiesToChaoXing(this@JwglWebActivity)
                    if (isChaoXingSignMode) {
                        if (ChaoXingNavigator.isSignSuccessUrl(url)) {
                            onChaoXingWebSignSuccessDetected()
                        } else if (!chaoXingSignDetectedSuccess) {
                            startChaoXingSignSuccessWatcher(view)
                        }
                    }
                }

                // 1. 正方教务原生登录拦截保护：一旦落入正方原生登录页，立即强制重定向至 SSO 入口
                // （学生的账号密码为 CAS 统一认证密码，绝不能在正方原生页面登录，否则会报密码错误并触发验证码风控）
                val isZfsoftLoginPage = url != null && (
                    url.contains("login_slogin.html") ||
                    url.contains("login_sso.html") ||
                    url.contains("login_dlglxt.html")
                )
                if (isZfsoftLoginPage) {
                    Log.w(TAG, "Landed on ZFSOFT native login page. Redirecting to SSO entry...")
                    view?.loadUrl("https://jwgl.usst.edu.cn/sso/jziotlogin")
                    return
                }

                // 2. 学工一体化 WeLink 免密登录拦截保护：若被服务端错误踢到 WeLink 移动端鉴权页，立即重定向回 XG 默认入口
                if (url != null && url.contains("WeLinkLogOn.aspx", ignoreCase = true)) {
                    Log.w(TAG, "Landed on WeLinkLogOn page. Redirecting to XG default entry...")
                    view?.loadUrl(XG_TARGET_URL)
                    return
                }

                // 3. 统一身份认证 (CAS SSO) 智能自动填充与提交 (同时兼容移动端与桌面端 CAS 布局)
                val isCas = isTrustedCasLoginUrl(url) || isTrustedCasLoginUrl(view?.url)
                if (isCas) {
                    val auth = AuthPreferences(this@JwglWebActivity)
                    val studentId = auth.getStudentId()
                    val password = auth.getPassword()
                    val maskedId = if (studentId.length > 4) studentId.take(3) + "****" + studentId.takeLast(2) else studentId
                    Log.i(TAG, "CAS login page detected: attempt=$casAttemptCount, studentId='$maskedId'")
                    if (casAttemptCount < 3 && studentId.isNotEmpty() && password.isNotEmpty()) {
                        casAttemptCount++
                        Log.w(TAG, "Auto-filling CAS login form in WebView (attempt $casAttemptCount)...")
                        val quotedStudentId = JSONObject.quote(studentId)
                        val quotedPassword = JSONObject.quote(password)
                        val jsCas = """
                            (function() {
                                var errEl = document.querySelector("#msg, .auth_error, #showErrorTip, .error-message, #errorMsg");
                                if (errEl && errEl.innerText && errEl.innerText.trim().length > 0 && window.getComputedStyle(errEl).display !== 'none') {
                                    console.warn("CAS error message visible, skipping auto-login:", errEl.innerText);
                                    return;
                                }

                                var attempts = 0;
                                var timer = setInterval(function() {
                                    attempts++;
                                    if (attempts > 40) {
                                        clearInterval(timer);
                                        return;
                                    }

                                    // 同时兼容移动端 (#mobileUsername, #mobilePassword) 与桌面端 (#username, #password)
                                    var u = document.querySelector("#mobileUsername, #username, input[name='username']");
                                    var p = document.querySelector("#mobilePassword, #password, input[name='password']");
                                    var btn = document.querySelector("button#load, .login-button, button.auth_login_btn, .auth_login_btn, button[type='submit'], input[type='submit']");
                                    var form = document.querySelector("#casLoginForm, form");

                                    if (u && p) {
                                        clearInterval(timer);

                                        u.focus();
                                        u.value = $quotedStudentId;
                                        u.dispatchEvent(new Event('input', { bubbles: true }));
                                        u.dispatchEvent(new Event('change', { bubbles: true }));

                                        p.focus();
                                        p.value = $quotedPassword;
                                        p.dispatchEvent(new Event('input', { bubbles: true }));
                                        p.dispatchEvent(new Event('change', { bubbles: true }));

                                        setTimeout(function() {
                                            console.warn("Triggering CAS form submit...");
                                            if (btn) {
                                                btn.disabled = false;
                                                btn.click();
                                            } else if (form) {
                                                if (typeof form.onsubmit === 'function') {
                                                    try { form.onsubmit(); } catch(e) {}
                                                }
                                                form.submit();
                                            }
                                        }, 250);
                                    }
                                }, 100);
                            })();
                        """.trimIndent()
                        view?.evaluateJavascript(jsCas) { result ->
                            Log.w(TAG, "jsCas eval result: $result")
                        }
                    }
                }

                val isLivePage = url != null && url.contains("live.usst.edu.cn")
                if (!isChaoXingSignMode) {
                    updateLiveSessionForPage(isLivePage)
                    liveMediaController?.onPageFinished(url)
                }

                // If on the Live video platform and course/date was specified, auto-navigate to playback
                if (isLivePage) {
                    if (!searchQuery.isNullOrBlank() || !targetDate.isNullOrBlank()) {
                        val quotedQuery = JSONObject.quote(searchQuery ?: "")
                        val quotedTargetDate = JSONObject.quote(targetDate ?: "")
                        val targetNodeVal = targetNode
                        val jsSearch = if (isLiveNavigation) {
                            """
                            (function() {
                                if (window.__usst_live_nav_running) return;
                                window.__usst_live_nav_running = true;

                                var courseQuery = $quotedQuery;
                                console.log("Starting USST Live auto-navigation (LIVE STREAM mode):", courseQuery);

                                var attempts = 0;
                                var maxAttempts = 75; // ~37.5s max duration
                                var searchedCourse = false;
                                var courseClicked = false;
                                var playbackStarted = false;

                                var timer = setInterval(function() {
                                    attempts++;
                                    if (attempts > maxAttempts || playbackStarted) {
                                        clearInterval(timer);
                                        window.__usst_live_nav_running = false;
                                        return;
                                    }

                                    var hash = window.location.hash || "";

                                    // 1. If in play-live player, ensure video starts playing
                                    if (hash.indexOf('/play-live') !== -1 || hash.indexOf('/play-center') !== -1) {
                                        var playBtn = document.querySelector('.kmedia-mobile-play-btn, .kmd-m-flex-center, .icon-play');
                                        if (playBtn) playBtn.click();
                                        var video = document.querySelector('video');
                                        if (video) {
                                            video.play().catch(function(e) {});
                                            playbackStarted = true;
                                            clearInterval(timer);
                                            window.__usst_live_nav_running = false;
                                            return;
                                        }
                                    }

                                    // 2. On Mobile H5: Stay on Live tab! If on videoList, switch back to liveList
                                    if (hash.indexOf('/videoList') !== -1) {
                                        var tabs = Array.from(document.querySelectorAll('.van-tab'));
                                        var liveTab = tabs.find(function(t) { return t.innerText && t.innerText.trim() === '直播'; });
                                        if (liveTab && liveTab.getAttribute('aria-selected') !== 'true') {
                                            liveTab.click();
                                            return;
                                        }
                                    }

                                    // 3. Search and find matching live course on liveList
                                    if (hash.indexOf('/liveList') !== -1 || hash === '' || hash === '#/') {
                                        var titleEls = Array.from(document.querySelectorAll('.live-item-title, .title, .live-item'));
                                        if (titleEls.length > 0 && !courseClicked) {
                                            var target = null;
                                            if (courseQuery) {
                                                target = titleEls.find(function(el) {
                                                    var txt = el.innerText ? el.innerText.trim() : '';
                                                    return txt && (txt === courseQuery || txt.indexOf(courseQuery) !== -1 || courseQuery.indexOf(txt) !== -1);
                                                });
                                            }
                                            if (!target && !courseQuery && titleEls.length > 0) {
                                                target = titleEls[0];
                                            }

                                            if (target) {
                                                courseClicked = true;
                                                var item = target.closest('.live-item') || target.closest('.van-cell') || target;
                                                item.click();
                                                return;
                                            }
                                        }

                                        // Try searching courseQuery in search box if available and not searched
                                        if (courseQuery && !searchedCourse) {
                                            var input = document.querySelector('input[placeholder*="课程名称"]') || 
                                                        document.querySelector('.van-search__content input') || 
                                                        document.querySelector('input[type="search"]');
                                            if (input && input.value !== courseQuery) {
                                                searchedCourse = true;
                                                input.focus();
                                                input.value = courseQuery;
                                                input.dispatchEvent(new Event('input', { bubbles: true }));
                                                input.dispatchEvent(new Event('change', { bubbles: true }));
                                                input.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', keyCode: 13, bubbles: true }));
                                                input.dispatchEvent(new KeyboardEvent('keypress', { key: 'Enter', keyCode: 13, bubbles: true }));
                                                input.dispatchEvent(new KeyboardEvent('keyup', { key: 'Enter', keyCode: 13, bubbles: true }));
                                                return;
                                            }
                                        }
                                    }

                                    // 4. Desktop mode
                                    if (hash.indexOf('/liveCourse') !== -1 || hash.indexOf('/home') !== -1) {
                                        var desktopLiveCards = Array.from(document.querySelectorAll('*')).filter(function(el) {
                                            return el.children.length === 0 && el.innerText && (el.innerText.trim() === courseQuery || el.innerText.indexOf(courseQuery) !== -1);
                                        });
                                        if (desktopLiveCards.length > 0 && !courseClicked) {
                                            courseClicked = true;
                                            desktopLiveCards[0].click();
                                            return;
                                        }
                                    }
                                }, 500);
                            })();
                            """.trimIndent()
                        } else {
                            """
                            (function() {
                                if (window.__usst_live_nav_running) return;
                                window.__usst_live_nav_running = true;

                                var courseQuery = $quotedQuery;
                                var targetDate = $quotedTargetDate;
                                var targetNode = $targetNodeVal;

                            console.log("Starting USST Live auto-navigation:", courseQuery, targetDate, targetNode);

                            var attempts = 0;
                            var maxAttempts = 75; // ~37.5s max duration
                            var searchedCourse = false;
                            var openedCourse = false;
                            var episodeSelected = false;

                            var timer = setInterval(function() {
                                attempts++;
                                if (attempts > maxAttempts || episodeSelected) {
                                    clearInterval(timer);
                                    window.__usst_live_nav_running = false;
                                    return;
                                }

                                var hash = window.location.hash || "";

                                // ==========================================
                                // 1. Mobile H5 Flow (jy-mobile-resourcemanage-ui)
                                // ==========================================

                                // Step A: Switch to "点播" tab if on liveList
                                if (hash.indexOf('/liveList') !== -1 || (!hash.indexOf('/videoList') !== -1 && !hash.indexOf('/play-video') !== -1)) {
                                    var tabs = Array.from(document.querySelectorAll('.van-tab'));
                                    var vodTab = tabs.find(function(t) { return t.innerText && t.innerText.trim() === '点播'; });
                                    if (vodTab && vodTab.getAttribute('aria-selected') !== 'true') {
                                        vodTab.click();
                                        return;
                                    }
                                }

                                // Step B & C: On videoList, search course and click it
                                if (hash.indexOf('/videoList') !== -1) {
                                    var input = document.querySelector('input[placeholder*="课程名称"]');
                                    if (input && courseQuery) {
                                        if (!searchedCourse && input.value !== courseQuery) {
                                            searchedCourse = true;
                                            input.focus();
                                            input.value = courseQuery;
                                            input.dispatchEvent(new Event('input', { bubbles: true }));
                                            input.dispatchEvent(new Event('change', { bubbles: true }));
                                            input.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', keyCode: 13, bubbles: true }));
                                            input.dispatchEvent(new KeyboardEvent('keypress', { key: 'Enter', keyCode: 13, bubbles: true }));
                                            input.dispatchEvent(new KeyboardEvent('keyup', { key: 'Enter', keyCode: 13, bubbles: true }));
                                            return;
                                        }

                                        if (!openedCourse) {
                                            var titleEls = Array.from(document.querySelectorAll('.vod-item-title'));
                                            if (titleEls.length > 0) {
                                                var targetCourse = titleEls.find(function(el) { return el.innerText && el.innerText.trim() === courseQuery; }) ||
                                                                     titleEls.find(function(el) { return el.innerText && el.innerText.indexOf(courseQuery) !== -1; }) ||
                                                                     titleEls.find(function(el) { return el.innerText && courseQuery.indexOf(el.innerText.trim()) !== -1; });
                                                if (targetCourse) {
                                                    openedCourse = true;
                                                    var item = targetCourse.closest('.vod-item') || targetCourse;
                                                    item.click();
                                                    return;
                                                }
                                            }
                                        }
                                    }
                                }

                                // Step D: On play-video, locate the episode matching targetDate & targetNode
                                if (hash.indexOf('/play-video') !== -1) {
                                    var cards = Array.from(document.querySelectorAll('.selection-card'));
                                    if (cards.length === 0) {
                                        return; // still loading episodes
                                    }

                                    function matchEpisode(cardList) {
                                        if (!targetDate) return cardList[0];
                                        
                                        // 1. Both targetDate AND node
                                        if (targetNode > 0) {
                                            var n1 = '第' + targetNode + '节';
                                            var n2 = '第 ' + targetNode + ' 节';
                                            var m1 = cardList.find(function(c) {
                                                var text = c.innerText;
                                                return text.indexOf(targetDate) !== -1 && (text.indexOf(n1) !== -1 || text.indexOf(n2) !== -1);
                                            });
                                            if (m1) return m1;
                                        }

                                        // 2. Exact targetDate (e.g. 2026-09-30)
                                        var m2 = cardList.find(function(c) { return c.innerText.indexOf(targetDate) !== -1; });
                                        if (m2) return m2;

                                        // 3. Short date (MM-dd, e.g. 09-30)
                                        if (targetDate.indexOf('-') !== -1) {
                                            var shortDate = targetDate.substring(5);
                                            var m3 = cardList.find(function(c) { return c.innerText.indexOf(shortDate) !== -1; });
                                            if (m3) return m3;
                                        }
                                        return null;
                                    }

                                    var matchedCard = matchEpisode(cards);

                                    // If not found in initial horizontal list, try opening the full "共计 X 节" sheet
                                    if (!matchedCard) {
                                        var moreBtn = document.querySelector('.title-box-right');
                                        if (moreBtn && !document.querySelector('.selection-more')) {
                                            moreBtn.click();
                                            return;
                                        }
                                        var popup = document.querySelector('.selection-more');
                                        if (popup) {
                                            var popupCards = Array.from(popup.querySelectorAll('.selection-card'));
                                            matchedCard = matchEpisode(popupCards);
                                        }
                                    }

                                    if (matchedCard) {
                                        episodeSelected = true;
                                        clearInterval(timer);
                                        window.__usst_live_nav_running = false;
                                        
                                        var matchedText = matchedCard.innerText.replace(/\s+/g, ' ');
                                        matchedCard.click();

                                        if (window.AndroidLiveNav && window.AndroidLiveNav.onEpisodeFound) {
                                            window.AndroidLiveNav.onEpisodeFound(matchedText);
                                        }

                                        // Auto-start video playback
                                        setTimeout(function() {
                                            var playBtn = document.querySelector('.kmedia-mobile-play-btn, .kmd-m-flex-center, .icon-play');
                                            if (playBtn) playBtn.click();
                                            var video = document.querySelector('video');
                                            if (video) {
                                                video.play().catch(function(e) { console.log("video play error:", e); });
                                            }
                                        }, 500);
                                        return;
                                    }
                                }

                                // ==========================================
                                // 2. Desktop Web Flow (jy-application-resourcemanage-ui)
                                // ==========================================
                                if (hash.indexOf('/home') !== -1 || hash.indexOf('/liveCourse') !== -1 || hash.indexOf('/vodCourse') !== -1) {
                                    var desktopCards = Array.from(document.querySelectorAll('*')).filter(function(el) {
                                        return el.children.length === 0 && el.innerText && (el.innerText.trim() === courseQuery || el.innerText.indexOf(courseQuery) !== -1);
                                    });
                                    if (desktopCards.length > 0 && !openedCourse) {
                                        openedCourse = true;
                                        desktopCards[0].click();
                                        return;
                                    }
                                }

                                if (hash.indexOf('/play-center') !== -1 && targetDate) {
                                    var desktopEpisodes = Array.from(document.querySelectorAll('.bottom-left, .list-item, .time')).filter(function(el) {
                                        return el.innerText && el.innerText.indexOf(targetDate) !== -1;
                                    });
                                    if (desktopEpisodes.length > 0 && !episodeSelected) {
                                        episodeSelected = true;
                                        clearInterval(timer);
                                        window.__usst_live_nav_running = false;
                                        var dtItem = desktopEpisodes[0].closest('.list-item') || desktopEpisodes[0];
                                        dtItem.click();
                                        if (window.AndroidLiveNav && window.AndroidLiveNav.onEpisodeFound) {
                                            window.AndroidLiveNav.onEpisodeFound(dtItem.innerText.replace(/\s+/g, ' '));
                                        }
                                    }
                                }
                            }, 500);
                        })();
                        """.trimIndent()
                    }
                    view?.evaluateJavascript(jsSearch, null)
                }
            }

            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                super.onReceivedError(view, request, error)
                Log.w(
                    TAG,
                    "onReceivedError: mainFrame=${request?.isForMainFrame}, code=${error?.errorCode}, desc=${error?.description}, url=${request?.url}"
                )
            }

            override fun onReceivedHttpError(
                view: WebView?,
                request: WebResourceRequest?,
                errorResponse: WebResourceResponse?
            ) {
                super.onReceivedHttpError(view, request, errorResponse)
                Log.w(
                    TAG,
                    "onReceivedHttpError: mainFrame=${request?.isForMainFrame}, status=${errorResponse?.statusCode}, url=${request?.url}"
                )
            }

            override fun onReceivedSslError(
                view: WebView?,
                handler: SslErrorHandler?,
                error: SslError?
            ) {
                Log.w(
                    TAG,
                    "onReceivedSslError: primaryError=${error?.primaryError}, url=${error?.url}"
                )
                super.onReceivedSslError(view, handler, error)
            }

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val uri = request?.url ?: return false
                val scheme = uri.scheme?.lowercase() ?: return true
                val host = uri.host

                if (scheme != "http" && scheme != "https") {
                    return true
                }

                if (uri.path?.contains("WeLinkLogOn.aspx", ignoreCase = true) == true) {
                    Log.w(TAG, "Intercepted WeLinkLogOn navigation. Redirecting to XG default entry...")
                    view?.loadUrl(XG_TARGET_URL)
                    return true
                }

                if (isChaoXingSignMode && !request.isForMainFrame && scheme == "https" &&
                    ChaoXingNavigator.isAllowedChaoXingSignSubframeHost(host)
                ) {
                    return false
                }

                if (!isAllowedTargetHost(host)) {
                    Log.w(TAG, "Blocked navigation to external host: $host")
                    if (request?.isForMainFrame == true && request.hasGesture()) {
                        Toast.makeText(this@JwglWebActivity, "仅支持在应用内访问校内及课程平台链接", Toast.LENGTH_SHORT).show()
                    }
                    return true
                }

                if (scheme == "http" && host?.lowercase()?.endsWith("chaoxing.com") != true) {
                    val httpsUrl = uri.buildUpon().scheme("https").build().toString()
                    view?.loadUrl(httpsUrl)
                    return true
                }

                return false
            }

            @Deprecated("Deprecated in Java")
            override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean {
                if (url == null) return false
                val uri = Uri.parse(url)
                val scheme = uri.scheme?.lowercase() ?: return true
                val host = uri.host
                if (scheme != "http" && scheme != "https") return true
                if (uri.path?.contains("WeLinkLogOn.aspx", ignoreCase = true) == true) {
                    Log.w(TAG, "Intercepted WeLinkLogOn navigation. Redirecting to XG default entry...")
                    view?.loadUrl(XG_TARGET_URL)
                    return true
                }
                if (!isAllowedTargetHost(host)) {
                    return true
                }
                if (scheme == "http" && host?.lowercase()?.endsWith("chaoxing.com") != true) {
                    val httpsUrl = uri.buildUpon().scheme("https").build().toString()
                    view?.loadUrl(httpsUrl)
                    return true
                }
                return false
            }
        }
    }

    private fun prepareAndLoad(targetUrl: String) {
        val authPrefs = AuthPreferences(this)
        val studentId = authPrefs.getStudentId()
        val password = authPrefs.getPassword()

        val isChaoXing = targetUrl.contains("chaoxing.com", ignoreCase = true) ||
            targetUrl.contains("cldisk.com", ignoreCase = true)
        if (isChaoXing) {
            val sid = studentId.ifBlank { null }
            if (isChaoXingSignMode) {
                val cxPrefs = ChaoXingPreferences(this)
                if (cxPrefs.isLoggedIn(sid)) {
                    CookieSyncHelper.syncChaoXingCookiesToWebView(this, sid)
                    val finalUrl = ChaoXingNavigator.ensureUidInPreSignUrl(targetUrl, cxPrefs.getUid(sid))
                    binding.layoutLoading.visibility = View.GONE
                    binding.webView.loadUrl(finalUrl)
                    return
                }
            }

            binding.layoutLoading.visibility = View.VISIBLE
            binding.tvLoadingMessage.text = "正在为超星学习通同步登录凭据..."

            lifecycleScope.launch {
                val cxClient = cn.edu.usst.jwgl.data.network.ChaoXingClient(this@JwglWebActivity)
                withContext(Dispatchers.IO) {
                    cxClient.ensureSession(sid)
                }
                CookieSyncHelper.syncChaoXingCookiesToWebView(this@JwglWebActivity, sid)
                val finalUrl = if (isChaoXingSignMode) {
                    ChaoXingNavigator.ensureUidInPreSignUrl(targetUrl, ChaoXingPreferences(this@JwglWebActivity).getUid(sid))
                } else {
                    targetUrl
                }

                binding.layoutLoading.visibility = View.GONE
                binding.webView.loadUrl(finalUrl)
            }
            return
        }

        // 1. 同步 JwglClient (OkHttp) 已有的认证 Cookie (JSESSIONID, CASTGC) 至 WebView
        CookieSyncHelper.syncJwglCookiesToWebView()

        val isTronClass = targetUrl.contains("1906.usst.edu.cn") || targetUrl.contains("tronclass.usst.edu.cn")
        if (isTronClass) {
            CookieSyncHelper.syncTronClassSessionToWebView(this, studentId.ifBlank { null })
            binding.layoutLoading.visibility = View.GONE
            binding.webView.loadUrl(targetUrl)
            return
        }

        val isLiveUrl = targetUrl.contains("live.usst.edu.cn")
        val isJwgl = targetUrl.contains("jwgl.usst.edu.cn")
        val isXg = targetUrl.contains("new2017.usst.edu.cn") || targetUrl.contains("new2017.webvpn.usst.edu.cn")

        val effectiveTargetUrl = when {
            isLiveUrl -> if (isDesktopMode) LIVE_DESKTOP_TARGET_URL else LIVE_TARGET_URL
            isJwgl && targetUrl.contains("/xsxk/") -> targetUrl
            isJwgl -> "https://jwgl.usst.edu.cn/sso/jziotlogin"
            isXg -> XG_TARGET_URL
            else -> targetUrl
        }

        if (studentId.isNotEmpty() && password.isNotEmpty()) {
            if (isXg) {
                // 学工一体化系统：后台通过 CAS SSO 静默换取 WebVPN 与 ASP.NET 会话，注入 Cookie 后直接进入学生主页
                binding.layoutLoading.visibility = View.VISIBLE
                binding.tvLoadingMessage.text = "正在为学工一体化认证统一登录会话..."

                lifecycleScope.launch {
                    val preAuthResult = withContext(Dispatchers.IO) {
                        JwglClient.preAuthCasService(XG_TARGET_URL, studentId, password)
                    }

                    binding.layoutLoading.visibility = View.GONE
                    CookieSyncHelper.syncJwglCookiesToWebView()

                    preAuthResult.onSuccess { finalUrl ->
                        Log.d(TAG, "XG pre-auth succeeded, loading $finalUrl")
                        binding.webView.loadUrl(finalUrl)
                    }.onFailure { e ->
                        Log.w(TAG, "XG pre-auth failed, fallback to direct load", e)
                        binding.webView.loadUrl(XG_TARGET_URL)
                    }
                }
                return
            }

            if (isLiveUrl) {
                // 直录播平台：仅预热并同步 CAS 全局会话 (CASTGC)，让 WebView 自身走 OAuth2 授权回调，
                // 避免后台代走 /oauth2/callback 后把带 ?type=cas 的回调页直接喂给 WebView 造成 /authority/me 500 白屏死锁。
                val trimmedId = studentId.trim()
                val hasFreshCasTgc = JwglClient.getSessionOwnerStudentId() == trimmedId &&
                    JwglClient.getCookies().any { it.name.equals("CASTGC", ignoreCase = true) }

                if (hasFreshCasTgc) {
                    binding.layoutLoading.visibility = View.GONE
                    CookieSyncHelper.syncJwglCookiesToWebView()
                    binding.webView.loadUrl(effectiveTargetUrl)
                } else {
                    binding.layoutLoading.visibility = View.VISIBLE
                    binding.tvLoadingMessage.text = "正在为课程直录播平台认证登录会话..."

                    lifecycleScope.launch {
                        val ensured = withContext(Dispatchers.IO) {
                            JwglClient.ensureSession(this@JwglWebActivity)
                        }
                        Log.d(TAG, "Live CAS session warm-up ensured=$ensured, loading $effectiveTargetUrl")
                        binding.layoutLoading.visibility = View.GONE
                        CookieSyncHelper.syncJwglCookiesToWebView()
                        binding.webView.loadUrl(effectiveTargetUrl)
                    }
                }
                return
            }

            // 教务系统：如果已有有效会话，直接载入目标 URL（凭证已通过 CookieSyncHelper 注入）
            if (JwglClient.hasValidSession()) {
                binding.layoutLoading.visibility = View.GONE
                binding.webView.loadUrl(effectiveTargetUrl)
                return
            }

            // 若尚未建立有效会话，后台发起静默登录与凭据同步
            binding.layoutLoading.visibility = View.VISIBLE
            binding.tvLoadingMessage.text = "正在为教务系统认证登录会话..."

            lifecycleScope.launch {
                val loginResult = withContext(Dispatchers.IO) {
                    JwglClient.login(studentId, password).map { Unit }
                }

                binding.layoutLoading.visibility = View.GONE
                loginResult.onSuccess {
                    CookieSyncHelper.syncJwglCookiesToWebView()
                    binding.webView.loadUrl(effectiveTargetUrl)
                }.onFailure { e ->
                    Log.w(TAG, "Login pre-auth failed, fallback to direct load with in-page auto-fill", e)
                    CookieSyncHelper.syncJwglCookiesToWebView()
                    binding.webView.loadUrl(effectiveTargetUrl)
                }
            }
        } else {
            binding.layoutLoading.visibility = View.GONE
            binding.webView.loadUrl(effectiveTargetUrl)
        }
    }



    private fun publishChaoXingSignResult(completed: Boolean) {
        if (!isChaoXingSignMode) return
        val data = Intent().apply {
            putExtra(RESULT_EXTRA_CHAOXING_SIGN_ACTIVE_ID, chaoXingSignActiveId)
            putExtra(RESULT_EXTRA_CHAOXING_SIGN_COMPLETED, completed)
            if (!chaoXingSignCourseId.isNullOrBlank()) {
                putExtra(RESULT_EXTRA_CHAOXING_SIGN_COURSE_ID, chaoXingSignCourseId)
            }
            if (!chaoXingSignClassId.isNullOrBlank()) {
                putExtra(RESULT_EXTRA_CHAOXING_SIGN_CLASS_ID, chaoXingSignClassId)
            }
        }
        setResult(if (completed) RESULT_OK else RESULT_CANCELED, data)
    }

    private fun unquoteJsString(raw: String?): String {
        if (raw.isNullOrBlank() || raw == "null") return ""
        return try {
            JSONArray("[$raw]").optString(0, "")
        } catch (_: Exception) {
            raw.trim('"')
        }
    }

    private fun startChaoXingSignSuccessWatcher(webView: WebView?) {
        if (!isChaoXingSignMode || chaoXingSignDetectedSuccess || webView == null) return
        chaoXingSignProbeJob?.cancel()
        chaoXingSignProbeJob = lifecycleScope.launch {
            repeat(120) {
                if (!isActive || chaoXingSignDetectedSuccess) return@launch
                webView.evaluateJavascript("(function(){ return document.body ? document.body.innerText : ''; })();") { raw ->
                    if (!chaoXingSignDetectedSuccess) {
                        val pageText = unquoteJsString(raw)
                        if (ChaoXingNavigator.isSignSuccessPageText(pageText)) {
                            onChaoXingWebSignSuccessDetected()
                        }
                    }
                }
                delay(1500L)
            }
        }
    }

    private fun onChaoXingWebSignSuccessDetected() {
        if (chaoXingSignDetectedSuccess) return
        chaoXingSignDetectedSuccess = true
        chaoXingSignProbeJob?.cancel()
        chaoXingSignProbeJob = null
        CookieSyncHelper.syncWebViewCookiesToChaoXing(this)
        publishChaoXingSignResult(completed = true)
        binding.cardRollcallBanner.visibility = View.VISIBLE
        binding.pbRollcallScanning.visibility = View.GONE
        binding.ivRollcallStatusIcon.visibility = View.VISIBLE
        binding.ivRollcallStatusIcon.setImageResource(R.drawable.ic_check_circle)
        binding.tvRollcallBannerTitle.text = "签到成功！点击左上角返回即可同步状态"
        Toast.makeText(this, "检测到学习通签到成功", Toast.LENGTH_SHORT).show()
    }

    override fun onPause() {
        super.onPause()
        if (isChaoXingSignMode) {
            CookieSyncHelper.syncWebViewCookiesToChaoXing(this)
        }
    }

    override fun onDestroy() {
        chaoXingSignProbeJob?.cancel()
        chaoXingSignProbeJob = null
        liveMediaController?.release()
        liveMediaController = null
        if (customVideoView != null) {
            videoChromeClient.onHideCustomView()
        }
        binding.webView.stopLoading()
        (binding.webView.parent as? ViewGroup)?.removeView(binding.webView)
        binding.webView.destroy()
        super.onDestroy()
    }
}
