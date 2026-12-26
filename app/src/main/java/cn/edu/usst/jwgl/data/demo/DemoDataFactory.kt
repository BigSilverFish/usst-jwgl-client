package cn.edu.usst.jwgl.data.demo

import cn.edu.usst.jwgl.data.model.AcademicCourse
import cn.edu.usst.jwgl.data.model.AcademicProgress
import cn.edu.usst.jwgl.data.model.ChaoXingActiveItem
import cn.edu.usst.jwgl.data.model.ChaoXingCourse
import cn.edu.usst.jwgl.data.model.ChaoXingUserInfo
import cn.edu.usst.jwgl.data.model.ChaoXingWork
import cn.edu.usst.jwgl.data.model.CourseGrade
import cn.edu.usst.jwgl.data.model.CourseItem
import cn.edu.usst.jwgl.data.model.CourseTimeSlot
import cn.edu.usst.jwgl.data.model.CreditCategory
import cn.edu.usst.jwgl.data.model.EntryActionType
import cn.edu.usst.jwgl.data.model.EntrySource
import cn.edu.usst.jwgl.data.model.ExamItem
import cn.edu.usst.jwgl.data.model.GradeReport
import cn.edu.usst.jwgl.data.model.LappCourseItem
import cn.edu.usst.jwgl.data.model.LearningPlatform
import cn.edu.usst.jwgl.data.model.MergedSchoolCourse
import cn.edu.usst.jwgl.data.model.RankingDataSource
import cn.edu.usst.jwgl.data.model.RankingHistoryReport
import cn.edu.usst.jwgl.data.model.RankingSnapshot
import cn.edu.usst.jwgl.data.model.SandboxEntry
import cn.edu.usst.jwgl.data.model.SandboxPlan
import cn.edu.usst.jwgl.data.model.SandboxSlot
import cn.edu.usst.jwgl.data.model.SelectedCourseItem
import cn.edu.usst.jwgl.data.model.SelectionCategoryTab
import cn.edu.usst.jwgl.data.model.SelectionContext
import cn.edu.usst.jwgl.data.model.SelectionCourse
import cn.edu.usst.jwgl.data.model.SelectionFilterOption
import cn.edu.usst.jwgl.data.model.SemesterGradeSummary
import cn.edu.usst.jwgl.data.model.StudentProfile
import cn.edu.usst.jwgl.data.model.TeachingClass
import cn.edu.usst.jwgl.data.model.TimetableData
import cn.edu.usst.jwgl.data.model.TronClassActivityItem
import cn.edu.usst.jwgl.data.model.TronClassBulletin
import cn.edu.usst.jwgl.data.model.TronClassCourse
import cn.edu.usst.jwgl.data.model.TronClassModule
import cn.edu.usst.jwgl.data.model.TronClassRollcall
import cn.edu.usst.jwgl.data.model.TronClassSyllabus
import cn.edu.usst.jwgl.data.model.TronClassTodo
import cn.edu.usst.jwgl.data.model.UnifiedBulletin
import cn.edu.usst.jwgl.data.model.UnifiedTodo
import cn.edu.usst.jwgl.data.network.FreeClassroomInfo
import cn.edu.usst.jwgl.data.wakeup.LabReservation
import com.google.gson.Gson
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.roundToInt

/**
 * 免登录演示模式数据工厂
 * 统一构造 2025 级「制药工程（演示）」的跨模块自洽模拟数据，不含任何真实个人隐私。
 */
object DemoDataFactory {

    const val DEMO_STUDENT_ID = "1234567890"
    const val DEMO_NAME = "演示专用"
    const val DEMO_COLLEGE = "演示专用学院"
    const val DEMO_MAJOR = "制药工程（演示）"
    const val DEMO_CLASS = "演示专用班"
    const val DEMO_GRADE = "2025"
    const val DEMO_DURATION_YEARS = "4"
    const val DEMO_CURRENT_YEAR = "2026"
    const val DEMO_CURRENT_TERM = "1"
    const val DEMO_SEMESTER_CODE = "2026-2027-1"
    const val DEMO_TARGET_YEAR = "2026"
    const val DEMO_TARGET_XQM = "12"
    const val DEMO_TARGET_SEMESTER_CODE = "2026-2027-2"
    const val DEMO_SEMESTER_TITLE = "2026-2027学年 第1学期"
    const val DEMO_START_DATE = "2026-09-07"
    const val DEMO_CURRENT_WEEK = 8

    data class DemoSemesterTableSeed(
        val tableName: String,
        val xnm: String,
        val xqm: String, // "3"=第1学期, "12"=第2学期
        val startDate: String,
        val nodes: Int,
        val timeTable: Int, // 1=新13节, 2=老12节
        val maxWeek: Int = 20,
        val isDefault: Boolean = false,
        val seeds: List<DemoCourseSeed>
    )

    data class DemoCourseSeed(
        val name: String,
        val teacher: String,
        val classroom: String,
        val day: Int,
        val startNode: Int,
        val step: Int,
        val startWeek: Int,
        val endWeek: Int,
        val type: Int = 0, // 0=全部 1=单周 2=双周
        val color: String,
        val courseCode: String,
        val classCode: String,
        val credit: Double,
        val examType: String = "考试",
        val courseType: String = "专业核心课程"
    )

    fun createProfile(): StudentProfile = StudentProfile(
        studentId = DEMO_STUDENT_ID,
        name = DEMO_NAME,
        pinyin = "Yanshi Zhuanyong",
        gender = "保密",
        college = DEMO_COLLEGE,
        major = DEMO_MAJOR,
        className = DEMO_CLASS,
        grade = DEMO_GRADE,
        status = "在读",
        durationYears = DEMO_DURATION_YEARS,
        educationLevel = "本科",
        studentCategory = "全日制本科生",
        phone = ""
    )

    /**
     * 2025-2026学年 第1学期（老12节）：1-2周短学期，3-18周长学期，19-20周考试周（无排课）。
     */
    fun create2025Term1Seeds(): List<DemoCourseSeed> = listOf(
        // 短学期 (1-2周)
        DemoCourseSeed("军训与国防教育", "王教官", "操场/一教报告厅", 1, 1, 4, 1, 2, color = "#64748B", courseCode = "MIL101", classCode = "(2025-2026-1)-MIL101-01", credit = 2.0, examType = "考查", courseType = "实践教学环节"),
        DemoCourseSeed("军训与国防教育", "王教官", "操场/一教报告厅", 2, 1, 4, 1, 2, color = "#64748B", courseCode = "MIL101", classCode = "(2025-2026-1)-MIL101-01", credit = 2.0, examType = "考查", courseType = "实践教学环节"),
        DemoCourseSeed("军训与国防教育", "王教官", "操场/一教报告厅", 3, 1, 4, 1, 2, color = "#64748B", courseCode = "MIL101", classCode = "(2025-2026-1)-MIL101-01", credit = 2.0, examType = "考查", courseType = "实践教学环节"),
        DemoCourseSeed("军训与国防教育", "王教官", "操场/一教报告厅", 4, 1, 4, 1, 2, color = "#64748B", courseCode = "MIL101", classCode = "(2025-2026-1)-MIL101-01", credit = 2.0, examType = "考查", courseType = "实践教学环节"),
        DemoCourseSeed("专业认知与安全教育", "林教授", "二教102", 5, 1, 2, 1, 2, color = "#0EA5E9", courseCode = "PHARM100", classCode = "(2025-2026-1)-PHARM100-01", credit = 0.5, examType = "考查", courseType = "实践教学环节"),
        // 长学期 (3-18周) — 与成绩单 2025-2026-1 完全对应，零冲突
        DemoCourseSeed("高等数学A(1)", "孙教授", "一教101", 1, 1, 2, 3, 18, color = "#3B82F6", courseCode = "MATH101", classCode = "(2025-2026-1)-MATH101-01", credit = 5.0, examType = "考试", courseType = "学科基础课程"),
        DemoCourseSeed("高等数学A(1)", "孙教授", "一教101", 3, 3, 2, 3, 18, color = "#3B82F6", courseCode = "MATH101", classCode = "(2025-2026-1)-MATH101-01", credit = 5.0, examType = "考试", courseType = "学科基础课程"),
        DemoCourseSeed("无机化学", "林教授", "二教201", 2, 1, 2, 3, 18, color = "#10B981", courseCode = "CHEM101", classCode = "(2025-2026-1)-CHEM101-01", credit = 4.0, examType = "考试", courseType = "学科基础课程"),
        DemoCourseSeed("无机化学", "林教授", "二教201", 4, 3, 2, 3, 18, color = "#10B981", courseCode = "CHEM101", classCode = "(2025-2026-1)-CHEM101-01", credit = 4.0, examType = "考试", courseType = "学科基础课程"),
        DemoCourseSeed("大学英语(1)", "李老师", "一教302", 1, 6, 2, 3, 18, color = "#8B5CF6", courseCode = "ENG101", classCode = "(2025-2026-1)-ENG101-01", credit = 3.0, examType = "考试", courseType = "通识教育课程"),
        DemoCourseSeed("程序设计基础", "张教授", "卓越楼105", 2, 6, 2, 3, 18, color = "#F59E0B", courseCode = "CS101", classCode = "(2025-2026-1)-CS101-01", credit = 3.0, examType = "考试", courseType = "学科基础课程"),
        DemoCourseSeed("思想道德与法治", "刘老师", "一教105", 3, 6, 2, 3, 18, color = "#EF4444", courseCode = "POLS101", classCode = "(2025-2026-1)-POLS101-01", credit = 3.0, examType = "考查", courseType = "通识教育课程"),
        DemoCourseSeed("体育(1)", "张教练", "体育馆A区", 5, 6, 2, 3, 18, color = "#06B6D4", courseCode = "PE101", classCode = "(2025-2026-1)-PE101-01", credit = 1.0, examType = "考查", courseType = "通识教育课程")
    )

