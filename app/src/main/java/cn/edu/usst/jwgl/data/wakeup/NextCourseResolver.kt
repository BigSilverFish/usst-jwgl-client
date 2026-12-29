package cn.edu.usst.jwgl.data.wakeup

import android.content.Context
import cn.edu.usst.jwgl.data.local.DataCacheManager
import cn.edu.usst.jwgl.data.model.ExamItem
import cn.edu.usst.jwgl.data.remote.RemoteConfigManager
import cn.edu.usst.jwgl.util.CourseReminderManager
import cn.edu.usst.jwgl.util.ExamHelper
import cn.edu.usst.jwgl.util.SemesterHelper
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

sealed class HeroCourseStatus {
    data class Ongoing(
        val course: CourseBean,
        val timeRange: String,
        val remainingMinutes: Int
    ) : HeroCourseStatus()

    data class UpcomingToday(
        val course: CourseBean,
        val timeRange: String,
        val minutesUntilStart: Int
    ) : HeroCourseStatus()

    data class HolidayOff(val holidayName: String) : HeroCourseStatus()

    data class ExamCountdown(
        val exam: ExamItem,
        val countdownText: String,
        val dateLabel: String,
        val timeRange: String,
        val location: String,
        val seatNumber: String
    ) : HeroCourseStatus()

    data class SemesterCountdown(
        val targetDateDisplay: String,
        val daysUntil: Int,
        val usesWeek3Anchor: Boolean
    ) : HeroCourseStatus()

    data class AllPassedToday(val completedCount: Int) : HeroCourseStatus()
    object NoClassToday : HeroCourseStatus()
    object NoTerm : HeroCourseStatus()
}

/**
 * 课程门户顶部卡片的统一状态解析器。
 * - 自动兼容免登录演示模式（AppDatabase 自动切换至内存演示库，DataCacheManager 返回演示考试）。
 * - 长学期全部常规课结束后至期末考结束前，自动切为下一门考试倒计时。
 * - 学期结束后自动切为开学倒计时；若下一学期为学年第一学期且 1-2 周无短学期排课，基准日顺延至第 3 周周一。
 */
object NextCourseResolver {

    private const val DAY_MS = 24L * 3600L * 1000L

