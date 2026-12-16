package cn.edu.usst.jwgl.ui.school

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.ProgressBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.button.MaterialButton
import cn.edu.usst.jwgl.R
import cn.edu.usst.jwgl.data.network.FreeClassroomInfo
import cn.edu.usst.jwgl.data.network.LappClient
import cn.edu.usst.jwgl.data.wakeup.CourseUtils
import kotlinx.coroutines.launch
import java.util.Calendar

class FreeClassroomBottomSheet : BottomSheetDialogFragment() {

    private val allRooms = mutableListOf<FreeClassroomInfo>()
    private val displayRooms = mutableListOf<FreeClassroomInfo>()
    private lateinit var adapter: FreeClassroomAdapter

    private var selectedBuilding = "全部教学楼"
    private var selectedDay = 1 // 1..7 (周一..周日)
    private var selectedSection = "1-2"

    private val buildingOptions = LappClient.ALL_KNOWN_BUILDINGS

    private val dayOptions: List<Pair<String, Int>>
        get() {
            val cal = Calendar.getInstance()
            val rawDay = cal.get(Calendar.DAY_OF_WEEK)
            val todayZj = if (rawDay == Calendar.SUNDAY) 7 else rawDay - 1
            val todayName = when (todayZj) {
                1 -> "周一"
                2 -> "周二"
                3 -> "周三"
                4 -> "周四"
                5 -> "周五"
                6 -> "周六"
                7 -> "周日"
                else -> "今日"
            }
            return listOf(
                Pair("${todayName}（今日）", 0),
                Pair("周一", 1),
                Pair("周二", 2),
                Pair("周三", 3),
                Pair("周四", 4),
                Pair("周五", 5),
                Pair("周六", 6),
                Pair("周日", 7)
            )
        }