    /**
     * 2025-2026学年 第2学期（老12节）：1-16周长学期，17-18周期末考试周（无排课），19-20周短学期。
     */
    fun create2025Term2Seeds(): List<DemoCourseSeed> = listOf(
        // 长学期 (1-16周) — 与成绩单 2025-2026-2 完全对应，零冲突
        DemoCourseSeed("高等数学A(2)", "孙教授", "一教101", 1, 1, 2, 1, 16, color = "#3B82F6", courseCode = "MATH102", classCode = "(2025-2026-2)-MATH102-01", credit = 5.0, examType = "考试", courseType = "学科基础课程"),
        DemoCourseSeed("高等数学A(2)", "孙教授", "一教101", 3, 3, 2, 1, 16, color = "#3B82F6", courseCode = "MATH102", classCode = "(2025-2026-2)-MATH102-01", credit = 5.0, examType = "考试", courseType = "学科基础课程"),
        DemoCourseSeed("分析化学", "郑老师", "二教205", 2, 1, 2, 1, 16, color = "#10B981", courseCode = "CHEM102", classCode = "(2025-2026-2)-CHEM102-01", credit = 3.5, examType = "考试", courseType = "学科基础课程"),
        DemoCourseSeed("分析化学", "郑老师", "二教205", 4, 3, 2, 1, 16, color = "#10B981", courseCode = "CHEM102", classCode = "(2025-2026-2)-CHEM102-01", credit = 3.5, examType = "考试", courseType = "学科基础课程"),
        DemoCourseSeed("线性代数", "赵副教授", "一教208", 4, 1, 2, 1, 16, color = "#F59E0B", courseCode = "MATH103", classCode = "(2025-2026-2)-MATH103-01", credit = 3.0, examType = "考试", courseType = "学科基础课程"),
        DemoCourseSeed("大学英语(2)", "李老师", "一教302", 1, 6, 2, 1, 16, color = "#8B5CF6", courseCode = "ENG102", classCode = "(2025-2026-2)-ENG102-01", credit = 3.0, examType = "考试", courseType = "通识教育课程"),
        DemoCourseSeed("中国近现代史纲要", "黄老师", "一教105", 2, 6, 2, 1, 16, color = "#EF4444", courseCode = "HIST101", classCode = "(2025-2026-2)-HIST101-01", credit = 3.0, examType = "考查", courseType = "通识教育课程"),
        DemoCourseSeed("制药安全与环保", "陈教授", "卓越楼206", 3, 6, 2, 1, 16, color = "#14B8A6", courseCode = "PHARM102", classCode = "(2025-2026-2)-PHARM102-01", credit = 2.0, examType = "考查", courseType = "专业核心课程"),
        DemoCourseSeed("体育(2)", "杨教练", "体育馆B区", 5, 6, 2, 1, 16, color = "#06B6D4", courseCode = "PE102", classCode = "(2025-2026-2)-PE102-01", credit = 1.0, examType = "考查", courseType = "通识教育课程"),
        // 短学期 (19-20周)
        DemoCourseSeed("化学实验技能实训", "林教授", "实验楼301", 1, 1, 4, 19, 20, color = "#0EA5E9", courseCode = "PRAC102", classCode = "(2025-2026-2)-PRAC102-01", credit = 2.0, examType = "考查", courseType = "实践教学环节"),
        DemoCourseSeed("化学实验技能实训", "林教授", "实验楼301", 2, 1, 4, 19, 20, color = "#0EA5E9", courseCode = "PRAC102", classCode = "(2025-2026-2)-PRAC102-01", credit = 2.0, examType = "考查", courseType = "实践教学环节"),
        DemoCourseSeed("化学实验技能实训", "林教授", "实验楼301", 3, 1, 4, 19, 20, color = "#0EA5E9", courseCode = "PRAC102", classCode = "(2025-2026-2)-PRAC102-01", credit = 2.0, examType = "考查", courseType = "实践教学环节"),
        DemoCourseSeed("化学实验技能实训", "林教授", "实验楼301", 4, 1, 4, 19, 20, color = "#0EA5E9", courseCode = "PRAC102", classCode = "(2025-2026-2)-PRAC102-01", credit = 2.0, examType = "考查", courseType = "实践教学环节"),
        DemoCourseSeed("工程制图实训", "吴老师", "综合楼B108", 5, 1, 4, 19, 20, color = "#EC4899", courseCode = "PRAC103", classCode = "(2025-2026-2)-PRAC103-01", credit = 1.0, examType = "考查", courseType = "实践教学环节")
    )

    /**
     * 2026-2027学年 第1学期（新13节，当前默认）：1-2周短学期，3-18周长学期，19-20周考试周（无排课）。全部零冲突。
     */
    fun createTimetableSeeds(): List<DemoCourseSeed> = listOf(
        // 短学期 (1-2周)
        DemoCourseSeed(
            name = "制药工程认识实习",
            teacher = "孙教授",
            classroom = "实验楼201",
            day = 1, startNode = 1, step = 4, startWeek = 1, endWeek = 2,
            color = "#0EA5E9", courseCode = "PRAC201", classCode = "(2026-2027-1)-PRAC201-01",
            credit = 2.0, examType = "考查", courseType = "实践教学环节"
        ),
        DemoCourseSeed(
            name = "制药工程认识实习",
            teacher = "孙教授",
            classroom = "实验楼201",
            day = 2, startNode = 1, step = 4, startWeek = 1, endWeek = 2,
            color = "#0EA5E9", courseCode = "PRAC201", classCode = "(2026-2027-1)-PRAC201-01",
            credit = 2.0, examType = "考查", courseType = "实践教学环节"
        ),
        DemoCourseSeed(
            name = "制药工程认识实习",
            teacher = "孙教授",
            classroom = "实验楼201",
            day = 3, startNode = 1, step = 4, startWeek = 1, endWeek = 2,
            color = "#0EA5E9", courseCode = "PRAC201", classCode = "(2026-2027-1)-PRAC201-01",
            credit = 2.0, examType = "考查", courseType = "实践教学环节"
        ),
        DemoCourseSeed(
            name = "制药工程认识实习",
            teacher = "孙教授",
            classroom = "实验楼201",
            day = 4, startNode = 1, step = 4, startWeek = 1, endWeek = 2,
            color = "#0EA5E9", courseCode = "PRAC201", classCode = "(2026-2027-1)-PRAC201-01",
            credit = 2.0, examType = "考查", courseType = "实践教学环节"
        ),
        DemoCourseSeed(
            name = "实验室安全与GMP导学",
            teacher = "吴老师",
            classroom = "卓越楼202",
            day = 5, startNode = 1, step = 4, startWeek = 1, endWeek = 2,
            color = "#64748B", courseCode = "PRAC202", classCode = "(2026-2027-1)-PRAC202-01",
            credit = 1.0, examType = "考查", courseType = "实践教学环节"
        ),
        // 长学期 (3-18周) — 无时间冲突
        DemoCourseSeed(
            name = "有机化学",
            teacher = "林教授",
            classroom = "一教201",
            day = 1, startNode = 1, step = 2, startWeek = 3, endWeek = 18,
            color = "#3B82F6", courseCode = "PHARM201", classCode = "(2026-2027-1)-PHARM201-01",
            credit = 4.0, examType = "考试", courseType = "专业核心课程"
        ),
        DemoCourseSeed(
            name = "有机化学",
            teacher = "林教授",
            classroom = "一教201",
            day = 3, startNode = 3, step = 2, startWeek = 3, endWeek = 18,
            color = "#3B82F6", courseCode = "PHARM201", classCode = "(2026-2027-1)-PHARM201-01",
            credit = 4.0, examType = "考试", courseType = "专业核心课程"
        ),
        DemoCourseSeed(
            name = "物理化学",
            teacher = "周副教授",
            classroom = "二教305",
            day = 1, startNode = 6, step = 2, startWeek = 3, endWeek = 18,
            color = "#10B981", courseCode = "PHARM203", classCode = "(2026-2027-1)-PHARM203-01",
            credit = 3.5, examType = "考试", courseType = "专业核心课程"
        ),
        DemoCourseSeed(
            name = "化工原理",
            teacher = "陈教授",
            classroom = "卓越楼315",
            day = 2, startNode = 1, step = 2, startWeek = 3, endWeek = 18,
            color = "#F59E0B", courseCode = "PHARM205", classCode = "(2026-2027-1)-PHARM205-01",
            credit = 4.0, examType = "考试", courseType = "专业核心课程"
        ),
        DemoCourseSeed(
            name = "化工原理",
            teacher = "陈教授",
            classroom = "卓越楼315",
            day = 4, startNode = 3, step = 2, startWeek = 3, endWeek = 18,
            color = "#F59E0B", courseCode = "PHARM205", classCode = "(2026-2027-1)-PHARM205-01",
            credit = 4.0, examType = "考试", courseType = "专业核心课程"
        ),
        DemoCourseSeed(
            name = "大学物理B(1)",
            teacher = "王老师",
            classroom = "综合楼B204",
            day = 2, startNode = 6, step = 2, startWeek = 3, endWeek = 18,
            color = "#8B5CF6", courseCode = "PHYS102", classCode = "(2026-2027-1)-PHYS102-02",
            credit = 3.0, examType = "考试", courseType = "学科基础课程"
        ),
        DemoCourseSeed(
            name = "药物分析选讲",
            teacher = "郑老师",
            classroom = "综合楼A106",
            day = 3, startNode = 1, step = 2, startWeek = 3, endWeek = 14,
            color = "#F97316", courseCode = "PHARM214", classCode = "(2026-2027-1)-PHARM214-01",
            credit = 1.5, examType = "考查", courseType = "专业选修课程"
        ),
        DemoCourseSeed(
            name = "概率论与数理统计",
            teacher = "赵副教授",
            classroom = "一教308",
            day = 3, startNode = 6, step = 2, startWeek = 3, endWeek = 18,
            color = "#EC4899", courseCode = "MATH204", classCode = "(2026-2027-1)-MATH204-03",
            credit = 3.0, examType = "考试", courseType = "学科基础课程"
        ),
        DemoCourseSeed(
            name = "制药工程导论",
            teacher = "孙教授",
            classroom = "二教102",
            day = 4, startNode = 1, step = 2, startWeek = 3, endWeek = 14,
            color = "#0EA5E9", courseCode = "PHARM208", classCode = "(2026-2027-1)-PHARM208-01",
            credit = 2.0, examType = "考查", courseType = "专业核心课程"
        ),
        DemoCourseSeed(
            name = "创新药研发导论",
            teacher = "吴老师",
            classroom = "卓越楼208",
            day = 4, startNode = 6, step = 2, startWeek = 3, endWeek = 14,
            color = "#14B8A6", courseCode = "PHARM212", classCode = "(2026-2027-1)-PHARM212-01",
            credit = 1.5, examType = "考查", courseType = "专业选修课程"
        ),
        // 单周课程示例（3-17单周，均位于长学期3-18周内）
        DemoCourseSeed(
            name = "形势与政策(3)",
            teacher = "刘老师",
            classroom = "一教105",
            day = 5, startNode = 1, step = 2, startWeek = 3, endWeek = 17, type = 1,
            color = "#EF4444", courseCode = "POLS201", classCode = "(2026-2027-1)-POLS201-04",
            credit = 1.0, examType = "考查", courseType = "通识教育课程"
        ),
        DemoCourseSeed(
            name = "体育(3) 羽毛球",
            teacher = "张教练",
            classroom = "体育馆A区",
            day = 5, startNode = 6, step = 2, startWeek = 3, endWeek = 18,
            color = "#06B6D4", courseCode = "PE203", classCode = "(2026-2027-1)-PE203-07",
            credit = 1.0, examType = "考查", courseType = "通识教育课程"
        )
    )

