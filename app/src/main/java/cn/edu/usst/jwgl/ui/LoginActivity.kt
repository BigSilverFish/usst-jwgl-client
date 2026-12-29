package cn.edu.usst.jwgl.ui

import android.content.Intent
import android.os.Bundle
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import cn.edu.usst.jwgl.data.local.AuthPreferences
import cn.edu.usst.jwgl.data.network.JwglClient
import cn.edu.usst.jwgl.databinding.ActivityLoginBinding
import android.net.Uri
import cn.edu.usst.jwgl.BuildConfig
import cn.edu.usst.jwgl.data.model.AppVersionInfo
import cn.edu.usst.jwgl.data.remote.RemoteConfigManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import cn.edu.usst.jwgl.ui.common.AuthorDisclaimerBottomSheet
import cn.edu.usst.jwgl.util.InitialSyncHelper
import cn.edu.usst.jwgl.util.UpdateDialogHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class LoginActivity : BaseActivity() {

    companion object {
        const val EXTRA_FROM_LOGOUT = "extra_from_logout"
    }

    private lateinit var binding: ActivityLoginBinding
    private lateinit var authPrefs: AuthPreferences
    private lateinit var cacheManager: cn.edu.usst.jwgl.data.local.DataCacheManager

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 若当前并非 Task 根 Activity（例如应用在后台时点击桌面图标重新唤起），直接关闭自身把已有栈顶页面拉回前台，避免重复创建 MainActivity
        if (!isTaskRoot &&
            intent?.hasCategory(Intent.CATEGORY_LAUNCHER) == true &&
            intent?.action == Intent.ACTION_MAIN
        ) {
            finish()
            return
        }

        authPrefs = AuthPreferences(this)
        cacheManager = cn.edu.usst.jwgl.data.local.DataCacheManager.getInstance(this)

        val savedId = authPrefs.getStudentId()
        val isAutoEnabled = authPrefs.isAutoLoginEnabled()
        val isFromLogout = intent.getBooleanExtra(EXTRA_FROM_LOGOUT, false)
        val hasAgreed = authPrefs.hasAgreedDisclaimer()

        // 极速冷启动快道：优先走零 Keystore 开销的明文概要直接跳转 MainActivity，完整加密档案由 MainActivity 后台水合
        if (hasAgreed && isAutoEnabled && savedId.isNotEmpty() && !isFromLogout) {
            val fastProfileHint = cacheManager.getFastProfileHint(savedId)
            val cachedProfile = fastProfileHint ?: cacheManager.getProfile(savedId)
            if (cachedProfile != null) {
                val intent = Intent(this@LoginActivity, MainActivity::class.java).apply {
                    putExtra(MainActivity.EXTRA_PROFILE, cachedProfile)
                    putExtra(MainActivity.EXTRA_FAST_PROFILE_HINT, fastProfileHint != null)
                    addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                }
                startActivity(intent)
                overridePendingTransition(0, 0)
                finish()
                return
            }
        }

        binding = ActivityLoginBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Immediately initialize RemoteConfigManager with cached preferences
        RemoteConfigManager.init(this)

        // Immediately fetch latest cloud configuration and show update dialog if available
        checkRemoteConfigAndUpdate()

        if (!hasAgreed) {
            showDisclaimerDialog {
                setupPrefillAndAutoLogin()
            }
        } else {
            setupPrefillAndAutoLogin()
        }
        setupListeners()
    }

    private fun showDisclaimerDialog(onAgreed: () -> Unit) {
        val sheet = AuthorDisclaimerBottomSheet.newInstance(allowDismiss = false).apply {
            onAgreedListener = {
                onAgreed()
            }
            onDisagreedListener = {
                finishAffinity()
            }
        }
        sheet.show(supportFragmentManager, AuthorDisclaimerBottomSheet.TAG)
    }

    private fun setupPrefillAndAutoLogin() {
        val savedId = authPrefs.getStudentId()
        val savedPwd = authPrefs.getPassword()
        val isAutoEnabled = authPrefs.isAutoLoginEnabled()
        val isFromLogout = intent.getBooleanExtra(EXTRA_FROM_LOGOUT, false)

        if (savedId.isNotEmpty()) {
            binding.etStudentId.setText(savedId)
        }
        if (savedPwd.isNotEmpty()) {
            binding.etPassword.setText(savedPwd)
        }
        binding.cbAutoLogin.isChecked = isAutoEnabled

        // If auto-login is enabled and not manually logging out
        if (isAutoEnabled && savedId.isNotEmpty() && !isFromLogout) {
            val cachedProfile = cacheManager.getProfile()
            if (cachedProfile != null) {
                // Instant entry with cached profile, zero delay
                val intent = Intent(this@LoginActivity, MainActivity::class.java).apply {
                    putExtra(MainActivity.EXTRA_PROFILE, cachedProfile)
                }
                startActivity(intent)
                finish()
                return
            } else if (savedPwd.isNotEmpty()) {
                performLogin(savedId, savedPwd, isAuto = true)
            }
        }
    }

    private fun setupListeners() {
        binding.btnLogin.setOnClickListener {
            val studentId = binding.etStudentId.text?.toString()?.trim() ?: ""
            val password = binding.etPassword.text?.toString()?.trim() ?: ""

            if (studentId.isEmpty()) {
                binding.studentIdLayout.error = "请输入学号"
                return@setOnClickListener
            } else {
                binding.studentIdLayout.error = null
            }

            if (password.isEmpty()) {
                binding.passwordLayout.error = "请输入密码"
                return@setOnClickListener
            } else {
                binding.passwordLayout.error = null
            }

            val autoLogin = binding.cbAutoLogin.isChecked
            performLogin(studentId, password, isAuto = false, autoLogin = autoLogin)
        }

        binding.btnSsoLogin.setOnClickListener {
            val studentId = binding.etStudentId.text?.toString()?.trim() ?: ""
            val password = binding.etPassword.text?.toString()?.trim() ?: ""
            val autoLogin = binding.cbAutoLogin.isChecked
            SsoLoginActivity.start(this@LoginActivity, studentId, password, autoLogin)
        }

        binding.btnGuestCourseSearch.setOnClickListener {
            val intent = Intent(this@LoginActivity, MainActivity::class.java).apply {
                putExtra(MainActivity.EXTRA_GUEST_MODE, true)
                putExtra(MainActivity.EXTRA_TAB, 3)
            }
            startActivity(intent)
        }

        binding.btnGuestFreeClassroom.setOnClickListener {
            val intent = Intent(this@LoginActivity, MainActivity::class.java).apply {
                putExtra(MainActivity.EXTRA_GUEST_MODE, true)
                putExtra(MainActivity.EXTRA_TAB, 4)
            }
            startActivity(intent)
        }

        binding.btnDemoMode.setOnClickListener {
            if (!authPrefs.hasAgreedDisclaimer()) {
                showDisclaimerDialog { enterDemoMode() }
            } else {
                enterDemoMode()
            }
        }
    }

    private fun enterDemoMode() {
        val profile = cn.edu.usst.jwgl.data.demo.DemoModeManager.enterDemoMode(this)
        val intent = Intent(this@LoginActivity, MainActivity::class.java).apply {
            putExtra(MainActivity.EXTRA_PROFILE, profile)
            putExtra(MainActivity.EXTRA_DEMO_MODE, true)
            addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        startActivity(intent)
        finish()
    }

    private fun performLogin(studentId: String, password: String, isAuto: Boolean, autoLogin: Boolean = isAuto) {
        setLoadingState(true, isAuto)

        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) {
                loginAndCommit(studentId, authenticate = { JwglClient.login(studentId, password) }) { profile ->
                    if (!isAuto) authPrefs.saveCredentials(studentId, password, autoLogin)
                    cacheManager.saveProfile(profile, studentId)
                }
            }

            result.onSuccess { profile ->
                if (!authPrefs.hasInitialSyncCompleted(studentId)) {
                    InitialSyncHelper.performInitialSync(this@LoginActivity, studentId) { statusMsg ->
                        binding.tvLoadingStatus.text = statusMsg
                    }
                }
                setLoadingState(false, false)
                val intent = Intent(this@LoginActivity, MainActivity::class.java).apply {
                    putExtra(MainActivity.EXTRA_PROFILE, profile)
                }
                startActivity(intent)
                finish()
            }.onFailure { error ->
                setLoadingState(false, false)
                val msg = error.message ?: "登录失败，请检查网络或账号密码"
                val displayMsg = if (msg.contains("验证码") || msg.contains("认证") || msg.contains("authserver") || msg.contains("失败")) {
                    "$msg\n💡 如遇到图片验证码或滑块，可直接点击上方【官方SSO页面登录】完成验证"
                } else {
                    msg
                }
                binding.tvError.text = displayMsg
                binding.tvError.visibility = View.VISIBLE
            }
        }
    }

    private fun setLoadingState(isLoading: Boolean, isAuto: Boolean = false) {
        binding.btnLogin.isEnabled = !isLoading
        binding.btnSsoLogin.isEnabled = !isLoading
        binding.btnDemoMode.isEnabled = !isLoading
        binding.etStudentId.isEnabled = !isLoading
        binding.etPassword.isEnabled = !isLoading
        binding.cbAutoLogin.isEnabled = !isLoading
        binding.progressBar.visibility = if (isLoading) View.VISIBLE else View.GONE
        binding.tvLoadingStatus.visibility = if (isLoading) View.VISIBLE else View.GONE

        if (isLoading) {
            binding.tvError.visibility = View.GONE
            binding.tvLoadingStatus.text = if (isAuto) "检测到已保存账号，正在自动登录..." else "正在登录并同步学籍信息..."
        }
    }

    private fun checkRemoteConfigAndUpdate() {
        lifecycleScope.launch {
            val result = RemoteConfigManager.fetchConfig(this@LoginActivity)
            result.onSuccess { config ->
                if (RemoteConfigManager.isUpdateAvailable(BuildConfig.VERSION_CODE)) {
                    UpdateDialogHelper.showUpdateDialog(this@LoginActivity, config.appVersion)
                }
            }.onFailure {
                // If offline, check if previously cached config had an update
                if (RemoteConfigManager.isUpdateAvailable(BuildConfig.VERSION_CODE)) {
                    UpdateDialogHelper.showUpdateDialog(this@LoginActivity, RemoteConfigManager.getLatestVersion())
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        cn.edu.usst.jwgl.util.ApkDownloadHelper.pendingInstallApkFile?.let { apk ->
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O && packageManager.canRequestPackageInstalls()) {
                cn.edu.usst.jwgl.util.ApkDownloadHelper.pendingInstallApkFile = null
                cn.edu.usst.jwgl.util.ApkDownloadHelper.installApk(this, apk)
            }
        }
        if (RemoteConfigManager.isForceUpdateRequired(BuildConfig.VERSION_CODE)) {
            UpdateDialogHelper.showUpdateDialog(this, RemoteConfigManager.getLatestVersion())
        }
    }
}
