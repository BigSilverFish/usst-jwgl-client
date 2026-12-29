package cn.edu.usst.jwgl.data.model

import java.io.Serializable
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 学生专业/年级学业成绩排名数据模型（兼容官方排名证明 PDF 解析）
 */
data class StudentRankingInfo(
    val major: String = "",
    val grade: String = "",
    val rank: Int = 0,
    val total: Int = 0,
    val percentile: Int = 0
) : Serializable {

    val majorAndGrade: String
        get() {
            val cleanMajor = major.removeSuffix("专业").trim()
            val cleanGrade = if (grade.isNotEmpty()) {
                if (grade.endsWith("级")) grade else "${grade}级"
            } else ""

            return when {
                cleanMajor.isNotEmpty() && cleanGrade.isNotEmpty() -> "$cleanMajor $cleanGrade"
                cleanMajor.isNotEmpty() -> cleanMajor
                cleanGrade.isNotEmpty() -> cleanGrade
                else -> "本科在读学生"
            }
        }
}

enum class RankingDataSource : Serializable {
    OFFICIAL_API,   // 历年成绩排名统计接口 tjlx=1（结果查询）
    TEMP_API,       // 历年成绩排名统计接口 tjlx=2（临时查看）
    PDF_FALLBACK    // 官方排名证明 PDF 解析降级
}

enum class RankingMetric {
    GPA,            // 加权绩点 (JQJD / JQJDPM)
    WEIGHTED_SCORE  // 加权平均分 (JQCJ / PM)
}

enum class MajorChangeType(val chartLabel: String, val badgeText: String) {
    STREAMING("分流", "专业分流后"),
    TRANSFER("转专业", "转专业后")
}

object RankingMajorChangeClassifier {
    private val codeSuffixRegex = Regex("[（(]\\d+[)）]$")
    private val broadCategoryRegex = Regex("类[)）]?$")

    fun normalizeMajor(major: String): String =
        major.trim().replace(codeSuffixRegex, "").removeSuffix("专业").trim()

    fun isBroadCategory(college: String, major: String): Boolean {
        val normMajor = normalizeMajor(major)
        if (normMajor.isEmpty()) return false
        return college.trim() == "基础学院" ||
            normMajor.contains("试验班") ||
            normMajor.contains("实验班") ||
            normMajor.contains("大类") ||
            broadCategoryRegex.containsMatchIn(normMajor)
    }

    /**
     * 对比前后两次快照的专业变化，区分「大类分流」与「转专业」：
     * - 从基础学院/试验班/大类进入具体专业 -> STREAMING（分流）
     * - 其余真实专业变更（具体专业→具体专业，或大类→大类） -> TRANSFER（转专业）
     */
    fun classify(prev: RankingSnapshot?, current: RankingSnapshot): MajorChangeType? {
        if (prev == null) return null
        val prevMajor = normalizeMajor(prev.major)
        val curMajor = normalizeMajor(current.major)
        if (prevMajor.isEmpty() || curMajor.isEmpty() || prevMajor == curMajor) return null

        val prevBroad = isBroadCategory(prev.college, prevMajor)
        val curBroad = isBroadCategory(current.college, curMajor)
        return if (prevBroad && !curBroad) {
            MajorChangeType.STREAMING
        } else {
            MajorChangeType.TRANSFER
        }
    }
}

/**
 * 单次成绩排名统计快照（不包含算术平均分/算术平均绩点）
 */