    /**
     * 2026-2027学年 第2学期（新13节，学校预排 4 门）：1-16周长学期，17-18周考试周（无排课），19-20周短学期。
     */
    fun create2026Term2PresetSeeds(): List<DemoCourseSeed> = listOf(
        DemoCourseSeed("药物化学", "林教授", "一教201", 1, 1, 2, 1, 16, color = "#3B82F6", courseCode = "PHARM301", classCode = "(2026-2027-2)-PHARM301-01", credit = 3.5, examType = "考试", courseType = "专业核心课程"),
        DemoCourseSeed("药物化学", "林教授", "一教201", 3, 3, 2, 1, 16, color = "#3B82F6", courseCode = "PHARM301", classCode = "(2026-2027-2)-PHARM301-01", credit = 3.5, examType = "考试", courseType = "专业核心课程"),
        DemoCourseSeed("药剂学", "孙教授", "二教305", 2, 1, 2, 1, 16, color = "#10B981", courseCode = "PHARM302", classCode = "(2026-2027-2)-PHARM302-01", credit = 3.5, examType = "考试", courseType = "专业核心课程"),
        DemoCourseSeed("药剂学", "孙教授", "二教305", 4, 3, 2, 1, 16, color = "#10B981", courseCode = "PHARM302", classCode = "(2026-2027-2)-PHARM302-01", credit = 3.5, examType = "考试", courseType = "专业核心课程"),
        DemoCourseSeed("马克思主义基本原理", "刘老师", "一教105", 1, 6, 2, 1, 16, color = "#EF4444", courseCode = "POLS202", classCode = "(2026-2027-2)-POLS202-01", credit = 3.0, examType = "考试", courseType = "思想政治理论课"),
        DemoCourseSeed("制药专业英语", "李老师", "二教102", 5, 1, 2, 1, 16, color = "#8B5CF6", courseCode = "ENG203", classCode = "(2026-2027-2)-ENG203-01", credit = 2.0, examType = "考查", courseType = "大学外语")
    )

    fun createAllDemoSemesterTables(): List<DemoSemesterTableSeed> = listOf(
        DemoSemesterTableSeed(
            tableName = "2025-2026学年 第1学期",
            xnm = "2025", xqm = "3",
            startDate = "2025-09-08", nodes = 12, timeTable = 2,
            isDefault = false, seeds = create2025Term1Seeds()
        ),
        DemoSemesterTableSeed(
            tableName = "2025-2026学年 第2学期",
            xnm = "2025", xqm = "12",
            startDate = "2026-03-02", nodes = 12, timeTable = 2,
            isDefault = false, seeds = create2025Term2Seeds()
        ),
        DemoSemesterTableSeed(
            tableName = DEMO_SEMESTER_TITLE,
            xnm = DEMO_CURRENT_YEAR, xqm = "3",
            startDate = DEMO_START_DATE, nodes = 13, timeTable = 1,
            isDefault = true, seeds = createTimetableSeeds()
        ),
        DemoSemesterTableSeed(
            tableName = "2026-2027学年 第2学期",
            xnm = DEMO_TARGET_YEAR, xqm = DEMO_TARGET_XQM,
            startDate = "2027-02-22", nodes = 13, timeTable = 1,
            isDefault = false, seeds = create2026Term2PresetSeeds()
        )
    )

    fun createLabReservations(): List<LabReservation> = listOf(
        LabReservation(
            name = "有机化学实验(一) 乙酰水杨酸合成",
            day = 2,
            startNode = 11,
            step = 2,
            week = DEMO_CURRENT_WEEK,
            room = "实验楼302"
        ),
        LabReservation(
            name = "物理化学实验 溶液表面张力测定",
            day = 5,
            startNode = 3,
            step = 2,
            week = DEMO_CURRENT_WEEK,
            room = "实验楼204"
        )
    )

    fun createTimetableData(xnm: String = DEMO_CURRENT_YEAR, xqm: String = DEMO_CURRENT_TERM): TimetableData {
        val normTerm = when (xqm) {
            "1", "3" -> "3"
            "2", "12" -> "12"
            else -> "3"
        }
        val matched = createAllDemoSemesterTables().firstOrNull { it.xnm == xnm && it.xqm == normTerm }
        val seeds = matched?.seeds ?: createTimetableSeeds()
        val items = seeds.mapIndexed { idx, s ->
            val weeks = (s.startWeek..s.endWeek).filter { w ->
                when (s.type) {
                    1 -> w % 2 != 0
                    2 -> w % 2 == 0
                    else -> true
                }
            }
            val rawWeeks = when (s.type) {
                1 -> "${s.startWeek}-${s.endWeek}周(单)"
                2 -> "${s.startWeek}-${s.endWeek}周(双)"
                else -> "${s.startWeek}-${s.endWeek}周"
            }
            CourseItem(
                id = "demo_course_$idx",
                name = s.name,
                teacher = s.teacher,
                classroom = s.classroom,
                dayOfWeek = s.day,
                startSection = s.startNode,
                step = s.step,
                rawSections = "${s.startNode}-${s.startNode + s.step - 1}",
                weeks = weeks,
                rawWeeks = rawWeeks,
                credit = s.credit,
                courseType = s.courseType,
                colorIndex = idx % 10,
                courseCode = s.courseCode,
                examType = s.examType,
                classCode = s.classCode,
                jxbId = "demo_jxb_$idx",
                kchId = s.courseCode,
                kklxdm = "01",
                campusName = "军工路校区"
            )
        }
        val title = "${xnm}-${(xnm.toIntOrNull() ?: 2026) + 1}学年 第${xqm}学期"
        return TimetableData(
            academicYear = xnm,
            semester = xqm,
            semesterTitle = title,
            studentName = DEMO_NAME,
            className = DEMO_CLASS,
            courses = items,
            currentWeek = DEMO_CURRENT_WEEK,
            campusName = "军工路校区",
            gradeCode = DEMO_GRADE,
            majorCode = "DEMO01"
        )
    }

    /**
     * 上海理工大学百分制成绩 -> 绩点换算规则（4.5 制分档）
     */
    fun usstScoreToGpa(score: Double): Double = when {
        score >= 95.0 -> 4.5
        score >= 90.0 -> 4.0
        score >= 85.0 -> 3.5
        score >= 80.0 -> 3.0
        score >= 75.0 -> 2.5
        score >= 70.0 -> 2.0
        score >= 61.0 -> 1.5
        score >= 60.0 -> 1.0
        else -> 0.0
    }

    fun createGradeReport(): GradeReport {
        fun grade(
            code: String, name: String, credit: Double,
            reg: String, regRatio: String, fin: String, finRatio: String,
            overall: String, xnm: String, xqm: String, semTitle: String,
            type: String, nature: String
        ) = CourseGrade(
            courseId = code,
            courseName = name,
            credit = credit,
            regularScore = reg,
            regularRatio = regRatio,
            finalScore = fin,
            finalRatio = finRatio,
            overallScore = overall,
            gpa = usstScoreToGpa(overall.toDoubleOrNull() ?: 0.0),
            yearName = xnm,
            semesterName = xqm,
            semesterTitle = semTitle,
            examType = type,
            ksxz = nature
        )

        val sem1Courses = listOf(
            grade("MATH101", "高等数学A(1)", 5.0, "92", "30", "89", "70", "90", "2025", "1", "2025-2026学年 第1学期", "考试", "正常考试"),
            grade("CHEM101", "无机化学", 4.0, "96", "30", "95", "70", "95", "2025", "1", "2025-2026学年 第1学期", "考试", "正常考试"),
            grade("ENG101", "大学英语(1)", 3.0, "88", "40", "84", "60", "86", "2025", "1", "2025-2026学年 第1学期", "考试", "正常考试"),
            grade("CS101", "程序设计基础", 3.0, "90", "40", "88", "60", "89", "2025", "1", "2025-2026学年 第1学期", "考试", "正常考试"),
            grade("POLS101", "思想道德与法治", 3.0, "91", "50", "87", "50", "89", "2025", "1", "2025-2026学年 第1学期", "考查", "正常考试"),
            grade("PE101", "体育(1)", 1.0, "92", "100", "92", "0", "92", "2025", "1", "2025-2026学年 第1学期", "考查", "正常考试")
        )
        val sem2Courses = listOf(
            grade("MATH102", "高等数学A(2)", 5.0, "93", "30", "92", "70", "92", "2025", "2", "2025-2026学年 第2学期", "考试", "正常考试"),
            grade("MATH103", "线性代数", 3.0, "90", "30", "86", "70", "87", "2025", "2", "2025-2026学年 第2学期", "考试", "正常考试"),
            grade("CHEM102", "分析化学", 3.5, "97", "30", "95", "70", "96", "2025", "2", "2025-2026学年 第2学期", "考试", "正常考试"),
            grade("ENG102", "大学英语(2)", 3.0, "90", "40", "87", "60", "88", "2025", "2", "2025-2026学年 第2学期", "考试", "正常考试"),
            grade("HIST101", "中国近现代史纲要", 3.0, "92", "50", "90", "50", "91", "2025", "2", "2025-2026学年 第2学期", "考查", "正常考试"),
            grade("PHARM102", "制药安全与环保", 2.0, "94", "40", "90", "60", "92", "2025", "2", "2025-2026学年 第2学期", "考查", "正常考试"),
            grade("PE102", "体育(2)", 1.0, "90", "100", "90", "0", "90", "2025", "2", "2025-2026学年 第2学期", "考查", "正常考试")
        )

        val sem1 = buildSemesterSummary("2025-2026学年 第1学期", sem1Courses)
        val sem2 = buildSemesterSummary("2025-2026学年 第2学期", sem2Courses)
        val all = sem1Courses + sem2Courses
        val totalCredits = all.sumOf { it.credit }
        val avgScore = all.sumOf { (it.overallScore.toDoubleOrNull() ?: 0.0) * it.credit } / totalCredits
        val avgGpa = all.sumOf { it.gpa * it.credit } / totalCredits

        return GradeReport(
            totalCredits = round2(totalCredits),
            cumulativeWeightedScore = round2(avgScore),
            cumulativeGpa = round2(avgGpa),
            semesters = listOf(sem2, sem1)
        )
    }

