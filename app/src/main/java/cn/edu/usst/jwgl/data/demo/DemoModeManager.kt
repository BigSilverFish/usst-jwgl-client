package cn.edu.usst.jwgl.data.demo

import android.content.Context
import cn.edu.usst.jwgl.data.model.AcademicCourse
import cn.edu.usst.jwgl.data.model.AcademicProgress
import cn.edu.usst.jwgl.data.model.ChaoXingActiveItem
import cn.edu.usst.jwgl.data.model.ChaoXingCourse
import cn.edu.usst.jwgl.data.model.ChaoXingUserInfo
import cn.edu.usst.jwgl.data.model.ChaoXingWork
import cn.edu.usst.jwgl.data.model.ExamItem
import cn.edu.usst.jwgl.data.model.GradeReport
import cn.edu.usst.jwgl.data.model.LappCourseItem
import cn.edu.usst.jwgl.data.model.RankingHistoryReport
import cn.edu.usst.jwgl.data.model.SandboxPlan
import cn.edu.usst.jwgl.data.model.SelectedCourseItem
import cn.edu.usst.jwgl.data.model.SelectionContext
import cn.edu.usst.jwgl.data.model.SelectionCourse
import cn.edu.usst.jwgl.data.model.StudentProfile
import cn.edu.usst.jwgl.data.model.TeachingClass
import cn.edu.usst.jwgl.data.model.TimetableData
import cn.edu.usst.jwgl.data.model.TronClassActivityItem
import cn.edu.usst.jwgl.data.model.TronClassBulletin
import cn.edu.usst.jwgl.data.model.TronClassCourse
import cn.edu.usst.jwgl.data.model.TronClassModule
import cn.edu.usst.jwgl.data.model.TronClassRollcall
import cn.edu.usst.jwgl.data.model.TronClassTodo
import cn.edu.usst.jwgl.data.model.UnifiedBulletin
import cn.edu.usst.jwgl.data.model.UnifiedTodo
import cn.edu.usst.jwgl.data.network.FreeClassroomInfo
import cn.edu.usst.jwgl.data.wakeup.AppDatabase
import cn.edu.usst.jwgl.data.wakeup.CourseBaseBean
import cn.edu.usst.jwgl.data.wakeup.CourseDetailBean
import cn.edu.usst.jwgl.data.wakeup.TableBean

/**
 * 免登录演示模式全局内存控制器。
 * - 纯内存态驻留：杀进程冷启动后 [isActive] 自动复位为 false，确保回到登录页。
 * - 零落盘隔离：演示数据与用户在演示态的修改绝不写入磁盘或覆盖真实账号缓存。
 */
object DemoModeManager {

    const val DEMO_STUDENT_ID = DemoDataFactory.DEMO_STUDENT_ID
    const val DEMO_ROLE_BADGE = "演示模式 · 模拟数据"
    const val DEMO_READONLY_NOTICE = "演示模式下不支持联网提交或访问远端服务"

    class DemoSessionState {
        val profile: StudentProfile = DemoDataFactory.createProfile()
        val grades: GradeReport = DemoDataFactory.createGradeReport()
        val academicProgress: AcademicProgress = DemoDataFactory.createAcademicProgress()
        val rankingHistory: RankingHistoryReport = DemoDataFactory.createRankingHistory()
        val exams: List<ExamItem> = DemoDataFactory.createExams()
        val timetable: TimetableData = DemoDataFactory.createTimetableData()
        val tronClassCourses: List<TronClassCourse> = DemoDataFactory.createTronClassCourses()
        val tronClassTodos: List<TronClassTodo> = DemoDataFactory.createTronClassTodos()
        val tronClassRollcalls: List<TronClassRollcall> = DemoDataFactory.createTronClassRollcalls()
        val chaoXingUser: ChaoXingUserInfo = DemoDataFactory.createChaoXingUser()
        val chaoXingCourses: List<ChaoXingCourse> = DemoDataFactory.createChaoXingCourses()
        val chaoXingTodos: List<ChaoXingWork> = DemoDataFactory.createChaoXingTodos()
        val chaoXingUnifiedTodos: List<UnifiedTodo> = DemoDataFactory.createChaoXingUnifiedTodos()
        val chaoXingNotices: List<UnifiedBulletin> = DemoDataFactory.createChaoXingNotices()
        val chaoXingRollcalls: List<ChaoXingActiveItem> = DemoDataFactory.createChaoXingRollcalls()
        val colleges: List<String> = DemoDataFactory.createDemoColleges()
        val schoolCourses: List<LappCourseItem> = DemoDataFactory.createDemoSchoolCourses()
        val selectionContext: SelectionContext = DemoDataFactory.createDemoSelectionContext()
        val selectionCoursesByTab: Map<String, List<SelectionCourse>> = DemoDataFactory.createDemoSelectionCoursesByTab()
        val teachingClassesByCourse: Map<String, List<TeachingClass>> = DemoDataFactory.createDemoTeachingClassesByCourse()
        val selectedCourses: List<SelectedCourseItem> = DemoDataFactory.createDemoSelectedCourses()
        val sandboxPlansBySemester: MutableMap<String, MutableList<SandboxPlan>> = mutableMapOf(
            DemoDataFactory.DEMO_TARGET_SEMESTER_CODE to DemoDataFactory.createInitialSandboxPlans()
        )
        val activeSandboxPlanIdBySemester: MutableMap<String, String> = mutableMapOf(
            DemoDataFactory.DEMO_TARGET_SEMESTER_CODE to "demo_plan_2026_2"
        )
        var dualPlatformEnabled: Boolean = true
        val createdAtMs: Long = System.currentTimeMillis()
    }

