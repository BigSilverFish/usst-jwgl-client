package cn.edu.usst.jwgl.ui.tronclass

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.util.Log
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import cn.edu.usst.jwgl.R
import cn.edu.usst.jwgl.data.local.AuthPreferences
import cn.edu.usst.jwgl.data.local.TronClassPreferences
import cn.edu.usst.jwgl.data.model.MultiAccountRollcallResult
import cn.edu.usst.jwgl.data.network.RollcallBatchEngine
import cn.edu.usst.jwgl.data.network.TronClassClient
import cn.edu.usst.jwgl.databinding.DialogRadarRollcallBinding
import cn.edu.usst.jwgl.util.CoordinateSystem
import cn.edu.usst.jwgl.util.CoordinateUtils
import cn.edu.usst.jwgl.util.DeveloperModeManager
import cn.edu.usst.jwgl.util.RadarLocationSelection
import cn.edu.usst.jwgl.util.RollcallLocation
import cn.edu.usst.jwgl.util.TrilaterationSolver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Locale

class RadarRollcallBottomSheetDialog : BottomSheetDialogFragment() {

    override fun onStart() {
        super.onStart()
        cn.edu.usst.jwgl.util.TabletLayoutHelper.setupBottomSheetForLargeScreen(dialog, requireContext())
    }

    private var _binding: DialogRadarRollcallBinding? = null
    private val binding get() = _binding!!

    private var rollcallId: Long = 0L
    private var courseId: Long = 0L
    private var courseName: String? = null
    private var classroom: String? = null
    private var teacherLat: Double? = null
    private var teacherLng: Double? = null
    private var teacherScope: Double? = null
    private var chaoXingCourseId: String? = null
    private var chaoXingClassId: String? = null
    private var locationAddress: String? = null
    private var isDevModeEnabled: Boolean = false
    private var rbTeacherBeacon: RadioButton? = null
    private var rbTrilateration: RadioButton? = null
    private var rbBuilding: RadioButton? = null
    private var spinnerBuildings: Spinner? = null
    private var tvTrilaterationStatus: TextView? = null
    private var btnStartTrilateration: Button? = null
    private var trilaterationPanel: LinearLayout? = null
    private var buildingPanel: LinearLayout? = null
    private var solvedTrilaterationLocation: RollcallLocation? = null
    private var trilaterationJob: Job? = null
    private val batchEngine by lazy { RollcallBatchEngine(requireContext().applicationContext) }

    private val isChaoXingMode: Boolean
        get() = !chaoXingCourseId.isNullOrBlank() && !chaoXingClassId.isNullOrBlank()

    private var selectedLatitude: Double = 31.292508
    private var selectedLongitude: Double = 121.557765
    private var selectedAccuracy: Double = 15.0
    private var selectedAddress: String = "上海理工大学"

    private val locationSelection = RadarLocationSelection()
    private var deviceLocationTimeoutJob: Job? = null

    private var onSignSuccessListener: (() -> Unit)? = null
    private var activeLocationListener: LocationListener? = null