    private fun buildSemesterSummary(title: String, courses: List<CourseGrade>): SemesterGradeSummary {
        val credits = courses.sumOf { it.credit }
        val avgScore = courses.sumOf { (it.overallScore.toDoubleOrNull() ?: 0.0) * it.credit } / credits
        val avgGpa = courses.sumOf { it.gpa * it.credit } / credits
        return SemesterGradeSummary(
            semesterTitle = title,
            totalCredits = round2(credits),
            weightedAverageScore = round2(avgScore),
            weightedGpa = round2(avgGpa),
            courses = courses
        )
    }

    fun createAcademicProgress(): AcademicProgress {
        val catPols = CreditCategory(id = "cat_gen_pols", parentId = "cat_gen", name = "思想政治理论课", earned = 6.0, required = 14.0, passed = false)
        val catEng = CreditCategory(id = "cat_gen_eng", parentId = "cat_gen", name = "大学外语", earned = 6.0, required = 10.0, passed = false)
        val catPe = CreditCategory(id = "cat_gen_pe", parentId = "cat_gen", name = "体育与健康", earned = 2.0, required = 4.0, passed = false)
        val catGenElec = CreditCategory(id = "cat_gen_elec", parentId = "cat_gen", name = "通识教育选修课", earned = 0.0, required = 10.0, passed = false)
        val catGen = CreditCategory(
            id = "cat_gen", parentId = "", name = "通识教育课程",
            earned = 14.0, required = 38.0, passed = false,
            children = listOf(catPols, catEng, catPe, catGenElec)
        )
        val catFound = CreditCategory(id = "cat_found", parentId = "", name = "学科基础课程", earned = 23.5, required = 38.0, passed = false)
        val catCore = CreditCategory(id = "cat_core", parentId = "", name = "专业核心课程", earned = 2.0, required = 42.0, passed = false)
        val catElec = CreditCategory(id = "cat_elec", parentId = "", name = "专业选修课程", earned = 0.0, required = 22.0, passed = false)
        val catPrac = CreditCategory(id = "cat_prac", parentId = "", name = "实践教学环节", earned = 0.0, required = 20.0, passed = false)

        val coursesByCat = linkedMapOf(
            "cat_gen_pols" to listOf(
                AcademicCourse("思想道德与法治", "POLS101", 3.0, "2025-2026-1", "89", "passed", "2025-2026-1", 1, "必修", "cat_gen_pols", "思想政治理论课"),
                AcademicCourse("中国近现代史纲要", "HIST101", 3.0, "2025-2026-2", "91", "passed", "2025-2026-2", 2, "必修", "cat_gen_pols", "思想政治理论课"),
                AcademicCourse("形势与政策(3)", "POLS201", 1.0, "2026-2027-1", "", "inProgress", "2026-2027-1", 3, "必修", "cat_gen_pols", "思想政治理论课"),
                AcademicCourse("马克思主义基本原理", "POLS202", 3.0, "", "", "notStarted", "2026-2027-2", 4, "必修", "cat_gen_pols", "思想政治理论课")
            ),
            "cat_gen_eng" to listOf(
                AcademicCourse("大学英语(1)", "ENG101", 3.0, "2025-2026-1", "86", "passed", "2025-2026-1", 1, "必修", "cat_gen_eng", "大学外语"),
                AcademicCourse("大学英语(2)", "ENG102", 3.0, "2025-2026-2", "88", "passed", "2025-2026-2", 2, "必修", "cat_gen_eng", "大学外语"),
                AcademicCourse("制药专业英语", "ENG203", 2.0, "", "", "notStarted", "2026-2027-2", 4, "限选", "cat_gen_eng", "大学外语")
            ),
            "cat_gen_pe" to listOf(
                AcademicCourse("体育(1)", "PE101", 1.0, "2025-2026-1", "92", "passed", "2025-2026-1", 1, "必修", "cat_gen_pe", "体育与健康"),
                AcademicCourse("体育(2)", "PE102", 1.0, "2025-2026-2", "90", "passed", "2025-2026-2", 2, "必修", "cat_gen_pe", "体育与健康"),
                AcademicCourse("体育(3) 羽毛球", "PE203", 1.0, "2026-2027-1", "", "inProgress", "2026-2027-1", 3, "必修", "cat_gen_pe", "体育与健康")
            ),
            "cat_gen_elec" to listOf(
                AcademicCourse("人工智能通识导论", "GEN301", 2.0, "", "", "notStarted", "2026-2027-2", 4, "任选", "cat_gen_elec", "通识教育选修课"),
                AcademicCourse("科学史与医药伦理", "GEN302", 2.0, "", "", "notStarted", "2026-2027-2", 4, "任选", "cat_gen_elec", "通识教育选修课")
            ),
            "cat_found" to listOf(
                AcademicCourse("高等数学A(1)", "MATH101", 5.0, "2025-2026-1", "90", "passed", "2025-2026-1", 1, "必修", "cat_found", "学科基础课程"),
                AcademicCourse("高等数学A(2)", "MATH102", 5.0, "2025-2026-2", "92", "passed", "2025-2026-2", 2, "必修", "cat_found", "学科基础课程"),
                AcademicCourse("线性代数", "MATH103", 3.0, "2025-2026-2", "87", "passed", "2025-2026-2", 2, "必修", "cat_found", "学科基础课程"),
                AcademicCourse("无机化学", "CHEM101", 4.0, "2025-2026-1", "92", "passed", "2025-2026-1", 1, "必修", "cat_found", "学科基础课程"),
                AcademicCourse("分析化学", "CHEM102", 3.5, "2025-2026-2", "94", "passed", "2025-2026-2", 2, "必修", "cat_found", "学科基础课程"),
                AcademicCourse("程序设计基础", "CS101", 3.0, "2025-2026-1", "89", "passed", "2025-2026-1", 1, "必修", "cat_found", "学科基础课程"),
                AcademicCourse("大学物理B(1)", "PHYS102", 3.0, "2026-2027-1", "", "inProgress", "2026-2027-1", 3, "必修", "cat_found", "学科基础课程"),
                AcademicCourse("概率论与数理统计", "MATH204", 3.0, "2026-2027-1", "", "inProgress", "2026-2027-1", 3, "必修", "cat_found", "学科基础课程")
            ),
            "cat_core" to listOf(
                AcademicCourse("制药安全与环保", "PHARM102", 2.0, "2025-2026-2", "92", "passed", "2025-2026-2", 2, "必修", "cat_core", "专业核心课程"),
                AcademicCourse("有机化学", "PHARM201", 4.0, "2026-2027-1", "", "inProgress", "2026-2027-1", 3, "必修", "cat_core", "专业核心课程"),
                AcademicCourse("物理化学", "PHARM203", 3.5, "2026-2027-1", "", "inProgress", "2026-2027-1", 3, "必修", "cat_core", "专业核心课程"),
                AcademicCourse("化工原理", "PHARM205", 4.0, "2026-2027-1", "", "inProgress", "2026-2027-1", 3, "必修", "cat_core", "专业核心课程"),
                AcademicCourse("制药工程导论", "PHARM208", 2.0, "2026-2027-1", "", "inProgress", "2026-2027-1", 3, "必修", "cat_core", "专业核心课程"),
                AcademicCourse("药物化学", "PHARM301", 3.5, "", "", "notStarted", "2026-2027-2", 4, "必修", "cat_core", "专业核心课程"),
                AcademicCourse("药剂学", "PHARM302", 3.5, "", "", "notStarted", "2026-2027-2", 4, "必修", "cat_core", "专业核心课程"),
                AcademicCourse("药物分析", "PHARM303", 3.0, "", "", "notStarted", "2026-2027-2", 4, "必修", "cat_core", "专业核心课程")
            ),
            "cat_elec" to listOf(
                AcademicCourse("创新药研发导论", "PHARM212", 1.5, "2026-2027-1", "", "inProgress", "2026-2027-1", 3, "任选", "cat_elec", "专业选修课程"),
                AcademicCourse("制药工艺设计", "PHARM310", 2.5, "", "", "notStarted", "2026-2027-2", 4, "任选", "cat_elec", "专业选修课程"),
                AcademicCourse("生物制药技术", "PHARM312", 2.5, "", "", "notStarted", "2026-2027-2", 4, "任选", "cat_elec", "专业选修课程")
            ),
            "cat_prac" to listOf(
                AcademicCourse("有机化学实验(一)", "PRAC201", 2.0, "2026-2027-1", "", "inProgress", "2026-2027-1", 3, "必修", "cat_prac", "实践教学环节"),
                AcademicCourse("制药工艺实习", "PRAC301", 4.0, "", "", "notStarted", "2026-2027-2", 4, "必修", "cat_prac", "实践教学环节")
            )
        )

        return AcademicProgress(
            majorName = DEMO_MAJOR,
            earned = 39.5,
            required = 160.0,
            categories = listOf(catGen, catFound, catCore, catElec, catPrac),
            coursesByCategory = coursesByCat
        )
    }