data class RankingSnapshot(
    val id: String = "",
    val statType: String = "",
    val statTypeName: String = "",
    val yearName: String = "",
    val termName: String = "",
    val statTime: String = "",
    val college: String = "",
    val majorCode: String = "",
    val major: String = "",
    val grade: String = "",
    val className: String = "",
    val majorTotal: Int = 0,
    val classTotal: Int = 0,
    val collegeTotal: Int = 0,
    val weightedGpa: Double? = null,
    val weightedGpaText: String = "",
    val gpaMajorRank: Int = 0,
    val gpaMajorPct: Double? = null,
    val gpaClassRank: Int = 0,
    val gpaCollegeRank: Int = 0,
    val weightedScore: Double? = null,
    val weightedScoreText: String = "",
    val scoreMajorRank: Int = 0,
    val scoreMajorPct: Double? = null,
    val scoreClassRank: Int = 0,
    val scoreCollegeRank: Int = 0
) : Serializable {

    val majorAndGrade: String
        get() {
            val cleanMajor = major.removeSuffix("专业").trim()
            val cleanGrade = if (grade.isNotEmpty()) {
                if (grade.endsWith("级")) grade else "${grade}级"
            } else ""

            return when {
                cleanMajor.isNotEmpty() && cleanGrade.isNotEmpty() -> "$cleanMajor · $cleanGrade"
                cleanMajor.isNotEmpty() -> cleanMajor
                cleanGrade.isNotEmpty() -> cleanGrade
                else -> "本科在读学生"
            }
        }

    /** yyyy-MM-dd */
    val displayDate: String
        get() = statTime.trim().take(10).ifEmpty { "未知日期" }

    /** yyyy-MM-dd HH:mm */
    val displayTime: String
        get() {
            val t = statTime.trim()
            return if (t.length >= 16) t.substring(0, 16) else t.ifEmpty { "未知时间" }
        }

    /** 用于折线图 X 轴的紧凑日期标签，如 26.10 */
    val shortDateLabel: String
        get() {
            val t = statTime.trim()
            if (t.length >= 7 && t[4] == '-') {
                return "${t.substring(2, 4)}.${t.substring(5, 7)}"
            }
            if (yearName.length >= 4 && termName.isNotEmpty()) {
                return "${yearName.takeLast(2)}.$termName"
            }
            return t.take(5).ifEmpty { "--" }
        }

    fun majorRank(metric: RankingMetric): Int = when (metric) {
        RankingMetric.GPA -> gpaMajorRank
        RankingMetric.WEIGHTED_SCORE -> scoreMajorRank
    }

    fun majorPct(metric: RankingMetric): Double? = when (metric) {
        RankingMetric.GPA -> gpaMajorPct ?: computePct(gpaMajorRank, majorTotal)
        RankingMetric.WEIGHTED_SCORE -> scoreMajorPct ?: computePct(scoreMajorRank, majorTotal)
    }

    fun classRank(metric: RankingMetric): Int = when (metric) {
        RankingMetric.GPA -> gpaClassRank
        RankingMetric.WEIGHTED_SCORE -> scoreClassRank
    }

    fun collegeRank(metric: RankingMetric): Int = when (metric) {
        RankingMetric.GPA -> gpaCollegeRank
        RankingMetric.WEIGHTED_SCORE -> scoreCollegeRank
    }

    fun scoreValue(metric: RankingMetric): Double? = when (metric) {
        RankingMetric.GPA -> weightedGpa
        RankingMetric.WEIGHTED_SCORE -> weightedScore
    }

    fun scoreDisplayText(metric: RankingMetric): String = when (metric) {
        RankingMetric.GPA -> weightedGpaText.ifBlank {
            weightedGpa?.let { String.format(Locale.US, "%.2f", it) } ?: "--"
        }
        RankingMetric.WEIGHTED_SCORE -> weightedScoreText.ifBlank {
            weightedScore?.let { String.format(Locale.US, "%.2f", it) } ?: "--"
        }
    }

    companion object {
        private fun computePct(rank: Int, total: Int): Double? {
            if (rank <= 0 || total <= 0) return null
            return (rank.toDouble() / total.toDouble()) * 100.0
        }
    }
}

/**
 * 历年成绩排名汇总对象（snapshots 按统计时间升序排列，末尾为最新记录）
 */
data class RankingHistoryReport(
    val snapshots: List<RankingSnapshot> = emptyList(),
    val source: RankingDataSource = RankingDataSource.OFFICIAL_API,
    val fetchedAt: Long = System.currentTimeMillis()
) : Serializable {

    val latestSnapshot: RankingSnapshot?
        get() = snapshots.lastOrNull()

    val hasWeightedScoreData: Boolean
        get() = snapshots.any { it.scoreMajorRank > 0 || it.weightedScore != null }

    companion object {
        fun fromPdfInfo(
            info: StudentRankingInfo,
            fetchedAt: Long = System.currentTimeMillis()
        ): RankingHistoryReport {
            val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.getDefault())
            val pct = if (info.percentile > 0) {
                info.percentile.toDouble()
            } else if (info.rank > 0 && info.total > 0) {
                (info.rank.toDouble() / info.total.toDouble()) * 100.0
            } else null

            val snapshot = RankingSnapshot(
                id = "pdf_fallback_$fetchedAt",
                statType = "pdf",
                statTypeName = "证明解析",
                statTime = sdf.format(Date(fetchedAt)),
                major = info.major,
                grade = info.grade,
                majorTotal = info.total,
                gpaMajorRank = info.rank,
                gpaMajorPct = pct
            )
            return RankingHistoryReport(
                snapshots = listOf(snapshot),
                source = RankingDataSource.PDF_FALLBACK,
                fetchedAt = fetchedAt
            )
        }
    }
}