    private val requestLocationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val fineGranted = permissions[Manifest.permission.ACCESS_FINE_LOCATION] ?: false
        val coarseGranted = permissions[Manifest.permission.ACCESS_COARSE_LOCATION] ?: false
        if (fineGranted || coarseGranted) {
            fetchDeviceLocation()
        } else {
            val b = _binding ?: return@registerForActivityResult
            if (isDevModeEnabled && switchToBuildingFallbackOnPermissionDenied()) {
                b.tvGpsStatus.text = "定位权限被拒绝，已自动回退到教学楼基准"
                updateModeVisibility()
            } else {
                b.tvGpsStatus.text = "定位权限被拒绝，请在系统设置中允许定位权限"
                Toast.makeText(requireContext(), "雷达签到须允许本机定位权限", Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        arguments?.let {
            rollcallId = it.getLong(ARG_ROLLCALL_ID, 0L)
            courseId = it.getLong(ARG_COURSE_ID, 0L)
            courseName = it.getString(ARG_COURSE_NAME)
            classroom = it.getString(ARG_CLASSROOM)
            if (it.containsKey(ARG_TEACHER_LAT)) {
                teacherLat = it.getDouble(ARG_TEACHER_LAT)
            }
            if (it.containsKey(ARG_TEACHER_LNG)) {
                teacherLng = it.getDouble(ARG_TEACHER_LNG)
            }
            if (it.containsKey(ARG_TEACHER_SCOPE)) {
                teacherScope = it.getDouble(ARG_TEACHER_SCOPE)
            }
            chaoXingCourseId = it.getString(ARG_CHAOXING_COURSE_ID)
            chaoXingClassId = it.getString(ARG_CHAOXING_CLASS_ID)
            locationAddress = it.getString(ARG_LOCATION_ADDRESS)
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = DialogRadarRollcallBinding.inflate(inflater, container, false)
        val scrollView = androidx.core.widget.NestedScrollView(requireContext()).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            isFillViewport = true
            addView(binding.root)
        }
        return scrollView
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        setupViews()
        setupListeners()
    }

    private fun setupViews() {
        val cName = courseName ?: "当前教学课程"
        binding.tvRadarCourseInfo.text = if (isChaoXingMode) "$cName · 超星位置签到" else "$cName · 正在雷达点名中"
        binding.tvRadarRollcallIdBadge.text = "ID: $rollcallId"
        binding.btnSubmitRadar.text = if (isChaoXingMode) "立即位置签到" else "立即雷达签到"

        if (!isChaoXingMode && rollcallId > 0) {
            binding.tvRadarAttendanceStats.visibility = View.VISIBLE
            binding.tvRadarAttendanceStats.text = "👥 正在查询已签到人数..."
            val client = TronClassClient(requireContext().applicationContext)
            viewLifecycleOwner.lifecycleScope.launch {
                val statsResult = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    client.fetchRollcallAttendanceStats(rollcallId)
                }
                if (!isAdded || _binding == null) return@launch
                statsResult.onSuccess { stats ->
                    _binding?.tvRadarAttendanceStats?.apply {
                        visibility = View.VISIBLE
                        text = stats.formatBadgeText()
                    }
                }.onFailure {
                    _binding?.tvRadarAttendanceStats?.visibility = View.GONE
                }
            }
        } else {
            binding.tvRadarAttendanceStats.visibility = View.GONE
        }

        isDevModeEnabled = DeveloperModeManager.isDeveloperMode(requireContext())
        if (isDevModeEnabled) {
            setupDeveloperRadarModes()
            binding.tvLocationModeTitle.text = "选择签到定位基准"
        } else {
            binding.devRadarExtraContainer.removeAllViews()
            binding.devRadarExtraContainer.visibility = View.GONE
            binding.devRadarBatchContainer.removeAllViews()
            binding.devRadarBatchContainer.visibility = View.GONE
            binding.tvLocationModeTitle.text = "签到定位基准：手机本机真实定位"
        }

        // 默认签到方式设为本机定位模式 (手机原生 GPS / 基站定位)
        binding.rbModeCurrentGps.isChecked = true
        checkLocationPermissionAndFetch()
        updateModeVisibility()
    }

    private fun setupListeners() {
        if (!isDevModeEnabled) {
            binding.rgLocationMode.setOnCheckedChangeListener { _, checkedId ->
                updateModeVisibility()
                if (checkedId == R.id.rbModeCurrentGps) {
                    checkLocationPermissionAndFetch()
                }
            }
        }

        binding.btnRefreshGps.setOnClickListener {
            checkLocationPermissionAndFetch()
        }

        binding.btnCancelRadar.setOnClickListener {
            dismiss()
        }

        binding.btnSubmitRadar.setOnClickListener {
            submitRadarRollcall()
        }
    }

    private fun isVirtualModeSelected(): Boolean =
        (rbTeacherBeacon?.isChecked == true) ||
            (rbBuilding?.isChecked == true) ||
            (rbTrilateration?.isChecked == true)

    private fun updateModeVisibility() {
        val isVirtual = isVirtualModeSelected()
        binding.layoutGpsStatus.visibility = if (isVirtual) View.GONE else View.VISIBLE
    }

    private fun stopDeviceLocationUpdates() {
        deviceLocationTimeoutJob?.cancel()
        deviceLocationTimeoutJob = null
        activeLocationListener?.let { listener ->
            try {
                val lm = context?.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
                lm?.removeUpdates(listener)
            } catch (_: Exception) {}
        }
        activeLocationListener = null
    }

    private fun toDeviceRollcallLocation(loc: Location): RollcallLocation {
        val providerName = when (loc.provider) {
            LocationManager.GPS_PROVIDER -> "卫星高精GPS"
            LocationManager.NETWORK_PROVIDER -> "基站/Wi-Fi网络"
            else -> "融合定位传感器"
        }
        return RollcallLocation(
            latitude = loc.latitude,
            longitude = loc.longitude,
            coordinateSystem = CoordinateSystem.WGS84,
            source = providerName,
            observedAtMillis = loc.time,
            accuracyMeters = if (loc.hasAccuracy()) loc.accuracy.toDouble() else null
        )
    }

    private fun checkLocationPermissionAndFetch() {
        stopDeviceLocationUpdates()
        locationSelection.select(RadarLocationSelection.Mode.DEVICE, null)
        selectedLatitude = 0.0
        selectedLongitude = 0.0
        selectedAccuracy = 0.0

        val finePerm = ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.ACCESS_FINE_LOCATION)
        val coarsePerm = ContextCompat.checkSelfPermission(requireContext(), Manifest.permission.ACCESS_COARSE_LOCATION)

        if (finePerm == PackageManager.PERMISSION_GRANTED || coarsePerm == PackageManager.PERMISSION_GRANTED) {
            fetchDeviceLocation()
        } else {
            requestLocationPermissionLauncher.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                )
            )
        }
    }

    @SuppressLint("MissingPermission")
    private fun fetchDeviceLocation() {
        stopDeviceLocationUpdates()
        val requestGen = locationSelection.beginDeviceRequest()
        selectedLatitude = 0.0
        selectedLongitude = 0.0
        selectedAccuracy = 0.0
        binding.tvGpsStatus.text = "正在通过系统 GPS / 基站获取高精度坐标..."

        val locationManager = requireContext().getSystemService(Context.LOCATION_SERVICE) as? LocationManager
        if (locationManager == null) {
            locationSelection.cancelDeviceRequest()
            binding.tvGpsStatus.text = "设备无可用定位模块，建议切回教学楼基准"
            return
        }

        val now = System.currentTimeMillis()
        var acceptedRawLoc: Location? = null
        val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)
        for (provider in providers) {
            try {
                if (locationManager.isProviderEnabled(provider)) {
                    val loc = locationManager.getLastKnownLocation(provider)
                    if (loc != null && locationSelection.acceptDeviceLocation(requestGen, toDeviceRollcallLocation(loc), now)) {
                        acceptedRawLoc = loc
                    }
                }
            } catch (_: Exception) {}
        }

        val cachedAccepted = locationSelection.selected
        if (cachedAccepted != null && acceptedRawLoc != null) {
            renderAcceptedDeviceLocation(cachedAccepted, acceptedRawLoc)
            if ((cachedAccepted.accuracyMeters ?: Double.MAX_VALUE) <= RadarLocationSelection.TARGET_DEVICE_ACCURACY_METERS) {
                return
            }
        }

        // 同时发起实时单次定位监听以获得最新高精数据（严格校验代次、2分钟有效期与100m精度门槛）
        var updateRequested = false
        try {
            val listener = object : LocationListener {
                override fun onLocationChanged(loc: Location) {
                    if (_binding == null || !isAdded || !locationSelection.isCurrentRequest(requestGen)) {
                        try { locationManager.removeUpdates(this) } catch (_: Exception) {}
                        if (activeLocationListener === this) activeLocationListener = null
                        return
                    }
                    val candidate = toDeviceRollcallLocation(loc)
                    if (locationSelection.acceptDeviceLocation(requestGen, candidate, System.currentTimeMillis())) {
                        val normalized = locationSelection.selected
                        if (normalized != null) {
                            renderAcceptedDeviceLocation(normalized, loc)
                        }
                        if ((normalized?.accuracyMeters ?: Double.MAX_VALUE) <= RadarLocationSelection.TARGET_DEVICE_ACCURACY_METERS) {
                            stopDeviceLocationUpdates()
                        }
                    } else if (locationSelection.selected == null && loc.hasAccuracy() && loc.accuracy > RadarLocationSelection.MAX_DEVICE_ACCURACY_METERS) {
                        _binding?.tvGpsStatus?.text = String.format(
                            Locale.CHINA,
                            "已收到弱定位信号 (±%.0fm > 100m)，正在等待更精准定位...",
                            loc.accuracy
                        )
                    }
                }
                override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
                override fun onProviderEnabled(provider: String) {}
                override fun onProviderDisabled(provider: String) {}
            }
            activeLocationListener = listener

            if (locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                locationManager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 1f, listener)
                updateRequested = true
            }
            if (locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                locationManager.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 1000L, 1f, listener)
                updateRequested = true
            }

            if (!updateRequested && locationSelection.selected == null) {
                locationSelection.cancelDeviceRequest()
                activeLocationListener = null
                binding.tvGpsStatus.text = "GPS与网络定位服务均未开启，请先在系统设置中开启定位"
                return
            }
        } catch (_: Exception) {
            activeLocationListener = null
            if (locationSelection.selected == null) {
                locationSelection.cancelDeviceRequest()
                _binding?.tvGpsStatus?.text = "GPS定位启动失败或未开启，建议使用教学楼基准定位"
            }
            return
        }

        if (updateRequested) {
            deviceLocationTimeoutJob = viewLifecycleOwner.lifecycleScope.launch {
                delay(DEVICE_LOCATION_TIMEOUT_MS)
                if (!isAdded || _binding == null || !locationSelection.isCurrentRequest(requestGen)) return@launch
                activeLocationListener?.let { listener ->
                    try { locationManager.removeUpdates(listener) } catch (_: Exception) {}
                }
                activeLocationListener = null
                if (locationSelection.snapshotForSubmission(System.currentTimeMillis()) == null) {
                    locationSelection.cancelDeviceRequest()
                    _binding?.tvGpsStatus?.text = if (isDevModeEnabled) {
                        "本机定位超时 (20s)，请点击刷新重试或切换教学楼基准"
                    } else {
                        "本机定位超时 (20s) 或精度不足 (>100m)，请移至窗边后点击刷新重试"
                    }
                }
            }
        }
    }

    private fun renderAcceptedDeviceLocation(accepted: RollcallLocation, rawLoc: Location) {
        val b = _binding ?: return
        if (!isAdded) return

        // RadarLocationSelection.toGcj02() 已将 WGS-84 纠偏为 GCJ-02 火星坐标，直接使用避免二次偏转
        selectedLatitude = accepted.latitude
        selectedLongitude = accepted.longitude
        selectedAccuracy = accepted.accuracyMeters ?: 15.0
        selectedAddress = locationAddress?.takeIf { it.isNotBlank() } ?: "上海理工大学"

        val providerName = accepted.source
        b.tvGpsStatus.text = String.format(
            Locale.CHINA,
            "定位成功 (%s · 精度 ±%.0fm)",
            providerName,
            selectedAccuracy
        )
        b.tvCoordinatesDisplay.text = String.format(
            Locale.CHINA,
            "纬度: %.6f, 经度: %.6f",
            selectedLatitude,
            selectedLongitude
        )
        b.tvAccuracyTip.text = String.format(Locale.CHINA, "定位精度: ±%.0fm (%s)", selectedAccuracy, providerName)
        b.tvSelectedBuildingCampus.text = "来源: 移动设备传感器实时定位 ($providerName · 已纠偏至GCJ-02)"

        // 若在开发者模式且启用了教学楼列表，按真实 GPS 位置自动吸附最近教学楼
        if (isDevModeEnabled) {
            onGpsLocationUpdatedForBuildings(rawLoc.latitude, rawLoc.longitude)
        }
    }

    private fun promptForRollcallId(onReady: (Long) -> Unit) {
        val ctx = requireContext()
        val input = android.widget.EditText(ctx).apply {
            hint = "请输入雷达点名 ID"
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        MaterialAlertDialogBuilder(ctx)
            .setTitle("输入点名 ID")
            .setMessage("当前未检测到进行中的点名活动，请向教师获取数字点名 ID 后提交：")
            .setView(input)
            .setPositiveButton("确定提交") { _, _ ->
                val enteredId = input.text.toString().trim().toLongOrNull() ?: 0L
                if (enteredId > 0L) {
                    rollcallId = enteredId
                    onReady(enteredId)
                } else {
                    Toast.makeText(ctx, "请输入有效的点名 ID", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun submitRadarRollcall() {
        val isVirtualMode = isVirtualModeSelected()
        if (!isVirtualMode) {
            val snapshot = locationSelection.snapshotForSubmission(System.currentTimeMillis())
            if (snapshot == null) {
                if (activeLocationListener != null) {
                    Toast.makeText(requireContext(), "正在获取有效本机定位（需2分钟内且精度≤100m），请稍候...", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(requireContext(), "尚未获取到有效定位或定位已过期，请点击刷新获取", Toast.LENGTH_SHORT).show()
                    checkLocationPermissionAndFetch()
                }
                return
            }
            selectedLatitude = snapshot.latitude
            selectedLongitude = snapshot.longitude
            selectedAccuracy = snapshot.accuracyMeters ?: 15.0
        }

        if (rollcallId <= 0L) {
            promptForRollcallId {
                submitRadarRollcall()
            }
            return
        }

        if (isDevModeEnabled && rbTrilateration?.isChecked == true && solvedTrilaterationLocation == null) {
            startTrilaterationProbe(rollcallId, autoSubmitAfterSolve = true)
            return
        }

        if (shouldBatchSign()) {
            val lat = solvedTrilaterationLocation?.latitude ?: selectedLatitude
            val lng = solvedTrilaterationLocation?.longitude ?: selectedLongitude
            val acc = solvedTrilaterationLocation?.accuracyMeters ?: selectedAccuracy
            executeBatchRadarSubmit(rollcallId, lat, lng, acc)
            return
        }

        binding.btnSubmitRadar.isEnabled = false
        binding.btnSubmitRadar.text = ""
        binding.progressRadarSubmitting.visibility = View.VISIBLE
        binding.btnCancelRadar.isEnabled = false

        val client = TronClassClient(requireContext().applicationContext)

        lifecycleScope.launch {
            if (isChaoXingMode) {
                val cxClient = cn.edu.usst.jwgl.data.network.ChaoXingClient(requireContext().applicationContext)
                val result = cxClient.submitSign(
                    courseId = chaoXingCourseId!!,
                    classId = chaoXingClassId!!,
                    activeId = rollcallId,
                    signType = "位置签到",
                    latitude = selectedLatitude,
                    longitude = selectedLongitude,
                    address = selectedAddress,
                    allowRejectedRetry = true
                )

                if (!isAdded) return@launch
                val b = _binding ?: return@launch
                b.btnSubmitRadar.isEnabled = true
                b.btnSubmitRadar.text = "立即位置签到"
                b.progressRadarSubmitting.visibility = View.GONE
                b.btnCancelRadar.isEnabled = true

                val res = result.getOrNull()
                if (res != null && res.isSuccess) {
                    Toast.makeText(requireContext(), "🎉 位置签到成功", Toast.LENGTH_SHORT).show()
                    onSignSuccessListener?.invoke()
                    dismiss()
                } else {
                    val errMsg = res?.message ?: result.exceptionOrNull()?.message ?: "未知网络错误"
                    MaterialAlertDialogBuilder(requireContext())
                        .setTitle("位置签到未通过")
                        .setMessage(errMsg)
                        .setPositiveButton("调整基准重试", null)
                        .setNegativeButton("放弃", null)
                        .show()
                }
                return@launch
            }

            val result = client.answerRadarRollcall(
                rollcallId = rollcallId,
                latitude = selectedLatitude,
                longitude = selectedLongitude,
                accuracy = selectedAccuracy,
                courseIdHint = courseId
            )

            if (!isAdded) return@launch
            val b = _binding ?: return@launch

            b.btnSubmitRadar.isEnabled = true
            b.btnSubmitRadar.text = "立即雷达签到"
            b.progressRadarSubmitting.visibility = View.GONE
            b.btnCancelRadar.isEnabled = true

            val res = result.getOrNull()
            if (res != null && res.success) {
                Toast.makeText(requireContext(), "🎉 雷达签到成功", Toast.LENGTH_SHORT).show()
                onSignSuccessListener?.invoke()
                dismiss()
            } else {
                val errMsg = res?.message ?: result.exceptionOrNull()?.message ?: "未知网络错误"
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle("雷达签到未通过")
                    .setMessage(errMsg)
                    .setPositiveButton("调整基准重试", null)
                    .setNegativeButton("放弃", null)
                    .show()
            }
        }
    }

    private fun shouldBatchSign(): Boolean =
        isDevModeEnabled &&
            !isChaoXingMode &&
            TronClassPreferences.getInstance(requireContext()).isRollcallMultiAccountSignEnabled() &&
            batchEngine.getTargetAccountsOrdered().size > 1

    private fun setSubmitEnabled(enabled: Boolean) {
        val b = _binding ?: return
        b.btnSubmitRadar.isEnabled = enabled
        b.btnSubmitRadar.text = if (enabled) {
            if (isChaoXingMode) "立即位置签到" else "立即雷达签到"
        } else ""
        b.progressRadarSubmitting.visibility = if (enabled) View.GONE else View.VISIBLE
        b.btnCancelRadar.isEnabled = enabled
    }

    private fun applyVirtualLocation(location: RollcallLocation, displayTitle: String, accuracyTip: String) {
        if (_binding == null || !isAdded) return
        stopDeviceLocationUpdates()
        selectedLatitude = location.latitude
        selectedLongitude = location.longitude
        selectedAccuracy = location.accuracyMeters ?: 15.0
        selectedAddress = location.source.ifBlank {
            locationAddress?.takeIf { it.isNotBlank() } ?: "上海理工大学"
        }
        locationSelection.select(RadarLocationSelection.Mode.TEACHER, location)
        binding.tvCoordinatesDisplay.text = if (selectedLatitude == 0.0 && selectedLongitude == 0.0) {
            "等待三点测距反解..."
        } else {
            String.format(Locale.CHINA, "纬度: %.6f, 经度: %.6f", selectedLatitude, selectedLongitude)
        }
        binding.tvSelectedBuildingCampus.text = displayTitle
        binding.tvAccuracyTip.text = accuracyTip
        updateModeVisibility()
    }

    private fun setupDeveloperRadarModes() {
        val ctx = requireContext()
        val dp = resources.displayMetrics.density
        fun dpPx(v: Int): Int = (v * dp).toInt()

        val textPrimary = ContextCompat.getColor(ctx, R.color.text_primary)
        val textSecondary = ContextCompat.getColor(ctx, R.color.text_secondary)
        val primaryColor = ContextCompat.getColor(ctx, R.color.primary)
        val accentBlue = ContextCompat.getColor(ctx, R.color.grade_blue_text)
        val surfaceColor = ContextCompat.getColor(ctx, R.color.surface)
        val surfaceVariant = ContextCompat.getColor(ctx, R.color.surface_variant)

        val buildings = CoordinateUtils.USST_BUILDINGS
        val matched = CoordinateUtils.findMatchingBuilding(classroom)
            ?: CoordinateUtils.findMatchingBuilding(courseName)
        val defaultBuildingIdx = matched?.let { buildings.indexOf(it).coerceAtLeast(0) } ?: 0

        val tLat = teacherLat
        val tLng = teacherLng
        val hasTeacherBeacon = tLat != null && tLng != null && !(tLat == 0.0 && tLng == 0.0)
        val rbTeacher: RadioButton? = if (hasTeacherBeacon) {
            RadioButton(ctx).apply {
                id = View.generateViewId()
                text = "🎯 教师基准点直连 (100% 必过 · 距教师约 0m)"
                setTextColor(accentBlue)
                textSize = 13f
                typeface = Typeface.DEFAULT_BOLD
            }.also {
                binding.rgLocationMode.addView(it, 0)
            }
        } else null
        rbTeacherBeacon = rbTeacher

        val rbTrilat = RadioButton(ctx).apply {
            id = View.generateViewId()
            text = "校园三点测距反解 (智能推算教师位置)"
            setTextColor(textPrimary)
            textSize = 13f
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dpPx(4) }
        }
        binding.rgLocationMode.addView(rbTrilat)
        rbTrilateration = rbTrilat

        val trilatPanel = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dpPx(28)
                topMargin = dpPx(4)
            }
        }
        val tvTrilatStatus = TextView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            text = "点击右侧按钮开始测距反解教师位置"
            textSize = 12f
            setTextColor(textSecondary)
        }
        val btnTrilat = Button(ctx).apply {
            text = "开始测距"
            textSize = 11.5f
            setTextColor(primaryColor)
            setBackgroundColor(Color.TRANSPARENT)
            isAllCaps = false
        }
        trilatPanel.addView(tvTrilatStatus)
        trilatPanel.addView(btnTrilat)
        binding.rgLocationMode.addView(trilatPanel)
        trilaterationPanel = trilatPanel
        tvTrilaterationStatus = tvTrilatStatus
        btnStartTrilateration = btnTrilat

        val rbBldg = RadioButton(ctx).apply {
            id = View.generateViewId()
            text = "上理教学楼基准 (备选，固定点位)"
            setTextColor(textPrimary)
            textSize = 13f
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dpPx(4) }
        }
        binding.rgLocationMode.addView(rbBldg)
        rbBuilding = rbBldg

        val bldgPanel = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dpPx(28)
                topMargin = dpPx(4)
                bottomMargin = dpPx(6)
            }
            background = GradientDrawable().apply {
                setColor(surfaceVariant)
                cornerRadius = 8 * dp
            }
            setPadding(dpPx(8), dpPx(2), dpPx(8), dpPx(2))
        }
        val buildingLabels = buildings.map { "${it.name} (${it.campus})" }
        val spinnerAdapter = object : ArrayAdapter<String>(ctx, android.R.layout.simple_spinner_item, buildingLabels) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val v = super.getView(position, convertView, parent)
                (v as? TextView)?.apply {
                    setTextColor(textPrimary)
                    textSize = 13f
                }
                return v
            }

            override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View {
                val v = super.getDropDownView(position, convertView, parent)
                (v as? TextView)?.apply {
                    setTextColor(textPrimary)
                    setBackgroundColor(surfaceColor)
                    setPadding(dpPx(14), dpPx(10), dpPx(14), dpPx(10))
                    textSize = 13f
                }
                return v
            }
        }.apply {
            setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        }
        val spinner = Spinner(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dpPx(40))
            adapter = spinnerAdapter
            setSelection(defaultBuildingIdx)
        }
        bldgPanel.addView(spinner)
        binding.rgLocationMode.addView(bldgPanel)
        buildingPanel = bldgPanel
        spinnerBuildings = spinner

        binding.devRadarExtraContainer.removeAllViews()
        binding.devRadarExtraContainer.visibility = View.GONE
        binding.devRadarBatchContainer.removeAllViews()
        binding.devRadarBatchContainer.visibility = View.GONE

        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val b = buildings.getOrNull(position) ?: return
                if (rbBldg.isChecked) {
                    applyBuildingSelection(b)
                }
            }
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }

        btnTrilat.setOnClickListener {
            startTrilaterationProbe(rollcallId, autoSubmitAfterSolve = false)
        }

        binding.rgLocationMode.setOnCheckedChangeListener { _, checkedId ->
            updateExtraPanelsVisibility(checkedId)
            when {
                rbTeacher != null && checkedId == rbTeacher.id -> applyTeacherBeaconSelection()
                checkedId == rbBldg.id -> {
                    val b = buildings.getOrNull(spinner.selectedItemPosition) ?: buildings.firstOrNull()
                    if (b != null) applyBuildingSelection(b)
                }
                checkedId == rbTrilat.id -> {
                    solvedTrilaterationLocation = null
                    applyVirtualLocation(
                        RollcallLocation(0.0, 0.0, CoordinateSystem.GCJ02, "三点测距反解", accuracyMeters = 5.0),
                        "基准: 校园三点几何测距反解 (教师真实位置)",
                        "算法拟合精度: ±1~5m"
                    )
                }
                checkedId == R.id.rbModeCurrentGps -> {
                    updateModeVisibility()
                    checkLocationPermissionAndFetch()
                }
            }
        }

        getFreshDeviceLastLocation()?.let { fresh ->
            val nearest = CoordinateUtils.findNearestBuildingFromWgs84(fresh.latitude, fresh.longitude)
            if (nearest.second <= 800.0) {
                val idx = buildings.indexOfFirst { it.id == nearest.first.id }
                if (idx >= 0) {
                    spinner.setSelection(idx)
                }
            }
        }
    }

    private fun updateExtraPanelsVisibility(checkedId: Int) {
        trilaterationPanel?.visibility = if (checkedId == rbTrilateration?.id) View.VISIBLE else View.GONE
        buildingPanel?.visibility = if (checkedId == rbBuilding?.id) View.VISIBLE else View.GONE
    }

    private fun applyBuildingSelection(b: CoordinateUtils.CampusBuilding, customTip: String? = null) {
        val loc = RollcallLocation(b.latitude, b.longitude, CoordinateSystem.GCJ02, "上海理工大学 ${b.name}", accuracyMeters = 15.0)
        val desc = customTip ?: "基准: 上海理工大学 ${b.name} (${b.campus})"
        applyVirtualLocation(loc, desc, "基准精度: ±15m")
    }

    private fun applyTeacherBeaconSelection() {
        val lat = teacherLat ?: return
        val lng = teacherLng ?: return
        val jitterLat = (Math.random() - 0.5) * 0.00003
        val jitterLng = (Math.random() - 0.5) * 0.00003
        val loc = RollcallLocation(lat + jitterLat, lng + jitterLng, CoordinateSystem.GCJ02, "教师端实时点名基准点", accuracyMeters = 5.0)
        val scopeText = teacherScope?.let { " · 范围 ±${it.toInt()}m" }.orEmpty()
        applyVirtualLocation(
            loc,
            "基准: 教师端实时点名基准点 (直连 100% 必过通道$scopeText)",
            "直连精度: ±5m (0m 偏差)"
        )
    }

    private fun switchToBuildingFallbackOnPermissionDenied(): Boolean {
        val rbBldg = rbBuilding ?: return false
        rbBldg.isChecked = true
        updateExtraPanelsVisibility(rbBldg.id)
        val buildings = CoordinateUtils.USST_BUILDINGS
        val b = buildings.getOrNull(spinnerBuildings?.selectedItemPosition ?: 0) ?: buildings.firstOrNull()
        if (b != null) applyBuildingSelection(b)
        return true
    }

    private fun onGpsLocationUpdatedForBuildings(wgsLat: Double, wgsLng: Double) {
        if (rbTeacherBeacon?.isChecked == true) return
        val nearest = CoordinateUtils.findNearestBuildingFromWgs84(wgsLat, wgsLng)
        if (nearest.second <= 800.0) {
            val idx = CoordinateUtils.USST_BUILDINGS.indexOfFirst { it.id == nearest.first.id }
            if (idx >= 0) {
                spinnerBuildings?.setSelection(idx)
                if (rbBuilding?.isChecked == true) {
                    applyBuildingSelection(
                        nearest.first,
                        "已自动为您吸附至最近教学楼: ${nearest.first.name} (距您仅 ${nearest.second.toInt()}m)"
                    )
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun getFreshDeviceLastLocation(): Location? {
        val ctx = context ?: return null
        val finePerm = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION)
        val coarsePerm = ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (finePerm != PackageManager.PERMISSION_GRANTED && coarsePerm != PackageManager.PERMISSION_GRANTED) return null
        val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
        val now = System.currentTimeMillis()
        var best: Location? = null
        for (p in listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)) {
            runCatching {
                if (lm.isProviderEnabled(p)) {
                    val loc = lm.getLastKnownLocation(p)
                    if (loc != null && (now - loc.time) in 0L..(5 * 60 * 1000L) && loc.hasAccuracy() && loc.accuracy in 0f..100f) {
                        if (best == null || loc.accuracy < best!!.accuracy) best = loc
                    }
                }
            }
        }
        return best
    }

    private fun executeBatchRadarSubmit(targetRollcallId: Long, lat: Double, lng: Double, acc: Double) {
        setSubmitEnabled(false)
        viewLifecycleOwner.lifecycleScope.launch {
            val results = batchEngine.batchAnswerRadar(targetRollcallId, lat, lng, acc, courseIdHint = courseId)
            if (!isAdded || _binding == null) return@launch
            setSubmitEnabled(true)
            val currId = AuthPreferences.currentStudentId(requireContext())
            if (results.any { it.studentId == currId && it.success }) {
                onSignSuccessListener?.invoke()
            }
            val hostAct = requireActivity()
            dismiss()
            val okCount = results.count { it.success }
            val title = if (okCount == results.size) {
                "🎉 雷达全员签到成功 ($okCount/${results.size})"
            } else {
                "📋 雷达签到结果 ($okCount/${results.size} 成功)"
            }
            showMultiAccountSummaryDialog(hostAct, title, results)
        }
    }

    private fun startTrilaterationProbe(targetRollcallId: Long, autoSubmitAfterSolve: Boolean) {
        if (targetRollcallId <= 0L) {
            promptForRollcallId { resolvedId ->
                startTrilaterationProbe(resolvedId, autoSubmitAfterSolve)
            }
            return
        }
        trilaterationJob?.cancel()
        btnStartTrilateration?.isEnabled = false
        setSubmitEnabled(false)
        trilaterationJob = viewLifecycleOwner.lifecycleScope.launch {
            try {
                tvTrilaterationStatus?.text = "正在获取校园基准三角锚点..."
                val anchors = TrilaterationSolver.getCampusAnchors(CoordinateUtils.USST_BUILDINGS, classroom, courseName)
                val observations = mutableListOf<TrilaterationSolver.AnchorObservation>()

                for ((idx, anchor) in anchors.withIndex()) {
                    tvTrilaterationStatus?.text = "正在探测点 ${idx + 1}/3: 【${anchor.name}】..."
                    when (val probe = batchEngine.probeRadarCoordinate(targetRollcallId, anchor.latitude, anchor.longitude, courseIdHint = courseId)) {
                        is RollcallBatchEngine.RadarProbeResult.InRange -> {
                            if (shouldBatchSign()) {
                                tvTrilaterationStatus?.text = "锚点【${anchor.name}】命中范围，正在为其余账号分发签到..."
                                val results = batchEngine.batchAnswerRadar(targetRollcallId, anchor.latitude, anchor.longitude, 60.0, courseIdHint = courseId)
                                if (!isAdded) return@launch
                                val currId = AuthPreferences.currentStudentId(requireContext())
                                if (results.any { it.studentId == currId && it.success }) {
                                    onSignSuccessListener?.invoke()
                                }
                                val hostAct = requireActivity()
                                dismiss()
                                val okCount = results.count { it.success }
                                showMultiAccountSummaryDialog(hostAct, "📋 雷达签到结果 ($okCount/${results.size} 成功)", results)
                                return@launch
                            }
                            tvTrilaterationStatus?.text = "锚点【${anchor.name}】在范围内，已直接签到成功！"
                            Toast.makeText(requireContext(), "🎉 探针命中范围，签到成功！", Toast.LENGTH_SHORT).show()
                            onSignSuccessListener?.invoke()
                            dismiss()
                            return@launch
                        }
                        is RollcallBatchEngine.RadarProbeResult.Distance -> {
                            observations.add(
                                TrilaterationSolver.AnchorObservation(
                                    anchor.latitude, anchor.longitude, probe.distanceMeters, anchor.name
                                )
                            )
                        }
                        is RollcallBatchEngine.RadarProbeResult.Error -> {
                            Log.w("RadarRollcall", "Anchor ${anchor.name} probe error: ${probe.message}")
                        }
                    }
                }

                btnStartTrilateration?.isEnabled = true
                setSubmitEnabled(true)

                if (observations.size < 3) {
                    tvTrilaterationStatus?.text = "测距获取不足 (${observations.size}/3 组)，请切换为本机定位重试"
                    if (autoSubmitAfterSolve) {
                        Toast.makeText(requireContext(), "三点测距不足，请使用本机定位签到", Toast.LENGTH_SHORT).show()
                    }
                    return@launch
                }

                tvTrilaterationStatus?.text = "已获取 3 组测距数据，正在三边测量反解教师坐标..."
                val solved = TrilaterationSolver.solve(observations)
                if (solved == null) {
                    tvTrilaterationStatus?.text = "反解几何方程退化，请重试或使用本机定位"
                    if (autoSubmitAfterSolve) {
                        Toast.makeText(requireContext(), "三点解算失败，请使用本机定位签到", Toast.LENGTH_SHORT).show()
                    }
                    return@launch
                }

                if (rbTrilateration?.isChecked != true) return@launch
                val loc = RollcallLocation(solved.latitude, solved.longitude, CoordinateSystem.GCJ02, "三点定位反解教师位置", accuracyMeters = 5.0)
                solvedTrilaterationLocation = loc
                tvTrilaterationStatus?.text = String.format(
                    Locale.CHINA,
                    "✅ 教师坐标反解成功！(拟合残差: ±%.1fm)",
                    solved.residualRmse
                )
                applyVirtualLocation(
                    loc,
                    "基准: 校园三点几何测距反解 (教师真实位置)",
                    String.format(Locale.CHINA, "反解精度: ±%.1fm", solved.residualRmse)
                )

                if (autoSubmitAfterSolve) {
                    if (shouldBatchSign()) {
                        executeBatchRadarSubmit(targetRollcallId, loc.latitude, loc.longitude, loc.accuracyMeters ?: 5.0)
                    } else {
                        submitSingleRadarLocation(targetRollcallId, loc.latitude, loc.longitude, loc.accuracyMeters ?: 5.0)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                btnStartTrilateration?.isEnabled = true
                setSubmitEnabled(true)
                tvTrilaterationStatus?.text = "测距反解异常: ${t.message ?: "请重试"}"
            }
        }
    }

    private fun submitSingleRadarLocation(targetRollcallId: Long, lat: Double, lng: Double, acc: Double) {
        setSubmitEnabled(false)
        val client = TronClassClient(requireContext().applicationContext)
        viewLifecycleOwner.lifecycleScope.launch {
            val res = client.answerRadarRollcall(targetRollcallId, lat, lng, acc)
            if (!isAdded || _binding == null) return@launch
            setSubmitEnabled(true)
            val s = res.getOrNull()
            if (s?.success == true) {
                Toast.makeText(requireContext(), "🎉 雷达签到成功", Toast.LENGTH_SHORT).show()
                onSignSuccessListener?.invoke()
                dismiss()
            } else {
                val err = s?.message ?: res.exceptionOrNull()?.message ?: "未知网络错误"
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle("雷达签到未通过")
                    .setMessage(err)
                    .setPositiveButton("调整基准重试", null)
                    .setNegativeButton("放弃", null)
                    .show()
            }
        }
    }

    private fun showMultiAccountSummaryDialog(
        activity: android.app.Activity,
        title: String,
        results: List<MultiAccountRollcallResult>
    ) {
        if (activity.isFinishing || activity.isDestroyed) return
        val sb = StringBuilder()
        for (r in results) {
            val icon = if (r.success) "🟢" else "🔴"
            val status = if (r.statusName.isNotBlank()) " [${r.statusName}]" else ""
            sb.append("$icon ${r.studentName} (${r.studentId})$status\n")
            sb.append("   ${r.message.trim()}\n\n")
        }
        MaterialAlertDialogBuilder(activity)
            .setTitle(title)
            .setMessage(sb.toString().trimEnd())
            .setPositiveButton("完成", null)
            .show()
    }

    fun setOnSignSuccessListener(listener: () -> Unit) {
        this.onSignSuccessListener = listener
    }

    override fun onDestroyView() {
        super.onDestroyView()
        trilaterationJob?.cancel()
        trilaterationJob = null
        stopDeviceLocationUpdates()
        locationSelection.cancelDeviceRequest()
        _binding = null
    }

    companion object {
        private const val DEVICE_LOCATION_TIMEOUT_MS = 20_000L
        private const val ARG_ROLLCALL_ID = "arg_rollcall_id"
        private const val ARG_COURSE_ID = "arg_course_id"
        private const val ARG_COURSE_NAME = "arg_course_name"
        private const val ARG_CLASSROOM = "arg_classroom"
        private const val ARG_TEACHER_LAT = "arg_teacher_lat"
        private const val ARG_TEACHER_LNG = "arg_teacher_lng"
        private const val ARG_TEACHER_SCOPE = "arg_teacher_scope"
        private const val ARG_CHAOXING_COURSE_ID = "arg_chaoxing_course_id"
        private const val ARG_CHAOXING_CLASS_ID = "arg_chaoxing_class_id"
        private const val ARG_LOCATION_ADDRESS = "arg_location_address"

        fun newInstance(
            rollcallId: Long,
            courseName: String? = null,
            classroom: String? = null,
            teacherLat: Double? = null,
            teacherLng: Double? = null,
            teacherScope: Double? = null,
            courseId: Long = 0L
        ): RadarRollcallBottomSheetDialog {
            return RadarRollcallBottomSheetDialog().apply {
                arguments = Bundle().apply {
                    putLong(ARG_ROLLCALL_ID, rollcallId)
                    putLong(ARG_COURSE_ID, courseId)
                    putString(ARG_COURSE_NAME, courseName)
                    putString(ARG_CLASSROOM, classroom)
                    if (teacherLat != null) putDouble(ARG_TEACHER_LAT, teacherLat)
                    if (teacherLng != null) putDouble(ARG_TEACHER_LNG, teacherLng)
                    if (teacherScope != null) putDouble(ARG_TEACHER_SCOPE, teacherScope)
                }
            }
        }

        fun newChaoXingLocationInstance(
            activeId: Long,
            courseId: String,
            classId: String,
            courseName: String? = null,
            classroom: String? = null,
            teacherLat: Double? = null,
            teacherLng: Double? = null,
            locationAddress: String? = null
        ): RadarRollcallBottomSheetDialog {
            return RadarRollcallBottomSheetDialog().apply {
                arguments = Bundle().apply {
                    putLong(ARG_ROLLCALL_ID, activeId)
                    putString(ARG_COURSE_NAME, courseName)
                    putString(ARG_CLASSROOM, classroom)
                    putString(ARG_CHAOXING_COURSE_ID, courseId)
                    putString(ARG_CHAOXING_CLASS_ID, classId)
                    putString(ARG_LOCATION_ADDRESS, locationAddress)
                    if (teacherLat != null) putDouble(ARG_TEACHER_LAT, teacherLat)
                    if (teacherLng != null) putDouble(ARG_TEACHER_LNG, teacherLng)
                }
            }
        }
    }
}