    @Volatile
    var isActive: Boolean = false
        private set

    @Volatile
    private var session: DemoSessionState? = null

    private val lock = Any()

    fun enterDemoMode(context: Context): StudentProfile {
        val state = synchronized(lock) {
            DemoSessionState().also {
                session = it
                isActive = true
            }
        }
        seedDemoDatabase(context.applicationContext)
        return state.profile
    }

    /**
     * 供纯 JVM 单元测试使用的无 Context 启动方法
     */
    internal fun enterDemoModeForTest(): StudentProfile {
        val state = synchronized(lock) {
            DemoSessionState().also {
                session = it
                isActive = true
            }
        }
        return state.profile
    }

    fun exitDemoMode() {
        synchronized(lock) {
            isActive = false
            session = null
        }
        AppDatabase.closeDemoDatabase()
    }

    private fun ensureSession(): DemoSessionState {
        return session ?: synchronized(lock) {
            session ?: DemoSessionState().also { session = it }
        }
    }

    private fun seedDemoDatabase(context: Context) {
        val demoDb = AppDatabase.resetDemoDatabase(context)
        val initialDefault = demoDb.tableDao.getDefaultTable()
        var currentActiveTableId = initialDefault.id

        for (semTable in DemoDataFactory.createAllDemoSemesterTables()) {
            val tableId = if (semTable.isDefault) {
                val updated = initialDefault.copy(
                    tableName = semTable.tableName,
                    nodes = semTable.nodes,
                    timeTable = semTable.timeTable,
                    startDate = semTable.startDate,
                    maxWeek = semTable.maxWeek,
                    showSat = false,
                    showSun = false,
                    type = 1
                )
                demoDb.tableDao.updateTable(updated)
                currentActiveTableId = updated.id
                updated.id
            } else {
                demoDb.tableDao.insertTable(
                    TableBean(
                        tableName = semTable.tableName,
                        nodes = semTable.nodes,
                        timeTable = semTable.timeTable,
                        startDate = semTable.startDate,
                        maxWeek = semTable.maxWeek,
                        showSat = false,
                        showSun = false,
                        type = 0
                    )
                ).toInt()
            }

            var nextCourseId = 1
            val courseIdByName = mutableMapOf<String, Int>()
            for (seed in semTable.seeds) {
                val baseId = courseIdByName.getOrPut(seed.name) {
                    val id = nextCourseId++
                    demoDb.courseBaseDao.insertCourseBase(
                        CourseBaseBean(
                            id = id,
                            courseName = seed.name,
                            color = seed.color,
                            tableId = tableId,
                            isLocked = false,
                            classCode = seed.classCode,
                            examType = seed.examType
                        )
                    )
                    id
                }
                demoDb.courseDetailDao.insertDetail(
                    CourseDetailBean(
                        id = baseId,
                        day = seed.day,
                        room = seed.classroom,
                        teacher = seed.teacher,
                        startNode = seed.startNode,
                        step = seed.step,
                        startWeek = seed.startWeek,
                        endWeek = seed.endWeek,
                        type = seed.type,
                        tableId = tableId
                    )
                )
            }
            if (semTable.isDefault) {
                demoDb.replaceAllLabReservations(tableId, DemoDataFactory.createLabReservations())
            }
        }
        demoDb.tableDao.setDefaultTable(currentActiveTableId)
    }

