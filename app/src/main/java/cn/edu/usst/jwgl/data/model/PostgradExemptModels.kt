package cn.edu.usst.jwgl.data.model

import com.google.gson.annotations.SerializedName
import java.io.Serializable

data class PostgradCohortRecord(
    @SerializedName("cohort") val cohort: Int = 0,
    @SerializedName("students") val students: Int = 0,
    @SerializedName("exempt") val exempt: Int = 0
) : Serializable {
    val ratePct: Double
        get() = if (students > 0) (exempt.toDouble() / students.toDouble()) * 100.0 else 0.0

    val cohortShortLabel: String
        get() = if (cohort > 0) "${cohort % 100}届" else "--"
}

data class PostgradMajorEntry(
    @SerializedName("college") val college: String = "",
    @SerializedName("name") val name: String = "",
    @SerializedName("records") val records: List<PostgradCohortRecord> = emptyList()
) : Serializable {
    val latestRecord: PostgradCohortRecord?
        get() = records.maxByOrNull { it.cohort }

    val previousRecord: PostgradCohortRecord?
        get() = records.sortedByDescending { it.cohort }.getOrNull(1)

    val latestRatePct: Double
        get() = latestRecord?.ratePct ?: 0.0

    val previousRatePct: Double?
        get() = previousRecord?.ratePct

    val diffPp: Double?
        get() {
            val prev = previousRatePct ?: return null
            return latestRatePct - prev
        }

    val collegeShortName: String
        get() = COLLEGE_SHORT_MAP[college] ?: college

    companion object {
        val COLLEGE_SHORT_MAP: Map<String, String> = mapOf(
            "光电信息与计算机工程学院" to "光电",
            "能源与动力工程学院" to "能动",
            "机械工程学院" to "机械",
            "健康科学与工程学院" to "健康",
            "出版印刷与艺术设计学院" to "版艺",
            "材料与化学学院" to "材化",
            "环境与建筑学院" to "环建",
            "中德国际学院" to "中德",
            "中英国际学院" to "中英",
            "智能科技学院" to "智科",
            "管理学院" to "管理",
            "外语学院" to "外语",
            "理学院" to "理学院"
        )
    }
}

data class PostgradExemptStats(
    @SerializedName("data_version") val dataVersion: Int = 0,
    @SerializedName("latest_cohort") val latestCohort: Int = 0,
    @SerializedName("updated_at") val updatedAt: String = "",
    @SerializedName("note") val note: String = "",
    @SerializedName("school_totals") val schoolTotals: List<PostgradCohortRecord> = emptyList(),
    @SerializedName("majors") val majors: Map<String, PostgradMajorEntry> = emptyMap()
) : Serializable {

    val latestSchoolTotal: PostgradCohortRecord?
        get() = schoolTotals.maxByOrNull { it.cohort }

    val previousSchoolTotal: PostgradCohortRecord?
        get() = schoolTotals.sortedByDescending { it.cohort }.getOrNull(1)

    val latestCohortShortLabel: String
        get() {
            val c = if (latestCohort > 0) latestCohort else (latestSchoolTotal?.cohort ?: 0)
            return if (c > 0) "${c % 100}届" else "历届"
        }

    val previousCohortShortLabel: String
        get() {
            val c = previousSchoolTotal?.cohort ?: 0
            return if (c > 0) "${c % 100}届" else "上届"
        }

    /**
     * 按优先级匹配学生所在专业：
     * 1. 4 位权威专业代码 ZYH_ID 精确匹配；
     * 2. 专业名末尾括号中的 4 位代码提取（如 "计算机科学与技术(1208)"）；
     * 3. 规范化后的 (学院, 专业名) 联合匹配（兼容升级前旧缓存快照）。
     */
    fun findMajor(
        majorCode: String,
        college: String,
        majorName: String
    ): Pair<String, PostgradMajorEntry>? {
        val cleanCode = majorCode.trim()
        if (cleanCode.length == 4 && cleanCode.all { it.isDigit() }) {
            majors[cleanCode]?.let { return cleanCode to it }
        }

        val extractedCode = trailingCodeRegex.find(majorName.trim())?.groupValues?.getOrNull(1)
        if (!extractedCode.isNullOrEmpty()) {
            majors[extractedCode]?.let { return extractedCode to it }
        }

        val normCollege = normalizeCollege(college)
        val normMajor = normalizeMajorName(majorName)
        if (normMajor.isEmpty()) return null

        // 3a. 学院 + 专业名精确匹配
        if (normCollege.isNotEmpty()) {
            majors.entries.firstOrNull { (_, entry) ->
                normalizeCollege(entry.college) == normCollege &&
                    normalizeMajorName(entry.name) == normMajor
            }?.let { return it.key to it.value }
        }

        // 3b. 仅当全校唯一同名专业时才允许按专业名兜底，避免机械/电气等跨学院同名误匹配
        val byName = majors.entries.filter { (_, entry) ->
            normalizeMajorName(entry.name) == normMajor
        }
        return if (byName.size == 1) byName[0].key to byName[0].value else null
    }

    companion object {
        private val trailingCodeRegex = Regex("[（(](\\d{4})[)）]\\s*$")

        fun empty(): PostgradExemptStats = PostgradExemptStats()

        private fun normalizeCollege(raw: String): String {
            val trimmed = raw.trim()
            return if (trimmed == "基础学部") "理学院" else trimmed
        }

        private fun normalizeMajorName(raw: String): String {
            return raw.trim()
                .replace(trailingCodeRegex, "")
                .replace('（', '(')
                .replace('）', ')')
                .removeSuffix("专业")
                .trim()
        }
    }
}
