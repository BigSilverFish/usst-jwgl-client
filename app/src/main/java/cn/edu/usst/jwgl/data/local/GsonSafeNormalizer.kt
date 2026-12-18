package cn.edu.usst.jwgl.data.local

import cn.edu.usst.jwgl.data.model.AcademicCourse
import cn.edu.usst.jwgl.data.model.AcademicProgress
import cn.edu.usst.jwgl.data.model.CourseItem
import cn.edu.usst.jwgl.data.model.CreditCategory
import cn.edu.usst.jwgl.data.model.LappCourseItem
import cn.edu.usst.jwgl.data.model.SelectionWindowConfig
import cn.edu.usst.jwgl.data.model.StudentProfile
import cn.edu.usst.jwgl.data.model.TimetableData
import cn.edu.usst.jwgl.data.model.UnscheduledCourseItem
import java.util.UUID

/**
 * Defensive normalizers for models deserialized via Gson.
 *
 * Older app versions cached JSON payloads without newly added Kotlin non-null properties
 * (e.g. TimetableData.campusName / CourseItem.jxbId / AcademicCourse.suggestedSemester).
 * Gson bypasses Kotlin primary constructor defaults via Unsafe allocation and leaves missing
 * fields as JVM `null`, which throws NPE when Kotlin intrinsics (like `isBlank()`) are called.
 */
object GsonSafeNormalizer {

    fun safeStr(value: String?, default: String = ""): String = value ?: default

    /**
     * Normalizes nullable strings and literal `"null"` strings produced by `JSONObject.optString`
     * when JSON values are `null` or persisted as `"null"` in older caches.
     */
    fun safeNonNullLiteral(value: String?, default: String = ""): String {
        if (value == null) return default
        val trimmed = value.trim()
        return if (trimmed.equals("null", ignoreCase = true)) default else value
    }

    fun <T> safeList(value: List<T>?): List<T> = value ?: emptyList()

    fun <T : Any> safeObj(value: T?, default: T): T = value ?: default

    fun normalizeProfile(raw: StudentProfile): StudentProfile = StudentProfile(
        studentId = safeStr(raw.studentId),
        name = safeStr(raw.name),
        pinyin = safeStr(raw.pinyin),
        gender = safeStr(raw.gender),
        college = safeStr(raw.college),
        major = safeStr(raw.major),
        className = safeStr(raw.className),
        grade = safeStr(raw.grade),
        status = safeStr(raw.status, "在读"),
        durationYears = safeStr(raw.durationYears, "4"),
        educationLevel = safeStr(raw.educationLevel, "本科"),
        studentCategory = safeStr(raw.studentCategory),
        phone = safeStr(raw.phone)
    )

    fun normalizeCourseItem(raw: CourseItem): CourseItem = CourseItem(
        id = safeStr(raw.id),
        name = safeStr(raw.name),
        teacher = safeStr(raw.teacher),
        classroom = safeStr(raw.classroom),
        dayOfWeek = raw.dayOfWeek,
        startSection = raw.startSection,
        step = raw.step,
        rawSections = safeStr(raw.rawSections),
        weeks = safeList(raw.weeks),
        rawWeeks = safeStr(raw.rawWeeks),
        credit = raw.credit,
        courseType = safeStr(raw.courseType),
        colorIndex = raw.colorIndex,
        courseCode = safeStr(raw.courseCode),
        examType = safeStr(raw.examType),
        classCode = safeStr(raw.classCode),
        jxbId = safeStr(raw.jxbId),
        kchId = safeStr(raw.kchId),
        kklxdm = safeStr(raw.kklxdm),
        campusId = safeStr(raw.campusId),
        campusName = safeStr(raw.campusName)
    )

    private fun normalizeUnscheduledItem(raw: UnscheduledCourseItem): UnscheduledCourseItem = UnscheduledCourseItem(
        name = safeStr(raw.name),
        teacher = safeStr(raw.teacher),
        classCode = safeStr(raw.classCode),
        courseCode = safeStr(raw.courseCode),
        examType = safeStr(raw.examType),
        credit = raw.credit,
        courseType = safeStr(raw.courseType)
    )

