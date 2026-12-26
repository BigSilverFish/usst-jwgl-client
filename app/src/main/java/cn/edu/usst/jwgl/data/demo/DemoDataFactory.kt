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
import cn.edu.usst.jwgl.data.model.SemesterGradeSummary
import cn.edu.usst.jwgl.data.model.StudentProfile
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
    const val DEMO_SEMESTER_TITLE = "2026-2027学年 第1学期"
    const val DEMO_START_DATE = "2026-09-07"
    const val DEMO_CURRENT_WEEK = 8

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

    fun createTimetableSeeds(): List<DemoCourseSeed> = listOf(
        DemoCourseSeed(
            name = "有机化学",
            teacher = "林教授",
            classroom = "一教201",
            day = 1, startNode = 1, step = 2, startWeek = 1, endWeek = 16,
            color = "#3B82F6", courseCode = "PHARM201", classCode = "(2026-2027-1)-PHARM201-01",
            credit = 4.0, examType = "考试", courseType = "专业核心课程"
        ),
        DemoCourseSeed(
            name = "有机化学",
            teacher = "林教授",
            classroom = "一教201",
            day = 3, startNode = 3, step = 2, startWeek = 1, endWeek = 16,
            color = "#3B82F6", courseCode = "PHARM201", classCode = "(2026-2027-1)-PHARM201-01",
            credit = 4.0, examType = "考试", courseType = "专业核心课程"
        ),
        DemoCourseSeed(
            name = "物理化学",
            teacher = "周副教授",
            classroom = "二教305",
            day = 1, startNode = 6, step = 2, startWeek = 1, endWeek = 16,
            color = "#10B981", courseCode = "PHARM203", classCode = "(2026-2027-1)-PHARM203-01",
            credit = 3.5, examType = "考试", courseType = "专业核心课程"
        ),
        DemoCourseSeed(
            name = "化工原理",
            teacher = "陈教授",
            classroom = "卓越楼315",
            day = 2, startNode = 1, step = 2, startWeek = 1, endWeek = 16,
            color = "#F59E0B", courseCode = "PHARM205", classCode = "(2026-2027-1)-PHARM205-01",
            credit = 4.0, examType = "考试", courseType = "专业核心课程"
        ),
        DemoCourseSeed(
            name = "化工原理",
            teacher = "陈教授",
            classroom = "卓越楼315",
            day = 4, startNode = 3, step = 2, startWeek = 1, endWeek = 16,
            color = "#F59E0B", courseCode = "PHARM205", classCode = "(2026-2027-1)-PHARM205-01",
            credit = 4.0, examType = "考试", courseType = "专业核心课程"
        ),
        DemoCourseSeed(
            name = "大学物理B(1)",
            teacher = "王老师",
            classroom = "综合楼B204",
            day = 2, startNode = 6, step = 2, startWeek = 1, endWeek = 16,
            color = "#8B5CF6", courseCode = "PHYS102", classCode = "(2026-2027-1)-PHYS102-02",
            credit = 3.0, examType = "考试", courseType = "学科基础课程"
        ),
        DemoCourseSeed(
            name = "概率论与数理统计",
            teacher = "赵副教授",
            classroom = "一教308",
            day = 3, startNode = 6, step = 2, startWeek = 1, endWeek = 16,
            color = "#EC4899", courseCode = "MATH204", classCode = "(2026-2027-1)-MATH204-03",
            credit = 3.0, examType = "考试", courseType = "学科基础课程"
        ),
        DemoCourseSeed(
            name = "制药工程导论",
            teacher = "孙教授",
            classroom = "二教102",
            day = 4, startNode = 1, step = 2, startWeek = 1, endWeek = 12,
            color = "#0EA5E9", courseCode = "PHARM208", classCode = "(2026-2027-1)-PHARM208-01",
            credit = 2.0, examType = "考查", courseType = "专业核心课程"
        ),
        // 故意保留一组时间冲突课程，用于演示课表并排双卡渲染
        DemoCourseSeed(
            name = "创新药研发导论",
            teacher = "吴老师",
            classroom = "卓越楼208",
            day = 4, startNode = 6, step = 2, startWeek = 1, endWeek = 12,
            color = "#14B8A6", courseCode = "PHARM212", classCode = "(2026-2027-1)-PHARM212-01",
            credit = 1.5, examType = "考查", courseType = "专业选修课程"
        ),
        DemoCourseSeed(
            name = "药物分析选讲",
            teacher = "郑老师",
            classroom = "综合楼A106",
            day = 4, startNode = 6, step = 2, startWeek = 1, endWeek = 12,
            color = "#F97316", courseCode = "PHARM214", classCode = "(2026-2027-1)-PHARM214-01",
            credit = 1.5, examType = "考查", courseType = "专业选修课程"
        ),
        // 单周课程示例
        DemoCourseSeed(
            name = "形势与政策(3)",
            teacher = "刘老师",
            classroom = "一教105",
            day = 5, startNode = 1, step = 2, startWeek = 1, endWeek = 15, type = 1,
            color = "#EF4444", courseCode = "POLS201", classCode = "(2026-2027-1)-POLS201-04",
            credit = 1.0, examType = "考查", courseType = "通识教育课程"
        ),
        DemoCourseSeed(
            name = "体育(3) 羽毛球",
            teacher = "张教练",
            classroom = "体育馆A区",
            day = 5, startNode = 6, step = 2, startWeek = 1, endWeek = 16,
            color = "#06B6D4", courseCode = "PE203", classCode = "(2026-2027-1)-PE203-07",
            credit = 1.0, examType = "考查", courseType = "通识教育课程"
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
        val items = createTimetableSeeds().mapIndexed { idx, s ->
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

    fun createGradeReport(): GradeReport {
        val sem1Courses = listOf(
            CourseGrade("MATH101", "高等数学A(1)", 5.0, "92", "30%", "89", "70%", "90", 4.0, "2025", "1", "2025-2026学年 第1学期", "考试", "正常考试"),
            CourseGrade("CHEM101", "无机化学", 4.0, "94", "30%", "91", "70%", "92", 4.2, "2025", "1", "2025-2026学年 第1学期", "考试", "正常考试"),
            CourseGrade("ENG101", "大学英语(1)", 3.0, "88", "40%", "84", "60%", "86", 3.6, "2025", "1", "2025-2026学年 第1学期", "考试", "正常考试"),
            CourseGrade("CS101", "程序设计基础", 3.0, "90", "40%", "88", "60%", "89", 3.9, "2025", "1", "2025-2026学年 第1学期", "考试", "正常考试"),
            CourseGrade("POLS101", "思想道德与法治", 3.0, "91", "50%", "87", "50%", "89", 3.9, "2025", "1", "2025-2026学年 第1学期", "考查", "正常考试"),
            CourseGrade("PE101", "体育(1)", 1.0, "92", "100%", "92", "0%", "92", 4.2, "2025", "1", "2025-2026学年 第1学期", "考查", "正常考试")
        )
        val sem2Courses = listOf(
            CourseGrade("MATH102", "高等数学A(2)", 5.0, "93", "30%", "92", "70%", "92", 4.2, "2025", "2", "2025-2026学年 第2学期", "考试", "正常考试"),
            CourseGrade("MATH103", "线性代数", 3.0, "90", "30%", "86", "70%", "87", 3.7, "2025", "2", "2025-2026学年 第2学期", "考试", "正常考试"),
            CourseGrade("CHEM102", "分析化学", 3.5, "95", "30%", "93", "70%", "94", 4.4, "2025", "2", "2025-2026学年 第2学期", "考试", "正常考试"),
            CourseGrade("ENG102", "大学英语(2)", 3.0, "90", "40%", "87", "60%", "88", 3.8, "2025", "2", "2025-2026学年 第2学期", "考试", "正常考试"),
            CourseGrade("HIST101", "中国近现代史纲要", 3.0, "92", "50%", "90", "50%", "91", 4.1, "2025", "2", "2025-2026学年 第2学期", "考查", "正常考试"),
            CourseGrade("PHARM102", "制药安全与环保", 2.0, "94", "40%", "90", "60%", "92", 4.2, "2025", "2", "2025-2026学年 第2学期", "考查", "正常考试"),
            CourseGrade("PE102", "体育(2)", 1.0, "90", "100%", "90", "0%", "90", 4.0, "2025", "2", "2025-2026学年 第2学期", "考查", "正常考试")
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
                weightedGpa = 3.93,
                weightedGpaText = "3.93",
                gpaMajorRank = 18,
                gpaMajorPct = 15.0,
                gpaClassRank = 4,
                gpaCollegeRank = 58,
                weightedScore = 89.26,
                weightedScoreText = "89.26",
                scoreMajorRank = 20,
                scoreMajorPct = 16.7,
                scoreClassRank = 5,
                scoreCollegeRank = 64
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
                weightedGpa = 4.00,
                weightedGpaText = "4.00",
                gpaMajorRank = 14,
                gpaMajorPct = 11.7,
                gpaClassRank = 3,
                gpaCollegeRank = 45,
                weightedScore = 89.97,
                weightedScoreText = "89.97",
                scoreMajorRank = 15,
                scoreMajorPct = 12.5,
                scoreClassRank = 3,
                scoreCollegeRank = 49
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
                weightedGpa = 4.05,
                weightedGpaText = "4.05",
                gpaMajorRank = 11,
                gpaMajorPct = 9.2,
                gpaClassRank = 2,
                gpaCollegeRank = 36,
                weightedScore = 90.35,
                weightedScoreText = "90.35",
                scoreMajorRank = 12,
                scoreMajorPct = 10.0,
                scoreClassRank = 2,
                scoreCollegeRank = 41
            )
        ),
        source = RankingDataSource.OFFICIAL_API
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
            item("sc_13", "PE204", "体育(4) 乒乓球", "体育与健康", "1.0", "体育教学部（演示）", "杨教练", 5, 6, 2, "体育馆B区"),
            item("sc_14", "PE204", "体育(4) 网球", "体育与健康", "1.0", "体育教学部（演示）", "马教练", 4, 1, 2, "网球场1"),
            item("sc_15", "MATH208", "计算方法与MATLAB应用", "学科基础课程", "2.5", "理学院（演示）", "赵副教授", 1, 3, 2, "一教402"),
            item("sc_16", "CHEM210", "仪器分析", "专业选修课程", "2.5", "材料与化学学院（演示）", "何教授", 5, 3, 2, "卓越楼412")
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
        val merged = MergedSchoolCourse.fromLappItems(createDemoSchoolCourses())
        val picks = listOf("PHARM301", "PHARM302", "POLS202", "GEN301")
        val catMap = mapOf(
            "PHARM301" to "cat_core",
            "PHARM302" to "cat_core",
            "POLS202" to "cat_gen_pols",
            "GEN301" to "cat_gen_elec"
        )
        val entries = picks.mapIndexedNotNull { idx, code ->
            val m = merged.firstOrNull { it.kcdm == code } ?: return@mapIndexedNotNull null
            SandboxEntry.fromMergedSchoolCourse(
                course = m,
                categoryNodeId = catMap[code].orEmpty(),
                inferredCampus = "军工路校区",
                actionType = EntryActionType.ADD,
                priority = idx
            ).copy(source = EntrySource.SCHOOL_SCHEDULE)
        }.toMutableList()

        return mutableListOf(
            SandboxPlan(
                id = "demo_plan_2026_2",
                name = "制药工程规划方案（演示）",
                semesterCode = "2026-2027-2",
                entries = entries,
                campusOverride = "军工路校区"
            )
        )
    }

    private fun round2(v: Double): Double = (v * 100.0).roundToInt() / 100.0
}
