package cn.edu.usst.jwgl.data.model

import java.io.Serializable

data class CourseItem(
    val id: String,
    val name: String,
    val teacher: String,
    val classroom: String,
    val dayOfWeek: Int, // 1 = 周一 .. 7 = 周日
    val startSection: Int, // 1 .. 12
    val step: Int, // 节数跨度 (如 6-7节 为 2)
    val rawSections: String, // "6-7"
    val weeks: List<Int>, // 包含周次列表 [3, 4, 5, ... 18]
    val rawWeeks: String, // "3-18周"
    val credit: Double = 0.0,
    val courseType: String = "",
    var colorIndex: Int = 0,
    val courseCode: String = "", // 课程代码 (如 12004546)
    val examType: String = "", // 考察形式 (考试 / 考查)
    val classCode: String = "", // 班级号 / 教学班编号 (如 (2026-2027-1)-12003550-01)
    val jxbId: String = "", // 教学班ID (jxb_id)
    val kchId: String = "", // 课程内部ID (kch_id)
    val kklxdm: String = "", // 开课类型代码 (如 01/10)
    val campusId: String = "", // 校区ID (xqh_id)
    val campusName: String = "" // 校区名称 (xqmc)
) : Serializable {
    fun isInWeek(week: Int): Boolean = weeks.isEmpty() || weeks.contains(week)
}

data class UnscheduledCourseItem(
    val name: String,
    val teacher: String = "",
    val classCode: String = "",
    val courseCode: String = "",
    val examType: String = "",
    val credit: Double = 0.0,
    val courseType: String = ""
) : Serializable

data class TimetableData(
    val academicYear: String,
    val semester: String,
    val semesterTitle: String,
    val studentName: String,
    val className: String,
    val courses: List<CourseItem>,
    val currentWeek: Int = 3,
    val unscheduledCourses: List<UnscheduledCourseItem>? = emptyList(),
    val campusId: String = "",
    val campusName: String = "",
    val gradeCode: String = "",
    val majorCode: String = ""
) : Serializable