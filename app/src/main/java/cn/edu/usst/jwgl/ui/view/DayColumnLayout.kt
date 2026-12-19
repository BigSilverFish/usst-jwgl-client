package cn.edu.usst.jwgl.ui.view

import android.content.Context
import android.view.View
import android.widget.FrameLayout

data class MultiColCardInfo(
    val cardView: View,
    val colIndex: Int,
    val totalCols: Int
)

/**
 * Adaptive single-day timetable column.
 *
 * Single-column cards use MATCH_PARENT width; overlapping multi-column cards
 * register in [multiColCards] and have their width/leftMargin recomputed on
 * every measure pass so portrait/landscape rotation and split-screen resizing
 * always match the actual column width.
 */
class DayColumnLayout(context: Context) : FrameLayout(context) {
    internal val multiColCards = mutableListOf<MultiColCardInfo>()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val availableWidth = MeasureSpec.getSize(widthMeasureSpec)
        if (availableWidth > 0 && multiColCards.isNotEmpty()) {
            val gapPx = (context.resources.displayMetrics.density * 1.5f).toInt().coerceAtLeast(1)
            for (info in multiColCards) {
                val safeTotal = info.totalCols.coerceAtLeast(1)
                val safeCol = info.colIndex.coerceIn(0, safeTotal - 1)
                val startX = safeCol * availableWidth / safeTotal
                val endX = (safeCol + 1) * availableWidth / safeTotal -
                    (if (safeCol < safeTotal - 1) gapPx else 0)
                val targetWidth = (endX - startX).coerceAtLeast(1)
                val lp = info.cardView.layoutParams as? FrameLayout.LayoutParams ?: continue
                lp.width = targetWidth
                lp.leftMargin = startX
            }
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }
}

data class OverlapColumnPlacement<T>(
    val item: T,
    val colIndex: Int,
    val totalCols: Int
)

/**
 * Pure JVM-testable greedy interval-graph coloring for overlapping timetable slots.
 *
 * Connected overlapping items form a cluster sharing the same [totalCols], and
 * non-overlapping items inside the cluster reuse the earliest free [colIndex].
 */
fun <T> computeOverlapColumns(
    items: List<T>,
    startNodeOf: (T) -> Int,
    stepOf: (T) -> Int,
    tieBreakerOf: (T) -> String = { "" }
): List<OverlapColumnPlacement<T>> {
    if (items.isEmpty()) return emptyList()

    val sortedItems = items.sortedWith(
        compareBy<T>(
            { startNodeOf(it) },
            { -stepOf(it).coerceAtLeast(1) },
            { tieBreakerOf(it) }
        )
    )

    val clusters = mutableListOf<MutableList<T>>()
    var currentCluster = mutableListOf<T>()
    var currentClusterEnd = -1

    for (item in sortedItems) {
        val start = startNodeOf(item)
        val end = start + stepOf(item).coerceAtLeast(1) - 1

        if (currentCluster.isEmpty()) {
            currentCluster.add(item)
            currentClusterEnd = end
        } else if (start <= currentClusterEnd) {
            currentCluster.add(item)
            if (end > currentClusterEnd) {
                currentClusterEnd = end
            }
        } else {
            clusters.add(currentCluster)
            currentCluster = mutableListOf(item)
            currentClusterEnd = end
        }
    }
    if (currentCluster.isNotEmpty()) {
        clusters.add(currentCluster)
    }

    val result = mutableListOf<OverlapColumnPlacement<T>>()
    for (cluster in clusters) {
        if (cluster.size == 1) {
            result.add(OverlapColumnPlacement(cluster[0], colIndex = 0, totalCols = 1))
            continue
        }

        val colEndNodes = mutableListOf<Int>()
        val assignments = mutableListOf<Pair<T, Int>>()

        for (item in cluster) {
            val start = startNodeOf(item)
            val end = start + stepOf(item).coerceAtLeast(1) - 1
            var assignedCol = -1
            for (col in colEndNodes.indices) {
                if (colEndNodes[col] < start) {
                    assignedCol = col
                    colEndNodes[col] = end
                    break
                }
            }
            if (assignedCol == -1) {
                assignedCol = colEndNodes.size
                colEndNodes.add(end)
            }
            assignments.add(item to assignedCol)
        }

        val totalCols = colEndNodes.size.coerceAtLeast(1)
        for ((item, colIndex) in assignments) {
            result.add(OverlapColumnPlacement(item, colIndex, totalCols))
        }
    }

    return result
}