    fun normalizeTimetable(raw: TimetableData): TimetableData = TimetableData(
        academicYear = safeStr(raw.academicYear),
        semester = safeStr(raw.semester),
        semesterTitle = safeStr(raw.semesterTitle),
        studentName = safeStr(raw.studentName),
        className = safeStr(raw.className),
        courses = safeList(raw.courses).map { normalizeCourseItem(it) },
        currentWeek = raw.currentWeek,
        unscheduledCourses = safeList(raw.unscheduledCourses).map { normalizeUnscheduledItem(it) },
        campusId = safeStr(raw.campusId),
        campusName = safeStr(raw.campusName),
        gradeCode = safeStr(raw.gradeCode),
        majorCode = safeStr(raw.majorCode)
    )

    fun normalizeCreditCategory(raw: CreditCategory): CreditCategory = CreditCategory(
        id = safeStr(raw.id),
        parentId = safeStr(raw.parentId),
        name = safeStr(raw.name),
        earned = raw.earned,
        required = raw.required,
        passed = raw.passed,
        children = safeList(raw.children).map { normalizeCreditCategory(it) }
    )

    fun normalizeAcademicCourse(raw: AcademicCourse): AcademicCourse = AcademicCourse(
        name = safeStr(raw.name),
        code = safeStr(raw.code),
        credits = raw.credits,
        term = safeStr(raw.term),
        score = safeStr(raw.score),
        status = safeStr(raw.status, "other"),
        suggestedSemester = safeStr(raw.suggestedSemester),
        suggestedTermOrder = raw.suggestedTermOrder,
        courseNature = safeStr(raw.courseNature),
        categoryId = safeStr(raw.categoryId),
        categoryName = safeStr(raw.categoryName)
    )

    fun normalizeAcademicProgress(raw: AcademicProgress): AcademicProgress {
        val rawMap: Map<String, List<AcademicCourse>> = safeObj(raw.coursesByCategory, emptyMap())
        val normalizedMap = linkedMapOf<String, List<AcademicCourse>>()
        for ((k, v) in rawMap) {
            val safeKey = safeStr(k)
            normalizedMap[safeKey] = safeList(v).map { normalizeAcademicCourse(it) }
        }
        return AcademicProgress(
            majorName = safeStr(raw.majorName),
            earned = raw.earned,
            required = raw.required,
            categories = safeList(raw.categories).map { normalizeCreditCategory(it) },
            coursesByCategory = normalizedMap,
            updatedAt = raw.updatedAt
        )
    }

    fun normalizeSelectionWindows(raw: List<SelectionWindowConfig>?): List<SelectionWindowConfig> {
        return safeList(raw).map { item ->
            val rawMap: Map<String, String> = safeObj(item.gradeStartTimes, emptyMap())
            val cleanedGrades = linkedMapOf<String, String>()
            for ((k, v) in rawMap) {
                val safeKey = safeStr(k).trim()
                val safeVal = safeStr(v).trim()
                if (safeKey.isNotBlank() && safeVal.isNotBlank()) {
                    cleanedGrades[safeKey] = safeVal
                }
            }
            SelectionWindowConfig(
                semesterId = safeStr(item.semesterId).trim(),
                roundName = safeStr(item.roundName).trim(),
                startTime = safeStr(item.startTime).trim(),
                endTime = safeStr(item.endTime).trim(),
                gradeStartTimes = cleanedGrades
            )
        }
    }

    fun normalizeLappCourseItem(raw: LappCourseItem): LappCourseItem = LappCourseItem(
        id = safeNonNullLiteral(raw.id),
        bjdm = safeNonNullLiteral(raw.bjdm),
        bjmc = safeNonNullLiteral(raw.bjmc),
        kcdm = safeNonNullLiteral(raw.kcdm),
        kcmc = safeNonNullLiteral(raw.kcmc),
        kclx = safeNonNullLiteral(raw.kclx),
        xf = safeNonNullLiteral(raw.xf),
        xs = safeNonNullLiteral(raw.xs),
        xy = safeNonNullLiteral(raw.xy),
        lsmc = safeNonNullLiteral(raw.lsmc),
        lsgh = safeNonNullLiteral(raw.lsgh),
        lszc = safeNonNullLiteral(raw.lszc),
        zj = raw.zj,
        jc = raw.jc,
        jccd = raw.jccd,
        classTimeBegin = safeNonNullLiteral(raw.classTimeBegin),
        classTimeEnd = safeNonNullLiteral(raw.classTimeEnd),
        jsdd = safeNonNullLiteral(raw.jsdd),
        jsbh = safeNonNullLiteral(raw.jsbh),
        qsz = raw.qsz,
        jsz = raw.jsz,
        zc = safeNonNullLiteral(raw.zc),
        xn = safeNonNullLiteral(raw.xn),
        xq = safeNonNullLiteral(raw.xq)
    )
}
