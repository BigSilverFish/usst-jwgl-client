package cn.edu.usst.jwgl.ui.sandbox

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import cn.edu.usst.jwgl.R
import cn.edu.usst.jwgl.data.model.EntryStatus
import cn.edu.usst.jwgl.data.sandbox.SandboxRuleEngine
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * 选课详情 - Tab 1：「课程清单」
 * 教务已选课程在上（支持直连退选 / 去换班），预选与预换队列在下（支持拖拽调序 / 取消）。
 */
class SandboxListFragment : Fragment() {

    private var rvList: RecyclerView? = null
    private var llEmpty: LinearLayout? = null

    private lateinit var entryAdapter: SandboxEntryAdapter
    private lateinit var touchHelper: ItemTouchHelper

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View = inflater.inflate(R.layout.fragment_sandbox_list, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        rvList = view.findViewById(R.id.rvSandboxList)
        llEmpty = view.findViewById(R.id.llSandboxListEmpty)

        entryAdapter = SandboxEntryAdapter(
            onStartDrag = { vh -> touchHelper.startDrag(vh) },
            onSwitchPreset = { preset ->
                (parentFragment as? SandboxFragment)?.jumpToSwitchOrSearchInLive(preset.kcdm, preset.kcmc)
            },
            onRevertSwitch = { entry ->
                val host = parentFragment as? SandboxFragment ?: return@SandboxEntryAdapter
                SandboxRuleEngine.revertPresetSwitch(host.activePlan, entry)
                host.onPlanMutated()
                Toast.makeText(requireContext(), "已撤销《${entry.kcmc}》换班", Toast.LENGTH_SHORT).show()
            },
            onRemoveEntry = { entry ->
                val host = parentFragment as? SandboxFragment ?: return@SandboxEntryAdapter
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle("取消预选")
                    .setMessage("确认将《${entry.kcmc}》从预选队列中移出？")
                    .setPositiveButton("移出") { _, _ ->
                        host.activePlan.entries.removeAll { it.id == entry.id }
                        host.onPlanMutated()
                    }
                    .setNegativeButton("保留", null)
                    .show()
            },
            onResetEntryStatus = { entry ->
                val host = parentFragment as? SandboxFragment ?: return@SandboxEntryAdapter
                entry.status = EntryStatus.PENDING
                entry.submitResult = null
                host.onPlanMutated()
                Toast.makeText(requireContext(), "已重置《${entry.kcmc}》为待提交", Toast.LENGTH_SHORT).show()
            },
            onDropSelected = { selectedItem ->
                val host = parentFragment as? SandboxFragment ?: return@SandboxEntryAdapter
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle("确认实时退选")
                    .setMessage(
                        "确定向教务系统退选【${selectedItem.courseName}】(${selectedItem.className.ifBlank { selectedItem.courseId }}) 吗？\n退选后名额将立即释放。"
                    )
                    .setPositiveButton("确定退选") { _, _ ->
                        host.requestDropLiveSelectedCourse(selectedItem)
                    }
                    .setNegativeButton("取消", null)
                    .show()
            },
            onSwitchSelected = { selectedItem ->
                (parentFragment as? SandboxFragment)?.jumpToSwitchOrSearchInLive(
                    selectedItem.courseId,
                    selectedItem.courseName
                )
            }
        )

        rvList?.layoutManager = LinearLayoutManager(requireContext())
        rvList?.adapter = entryAdapter

        touchHelper = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(
            ItemTouchHelper.UP or ItemTouchHelper.DOWN,
            0
        ) {
            override fun isLongPressDragEnabled(): Boolean = false

            override fun getMovementFlags(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder): Int {
                val range = entryAdapter.getActionEntryRange()
                val pos = viewHolder.bindingAdapterPosition
                val canDrag = range != null && pos in range.first..range.second
                return makeMovementFlags(if (canDrag) ItemTouchHelper.UP or ItemTouchHelper.DOWN else 0, 0)
            }

            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder
            ): Boolean {
                return entryAdapter.onItemMove(viewHolder.bindingAdapterPosition, target.bindingAdapterPosition)
            }

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {}

            override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
                super.clearView(recyclerView, viewHolder)
                entryAdapter.commitPriorityOrder()
                (parentFragment as? SandboxFragment)?.onPlanMutated()
            }
        })
        touchHelper.attachToRecyclerView(rvList)

        refreshFromHost()
    }

    fun refreshFromHost() {
        if (!isAdded || view == null) return
        val host = parentFragment as? SandboxFragment ?: return
        entryAdapter.submitData(
            plan = host.activePlan,
            liveSelected = host.effectiveLiveSelectedCourses(),
            canLiveDrop = host.canDropLiveCourseNow()
        )
        if (!entryAdapter.hasVisibleRows()) {
            rvList?.visibility = View.GONE
            llEmpty?.visibility = View.VISIBLE
        } else {
            llEmpty?.visibility = View.GONE
            rvList?.visibility = View.VISIBLE
        }
    }
}