    private val sectionOptions: List<Pair<String, String>>
        get() {
            val (curXnm, curXqm) = cn.edu.usst.jwgl.util.SemesterHelper.getCurrentSemester()
            val currentXn = "$curXnm-${(curXnm.toIntOrNull() ?: 2026) + 1}"
            val currentXq = if (curXqm == "3") "1" else if (curXqm == "12") "2" else "3"
            return if (CourseUtils.isLegacy12NodeSemester(currentXn, currentXq)) {
                listOf(
                    Pair("1-2节 (08:00-09:35)", "1-2"),
                    Pair("3-5节 (09:55-12:20)", "3-5"),
                    Pair("6-7节 (13:15-14:50)", "6-7"),
                    Pair("8-9节 (15:05-16:40)", "8-9"),
                    Pair("10-12节 (18:00-20:25)", "10-12")
                )
            } else {
                listOf(
                    Pair("1-2节 (08:00-09:25)", "1-2"),
                    Pair("3-5节 (09:45-11:55)", "3-5"),
                    Pair("6-7节 (13:00-14:25)", "6-7"),
                    Pair("8-10节 (14:45-16:55)", "8-9"),
                    Pair("11-13节 (18:00-20:10)", "10-12")
                )
            }
        }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        return inflater.inflate(R.layout.bottom_sheet_free_classroom, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val btnClose = view.findViewById<MaterialButton>(R.id.btnCloseSheet)
        val spBuilding = view.findViewById<Spinner>(R.id.spinnerBuilding)
        val spDay = view.findViewById<Spinner>(R.id.spinnerDay)
        val spSection = view.findViewById<Spinner>(R.id.spinnerSection)
        val cbOnlyFree = view.findViewById<CheckBox>(R.id.cbOnlyFree)
        val tvSummary = view.findViewById<TextView>(R.id.tvSummaryCount)
        val progressBar = view.findViewById<ProgressBar>(R.id.progressBarFree)
        val rvClassrooms = view.findViewById<RecyclerView>(R.id.rvClassroomList)
        val emptyLayout = view.findViewById<View>(R.id.layoutEmptyFree)

        btnClose.setOnClickListener { dismiss() }

        // Setup RecyclerView
        adapter = FreeClassroomAdapter(displayRooms)
        rvClassrooms.layoutManager = LinearLayoutManager(context)
        rvClassrooms.adapter = adapter

        // Setup Building Spinner
        val bAdapter = ArrayAdapter(requireContext(), android.R.layout.simple_spinner_dropdown_item, buildingOptions)
        spBuilding.adapter = bAdapter

        // Setup Day Spinner
        val dAdapter = ArrayAdapter(requireContext(), android.R.layout.simple_spinner_dropdown_item, dayOptions.map { it.first })
        spDay.adapter = dAdapter

        // Calculate today's day of week
        val cal = Calendar.getInstance()
        val rawDay = cal.get(Calendar.DAY_OF_WEEK)
        val todayZj = if (rawDay == Calendar.SUNDAY) 7 else rawDay - 1
        selectedDay = todayZj

        // Setup Section Spinner (Pick appropriate section by current hour)
        val currentSectionList = sectionOptions
        val sAdapter = ArrayAdapter(requireContext(), android.R.layout.simple_spinner_dropdown_item, currentSectionList.map { it.first })
        spSection.adapter = sAdapter
        val currentHour = cal.get(Calendar.HOUR_OF_DAY)
        val defaultSectionIdx = when {
            currentHour < 10 -> 0 // 1-2节
            currentHour < 12 -> 1 // 3-5节
            currentHour < 14 -> 2 // 6-7节
            currentHour < 16 -> 3 // 8-9/8-10节
            else -> 4 // 10-12/11-13节
        }
        spSection.setSelection(defaultSectionIdx)
        selectedSection = currentSectionList[defaultSectionIdx].second

        var currentTargetWeek = 1

        fun filterAndDisplay() {
            val onlyFree = cbOnlyFree.isChecked
            displayRooms.clear()
            if (onlyFree) {
                displayRooms.addAll(allRooms.filter { it.isFree })
            } else {
                displayRooms.addAll(allRooms)
            }
            adapter.notifyDataSetChanged()

            val freeCount = allRooms.count { it.isFree }
            val occupiedCount = allRooms.size - freeCount
            val cacheTag = LappClient.formatCacheTag()
            val cacheSuffix = if (cacheTag.isNotEmpty()) " ($cacheTag)" else ""
            tvSummary.text = "第 $currentTargetWeek 周 · 空闲: ${freeCount} 间 · 占用: ${occupiedCount} 间$cacheSuffix"

            if (displayRooms.isEmpty()) {
                emptyLayout.visibility = View.VISIBLE
                rvClassrooms.visibility = View.GONE
            } else {
                emptyLayout.visibility = View.GONE
                rvClassrooms.visibility = View.VISIBLE
            }
        }

        fun queryFree() {
            progressBar.visibility = View.VISIBLE
            tvSummary.text = "正在实时排查教室占用..."

            val actualDay = if (selectedDay == 0) todayZj else selectedDay

            lifecycleScope.launch {
                val db = cn.edu.usst.jwgl.data.wakeup.AppDatabase.getDatabase(requireContext())
                val curWeek = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    db.tableDao.getDefaultTable()?.let { cn.edu.usst.jwgl.data.wakeup.CourseUtils.countWeek(it.startDate) }
                } ?: 1
                currentTargetWeek = if (curWeek in 1..25) curWeek else 1

                val (curXnm, curXqm) = cn.edu.usst.jwgl.util.SemesterHelper.getCurrentSemester()
                val currentXn = "$curXnm-${(curXnm.toIntOrNull() ?: 2026) + 1}"
                val currentXq = if (curXqm == "3") "1" else if (curXqm == "12") "2" else "3"

                val result = LappClient.queryFreeClassrooms(
                    context = requireContext(),
                    xn = currentXn,
                    xq = currentXq,
                    week = currentTargetWeek,
                    zj = actualDay,
                    jc = selectedSection,
                    building = selectedBuilding
                )

                progressBar.visibility = View.GONE
                if (result.isSuccess) {
                    val list = result.getOrNull() ?: emptyList()
                    allRooms.clear()
                    allRooms.addAll(list)
                    filterAndDisplay()
                } else {
                    val err = result.exceptionOrNull()?.message ?: "查询失败"
                    tvSummary.text = "查询失败: $err"
                    Toast.makeText(context, "查询失败: $err", Toast.LENGTH_SHORT).show()
                }
            }
        }

        spBuilding.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                selectedBuilding = buildingOptions[position]
                queryFree()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        spDay.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                val v = dayOptions[position].second
                selectedDay = if (v == 0) todayZj else v
                queryFree()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        spSection.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                selectedSection = sectionOptions[position].second
                queryFree()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }

        cbOnlyFree.setOnCheckedChangeListener { _, _ ->
            filterAndDisplay()
        }

        queryFree()
    }
}


