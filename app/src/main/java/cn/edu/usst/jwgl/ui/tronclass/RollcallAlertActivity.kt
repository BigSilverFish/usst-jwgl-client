package cn.edu.usst.jwgl.ui.tronclass

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import cn.edu.usst.jwgl.R
import cn.edu.usst.jwgl.data.local.TronClassPreferences
import cn.edu.usst.jwgl.data.model.TronClassRollcall
import cn.edu.usst.jwgl.data.network.TronClassClient
import cn.edu.usst.jwgl.devaddon.DevAddonManager
import cn.edu.usst.jwgl.devapi.HostRollcallInfo
import cn.edu.usst.jwgl.devapi.NumberCodeResult
import cn.edu.usst.jwgl.ui.MainActivity
import cn.edu.usst.jwgl.util.DeveloperModeManager
import cn.edu.usst.jwgl.util.NotificationDiagnosticHelper
import cn.edu.usst.jwgl.util.RollcallNotificationHelper
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 课堂签到即时强弹窗 Activity
 * 支持锁屏直接唤醒点亮弹出、亮屏桌面顶层覆盖提醒，直接在弹窗内输入口令或选点完成签到。
 */
class RollcallAlertActivity : AppCompatActivity() {

    private var rollcallId: Long = 0L
    private var courseName: String? = null
    private var rollcallType: String = TYPE_NUMBER
    private var classroom: String? = null
    private var buildingName: String? = null
    private var targetLatitude: Double? = null
    private var targetLongitude: Double? = null
    private var chaoXingCourseId: String? = null
    private var chaoXingClassId: String? = null
    private var chaoXingSignTypeName: String? = null
    private var chaoXingOtherId: Int = -1

    private lateinit var tvAlertCourseName: TextView
    private lateinit var tvRollcallTypeBadge: TextView
    private lateinit var tvRollcallStatusTip: TextView
    private lateinit var layoutNumberSection: LinearLayout
    private lateinit var layoutLocationSection: LinearLayout
    private lateinit var layoutGenericSection: LinearLayout
    private lateinit var tvLocationDesc: TextView
    private lateinit var tvTargetBuilding: TextView
    private lateinit var tvGenericMessage: TextView
    private lateinit var layoutSubmitting: LinearLayout
    private lateinit var tvSubmittingText: TextView
    private lateinit var btnAutoFetchCode: MaterialButton
    private lateinit var btnDismiss: MaterialButton
    private lateinit var btnConfirmSign: MaterialButton
    private lateinit var btnClose: ImageView
    private lateinit var etHiddenCode: EditText

    private lateinit var boxPins: Array<FrameLayout>
    private lateinit var tvPins: Array<TextView>

    private val tronClassClient by lazy { TronClassClient(applicationContext) }
    private val prefs by lazy { TronClassPreferences.getInstance(applicationContext) }

    private var isSubmitting = false