    fun resolve(
        context: Context,
        nowCal: Calendar = SemesterHelper.getToday()
    ): HeroCourseStatus {
        return try {
            val db = AppDatabase.getDatabase(context.applicationContext)
            val tables = db.tableDao.getAllTables()
            val dayOfWeekCal = nowCal.get(Calendar.DAY_OF_WEEK)
            val dayNumber = if (dayOfWeekCal == Calendar.SUNDAY) 7 else dayOfWeekCal - 1
            val nowMinutes = nowCal.get(Calendar.HOUR_OF_DAY) * 60 + nowCal.get(Calendar.MINUTE)
            val nowMs = nowCal.timeInMillis
            val dateStr = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA).format(nowCal.time)

            val ongoingTarget = CourseUtils.findOngoingTableForDate(tables, nowCal)
            if (ongoingTarget != null) {
                val activeTable = ongoingTarget.table
                val weekNum = ongoingTarget.week
                val allCourses = db.courseBaseDao.getCourseOfTable(activeTable.id)
                val timeDetails = db.timeDetailDao.getTimeDetails(activeTable.timeTable)

                val resolved = CourseAdjustmentResolver.resolve(
                    db,
                    activeTable.id,
                    dateStr,
                    weekNum,
                    dayNumber,
                    allCourses
                )

                val dayCourses: List<CourseBean> = if (resolved.isHolidayOff) {
                    emptyList()
                } else if (resolved.isSwapped) {
                    resolved.courses.sortedBy { it.startNode }
                } else {
                    val weekType = if (weekNum % 2 != 0) 1 else 2
                    db.courseBaseDao.getCourseByDayAndWeekOfTable(
                        dayNumber,
                        weekNum,
                        weekType,
                        activeTable.id
                    ).sortedBy { it.startNode }
                }

                if (resolved.isHolidayOff) {
                    // 放假停课当天仍优先提示放假，除非本学期全部常规课已结束进入期末/假期阶段
                    if (hasRemainingRegularCourse(allCourses, timeDetails, weekNum, dayNumber, nowMinutes, activeTable.maxWeek, isTodayHoliday = true)) {
                        return HeroCourseStatus.HolidayOff(resolved.holidayName?.ifBlank { "节假日" } ?: "节假日")
                    }
                } else if (dayCourses.isNotEmpty()) {
                    for (c in dayCourses) {
                        val (startMin, endMin, timeRange) = resolveCourseTimeBounds(c, timeDetails)
                        if (nowMinutes in startMin..endMin) {
                            return HeroCourseStatus.Ongoing(
                                course = c,
                                timeRange = timeRange,
                                remainingMinutes = (endMin - nowMinutes).coerceAtLeast(0)
                            )
                        }
                        if (nowMinutes < startMin) {
                            return HeroCourseStatus.UpcomingToday(
                                course = c,
                                timeRange = timeRange,
                                minutesUntilStart = (startMin - nowMinutes).coerceAtLeast(0)
                            )
                        }
                    }
                }

                val stillHasRegular = hasRemainingRegularCourse(
                    allCourses = allCourses,
                    timeDetails = timeDetails,
                    currentWeek = weekNum,
                    currentDay = dayNumber,
                    nowMinutes = nowMinutes,
                    maxWeek = activeTable.maxWeek,
                    isTodayHoliday = resolved.isHolidayOff
                )

                if (!stillHasRegular) {
                    val nextExam = findNextExamStatus(context, activeTable.tableName, nowMs)
                    if (nextExam != null) return nextExam

                    val semCountdown = resolveNextSemesterCountdown(db, tables, nowCal)
                    if (semCountdown != null) return semCountdown
                }

                if (dayCourses.isNotEmpty()) {
                    val distinctCount = dayCourses.distinctBy { it.courseName.ifBlank { it.id.toString() } }.size
                    return HeroCourseStatus.AllPassedToday(distinctCount)
                }
                return HeroCourseStatus.NoClassToday
            }

            resolveNextSemesterCountdown(db, tables, nowCal) ?: HeroCourseStatus.NoTerm
        } catch (_: Exception) {
            HeroCourseStatus.NoTerm
        }
    }

    private fun resolveCourseTimeBounds(
        course: CourseBean,
        timeDetails: List<TimeDetailBean>
    ): Triple<Int, Int, String> {
        val startNode = course.startNode
        val endNode = course.startNode + course.step - 1
        val startTimeStr = timeDetails.find { it.node == startNode }?.startTime
            ?: CourseReminderManager.SECTION_START_TIMES[startNode]?.let { "%02d:%02d".format(it.first, it.second) }
            ?: ""
        val endTimeStr = timeDetails.find { it.node == endNode }?.endTime ?: ""

        val startMin = parseTimeToMinutes(startTimeStr) ?: (startNode * 50)
        val endMin = parseTimeToMinutes(endTimeStr) ?: (endNode * 50 + 45)
        val sectionStr = if (course.step > 1) "${startNode}-${endNode}节" else "${startNode}节"
        val rangeStr = if (startTimeStr.isNotEmpty() && endTimeStr.isNotEmpty()) {
            "$sectionStr $startTimeStr-$endTimeStr"
        } else {
            sectionStr
        }
        return Triple(startMin, endMin, rangeStr)
    }

    private fun hasRemainingRegularCourse(
        allCourses: List<CourseBean>,
        timeDetails: List<TimeDetailBean>,
        currentWeek: Int,
        currentDay: Int,
        nowMinutes: Int,
        maxWeek: Int,
        isTodayHoliday: Boolean
    ): Boolean {
        if (allCourses.isEmpty()) return false
        val safeMax = maxWeek.coerceAtLeast(currentWeek)
        for (c in allCourses) {
            val endW = c.endWeek.coerceAtMost(safeMax)
            val startW = c.startWeek.coerceAtLeast(currentWeek)
            if (startW > endW) continue
            for (w in startW..endW) {
                val matchesType = when (c.type) {
                    1 -> w % 2 != 0
                    2 -> w % 2 == 0
                    else -> true
                }
                if (!matchesType) continue
                if (w > currentWeek) return true
                if (w == currentWeek) {
                    if (c.day > currentDay) return true
                    if (c.day == currentDay && !isTodayHoliday) {
                        val (_, endMin, _) = resolveCourseTimeBounds(c, timeDetails)
                        if (endMin >= nowMinutes) return true
                    }
                }
            }
        }
        return false
    }

    private fun findNextExamStatus(
        context: Context,
        tableName: String,
        nowMs: Long
    ): HeroCourseStatus.ExamCountdown? {
        val parsedSem = SemesterHelper.parseSemesterFromTableName(tableName)
            ?: SemesterHelper.getCurrentSemester()
        val xnm = parsedSem.first
        val xqmParam = if (parsedSem.second == "12") "2" else "1"
        val cache = DataCacheManager.getInstance(context.applicationContext)
        val exams = cache.getExams(xnm, xqmParam).ifEmpty {
            cache.getExams(xnm, parsedSem.second)
        }
        return nextExam(exams, nowMs)
    }

    internal fun nextExam(exams: List<ExamItem>, nowMs: Long): HeroCourseStatus.ExamCountdown? {
        val upcoming = exams.mapNotNull { exam ->
            val startMs = exam.getExamStartTimeMillis() ?: return@mapNotNull null
            if (nowMs >= exam.getExamEndTimeMillis(startMs)) return@mapNotNull null
            exam to startMs
        }.minByOrNull { it.second } ?: return null

        val (exam, startMs) = upcoming
        val diff = startMs - nowMs
        val countdownText = when {
            diff <= 0L -> "考试进行中"
            diff >= DAY_MS -> "还有 ${(diff + DAY_MS - 1L) / DAY_MS} 天"
            diff >= 3600_000L -> "还有 ${diff / 3600_000L} 小时"
            diff >= 60_000L -> "还有 ${diff / 60_000L} 分钟"
            else -> "即将开考"
        }
        val dateStr = exam.getDateString()
        val dateLabel = if (dateStr.length >= 10) dateStr.substring(5, 10) else dateStr
        val loc = exam.location.ifBlank { exam.building }.trim()
        return HeroCourseStatus.ExamCountdown(
            exam = exam,
            countdownText = countdownText,
            dateLabel = dateLabel,
            timeRange = exam.getTimeRangeString(),
            location = loc,
            seatNumber = exam.seatNumber.trim()
        )
    }

    private fun resolveNextSemesterCountdown(
        db: AppDatabase,
        tables: List<TableBean>,
        nowCal: Calendar
    ): HeroCourseStatus.SemesterCountdown? {
        val sdf = SimpleDateFormat("yyyy-MM-dd", Locale.CHINA)
        val displayFmt = SimpleDateFormat("yyyy年MM月dd日", Locale.CHINA)
        val todayStartMs = Calendar.getInstance(Locale.CHINA).apply {
            timeInMillis = nowCal.timeInMillis
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        data class Candidate(val anchorMs: Long, val usesWeek3: Boolean)

        val candidates = mutableListOf<Candidate>()

        fun addCandidate(semTitle: String, semIdOrXqm: String, startDateStr: String, matchedTable: TableBean?) {
            val baseDate = runCatching { sdf.parse(startDateStr) }.getOrNull() ?: return
            val cal = Calendar.getInstance(Locale.CHINA).apply {
                time = baseDate
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            val isTerm1 = semIdOrXqm.endsWith("-1") ||
                semIdOrXqm == "3" ||
                semIdOrXqm == "1" ||
                ExamHelper.getSemesterType(semTitle) == 1
            var usesWeek3 = false
            if (isTerm1 && matchedTable != null) {
                val courses = db.courseBaseDao.getCourseOfTable(matchedTable.id)
                val hasShortTerm = courses.any { it.startWeek <= 2 && it.endWeek >= 1 }
                if (courses.isNotEmpty() && !hasShortTerm) {
                    cal.add(Calendar.DAY_OF_YEAR, 14)
                    usesWeek3 = true
                }
            }
            val anchorMs = cal.timeInMillis
            if (anchorMs > todayStartMs) {
                candidates.add(Candidate(anchorMs, usesWeek3))
            }
        }

        // 1. 本地已存在的课表
        for (t in tables) {
            if (t.startDate.isBlank()) continue
            val parsed = SemesterHelper.parseSemesterFromTableName(t.tableName)
            addCandidate(t.tableName, parsed?.second.orEmpty(), t.startDate, t)
        }

        // 2. 远端校历配置（即使用户尚未同步下学期课表，也能显示开学倒计时）
        for (item in RemoteConfigManager.getSemesters()) {
            if (item.startDate.isBlank()) continue
            val matchedTable = tables.firstOrNull { t ->
                val tSem = SemesterHelper.parseSemesterFromTableName(t.tableName)
                val parts = item.semesterId.split("-")
                val rXnm = parts.getOrNull(0)
                val rXqm = when (parts.getOrNull(2)) {
                    "1" -> "3"
                    "2" -> "12"
                    else -> null
                }
                (tSem != null && rXnm != null && rXqm != null && tSem.first == rXnm && tSem.second == rXqm) ||
                    (item.semesterTitle.isNotBlank() && t.tableName.contains(item.semesterTitle))
            }
            addCandidate(item.semesterTitle, item.semesterId, item.startDate, matchedTable)
        }

        val earliest = candidates.minByOrNull { it.anchorMs } ?: return null
        val daysUntil = ((earliest.anchorMs - todayStartMs) / DAY_MS).toInt().coerceAtLeast(1)
        val targetDateDisplay = displayFmt.format(earliest.anchorMs)
        return HeroCourseStatus.SemesterCountdown(
            targetDateDisplay = targetDateDisplay,
            daysUntil = daysUntil,
            usesWeek3Anchor = earliest.usesWeek3
        )
    }

    private fun parseTimeToMinutes(timeStr: String): Int? {
        val parts = timeStr.trim().split(":")
        if (parts.size < 2) return null
        val h = parts[0].toIntOrNull() ?: return null
        val m = parts[1].toIntOrNull() ?: return null
        return h * 60 + m
    }
}
