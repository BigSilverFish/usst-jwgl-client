package cn.edu.usst.jwgl.ui.wakeup

import cn.edu.usst.jwgl.data.wakeup.TimeDetailBean
import cn.edu.usst.jwgl.util.ExamSession
import java.util.Locale

data class TimeSlotRange(
    val index: Int,
    val startMinutes: Int,
    val endMinutes: Int
)

sealed class SidebarTimeState {
    data object Hidden : SidebarTimeState()
    data class InSlot(val slotIndex: Int) : SidebarTimeState()
    data class InBreak(
        val afterSlotIndex: Int,
        val seamFraction: Float,
        val timeLabel: String
    ) : SidebarTimeState()
}

/**
 * Pure time-to-slot resolver for the timetable sidebar current-time indicator (Mode A).
 * - Inside a class/exam slot: returns [SidebarTimeState.InSlot] to highlight that node capsule.
 * - Between two slots (break/noon/evening): returns [SidebarTimeState.InBreak] for a seam HH:mm pill.
 * - Before the first slot or after the last slot: returns [SidebarTimeState.Hidden].
 */
object SidebarTimeIndicatorResolver {

    fun parseMinutes(hhmm: String): Int? {
        val parts = hhmm.trim().split(":")
        if (parts.size != 2) return null
        val hour = parts[0].trim().toIntOrNull() ?: return null
        val minute = parts[1].trim().toIntOrNull() ?: return null
        if (hour !in 0..23 || minute !in 0..59) return null
        return hour * 60 + minute
    }

    fun formatMinutes(totalMinutes: Int): String {
        val clamped = totalMinutes.coerceIn(0, 23 * 60 + 59)
        val hour = clamped / 60
        val minute = clamped % 60
        return String.format(Locale.US, "%02d:%02d", hour, minute)
    }

    fun buildRegularSlots(times: List<TimeDetailBean>, nodeCount: Int): List<TimeSlotRange> {
        val maxNodes = minOf(nodeCount, times.size)
        val result = ArrayList<TimeSlotRange>(maxNodes.coerceAtLeast(0))
        for (node in 1..maxNodes) {
            val item = times[node - 1]
            val start = parseMinutes(item.startTime) ?: continue
            val end = parseMinutes(item.endTime) ?: continue
            if (end <= start) continue
            result.add(TimeSlotRange(index = node - 1, startMinutes = start, endMinutes = end))
        }
        return result
    }

    fun buildExamSlots(sessions: List<ExamSession>): List<TimeSlotRange> {
        val result = ArrayList<TimeSlotRange>(sessions.size)
        sessions.forEachIndexed { idx, session ->
            val start = parseMinutes(session.startTime) ?: return@forEachIndexed
            val end = parseMinutes(session.endTime) ?: return@forEachIndexed
            if (end <= start) return@forEachIndexed
            result.add(TimeSlotRange(index = idx, startMinutes = start, endMinutes = end))
        }
        return result
    }

    fun resolve(slots: List<TimeSlotRange>, nowMinutes: Int): SidebarTimeState {
        if (slots.isEmpty()) return SidebarTimeState.Hidden
        val sorted = if (slots.size <= 1) slots else slots.sortedBy { it.startMinutes }
        if (nowMinutes < sorted.first().startMinutes || nowMinutes > sorted.last().endMinutes) {
            return SidebarTimeState.Hidden
        }
        for (i in sorted.indices) {
            val slot = sorted[i]
            if (nowMinutes in slot.startMinutes..slot.endMinutes) {
                return SidebarTimeState.InSlot(slot.index)
            }
            if (i < sorted.lastIndex) {
                val next = sorted[i + 1]
                if (nowMinutes > slot.endMinutes && nowMinutes < next.startMinutes) {
                    val gap = (next.startMinutes - slot.endMinutes).coerceAtLeast(1)
                    val fraction = ((nowMinutes - slot.endMinutes).toFloat() / gap).coerceIn(0f, 1f)
                    return SidebarTimeState.InBreak(
                        afterSlotIndex = slot.index,
                        seamFraction = fraction,
                        timeLabel = formatMinutes(nowMinutes)
                    )
                }
            }
        }
        return SidebarTimeState.Hidden
    }

    fun computeBreakCenterYPx(
        afterSlotIndex: Int,
        seamFraction: Float,
        slotHeightPx: Int,
        marTopPx: Int
    ): Int {
        val slotTop = afterSlotIndex * (slotHeightPx + marTopPx) + marTopPx
        val slotBottom = slotTop + slotHeightPx
        return (slotBottom + marTopPx * seamFraction.coerceIn(0f, 1f)).toInt()
    }
}