    fun createRankingHistory(): RankingHistoryReport = RankingHistoryReport(
        snapshots = listOf(
            RankingSnapshot(
                id = "demo_rank_1",
                statType = "1",
                statTypeName = "正式统计",
                yearName = "2025",
                termName = "1",
                statTime = "2026-02-28 10:00:00",
                college = DEMO_COLLEGE,
                major = DEMO_MAJOR,
                grade = DEMO_GRADE,
                className = DEMO_CLASS,
                majorTotal = 120,
                classTotal = 30,
                collegeTotal = 420,
                weightedGpa = 3.87,
                weightedGpaText = "3.87",
                gpaMajorRank = 18,
                gpaMajorPct = 15.0,
                gpaClassRank = 4,
                gpaCollegeRank = 58,
                weightedScore = 90.21,
                weightedScoreText = "90.21",
                scoreMajorRank = 19,
                scoreMajorPct = 15.8,
                scoreClassRank = 4,
                scoreCollegeRank = 61
            ),
            RankingSnapshot(
                id = "demo_rank_2",
                statType = "1",
                statTypeName = "正式统计",
                yearName = "2025",
                termName = "2",
                statTime = "2026-08-25 10:00:00",
                college = DEMO_COLLEGE,
                major = DEMO_MAJOR,
                grade = DEMO_GRADE,
                className = DEMO_CLASS,
                majorTotal = 120,
                classTotal = 30,
                collegeTotal = 420,
                weightedGpa = 3.91,
                weightedGpaText = "3.91",
                gpaMajorRank = 14,
                gpaMajorPct = 11.7,
                gpaClassRank = 3,
                gpaCollegeRank = 45,
                weightedScore = 90.68,
                weightedScoreText = "90.68",
                scoreMajorRank = 15,
                scoreMajorPct = 12.5,
                scoreClassRank = 3,
                scoreCollegeRank = 48
            ),
            RankingSnapshot(
                id = "demo_rank_3",
                statType = "2",
                statTypeName = "阶段参考",
                yearName = "2026",
                termName = "1",
                statTime = "2026-11-15 10:00:00",
                college = DEMO_COLLEGE,
                major = DEMO_MAJOR,
                grade = DEMO_GRADE,
                className = DEMO_CLASS,
                majorTotal = 120,
                classTotal = 30,
                collegeTotal = 420,
                weightedGpa = 3.95,
                weightedGpaText = "3.95",
                gpaMajorRank = 11,
                gpaMajorPct = 9.2,
                gpaClassRank = 2,
                gpaCollegeRank = 36,
                weightedScore = 91.05,
                weightedScoreText = "91.05",
                scoreMajorRank = 12,
                scoreMajorPct = 10.0,
                scoreClassRank = 2,
                scoreCollegeRank = 40
            )
        ),
        source = RankingDataSource.OFFICIAL_API,
        fetchedAt = System.currentTimeMillis()
    )

    fun createExams(xnm: String = DEMO_CURRENT_YEAR, xqm: String = DEMO_CURRENT_TERM): List<ExamItem> = listOf(
        ExamItem(
            courseName = "有机化学",
            courseCode = "PHARM201",
            examName = "期末考试",
            examTime = "2027-01-12 09:00-11:00",
            location = "一教201",
            building = "一教",
            seatNumber = "18",
            session = "第1场",
            examNature = "正常考试",
            examMethod = "闭卷",
            credit = 4.0,
            yearName = xnm,
            semesterName = xqm,
            semesterTitle = DEMO_SEMESTER_TITLE
        ),
        ExamItem(
            courseName = "物理化学",
            courseCode = "PHARM203",
            examName = "期末考试",
            examTime = "2027-01-14 13:00-15:00",
            location = "二教305",
            building = "二教",
            seatNumber = "26",
            session = "第2场",
            examNature = "正常考试",
            examMethod = "闭卷",
            credit = 3.5,
            yearName = xnm,
            semesterName = xqm,
            semesterTitle = DEMO_SEMESTER_TITLE
        ),
        ExamItem(
            courseName = "化工原理",
            courseCode = "PHARM205",
            examName = "期末考试",
            examTime = "2027-01-16 09:00-11:00",
            location = "卓越楼315",
            building = "卓越楼",
            seatNumber = "09",
            session = "第1场",
            examNature = "正常考试",
            examMethod = "闭卷",
            credit = 4.0,
            yearName = xnm,
            semesterName = xqm,
            semesterTitle = DEMO_SEMESTER_TITLE
        ),
        ExamItem(
            courseName = "概率论与数理统计",
            courseCode = "MATH204",
            examName = "期末考试",
            examTime = "2027-01-18 15:30-17:30",
            location = "一教308",
            building = "一教",
            seatNumber = "31",
            session = "第3场",
            examNature = "正常考试",
            examMethod = "闭卷",
            credit = 3.0,
            yearName = xnm,
            semesterName = xqm,
            semesterTitle = DEMO_SEMESTER_TITLE
        ),
        ExamItem(
            courseName = "大学物理B(1)",
            courseCode = "PHYS102",
            examName = "期末考试",
            examTime = "2027-01-20 09:00-11:00",
            location = "综合楼B204",
            building = "综合楼",
            seatNumber = "14",
            session = "第1场",
            examNature = "正常考试",
            examMethod = "闭卷",
            credit = 3.0,
            yearName = xnm,
            semesterName = xqm,
            semesterTitle = DEMO_SEMESTER_TITLE
        )
    )

    fun createTronClassCourses(): List<TronClassCourse> = listOf(
        TronClassCourse(
            id = 900101L,
            name = "有机化学(2026-2027-1)",
            courseCode = "PHARM201(2026-2027-1)",
            department = TronClassCourse.DepartmentInfo(DEMO_COLLEGE),
            academicYear = TronClassCourse.AcademicYearInfo(DEMO_SEMESTER_CODE),
            instructors = listOf("林教授")
        ),
        TronClassCourse(
            id = 900102L,
            name = "物理化学(2026-2027-1)",
            courseCode = "PHARM203(2026-2027-1)",
            department = TronClassCourse.DepartmentInfo(DEMO_COLLEGE),
            academicYear = TronClassCourse.AcademicYearInfo(DEMO_SEMESTER_CODE),
            instructors = listOf("周副教授")
        ),
        TronClassCourse(
            id = 900103L,
            name = "化工原理(2026-2027-1)",
            courseCode = "PHARM205(2026-2027-1)",
            department = TronClassCourse.DepartmentInfo(DEMO_COLLEGE),
            academicYear = TronClassCourse.AcademicYearInfo(DEMO_SEMESTER_CODE),
            instructors = listOf("陈教授")
        ),
        TronClassCourse(
            id = 900104L,
            name = "制药工程导论(2026-2027-1)",
            courseCode = "PHARM208(2026-2027-1)",
            department = TronClassCourse.DepartmentInfo(DEMO_COLLEGE),
            academicYear = TronClassCourse.AcademicYearInfo(DEMO_SEMESTER_CODE),
            instructors = listOf("孙教授")
        )
    )

    private fun futureIsoUtc(hoursFromNow: Long): String {
        val sdf = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        return sdf.format(Date(System.currentTimeMillis() + hoursFromNow * 3600_000L))
    }

    fun createTronClassTodos(): List<TronClassTodo> = listOf(
        TronClassTodo(
            id = 800001L,
            title = "第五章 芳香烃亲电取代反应课后作业（演示）",
            courseId = 900101L,
            courseName = "有机化学(2026-2027-1)",
            courseCode = "PHARM201",
            endTime = futureIsoUtc(18),
            type = "homework"
        ),
        TronClassTodo(
            id = 800002L,
            title = "热力学第二定律计算习题（演示）",
            courseId = 900102L,
            courseName = "物理化学(2026-2027-1)",
            courseCode = "PHARM203",
            endTime = futureIsoUtc(52),
            type = "homework"
        ),
        TronClassTodo(
            id = 800003L,
            title = "流体阻力在线小测（演示）",
            courseId = 900103L,
            courseName = "化工原理(2026-2027-1)",
            courseCode = "PHARM205",
            endTime = futureIsoUtc(96),
            type = "quiz"
        )
    )

    fun createTronClassRollcalls(): List<TronClassRollcall> = listOf(
        TronClassRollcall(
            id = 700001L,
            rollcallId = 700001L,
            courseId = 900101L,
            courseName = "有机化学",
            type = "number",
            status = "in_progress",
            studentStatus = "absent",
            isNumber = true,
            classroom = "一教201",
            createdAt = futureIsoUtc(0),
            rollcallStatus = "in_progress"
        )
    )

    fun createTronClassModules(courseId: Long): List<TronClassModule> = listOf(
        TronClassModule(
            id = courseId * 10 + 1,
            name = "第一章 课程导学与教学大纲（演示）",
            sort = 1,
            syllabuses = listOf(
                TronClassSyllabus(
                    id = courseId * 100 + 1,
                    name = "课程教学日历与考核说明.pdf"
                ),
                TronClassSyllabus(
                    id = courseId * 100 + 2,
                    name = "第 1 讲 课堂讲义（演示）"
                )
            )
        ),
        TronClassModule(
            id = courseId * 10 + 2,
            name = "第二章 核心理论与典型例题（演示）",
            sort = 2,
            syllabuses = listOf(
                TronClassSyllabus(
                    id = courseId * 100 + 3,
                    name = "核心概念精讲课件.pdf"
                ),
                TronClassSyllabus(
                    id = courseId * 100 + 4,
                    name = "阶段练习作业（演示）"
                )
            )
        )
    )