    fun demoProfile(): StudentProfile = ensureSession().profile
    fun demoGrades(): GradeReport = ensureSession().grades
    fun demoAcademicProgress(): AcademicProgress = ensureSession().academicProgress
    fun demoCategoryCourses(categoryId: String): List<AcademicCourse> =
        ensureSession().academicProgress.coursesByCategory[categoryId].orEmpty()
    fun demoRankingHistory(): RankingHistoryReport = ensureSession().rankingHistory
    fun demoExams(xnm: String = DemoDataFactory.DEMO_CURRENT_YEAR, xqm: String = DemoDataFactory.DEMO_CURRENT_TERM): List<ExamItem> =
        ensureSession().exams.map { it.copy(yearName = xnm, semesterName = xqm) }
    fun demoTimetable(xnm: String = DemoDataFactory.DEMO_CURRENT_YEAR, xqm: String = DemoDataFactory.DEMO_CURRENT_TERM): TimetableData =
        when {
            xnm == DemoDataFactory.DEMO_TARGET_YEAR && (xqm == "12" || xqm == "2") -> DemoDataFactory.createTargetPresetTimetable(xnm, xqm)
            xnm == DemoDataFactory.DEMO_CURRENT_YEAR && (xqm == DemoDataFactory.DEMO_CURRENT_TERM || xqm == "3") -> ensureSession().timetable
            else -> DemoDataFactory.createTimetableData(xnm, xqm)
        }
    fun demoTimestamp(): Long = ensureSession().createdAtMs

    fun demoTronClassCourses(): List<TronClassCourse> = ensureSession().tronClassCourses
    fun demoTronClassTodos(): List<TronClassTodo> = ensureSession().tronClassTodos
    fun demoTronClassRollcalls(): List<TronClassRollcall> = ensureSession().tronClassRollcalls
    fun demoTronClassModules(courseId: Long): List<TronClassModule> = DemoDataFactory.createTronClassModules(courseId)
    fun demoTronClassActivities(courseId: Long): List<TronClassActivityItem> = DemoDataFactory.createTronClassActivities(courseId)
    fun demoTronClassBulletins(courseId: Long): List<TronClassBulletin> = DemoDataFactory.createTronClassBulletins(courseId)

    fun demoChaoXingUser(): ChaoXingUserInfo = ensureSession().chaoXingUser
    fun demoChaoXingCourses(): List<ChaoXingCourse> = ensureSession().chaoXingCourses
    fun demoChaoXingTodos(): List<ChaoXingWork> = ensureSession().chaoXingTodos
    fun demoChaoXingUnifiedTodos(): List<UnifiedTodo> = ensureSession().chaoXingUnifiedTodos
    fun demoChaoXingNotices(): List<UnifiedBulletin> = ensureSession().chaoXingNotices
    fun demoChaoXingRollcalls(): List<ChaoXingActiveItem> = ensureSession().chaoXingRollcalls

    fun demoColleges(): List<String> = ensureSession().colleges
    fun demoSchoolCourses(): List<LappCourseItem> = ensureSession().schoolCourses
    fun demoSelectionContext(): SelectionContext = ensureSession().selectionContext
    fun demoSelectionCourses(tabId: String): List<SelectionCourse> =
        ensureSession().selectionCoursesByTab[tabId].orEmpty()
    fun demoTeachingClasses(courseUniqueId: String): List<TeachingClass> =
        ensureSession().teachingClassesByCourse[courseUniqueId].orEmpty()
    fun demoSelectedCourses(): List<SelectedCourseItem> = ensureSession().selectedCourses
    fun demoFreeClassrooms(building: String? = null): List<FreeClassroomInfo> =
        DemoDataFactory.createDemoFreeClassrooms(building)

    fun loadDemoSandboxPlans(semesterCode: String): List<SandboxPlan> = synchronized(lock) {
        ensureSession().sandboxPlansBySemester[semesterCode]?.toList().orEmpty()
    }

    fun saveDemoSandboxPlans(semesterCode: String, plans: List<SandboxPlan>) = synchronized(lock) {
        ensureSession().sandboxPlansBySemester[semesterCode] = plans.toMutableList()
    }

    fun getDemoActivePlanId(semesterCode: String): String? = synchronized(lock) {
        ensureSession().activeSandboxPlanIdBySemester[semesterCode]
    }

    fun setDemoActivePlanId(semesterCode: String, planId: String?) = synchronized(lock) {
        val map = ensureSession().activeSandboxPlanIdBySemester
        if (planId.isNullOrBlank()) map.remove(semesterCode) else map[semesterCode] = planId
    }

    fun isDualPlatformEnabled(): Boolean = ensureSession().dualPlatformEnabled
    fun setDualPlatformEnabled(enabled: Boolean) {
        ensureSession().dualPlatformEnabled = enabled
    }
}
