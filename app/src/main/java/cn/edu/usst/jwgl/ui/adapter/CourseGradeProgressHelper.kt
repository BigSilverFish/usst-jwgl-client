package cn.edu.usst.jwgl.ui.adapter

import cn.edu.usst.jwgl.data.model.CourseGrade

enum class GradeScoreTier {
    GREEN,
    BLUE,
    PURPLE,
    ORANGE,
    RED,
    DEFAULT
}

data class SubScoreDisplayItem(
    val visible: Boolean,
    val showDot: Boolean,
    val labelText: String,
    val scoreText: String,
    val hasScore: Boolean,
    val tier: GradeScoreTier,
    val progressPercent: Float,
    val segmentWeight: Float
)

data class SubScoreSectionModel(
    val visible: Boolean,
    val regular: SubScoreDisplayItem,
    val finalExam: SubScoreDisplayItem
)

data class StackedBarFractions(
    val firstFraction: Float,
    val secondFraction: Float,
    val softenFirst: Boolean
)

object CourseGradeProgressHelper {

    const val REGULAR_SOFT_ALPHA = 0.62f

    fun computeStackedBarFractions(
        firstWeight: Float,
        firstPercent: Float,
        secondWeight: Float,
        secondPercent: Float
    ): StackedBarFractions {
        val w1 = firstWeight.coerceAtLeast(0f)
        val w2 = secondWeight.coerceAtLeast(0f)
        val p1 = firstPercent.coerceIn(0f, 100f) / 100f
        val p2 = secondPercent.coerceIn(0f, 100f) / 100f
        val total = w1 + w2
        if (total <= 0f) {
            return StackedBarFractions(firstFraction = 0f, secondFraction = 0f, softenFirst = false)
        }
        val hasBoth = w1 > 0f && w2 > 0f
        val f1 = if (w1 > 0f) (w1 / total) * p1 else 0f
        val f2 = if (w2 > 0f) (w2 / total) * p2 else 0f
        return StackedBarFractions(
            firstFraction = f1.coerceIn(0f, 1f),
            secondFraction = f2.coerceIn(0f, 1f),
            softenFirst = hasBoth
        )
    }

    fun resolveTier(scoreStr: String): GradeScoreTier {
        val trimmed = scoreStr.trim()
        if (trimmed.isEmpty()) return GradeScoreTier.DEFAULT
        val score = trimmed.toDoubleOrNull()
        return when {
            score != null -> when {
                score < 60.0 -> GradeScoreTier.RED
                score < 70.0 -> GradeScoreTier.ORANGE
                score < 80.0 -> GradeScoreTier.PURPLE
                score < 90.0 -> GradeScoreTier.BLUE
                else -> GradeScoreTier.GREEN
            }
            trimmed.contains("不及格") || trimmed.contains("不合格") -> GradeScoreTier.RED
            trimmed.contains("及格") || trimmed.contains("合格") -> GradeScoreTier.ORANGE
            trimmed.contains("中等") || trimmed == "中" -> GradeScoreTier.PURPLE
            trimmed.contains("良好") || trimmed == "良" -> GradeScoreTier.BLUE
            trimmed.contains("优秀") || trimmed == "优" -> GradeScoreTier.GREEN
            else -> GradeScoreTier.DEFAULT
        }
    }

    fun parseScoreProgress(scoreStr: String): Float {
        val trimmed = scoreStr.trim()
        if (trimmed.isEmpty()) return 0f
        val score = trimmed.toDoubleOrNull()
        if (score != null) {
            return if (score.isFinite()) score.toFloat().coerceIn(0f, 100f) else 0f
        }
        return when {
            trimmed.contains("不及格") || trimmed.contains("不合格") -> 45f
            trimmed.contains("及格") || trimmed.contains("合格") -> 65f
            trimmed.contains("中等") || trimmed == "中" -> 75f
            trimmed.contains("良好") || trimmed == "良" -> 85f
            trimmed.contains("优秀") || trimmed == "优" -> 95f
            else -> 0f
        }
    }