    fun createTronClassActivities(courseId: Long): List<TronClassActivityItem> = listOf(
        TronClassActivityItem(
            id = courseId * 100 + 1,
            title = "课程教学日历与考核说明.pdf",
            type = "material",
            courseId = courseId,
            moduleId = courseId * 10 + 1,
            syllabusId = courseId * 100 + 1
        ),
        TronClassActivityItem(
            id = courseId * 100 + 2,
            title = "第 1 讲 课堂讲义（演示）",
            type = "material",
            courseId = courseId,
            moduleId = courseId * 10 + 1,
            syllabusId = courseId * 100 + 2
        ),
        TronClassActivityItem(
            id = courseId * 100 + 3,
            title = "核心概念精讲课件.pdf",
            type = "material",
            courseId = courseId,
            moduleId = courseId * 10 + 2,
            syllabusId = courseId * 100 + 3
        ),
        TronClassActivityItem(
            id = courseId * 100 + 4,
            title = "阶段练习作业（演示）",
            type = "homework",
            courseId = courseId,
            moduleId = courseId * 10 + 2,
            syllabusId = courseId * 100 + 4
        )
    )

    fun createTronClassBulletins(courseId: Long): List<TronClassBulletin> = listOf(
        TronClassBulletin(
            id = courseId * 100 + 11,
            title = "关于期中阶段复习答疑的通知（演示）",
            content = "<p>各位同学好，本周四晚 18:30 将在一教201开展阶段复习答疑，请提前整理问题。</p>",
            createdAt = "2026-11-10T09:00:00Z"
        )
    )

    fun createChaoXingUser(): ChaoXingUserInfo = ChaoXingUserInfo(
        uid = "demo_cx_uid",
        name = DEMO_NAME,
        studentNo = DEMO_STUDENT_ID,
        schoolId = "207",
        schoolName = "上海理工大学"
    )

    fun createChaoXingCourses(): List<ChaoXingCourse> = listOf(
        ChaoXingCourse(
            courseId = "cx_900201",
            classId = "cls_201",
            courseName = "概率论与数理统计",
            teacherName = "赵副教授",
            courseCode = "MATH204"
        ),
        ChaoXingCourse(
            courseId = "cx_900202",
            classId = "cls_202",
            courseName = "大学物理B(1)",
            teacherName = "王老师",
            courseCode = "PHYS102"
        )
    )

    fun createChaoXingTodos(): List<ChaoXingWork> = listOf(
        ChaoXingWork(
            workId = "cx_work_1",
            title = "随机变量分布函数作业（演示）",
            courseName = "概率论与数理统计",
            statusText = "待完成",
            deadline = "3天后截止",
            expired = false
        )
    )

    fun createChaoXingUnifiedTodos(): List<UnifiedTodo> {
        val deadlineMs = System.currentTimeMillis() + 3L * 24 * 60 * 60 * 1000L
        return listOf(
            UnifiedTodo(
                unifiedId = "cx_work_1",
                platform = LearningPlatform.CHAOXING,
                originalTodoId = "cx_work_1",
                courseId = "cx_900201_cls_201",
                originalCourseId = "cx_900201",
                originalClassId = "cls_201",
                courseName = "概率论与数理统计",
                cleanCourseName = "概率论与数理统计",
                title = "随机变量分布函数作业（演示）",
                cleanTitle = "随机变量分布函数作业（演示）",
                deadlineDate = Date(deadlineMs),
                deadlineMillis = deadlineMs,
                type = "homework",
                typeDisplayName = "作业",
                isSubmitted = false,
                isLocked = false
            )
        )
    }

    fun createChaoXingNotices(): List<UnifiedBulletin> = listOf(
        UnifiedBulletin(
            unifiedId = "cx_notice_1",
            platform = LearningPlatform.CHAOXING,
            originalBulletinId = "cx_notice_1",
            courseId = "cx_900201_cls_201",
            originalCourseId = "cx_900201",
            courseName = "概率论与数理统计",
            title = "第三章习题讲解视频已发布（演示）",
            content = "请同学们结合例题完成第三章课后思考题，演示模式下不拉取远端附件。",
            cleanContent = "请同学们结合例题完成第三章课后思考题，演示模式下不拉取远端附件。",
            publishTimeText = "2026-11-08 16:30",
            publishMillis = System.currentTimeMillis() - 3L * 24 * 60 * 60 * 1000L
        )
    )

    fun createChaoXingRollcalls(): List<ChaoXingActiveItem> {
        val now = System.currentTimeMillis()
        val json = """
            {
              "id": 600001,
              "activeType": 2,
              "status": 1,
              "userStatus": 0,
              "nameOne": "普通签到",
              "nameTwo": "[普通签到]",
              "nameFour": "进行中",
              "startTime": $now,
              "endTime": ${now + 10 * 60 * 1000L},
              "otherId": 0
            }
        """.trimIndent()
        return listOf(Gson().fromJson(json, ChaoXingActiveItem::class.java))
    }

    fun createDemoColleges(): List<String> = listOf(
        DEMO_COLLEGE,
        "材料与化学学院（演示）",
        "光电信息与计算机工程学院（演示）",
        "理学院（演示）",
        "外语学院（演示）",
        "马克思主义学院（演示）",
        "体育教学部（演示）"
    )

    fun createDemoSchoolCourses(): List<LappCourseItem> {
        fun item(
            id: String, code: String, name: String, type: String, xf: String,
            college: String, teacher: String, zj: Int, jc: Int, jccd: Int,
            room: String, qsz: Int = 1, jsz: Int = 16, zc: String = "$qsz-$jsz"
        ): LappCourseItem = LappCourseItem(
            id = id,
            bjdm = "(2026-2027-2)-$code-01",
            bjmc = "(2026-2027-2)-$code-01",
            kcdm = code,
            kcmc = name,
            kclx = type,
            xf = xf,
            xs = ((xf.toDoubleOrNull() ?: 2.0) * 16).roundToInt().toString(),
            xy = college,
            lsmc = teacher,
            zj = zj,
            jc = jc,
            jccd = jccd,
            classTimeBegin = CourseTimeSlot.getStandardStartTime(jc, false),
            classTimeEnd = CourseTimeSlot.getStandardEndTime(jc + jccd - 1, false),
            jsdd = room,
            qsz = qsz,
            jsz = jsz,
            zc = zc,
            xn = "2026",
            xq = "2"
        )
        return listOf(
            item("sc_1", "PHARM301", "药物化学", "专业核心课程", "3.5", DEMO_COLLEGE, "林教授", 1, 1, 2, "一教201"),
            item("sc_2", "PHARM301", "药物化学", "专业核心课程", "3.5", DEMO_COLLEGE, "林教授", 3, 3, 2, "一教201"),
            item("sc_3", "PHARM302", "药剂学", "专业核心课程", "3.5", DEMO_COLLEGE, "孙教授", 2, 1, 2, "二教305"),
            item("sc_4", "PHARM302", "药剂学", "专业核心课程", "3.5", DEMO_COLLEGE, "孙教授", 4, 3, 2, "二教305"),
            item("sc_5", "PHARM303", "药物分析", "专业核心课程", "3.0", DEMO_COLLEGE, "郑老师", 2, 6, 2, "卓越楼315"),
            item("sc_6", "PHARM310", "制药工艺设计", "专业选修课程", "2.5", DEMO_COLLEGE, "陈教授", 3, 6, 2, "综合楼B204"),
            item("sc_7", "PHARM312", "生物制药技术", "专业选修课程", "2.5", DEMO_COLLEGE, "周副教授", 4, 6, 2, "卓越楼208"),
            item("sc_8", "POLS202", "马克思主义基本原理", "通识教育课程", "3.0", "马克思主义学院（演示）", "刘老师", 1, 6, 2, "一教105"),
            item("sc_9", "ENG203", "制药专业英语", "通识教育课程", "2.0", "外语学院（演示）", "李老师", 5, 1, 2, "二教102"),
            item("sc_10", "GEN301", "人工智能通识导论", "通识教育选修课", "2.0", "光电信息与计算机工程学院（演示）", "张教授", 3, 11, 2, "卓越楼101"),
            item("sc_11", "GEN302", "科学史与医药伦理", "通识教育选修课", "2.0", "马克思主义学院（演示）", "黄老师", 2, 11, 2, "一教308"),
            item("sc_12", "GEN305", "数据可视化与办公效率", "通识教育选修课", "2.0", "光电信息与计算机工程学院（演示）", "徐老师", 4, 11, 2, "综合楼A106"),
            item("sc_12b", "GEN308", "社会心理学与沟通艺术", "通识教育选修课", "2.0", "外语学院（演示）", "韩老师", 5, 11, 2, "一教108"),
            item("sc_13", "PE204", "体育(4) 乒乓球", "体育与健康", "1.0", "体育教学部（演示）", "杨教练", 5, 6, 2, "体育馆B区"),
            item("sc_14", "PE204", "体育(4) 网球", "体育与健康", "1.0", "体育教学部（演示）", "马教练", 4, 1, 2, "网球场1"),
            item("sc_14b", "PE204", "体育(4) 羽毛球", "体育与健康", "1.0", "体育教学部（演示）", "钱教练", 3, 6, 2, "体育馆A区"),
            item("sc_15", "MATH208", "计算方法与MATLAB应用", "学科基础课程", "2.5", "理学院（演示）", "赵副教授", 1, 3, 2, "一教402"),
            item("sc_16", "CHEM210", "仪器分析", "专业选修课程", "2.5", "材料与化学学院（演示）", "何教授", 5, 3, 2, "卓越楼412")
        )
    }