    companion object {
        const val EXTRA_ROLLCALL_ID = "extra_rollcall_id"
        const val EXTRA_COURSE_NAME = "extra_course_name"
        const val EXTRA_ROLLCALL_TYPE = "extra_rollcall_type"
        const val EXTRA_CLASSROOM = "extra_classroom"
        const val EXTRA_BUILDING_NAME = "extra_building_name"
        const val EXTRA_LATITUDE = "extra_latitude"
        const val EXTRA_LONGITUDE = "extra_longitude"
        const val EXTRA_CX_COURSE_ID = "extra_cx_course_id"
        const val EXTRA_CX_CLASS_ID = "extra_cx_class_id"
        const val EXTRA_CX_SIGN_TYPE = "extra_cx_sign_type"
        const val EXTRA_CX_OTHER_ID = "extra_cx_other_id"

        const val TYPE_NUMBER = "number"
        const val TYPE_RADAR = "radar"
        const val TYPE_QR = "qr"
        const val TYPE_LIVE_QR = "live_qr"
        const val TYPE_CHAOXING_LOCATION = "cx_location"
        const val TYPE_CHAOXING_SIGN = "cx_sign"
        const val TYPE_GENERIC = "generic"

        fun createIntent(
            context: Context,
            rollcallId: Long,
            courseName: String?,
            type: String = TYPE_NUMBER,
            classroom: String? = null,
            buildingName: String? = null,
            latitude: Double? = null,
            longitude: Double? = null
        ): Intent {
            return Intent(context, RollcallAlertActivity::class.java).apply {
                putExtra(EXTRA_ROLLCALL_ID, rollcallId)
                putExtra(EXTRA_COURSE_NAME, courseName)
                putExtra(EXTRA_ROLLCALL_TYPE, type)
                putExtra(EXTRA_CLASSROOM, classroom)
                putExtra(EXTRA_BUILDING_NAME, buildingName)
                if (latitude != null) putExtra(EXTRA_LATITUDE, latitude)
                if (longitude != null) putExtra(EXTRA_LONGITUDE, longitude)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
        }

        fun createChaoXingIntent(
            context: Context,
            activeId: Long,
            courseId: String,
            classId: String,
            courseName: String?,
            signTypeName: String?,
            otherId: Int = -1
        ): Intent {
            return Intent(context, RollcallAlertActivity::class.java).apply {
                putExtra(EXTRA_ROLLCALL_ID, activeId)
                putExtra(EXTRA_COURSE_NAME, courseName)
                putExtra(EXTRA_ROLLCALL_TYPE, TYPE_CHAOXING_SIGN)
                putExtra(EXTRA_CX_COURSE_ID, courseId)
                putExtra(EXTRA_CX_CLASS_ID, classId)
                putExtra(EXTRA_CX_SIGN_TYPE, signTypeName)
                putExtra(EXTRA_CX_OTHER_ID, otherId)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setupWindowFlags()
        setContentView(R.layout.activity_rollcall_alert)

        parseIntentData(intent)
        initViews()
        setupListeners()
        bindDataToUI()
        triggerAlertFeedback()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        parseIntentData(intent)
        bindDataToUI()
    }

    override fun onResume() {
        super.onResume()
        updateAutoFetchButtonVisibility()
        if (rollcallType == TYPE_RADAR) {
            updateRadarSectionForDevMode()
        }
    }

    private fun setupWindowFlags() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun parseIntentData(intent: Intent?) {
        if (intent == null) return
        rollcallId = intent.getLongExtra(EXTRA_ROLLCALL_ID, 0L)
        courseName = intent.getStringExtra(EXTRA_COURSE_NAME)
        rollcallType = intent.getStringExtra(EXTRA_ROLLCALL_TYPE) ?: TYPE_NUMBER
        classroom = intent.getStringExtra(EXTRA_CLASSROOM)
        buildingName = intent.getStringExtra(EXTRA_BUILDING_NAME)
        targetLatitude = if (intent.hasExtra(EXTRA_LATITUDE)) intent.getDoubleExtra(EXTRA_LATITUDE, 0.0).takeIf { it != 0.0 } else null
        targetLongitude = if (intent.hasExtra(EXTRA_LONGITUDE)) intent.getDoubleExtra(EXTRA_LONGITUDE, 0.0).takeIf { it != 0.0 } else null
        chaoXingCourseId = intent.getStringExtra(EXTRA_CX_COURSE_ID)
        chaoXingClassId = intent.getStringExtra(EXTRA_CX_CLASS_ID)
        chaoXingSignTypeName = intent.getStringExtra(EXTRA_CX_SIGN_TYPE)
        chaoXingOtherId = intent.getIntExtra(EXTRA_CX_OTHER_ID, -1)
    }

    private fun initViews() {
        tvAlertCourseName = findViewById(R.id.tvAlertCourseName)
        tvRollcallTypeBadge = findViewById(R.id.tvRollcallTypeBadge)
        tvRollcallStatusTip = findViewById(R.id.tvRollcallStatusTip)
        layoutNumberSection = findViewById(R.id.layoutNumberSection)
        layoutLocationSection = findViewById(R.id.layoutLocationSection)
        layoutGenericSection = findViewById(R.id.layoutGenericSection)
        tvLocationDesc = findViewById(R.id.tvLocationDesc)
        tvTargetBuilding = findViewById(R.id.tvTargetBuilding)
        tvGenericMessage = findViewById(R.id.tvGenericMessage)
        layoutSubmitting = findViewById(R.id.layoutSubmitting)
        tvSubmittingText = findViewById(R.id.tvSubmittingText)
        btnAutoFetchCode = findViewById(R.id.btnAutoFetchCode)
        btnDismiss = findViewById(R.id.btnDismiss)
        btnConfirmSign = findViewById(R.id.btnConfirmSign)
        btnClose = findViewById(R.id.btnClose)
        etHiddenCode = findViewById(R.id.etHiddenCode)

        boxPins = arrayOf(
            findViewById(R.id.boxPin0),
            findViewById(R.id.boxPin1),
            findViewById(R.id.boxPin2),
            findViewById(R.id.boxPin3)
        )
        tvPins = arrayOf(
            findViewById(R.id.tvPin0),
            findViewById(R.id.tvPin1),
            findViewById(R.id.tvPin2),
            findViewById(R.id.tvPin3)
        )

        // 点击卡片外阴影区域退出弹窗
        findViewById<View>(R.id.layoutAlertRoot).setOnClickListener {
            if (!isSubmitting) {
                RollcallNotificationHelper.cancelRollcallNotification(this, rollcallId)
                finish()
            }
        }
        findViewById<View>(R.id.cardAlert).setOnClickListener {
            // 消费点击事件，避免点卡片内部触发外部关闭
        }
    }

    private fun setupListeners() {
        btnClose.setOnClickListener {
            RollcallNotificationHelper.cancelRollcallNotification(this, rollcallId)
            finish()
        }
        btnDismiss.setOnClickListener {
            RollcallNotificationHelper.cancelRollcallNotification(this, rollcallId)
            finish()
        }

        // 点击方格自动聚焦隐藏输入框并呼出键盘
        boxPins.forEach { box ->
            box.setOnClickListener {
                focusCodeInput()
            }
        }

        etHiddenCode.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                val text = s?.toString().orEmpty()
                updatePinDisplay(text)
                if (text.length == 4 && !isSubmitting) {
                    submitNumberCode(text)
                }
            }
        })

        btnAutoFetchCode.setOnClickListener {
            if (!DeveloperModeManager.isDeveloperMode(this)) {
                updateAutoFetchButtonVisibility()
                Toast.makeText(this, "该功能仅在开发者模式下可用", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            fetchNumberCodeAutomatically()
        }

        btnConfirmSign.setOnClickListener {
            when (rollcallType) {
                TYPE_NUMBER -> {
                    val code = etHiddenCode.text.toString().trim()
                    if (code.length == 4) {
                        submitNumberCode(code)
                    } else {
                        focusCodeInput()
                        Toast.makeText(this, "请输入4位数字签到码", Toast.LENGTH_SHORT).show()
                    }
                }
                TYPE_RADAR -> {
                    if (DeveloperModeManager.isDeveloperMode(this)) {
                        submitRadarLocation()
                    } else {
                        openRealRadarRollcallInMain()
                    }
                }
                TYPE_QR, TYPE_LIVE_QR -> {
                    // 跳转主界面一网畅学页并由带回调的扫码器启动，避免扫码结果丢失
                    val qrIntent = Intent(this, MainActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                        putExtra(MainActivity.EXTRA_TAB, 8)
                        putExtra("extra_open_qr_scan", true)
                        putExtra("extra_rollcall_id", rollcallId)
                        putExtra("extra_course_name", courseName)
                    }
                    startActivity(qrIntent)
                    finish()
                }
                TYPE_CHAOXING_SIGN, TYPE_CHAOXING_LOCATION -> {
                    val cxIntent = Intent(this, MainActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                        putExtra(MainActivity.EXTRA_TAB, 8)
                        if (!chaoXingCourseId.isNullOrBlank() && !chaoXingClassId.isNullOrBlank() && rollcallId > 0L) {
                            putExtra("extra_open_chaoxing_sign", true)
                            putExtra("extra_cx_course_id", chaoXingCourseId)
                            putExtra("extra_cx_class_id", chaoXingClassId)
                            putExtra("extra_cx_active_id", rollcallId)
                            putExtra("extra_cx_course_name", courseName)
                            putExtra("extra_cx_sign_type", chaoXingSignTypeName)
                            putExtra("extra_cx_other_id", chaoXingOtherId)
                        }
                    }
                    startActivity(cxIntent)
                    finish()
                }
                else -> {
                    // 跳转主界面一网畅学页
                    val mainIntent = Intent(this, MainActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                        putExtra(MainActivity.EXTRA_TAB, 8)
                    }
                    startActivity(mainIntent)
                    finish()
                }
            }
        }
    }

    private fun updateAutoFetchButtonVisibility() {
        val isDev = DeveloperModeManager.isDeveloperMode(this)
        btnAutoFetchCode.visibility = if (rollcallType == TYPE_NUMBER && isDev) View.VISIBLE else View.GONE
    }

    private fun updateRadarSectionForDevMode() {
        tvRollcallTypeBadge.text = "雷达定位签到"
        if (DeveloperModeManager.isDeveloperMode(this)) {
            tvRollcallStatusTip.text = "需确认基准教学楼点位以完成签到"
            layoutNumberSection.visibility = View.GONE
            layoutLocationSection.visibility = View.VISIBLE
            layoutGenericSection.visibility = View.GONE

            val matched = buildingName
                ?: DevAddonManager.getEntry(this).radarRollcallExtension.resolveDefaultBuildingLabel(buildingName, classroom)
                ?: "军工路第一教学楼"
            tvTargetBuilding.text = matched
            btnConfirmSign.text = "一键选点签到"
        } else {
            tvRollcallStatusTip.text = "请前往使用本机真实定位完成雷达签到"
            layoutNumberSection.visibility = View.GONE
            layoutLocationSection.visibility = View.GONE
            layoutGenericSection.visibility = View.VISIBLE
            tvGenericMessage.text = "检测到课堂雷达点名，点击下方按钮使用手机本机定位签到"
            btnConfirmSign.text = "前往定位签到"
        }
    }

    private fun openRealRadarRollcallInMain() {
        val mainIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(MainActivity.EXTRA_TAB, 8)
            putExtra("extra_open_radar_rollcall", true)
            putExtra("extra_rollcall_id", rollcallId)
            putExtra("extra_course_name", courseName)
            putExtra("extra_classroom", classroom)
            if (targetLatitude != null) putExtra("extra_latitude", targetLatitude!!)
            if (targetLongitude != null) putExtra("extra_longitude", targetLongitude!!)
        }
        startActivity(mainIntent)
        finish()
    }

    private fun bindDataToUI() {
        tvAlertCourseName.text = courseName ?: "当前课堂点名"
        updateAutoFetchButtonVisibility()

        when (rollcallType) {
            TYPE_NUMBER -> {
                tvRollcallTypeBadge.text = "4位数字口令"
                tvRollcallStatusTip.text = "教师已发起口令签到，请输入4位数字"
                layoutNumberSection.visibility = View.VISIBLE
                layoutLocationSection.visibility = View.GONE
                layoutGenericSection.visibility = View.GONE
                btnConfirmSign.text = "提交口令"
                focusCodeInput()
            }
            TYPE_RADAR -> {
                updateRadarSectionForDevMode()
            }
            TYPE_QR, TYPE_LIVE_QR -> {
                tvRollcallTypeBadge.text = if (rollcallType == TYPE_LIVE_QR) "动态二维码" else "扫码签到"
                tvRollcallStatusTip.text = "教师已展示签到二维码，需相机扫描"
                layoutNumberSection.visibility = View.GONE
                layoutLocationSection.visibility = View.GONE
                layoutGenericSection.visibility = View.VISIBLE
                tvGenericMessage.text = "请对准讲台或投影仪上的签到二维码扫描"
                btnConfirmSign.text = "立即扫码"
            }
            TYPE_CHAOXING_SIGN, TYPE_CHAOXING_LOCATION -> {
                val displayType = chaoXingSignTypeName?.takeIf { it.isNotBlank() } ?: "位置签到"
                tvRollcallTypeBadge.text = "学习通 · $displayType"
                tvRollcallStatusTip.text = "检测到超星学习通签到，将打开官方网页完成验证"
                layoutNumberSection.visibility = View.GONE
                layoutLocationSection.visibility = View.GONE
                layoutGenericSection.visibility = View.VISIBLE
                tvGenericMessage.text = "课程【${courseName ?: "当前课堂"}】正在进行 $displayType，点击下方按钮前往内置网页完成签到与人机验证"
                btnConfirmSign.text = "前往网页签到"
            }
            else -> {
                tvRollcallTypeBadge.text = "课堂签到"
                tvRollcallStatusTip.text = "收到签到提醒，请在有效时间内完成"
                layoutNumberSection.visibility = View.GONE
                layoutLocationSection.visibility = View.GONE
                layoutGenericSection.visibility = View.VISIBLE
                tvGenericMessage.text = "请点击下方按钮打开掌上理工签到页"
                btnConfirmSign.text = "前往签到"
            }
        }
    }

    private fun focusCodeInput() {
        etHiddenCode.post {
            etHiddenCode.requestFocus()
            val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.showSoftInput(etHiddenCode, InputMethodManager.SHOW_IMPLICIT)
        }
    }

    private fun updatePinDisplay(code: String) {
        for (i in 0 until 4) {
            val char = code.getOrNull(i)
            tvPins[i].text = char?.toString() ?: ""
            if (i == code.length) {
                boxPins[i].setBackgroundResource(R.drawable.bg_pin_box_active)
            } else {
                boxPins[i].setBackgroundResource(R.drawable.bg_pin_box)
            }
        }
    }

    private fun triggerAlertFeedback() {
        NotificationDiagnosticHelper.wakeScreenBriefly(this, 6000L)
        try {
            val vibrator = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator?.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 300, 100, 300), -1))
            } else {
                @Suppress("DEPRECATION")
                vibrator?.vibrate(longArrayOf(0, 300, 100, 300), -1)
            }
        } catch (_: Exception) {}
    }

    private fun submitNumberCode(code: String) {
        if (isSubmitting) return
        isSubmitting = true
        setSubmittingUI(true, "正在向服务器验证签到码...")

        lifecycleScope.launch {
            val result = tronClassClient.answerNumberRollcall(rollcallId, code)
            isSubmitting = false

            if (result.isSuccess && result.getOrNull()?.success == true) {
                handleSignSuccess("口令签到成功")
            } else {
                val msg = result.getOrNull()?.message ?: result.exceptionOrNull()?.message ?: "签到码错误或已失效"
                handleSignFailure(msg)
            }
        }
    }

    private fun fetchNumberCodeAutomatically() {
        if (!DeveloperModeManager.isDeveloperMode(this)) {
            updateAutoFetchButtonVisibility()
            Toast.makeText(this, "该功能仅在开发者模式下可用", Toast.LENGTH_SHORT).show()
            return
        }
        if (isSubmitting) return
        btnAutoFetchCode.isEnabled = false
        setSubmittingUI(true, "正在智能嗅探点名口令...")

        lifecycleScope.launch {
            try {
                val rollcallsResult = tronClassClient.fetchOngoingRollcalls()
                val targetRollcall = rollcallsResult.getOrNull()?.firstOrNull { it.getEffectiveId() == rollcallId }
                    ?: TronClassRollcall(id = rollcallId, courseName = courseName)

                val hostRollcall = HostRollcallInfo(
                    id = targetRollcall.getEffectiveId(),
                    courseId = targetRollcall.courseId,
                    courseName = targetRollcall.courseName,
                    normalizedType = targetRollcall.getNormalizedType(),
                    typeDisplayName = targetRollcall.getTypeDisplayName(),
                    classroom = targetRollcall.classroom,
                    latitude = targetRollcall.latitude,
                    longitude = targetRollcall.longitude,
                    scope = targetRollcall.scope,
                    numberCode = targetRollcall.numberCode,
                    isExpired = targetRollcall.isExpired
                )
                val lookup = DevAddonManager.getEntry(this@RollcallAlertActivity)
                    .numberRollcallExtension
                    .lookupNumberCode(hostRollcall)
                setSubmittingUI(false)
                btnAutoFetchCode.isEnabled = true

                when (lookup) {
                    is NumberCodeResult.Found -> {
                        val code = lookup.code
                        etHiddenCode.setText(code)
                    }
                    is NumberCodeResult.Unavailable -> {
                        tvRollcallStatusTip.text = "⚠️ 未获取到有效口令，请手动输入"
                        tvRollcallStatusTip.setTextColor(ContextCompat.getColor(this@RollcallAlertActivity, R.color.primary_dark))
                    }
                }
            } catch (e: Exception) {
                setSubmittingUI(false)
                btnAutoFetchCode.isEnabled = true
                tvRollcallStatusTip.text = "⚠️ 口令查询异常，请手动输入"
                tvRollcallStatusTip.setTextColor(ContextCompat.getColor(this@RollcallAlertActivity, R.color.primary_dark))
            }
        }
    }

    private fun submitRadarLocation() {
        if (!DeveloperModeManager.isDeveloperMode(this)) {
            openRealRadarRollcallInMain()
            return
        }
        if (isSubmitting) return
        isSubmitting = true
        setSubmittingUI(true, "正在提交基准教学楼坐标...")

        lifecycleScope.launch {
            val result = DevAddonManager.getEntry(this@RollcallAlertActivity)
                .radarRollcallExtension
                .submitQuickBuildingRadar(
                    rollcallId = rollcallId,
                    classroom = classroom,
                    targetLat = targetLatitude,
                    targetLng = targetLongitude
                )
            isSubmitting = false

            if (result.isSuccess && result.getOrNull()?.success == true) {
                handleSignSuccess("雷达定位签到成功")
            } else {
                val msg = result.getOrNull()?.message ?: result.exceptionOrNull()?.message ?: "定位超出范围或活动已结束"
                handleSignFailure(msg)
            }
        }
    }

    private fun handleSignSuccess(tip: String) {
        prefs.markRollcallHandled(rollcallId)
        RollcallNotificationHelper.cancelRollcallNotification(this, rollcallId)
        setSubmittingUI(false)
        tvRollcallStatusTip.text = tip
        tvRollcallStatusTip.setTextColor(ContextCompat.getColor(this, R.color.primary))

        lifecycleScope.launch {
            delay(1000L)
            finish()
        }
    }

    private fun handleSignFailure(reason: String) {
        setSubmittingUI(false)
        tvRollcallStatusTip.text = reason
        tvRollcallStatusTip.setTextColor(ContextCompat.getColor(this, R.color.primary_dark))

        // 如果是数字签到码错误，清空输入框并让方格变红
        if (rollcallType == TYPE_NUMBER) {
            etHiddenCode.setText("")
            boxPins.forEach { it.setBackgroundResource(R.drawable.bg_pin_box_error) }
            etHiddenCode.postDelayed({
                updatePinDisplay("")
            }, 800L)
        }
    }

    private fun setSubmittingUI(submitting: Boolean, text: String = "") {
        layoutSubmitting.visibility = if (submitting) View.VISIBLE else View.GONE
        tvSubmittingText.text = text
        btnConfirmSign.isEnabled = !submitting
        btnDismiss.isEnabled = !submitting
    }
}