    fun formatScoreText(scoreStr: String): String {
        val trimmed = scoreStr.trim()
        if (trimmed.isEmpty()) return "--"
        return if (trimmed.toDoubleOrNull() != null) "${trimmed}分" else trimmed
    }

    fun parsePositiveRatio(ratioStr: String): Float? {
        val cleaned = cleanRatioText(ratioStr)
        val value = cleaned.toDoubleOrNull() ?: return null
        return if (value.isFinite() && value > 0.0) value.toFloat() else null
    }

    fun formatRatioLabel(prefix: String, ratioStr: String): String {
        val cleaned = cleanRatioText(ratioStr)
        val value = cleaned.toDoubleOrNull()
        return if (value != null && value.isFinite() && value > 0.0) {
            "$prefix ($cleaned%)"
        } else {
            prefix
        }
    }

    fun buildSubScoreSection(grade: CourseGrade): SubScoreSectionModel {
        val hasRegularScore = grade.regularScore.trim().isNotEmpty()
        val hasFinalScore = grade.finalScore.trim().isNotEmpty()

        if (!hasRegularScore && !hasFinalScore) {
            val emptyItem = SubScoreDisplayItem(
                visible = false,
                showDot = false,
                labelText = "",
                scoreText = "--",
                hasScore = false,
                tier = GradeScoreTier.DEFAULT,
                progressPercent = 0f,
                segmentWeight = 0f
            )
            return SubScoreSectionModel(visible = false, regular = emptyItem, finalExam = emptyItem)
        }

        val regRatio = parsePositiveRatio(grade.regularRatio)
        val finRatio = parsePositiveRatio(grade.finalRatio)

        val (regularWeight, finalWeight) = when {
            regRatio != null && finRatio != null -> {
                val share = (regRatio / (regRatio + finRatio)).coerceIn(0.08f, 0.92f)
                share to (1f - share)
            }
            regRatio != null -> 1f to 0f
            finRatio != null -> 0f to 1f
            hasRegularScore && hasFinalScore -> 0.5f to 0.5f
            hasRegularScore -> 1f to 0f
            else -> 0f to 1f
        }

        val overallTier = resolveTier(grade.overallScore)
        val regularTier = if (hasRegularScore) {
            resolveTier(grade.regularScore).takeIf { it != GradeScoreTier.DEFAULT } ?: overallTier
        } else {
            GradeScoreTier.DEFAULT
        }
        val finalTier = if (hasFinalScore) {
            resolveTier(grade.finalScore).takeIf { it != GradeScoreTier.DEFAULT } ?: overallTier
        } else {
            GradeScoreTier.DEFAULT
        }

        val regularItem = SubScoreDisplayItem(
            visible = hasRegularScore || regularWeight > 0f,
            showDot = regularWeight > 0f,
            labelText = formatRatioLabel("平时", grade.regularRatio),
            scoreText = formatScoreText(grade.regularScore),
            hasScore = hasRegularScore,
            tier = regularTier,
            progressPercent = if (hasRegularScore) parseScoreProgress(grade.regularScore) else 0f,
            segmentWeight = regularWeight
        )
        val finalItem = SubScoreDisplayItem(
            visible = hasFinalScore || finalWeight > 0f,
            showDot = finalWeight > 0f,
            labelText = formatRatioLabel("期末", grade.finalRatio),
            scoreText = formatScoreText(grade.finalScore),
            hasScore = hasFinalScore,
            tier = finalTier,
            progressPercent = if (hasFinalScore) parseScoreProgress(grade.finalScore) else 0f,
            segmentWeight = finalWeight
        )

        return SubScoreSectionModel(
            visible = true,
            regular = regularItem,
            finalExam = finalItem
        )
    }

    private fun cleanRatioText(ratioStr: String): String {
        return ratioStr.trim().removeSuffix("%").trim()
    }
}