    fun createDemoSelectionContext(): SelectionContext = SelectionContext(
        xkxnm = DEMO_TARGET_YEAR,
        xkxqm = DEMO_TARGET_XQM,
        roundName = "2026-2027-2 选课预览（演示）",
        timeRange = "正式选课尚未开始",
        indexParams = mapOf(
            "xszxzt" to "0",
            "sfkxk" to "0",
            "iskxk" to "0",
            "sfktk" to "0"
        ),
        categories = listOf(
            SelectionCategoryTab(
                id = "01",
                name = "主修课程",
                xkkzId = "demo_xkkz_01",
                xkkzXh = "1",
                grade = DEMO_GRADE,
                major = "DEMO01"
            ),
            SelectionCategoryTab(
                id = "10",
                name = "通识教育选修课",
                xkkzId = "demo_xkkz_10",
                xkkzXh = "2",
                grade = DEMO_GRADE,
                major = "DEMO01"
            ),
            SelectionCategoryTab(
                id = "05",
                name = "体育",
                xkkzId = "demo_xkkz_05",
                xkkzXh = "3",
                grade = DEMO_GRADE,
                major = "DEMO01"
            )
        ),
        collegeOptions = createDemoColleges().mapIndexed { idx, name ->
            SelectionFilterOption(code = "demo_col_$idx", name = name)
        },
        affiliationOptions = listOf(
            SelectionFilterOption(code = "aff_sci", name = "科技进步与科学精神"),
            SelectionFilterOption(code = "aff_hum", name = "人文经典与文化传承"),
            SelectionFilterOption(code = "aff_soc", name = "社会发展与公民责任")
        )
    )

    fun createDemoSelectedCourses(): List<SelectedCourseItem> = listOf(
        SelectedCourseItem(
            courseId = "PHARM301",
            courseUniqueId = "demo_kchid_PHARM301",
            courseName = "药物化学",
            jxbId = "demo_jxb_PHARM301_01",
            doJxbId = "",
            className = "(2026-2027-2)-PHARM301-01",
            teacherInfo = "10001/林教授/教授",
            scheduleTime = "周一第1-2节{1-16周};周三第3-4节{1-16周}",
            location = "一教201",
            credit = 3.5,
            xkxnm = DEMO_TARGET_YEAR,
            xkxqm = DEMO_TARGET_XQM
        ),
        SelectedCourseItem(
            courseId = "PHARM302",
            courseUniqueId = "demo_kchid_PHARM302",
            courseName = "药剂学",
            jxbId = "demo_jxb_PHARM302_01",
            doJxbId = "",
            className = "(2026-2027-2)-PHARM302-01",
            teacherInfo = "10002/孙教授/教授",
            scheduleTime = "周二第1-2节{1-16周};周四第3-4节{1-16周}",
            location = "二教305",
            credit = 3.5,
            xkxnm = DEMO_TARGET_YEAR,
            xkxqm = DEMO_TARGET_XQM
        ),
        SelectedCourseItem(
            courseId = "POLS202",
            courseUniqueId = "demo_kchid_POLS202",
            courseName = "马克思主义基本原理",
            jxbId = "demo_jxb_POLS202_01",
            doJxbId = "",
            className = "(2026-2027-2)-POLS202-01",
            teacherInfo = "10003/刘老师/讲师",
            scheduleTime = "周一第6-7节{1-16周}",
            location = "一教105",
            credit = 3.0,
            xkxnm = DEMO_TARGET_YEAR,
            xkxqm = DEMO_TARGET_XQM
        ),
        SelectedCourseItem(
            courseId = "ENG203",
            courseUniqueId = "demo_kchid_ENG203",
            courseName = "制药专业英语",
            jxbId = "demo_jxb_ENG203_01",
            doJxbId = "",
            className = "(2026-2027-2)-ENG203-01",
            teacherInfo = "10004/李老师/副教授",
            scheduleTime = "周五第1-2节{1-16周}",
            location = "二教102",
            credit = 2.0,
            xkxnm = DEMO_TARGET_YEAR,
            xkxqm = DEMO_TARGET_XQM
        )
    )

    fun createTargetPresetTimetable(xnm: String = DEMO_TARGET_YEAR, xqm: String = DEMO_TARGET_XQM): TimetableData {
        val allWeeks = (1..16).toList()
        val presetItems = listOf(
            CourseItem(
                id = "demo_preset_PHARM301_1", name = "药物化学", teacher = "林教授", classroom = "一教201",
                dayOfWeek = 1, startSection = 1, step = 2, rawSections = "1-2",
                weeks = allWeeks, rawWeeks = "1-16周", credit = 3.5, courseType = "专业核心课程",
                colorIndex = 0, courseCode = "PHARM301", examType = "考试",
                classCode = "(2026-2027-2)-PHARM301-01", jxbId = "demo_jxb_PHARM301_01",
                kchId = "demo_kchid_PHARM301", kklxdm = "01", campusName = "军工路校区"
            ),
            CourseItem(
                id = "demo_preset_PHARM301_2", name = "药物化学", teacher = "林教授", classroom = "一教201",
                dayOfWeek = 3, startSection = 3, step = 2, rawSections = "3-4",
                weeks = allWeeks, rawWeeks = "1-16周", credit = 3.5, courseType = "专业核心课程",
                colorIndex = 0, courseCode = "PHARM301", examType = "考试",
                classCode = "(2026-2027-2)-PHARM301-01", jxbId = "demo_jxb_PHARM301_01",
                kchId = "demo_kchid_PHARM301", kklxdm = "01", campusName = "军工路校区"
            ),
            CourseItem(
                id = "demo_preset_PHARM302_1", name = "药剂学", teacher = "孙教授", classroom = "二教305",
                dayOfWeek = 2, startSection = 1, step = 2, rawSections = "1-2",
                weeks = allWeeks, rawWeeks = "1-16周", credit = 3.5, courseType = "专业核心课程",
                colorIndex = 1, courseCode = "PHARM302", examType = "考试",
                classCode = "(2026-2027-2)-PHARM302-01", jxbId = "demo_jxb_PHARM302_01",
                kchId = "demo_kchid_PHARM302", kklxdm = "01", campusName = "军工路校区"
            ),
            CourseItem(
                id = "demo_preset_PHARM302_2", name = "药剂学", teacher = "孙教授", classroom = "二教305",
                dayOfWeek = 4, startSection = 3, step = 2, rawSections = "3-4",
                weeks = allWeeks, rawWeeks = "1-16周", credit = 3.5, courseType = "专业核心课程",
                colorIndex = 1, courseCode = "PHARM302", examType = "考试",
                classCode = "(2026-2027-2)-PHARM302-01", jxbId = "demo_jxb_PHARM302_01",
                kchId = "demo_kchid_PHARM302", kklxdm = "01", campusName = "军工路校区"
            ),
            CourseItem(
                id = "demo_preset_POLS202_1", name = "马克思主义基本原理", teacher = "刘老师", classroom = "一教105",
                dayOfWeek = 1, startSection = 6, step = 2, rawSections = "6-7",
                weeks = allWeeks, rawWeeks = "1-16周", credit = 3.0, courseType = "思想政治理论课",
                colorIndex = 2, courseCode = "POLS202", examType = "考试",
                classCode = "(2026-2027-2)-POLS202-01", jxbId = "demo_jxb_POLS202_01",
                kchId = "demo_kchid_POLS202", kklxdm = "01", campusName = "军工路校区"
            ),
            CourseItem(
                id = "demo_preset_ENG203_1", name = "制药专业英语", teacher = "李老师", classroom = "二教102",
                dayOfWeek = 5, startSection = 1, step = 2, rawSections = "1-2",
                weeks = allWeeks, rawWeeks = "1-16周", credit = 2.0, courseType = "大学外语",
                colorIndex = 3, courseCode = "ENG203", examType = "考查",
                classCode = "(2026-2027-2)-ENG203-01", jxbId = "demo_jxb_ENG203_01",
                kchId = "demo_kchid_ENG203", kklxdm = "01", campusName = "军工路校区"
            )
        )
        return TimetableData(
            academicYear = xnm,
            semester = xqm,
            semesterTitle = "2026-2027学年 第2学期",
            studentName = DEMO_NAME,
            className = DEMO_CLASS,
            courses = presetItems,
            currentWeek = 1,
            campusName = "军工路校区",
            gradeCode = DEMO_GRADE,
            majorCode = "DEMO01"
        )
    }

    fun createDemoSelectionCoursesByTab(): Map<String, List<SelectionCourse>> = linkedMapOf(
        "01" to listOf(
            SelectionCourse("PHARM301", "demo_kchid_PHARM301", "药物化学", 3.5, "56", "01", "专业核心课程", 112, collegeName = DEMO_COLLEGE),
            SelectionCourse("PHARM302", "demo_kchid_PHARM302", "药剂学", 3.5, "56", "01", "专业核心课程", 108, collegeName = DEMO_COLLEGE),
            SelectionCourse("POLS202", "demo_kchid_POLS202", "马克思主义基本原理", 3.0, "48", "01", "思想政治理论课", 160, collegeName = "马克思主义学院（演示）"),
            SelectionCourse("ENG203", "demo_kchid_ENG203", "制药专业英语", 2.0, "32", "01", "大学外语", 86, collegeName = "外语学院（演示）"),
            SelectionCourse("PHARM303", "demo_kchid_PHARM303", "药物分析", 3.0, "48", "01", "专业核心课程", 74, collegeName = DEMO_COLLEGE),
            SelectionCourse("PHARM310", "demo_kchid_PHARM310", "制药工艺设计", 2.5, "40", "01", "专业选修课程", 58, collegeName = DEMO_COLLEGE),
            SelectionCourse("PHARM312", "demo_kchid_PHARM312", "生物制药技术", 2.5, "40", "01", "专业选修课程", 62, collegeName = DEMO_COLLEGE),
            SelectionCourse("CHEM210", "demo_kchid_CHEM210", "仪器分析", 2.5, "40", "01", "专业选修课程", 45, collegeName = "材料与化学学院（演示）"),
            SelectionCourse("MATH208", "demo_kchid_MATH208", "计算方法与MATLAB应用", 2.5, "40", "01", "学科基础课程", 52, collegeName = "理学院（演示）")
        ),
        "10" to listOf(
            SelectionCourse("GEN301", "demo_kchid_GEN301", "人工智能通识导论", 2.0, "32", "10", "通识教育选修课", 142, collegeName = "光电信息与计算机工程学院（演示）", attribution = "科技进步与科学精神"),
            SelectionCourse("GEN302", "demo_kchid_GEN302", "科学史与医药伦理", 2.0, "32", "10", "通识教育选修课", 89, collegeName = "马克思主义学院（演示）", attribution = "人文经典与文化传承"),
            SelectionCourse("GEN305", "demo_kchid_GEN305", "数据可视化与办公效率", 2.0, "32", "10", "通识教育选修课", 118, collegeName = "光电信息与计算机工程学院（演示）", attribution = "科技进步与科学精神"),
            SelectionCourse("GEN308", "demo_kchid_GEN308", "社会心理学与沟通艺术", 2.0, "32", "10", "通识教育选修课", 96, collegeName = "外语学院（演示）", attribution = "社会发展与公民责任")
        ),
        "05" to listOf(
            SelectionCourse("PE204", "demo_kchid_PE204", "体育(4)", 1.0, "32", "05", "体育与健康", 128, collegeName = "体育教学部（演示）")
        )
    )

    fun createDemoTeachingClassesByCourse(): Map<String, List<TeachingClass>> {
        fun tc(
            code: String, no: String, teacher: String, schedule: String, location: String,
            cap: Int, selected: Int, credit: Double, college: String, chosen: Boolean = false
        ): TeachingClass = TeachingClass(
            jxbId = "demo_jxb_${code}_$no",
            doJxbId = "",
            className = "(2026-2027-2)-$code-$no",
            jxbbh = no,
            teacherInfo = teacher,
            scheduleTime = schedule,
            location = location,
            campus = "军工路校区",
            capacity = cap,
            selectedCount = selected,
            remainingCapacity = (cap - selected).coerceAtLeast(0),
            credit = credit,
            collegeName = college,
            teachingMode = "线上线下混合式",
            isChosenByStudent = chosen
        )

        return linkedMapOf(
            "demo_kchid_PHARM301" to listOf(
                tc("PHARM301", "01", "10001/林教授/教授", "周一第1-2节{1-16周};周三第3-4节{1-16周}", "一教201", 60, 56, 3.5, DEMO_COLLEGE, chosen = true),
                tc("PHARM301", "02", "10011/宋副教授/副教授", "周二第3-4节{1-16周};周四第1-2节{1-16周}", "一教205", 60, 48, 3.5, DEMO_COLLEGE)
            ),
            "demo_kchid_PHARM302" to listOf(
                tc("PHARM302", "01", "10002/孙教授/教授", "周二第1-2节{1-16周};周四第3-4节{1-16周}", "二教305", 60, 54, 3.5, DEMO_COLLEGE, chosen = true),
                tc("PHARM302", "02", "10012/郭老师/讲师", "周一第3-4节{1-16周};周五第3-4节{1-16周}", "二教302", 60, 44, 3.5, DEMO_COLLEGE)
            ),
            "demo_kchid_POLS202" to listOf(
                tc("POLS202", "01", "10003/刘老师/讲师", "周一第6-7节{1-16周}", "一教105", 100, 82, 3.0, "马克思主义学院（演示）", chosen = true),
                tc("POLS202", "02", "10013/陆副教授/副教授", "周三第6-7节{1-16周}", "一教108", 100, 76, 3.0, "马克思主义学院（演示）")
            ),
            "demo_kchid_ENG203" to listOf(
                tc("ENG203", "01", "10004/李老师/副教授", "周五第1-2节{1-16周}", "二教102", 50, 43, 2.0, "外语学院（演示）", chosen = true),
                tc("ENG203", "02", "10014/沈老师/讲师", "周四第6-7节{1-16周}", "二教104", 50, 39, 2.0, "外语学院（演示）")
            ),
            "demo_kchid_PHARM303" to listOf(
                tc("PHARM303", "01", "10005/郑老师/副教授", "周二第6-7节{1-16周}", "卓越楼315", 55, 38, 3.0, DEMO_COLLEGE),
                tc("PHARM303", "02", "10015/胡老师/讲师", "周四第6-7节{1-16周}", "卓越楼318", 55, 36, 3.0, DEMO_COLLEGE)
            ),
            "demo_kchid_PHARM310" to listOf(
                tc("PHARM310", "01", "10006/陈教授/教授", "周三第6-7节{1-16周}", "综合楼B204", 50, 31, 2.5, DEMO_COLLEGE),
                tc("PHARM310", "02", "10016/邓副教授/副教授", "周五第6-7节{1-16周}", "综合楼B206", 50, 27, 2.5, DEMO_COLLEGE)
            ),
            "demo_kchid_PHARM312" to listOf(
                tc("PHARM312", "01", "10007/周副教授/副教授", "周四第6-7节{1-16周}", "卓越楼208", 50, 34, 2.5, DEMO_COLLEGE),
                tc("PHARM312", "02", "10017/梁老师/讲师", "周二第8-9节{1-16周}", "卓越楼210", 50, 28, 2.5, DEMO_COLLEGE)
            ),
            "demo_kchid_CHEM210" to listOf(
                // 01 故意满员（0/45），用于演示预览页「已满」状态显示
                tc("CHEM210", "01", "10008/何教授/教授", "周五第3-4节{1-16周}", "卓越楼412", 45, 45, 2.5, "材料与化学学院（演示）"),
                tc("CHEM210", "02", "10018/彭副教授/副教授", "周三第8-9节{1-16周}", "卓越楼414", 45, 29, 2.5, "材料与化学学院（演示）")
            ),
            "demo_kchid_MATH208" to listOf(
                tc("MATH208", "01", "10009/赵副教授/副教授", "周一第3-4节{1-16周}", "一教402", 65, 41, 2.5, "理学院（演示）")
            ),
            "demo_kchid_GEN301" to listOf(
                tc("GEN301", "01", "10021/张教授/教授", "周三第11-12节{1-16周}", "卓越楼101", 80, 66, 2.0, "光电信息与计算机工程学院（演示）"),
                tc("GEN301", "02", "10022/曹老师/讲师", "周一第11-12节{1-16周}", "卓越楼103", 80, 76, 2.0, "光电信息与计算机工程学院（演示）")
            ),
            "demo_kchid_GEN302" to listOf(
                tc("GEN302", "01", "10023/黄老师/副教授", "周二第11-12节{1-16周}", "一教308", 75, 52, 2.0, "马克思主义学院（演示）")
            ),
            "demo_kchid_GEN305" to listOf(
                tc("GEN305", "01", "10024/徐老师/讲师", "周四第11-12节{1-16周}", "综合楼A106", 70, 58, 2.0, "光电信息与计算机工程学院（演示）"),
                tc("GEN305", "02", "10025/朱老师/讲师", "周五第11-12节{1-16周}", "综合楼A108", 70, 60, 2.0, "光电信息与计算机工程学院（演示）")
            ),
            "demo_kchid_GEN308" to listOf(
                tc("GEN308", "01", "10026/韩老师/副教授", "周五第11-12节{1-16周}", "一教108", 75, 55, 2.0, "外语学院（演示）")
            ),
            "demo_kchid_PE204" to listOf(
                tc("PE204", "01", "10031/杨教练/讲师", "周五第6-7节{1-16周}", "体育馆B区（乒乓球）", 40, 32, 1.0, "体育教学部（演示）"),
                tc("PE204", "02", "10032/马教练/讲师", "周四第1-2节{1-16周}", "网球场1（网球）", 36, 30, 1.0, "体育教学部（演示）"),
                tc("PE204", "03", "10033/钱教练/讲师", "周三第6-7节{1-16周}", "体育馆A区（羽毛球）", 40, 35, 1.0, "体育教学部（演示）")
            )
        )
    }

    fun createDemoFreeClassrooms(building: String? = null): List<FreeClassroomInfo> {
        val all = listOf(
            FreeClassroomInfo("一教102", "一教", true),
            FreeClassroomInfo("一教201", "一教", false, "有机化学", "林教授"),
            FreeClassroomInfo("一教205", "一教", true),
            FreeClassroomInfo("一教308", "一教", true),
            FreeClassroomInfo("二教104", "二教", true),
            FreeClassroomInfo("二教305", "二教", false, "物理化学", "周副教授"),
            FreeClassroomInfo("卓越楼208", "卓越楼", true),
            FreeClassroomInfo("卓越楼315", "卓越楼", false, "化工原理", "陈教授"),
            FreeClassroomInfo("卓越楼402", "卓越楼", true),
            FreeClassroomInfo("综合楼A106", "综合楼", true),
            FreeClassroomInfo("综合楼B204", "综合楼", false, "大学物理B(1)", "王老师")
        )
        val b = building?.trim().orEmpty()
        return if (b.isEmpty() || b == "全部") all else all.filter { it.building.contains(b, ignoreCase = true) }
    }

    fun createInitialSandboxPlans(): MutableList<SandboxPlan> {
        val selCtx = createDemoSelectionContext()
        val coursesByTab = createDemoSelectionCoursesByTab()
        val classesByCourse = createDemoTeachingClassesByCourse()
        val tabById = selCtx.categories.associateBy { it.id }

        val picks = listOf(
            Triple("01", "PHARM303", "cat_core"),
            Triple("10", "GEN301", "cat_gen_elec")
        )
        val entries = picks.mapIndexedNotNull { idx, (tabId, code, nodeId) ->
            val tab = tabById[tabId] ?: return@mapIndexedNotNull null
            val course = coursesByTab[tabId]?.firstOrNull { it.courseId == code } ?: return@mapIndexedNotNull null
            val tc = classesByCourse[course.courseUniqueId]?.firstOrNull() ?: return@mapIndexedNotNull null
            SandboxEntry.fromSelectionCourse(
                course = course,
                section = tc,
                tab = tab,
                actionType = EntryActionType.ADD,
                priority = idx,
                categoryNodeId = nodeId
            )
        }.toMutableList()

        return mutableListOf(
            SandboxPlan(
                id = "demo_plan_2026_2",
                name = "制药工程规划方案（演示）",
                semesterCode = DEMO_TARGET_SEMESTER_CODE,
                entries = entries,
                campusOverride = "军工路校区"
            )
        )
    }

    private fun round2(v: Double): Double = (v * 100.0).roundToInt() / 100.0
}
