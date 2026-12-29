package cn.edu.usst.jwgl.ui.settings

import cn.edu.usst.jwgl.R
import cn.edu.usst.jwgl.util.RollcallAlertMode

object ProfileSettingsListBuilder {

    fun formatFontSizeLabel(itemHeight: Int?): String {
        return when (itemHeight) {
            48 -> "紧凑"
            56 -> "标准"
            64 -> "宽松"
            72 -> "大号"
            else -> "标准"
        }
    }

    fun build(state: ProfileSettingsState): List<SettingsRowModel> {
        val out = ArrayList<SettingsRowModel>(24)

        if (!state.isTabletLandscape) {
            val cleanName = state.studentName.trim().ifEmpty { "学生用户" }
            val avatarInitial = cleanName.firstOrNull { it.isLetter() }?.toString() ?: "理"
            val summaryParts = buildList {
                add("学号 ${state.studentId.ifBlank { "--" }}")
                if (state.college.isNotBlank() && state.college != "--") {
                    add(state.college)
                }
            }
            out += SettingsRowModel.ProfileCardRow(
                avatarInitial = avatarInitial,
                studentName = cleanName,
                roleBadge = state.roleBadge.ifBlank { "本科生 · 在读" },
                summary = summaryParts.joinToString(" · "),
                isArchiveExpanded = state.isArchiveExpanded,
                college = state.college.ifBlank { "未知学院" },
                major = state.major.ifBlank { "未知专业" },
                className = state.className.ifBlank { "--" },
                gradeDisplay = state.gradeDisplay.ifBlank { "--" },
                gender = state.gender.ifBlank { "--" },
                englishLevel = state.englishLevel.ifBlank { "--" }
            )
        }

        // 1. 外观与课表
        val appearanceItems = buildList {
            add(
                SettingsRowModel.ActionRow(
                    id = SettingsItemId.DARK_MODE,
                    title = "深色模式",
                    subtitle = null,
                    valueText = state.darkModeLabel,
                    iconRes = R.drawable.ic_palette,
                    iconTone = IconTone.PRIMARY
                )
            )
            add(
                SettingsRowModel.ActionRow(
                    id = SettingsItemId.FONT_SCALE_POLICY,
                    title = "界面字体缩放",
                    subtitle = "限制系统大字体最大缩放，防止排版错位",
                    valueText = state.fontScaleModeLabel,
                    iconRes = R.drawable.ic_format_size,
                    iconTone = IconTone.PRIMARY
                )
            )
            if (!state.isGuestMode) {
                add(
                    SettingsRowModel.ActionRow(
                        id = SettingsItemId.DEFAULT_START_TAB,
                        title = "开屏默认页面",
                        subtitle = "自定义冷启动进入应用时优先展示的页面",
                        valueText = state.defaultStartTabLabel,
                        iconRes = R.drawable.ic_nav_timetable,
                        iconTone = IconTone.BLUE
                    )
                )
            }
            if (!state.isGuestMode && !state.isTabletLandscape) {
                add(
                    SettingsRowModel.ActionRow(
                        id = SettingsItemId.PHONE_NAV_MODE,
                        title = "导航栏模式",
                        subtitle = when {
                            !state.isBottomBarMode -> "左侧抽屉导航"
                            state.isGradesFoldedIntoMoreEnabled -> "底部四栏导航"
                            else -> "底部五栏导航"
                        },
                        valueText = state.phoneNavModeLabel,
                        iconRes = R.drawable.ic_layers,
                        iconTone = IconTone.BLUE
                    )
                )
            }
            if (!state.isGuestMode && !state.isTabletLandscape && state.isBottomBarMode) {
                add(
                    SettingsRowModel.SwitchRow(
                        id = SettingsItemId.FOLD_GRADES_INTO_MORE,
                        title = "将成绩查询收入更多功能",
                        subtitle = "隐藏底栏成绩入口，改为在「更多功能」中与成绩证明合并",
                        isChecked = state.isGradesFoldedIntoMoreEnabled,
                        iconRes = R.drawable.ic_nav_grades,
                        iconTone = IconTone.BLUE
                    )
                )
            }
            if (!state.isGuestMode && !state.isTabletLandscape && !state.isBottomBarMode) {
                add(
                    SettingsRowModel.SwitchRow(
                        id = SettingsItemId.DOUBLE_TAP_DRAWER,
                        title = "双击课表空白处呼出侧栏",
                        subtitle = "双击课表无课区域快速打开侧边栏",
                        isChecked = state.isDoubleTapDrawerEnabled,
                        iconRes = R.drawable.ic_gesture,
                        iconTone = IconTone.BLUE
                    )
                )
            }
            if (!state.isGuestMode && (state.isTabletLandscape || !state.isBottomBarMode)) {
                add(
                    SettingsRowModel.SwitchRow(
                        id = SettingsItemId.DRAWER_PROFILE_HEADER,
                        title = "侧栏顶部显示个人信息",
                        subtitle = "在侧边栏顶部展示姓名、学号与院系卡片",
                        isChecked = state.isDrawerProfileHeaderEnabled,
                        iconRes = R.drawable.ic_nav_profile,
                        iconTone = IconTone.BLUE
                    )
                )
            }
            add(
                SettingsRowModel.ActionRow(
                    id = SettingsItemId.TIMETABLE_FONT_SIZE,
                    title = "课表格子大小",
                    subtitle = "调节课表行高与字体显示密度",
                    valueText = state.timetableFontSizeLabel,
                    iconRes = R.drawable.ic_format_size,
                    iconTone = IconTone.BLUE
                )
            )
            add(
                SettingsRowModel.SwitchRow(
                    id = SettingsItemId.DAY_PART_DIVIDERS,
                    title = "课表区分时段",
                    subtitle = "显示上午 / 下午 / 晚上分界线",
                    isChecked = state.isDayPartDividersEnabled,
                    iconRes = R.drawable.ic_schedule,
                    iconTone = IconTone.BLUE
                )
            )
        }
        appendGroup(out, "appearance", "外观与课表", appearanceItems)

        // 2. 日程与作业提醒
        val reminderItems = buildList {
            add(
                SettingsRowModel.SwitchRow(
                    id = SettingsItemId.COURSE_REMINDER,
                    title = "课前提醒",
                    subtitle = if (state.isCourseReminderEnabled) null else "已关闭",
                    isChecked = state.isCourseReminderEnabled,
                    paramChipText = if (state.isCourseReminderEnabled) "提前 ${state.courseAdvanceLabel}" else null,
                    iconRes = R.drawable.ic_schedule,
                    iconTone = IconTone.ORANGE
                )
            )
            add(
                SettingsRowModel.SwitchRow(
                    id = SettingsItemId.EXAM_REMINDER,
                    title = "考前提醒",
                    subtitle = if (state.isExamReminderEnabled) null else "已关闭",
                    isChecked = state.isExamReminderEnabled,
                    paramChipText = if (state.isExamReminderEnabled) "提前 ${state.examAdvanceLabel}" else null,
                    iconRes = R.drawable.ic_exam,
                    iconTone = IconTone.ORANGE
                )
            )
            add(
                SettingsRowModel.SwitchRow(
                    id = SettingsItemId.DDL_24H,
                    title = "作业截止预警 (24h)",
                    subtitle = if (state.isDdl24hEnabled) "作业与测验截止前 24 小时首轮提醒" else "已关闭",
                    isChecked = state.isDdl24hEnabled,
                    iconRes = R.drawable.ic_homework,
                    iconTone = IconTone.ORANGE
                )
            )
            add(
                SettingsRowModel.SwitchRow(
                    id = SettingsItemId.DDL_URGENT,
                    title = "作业临期提醒",
                    subtitle = if (state.isDdlUrgentEnabled) null else "已关闭",
                    isChecked = state.isDdlUrgentEnabled,
                    paramChipText = if (state.isDdlUrgentEnabled) "提前 ${state.ddlUrgentHours} 小时" else null,
                    iconRes = R.drawable.ic_homework,
                    iconTone = IconTone.ORANGE
                )
            )
        }
        appendGroup(out, "reminders", "日程与作业提醒", reminderItems)

        // 3. 课堂签到
        val rollcallItems = buildList {
            add(
                SettingsRowModel.SwitchRow(
                    id = SettingsItemId.ROLLCALL_MONITOR,
                    title = "上课签到后台监听",
                    subtitle = if (state.isRollcallMonitorEnabled) {
                        "上课时后台检测签到活动，发现后即时提醒"
                    } else {
                        "已关闭 · 开启后可配置学习通监听与提醒方式"
                    },
                    isChecked = state.isRollcallMonitorEnabled,
                    iconRes = R.drawable.ic_radar,
                    iconTone = IconTone.GREEN
                )
            )
            if (state.isRollcallMonitorEnabled) {
                val (cxBadge, cxTone, cxSubtitle) = when {
                    !state.isChaoXingMonitorEnabled -> Triple(
                        null,
                        StatusTone.NEUTRAL,
                        "按课表锁定当前课程 50~60s 低频探测，防风控"
                    )
                    state.isChaoXingCircuitOpen -> Triple(
                        "风控冷却中",
                        StatusTone.DANGER,
                        "当前处于学习通风控冷却期，已暂缓请求"
                    )
                    !state.isChaoXingLoggedIn -> Triple(
                        "未登录",
                        StatusTone.WARNING,
                        "请先在一网畅学页授权登录超星学习通"
                    )
                    else -> Triple(
                        null,
                        StatusTone.NEUTRAL,
                        "仅锁定当前课程 50~60s 低频探测，发现即提醒"
                    )
                }
                add(
                    SettingsRowModel.SwitchRow(
                        id = SettingsItemId.ROLLCALL_CHAOXING,
                        title = "同步监听学习通签到",
                        subtitle = cxSubtitle,
                        isChecked = state.isChaoXingMonitorEnabled,
                        statusBadgeText = cxBadge,
                        statusBadgeTone = cxTone,
                        iconRes = R.drawable.ic_school,
                        iconTone = IconTone.GREEN
                    )
                )

                val alertValue = if (state.rollcallAlertMode == RollcallAlertMode.BANNER_ONLY) "仅横幅" else "强弹窗"
                val alertSubtitle = when (state.rollcallAlertMode) {
                    RollcallAlertMode.POPUP -> if (state.hasOverlayPermission) {
                        "亮屏居中弹窗 + 锁屏唤醒"
                    } else {
                        "锁屏唤醒提醒（授权悬浮窗后支持桌面居中弹窗）"
                    }
                    RollcallAlertMode.BANNER_ONLY -> "顶部轻量悬浮横幅 + 高优通知"
                }
                add(
                    SettingsRowModel.ActionRow(
                        id = SettingsItemId.ROLLCALL_ALERT_MODE,
                        title = "签到提醒方式",
                        subtitle = alertSubtitle,
                        valueText = alertValue,
                        iconRes = R.drawable.ic_notifications,
                        iconTone = IconTone.GREEN
                    )
                )
            }
        }
        appendGroup(out, "rollcall", "课堂签到", rollcallItems)

        // 4. 提醒保障与诊断
        val diagnosticBadgeText = if (state.missingDiagnosticCount <= 0) {
            "状态正常"
        } else {
            "${state.missingDiagnosticCount} 项待优化"
        }
        val diagnosticBadgeTone = if (state.missingDiagnosticCount <= 0) {
            StatusTone.SUCCESS
        } else {
            StatusTone.WARNING
        }
        val reliabilityItems = listOf(
            SettingsRowModel.SwitchRow(
                id = SettingsItemId.POWERFUL_REMINDER,
                title = "高优先级闹钟模式",
                subtitle = if (state.isPowerfulReminderEnabled) {
                    "系统级闹钟准时触发 · 状态栏显示 ⏰ 图标"
                } else {
                    "标准模式 · 息屏较久时可能出现轻微延迟"
                },
                isChecked = state.isPowerfulReminderEnabled,
                iconRes = R.drawable.ic_bolt,
                iconTone = IconTone.PURPLE
            ),
            SettingsRowModel.ActionRow(
                id = SettingsItemId.NOTIFICATION_DIAGNOSTIC,
                title = "提醒与后台运行自检",
                subtitle = "横幅、锁屏显示、悬浮窗与电池优化白名单",
                badgeText = diagnosticBadgeText,
                badgeTone = diagnosticBadgeTone,
                iconRes = R.drawable.ic_shield,
                iconTone = IconTone.PURPLE
            ),
            SettingsRowModel.ActionRow(
                id = SettingsItemId.ROLLCALL_DIAGNOSTIC_LOG,
                title = "签到诊断日志",
                subtitle = "查看、一键复制或导出畅课签到脱敏日志（Release 包可用）",
                valueText = if (state.rollcallDiagnosticLogCount > 0) "${state.rollcallDiagnosticLogCount} 条" else "暂无",
                iconRes = R.drawable.ic_rollcall_history,
                iconTone = IconTone.PURPLE
            ),
            SettingsRowModel.ActionRow(
                id = SettingsItemId.SELECTION_DIAGNOSTIC_LOG,
                title = "选课诊断日志",
                subtitle = "查看、一键复制或导出实时选课、退选与换班脱敏日志",
                valueText = if (state.selectionDiagnosticLogCount > 0) "${state.selectionDiagnosticLogCount} 条" else "暂无",
                iconRes = R.drawable.ic_rollcall_history,
                iconTone = IconTone.BLUE
            )
        )
        appendGroup(out, "reliability", "提醒保障与诊断", reliabilityItems)

        // 4.5 AI 学习助手
        val aiItems = listOf(
            SettingsRowModel.ActionRow(
                id = SettingsItemId.AI_LLM_CONFIG,
                title = "AI 大模型配置",
                subtitle = if (state.isAiConfigured) {
                    "${state.aiModelLabel} · 课堂讲义与作业解析"
                } else {
                    "登录 ai.usst.edu.cn 同步上理免费模型"
                },
                badgeText = if (state.isAiConfigured) "已就绪" else "去配置",
                badgeTone = if (state.isAiConfigured) StatusTone.SUCCESS else StatusTone.WARNING,
                iconRes = R.drawable.ic_bolt,
                iconTone = IconTone.PRIMARY
            )
        )
        appendGroup(out, "ai_assistant", "AI 学习助手", aiItems)

        // 5. 系统与关于
        val systemItems = listOf(
            SettingsRowModel.ActionRow(
                id = SettingsItemId.CHECK_UPDATE,
                title = "检查更新与同步校历",
                subtitle = state.semesterSummary.ifBlank { "同步最新版本与学期基准周配置" },
                valueText = state.appVersionLabel,
                iconRes = R.drawable.ic_system_update,
                iconTone = IconTone.NEUTRAL
            ),
            SettingsRowModel.ActionRow(
                id = SettingsItemId.GITHUB_REPO,
                title = "开源项目",
                subtitle = "BigSilverFish/usst-jwgl-client",
                valueText = "GitHub",
                iconRes = R.drawable.ic_globe,
                iconTone = IconTone.NEUTRAL,
                isExternalLink = true
            ),
            SettingsRowModel.ActionRow(
                id = SettingsItemId.DISCLAIMER,
                title = "作者声明与隐私说明",
                subtitle = "非官方 · 仅供学习 · 保护隐私",
                iconRes = R.drawable.ic_shield,
                iconTone = IconTone.NEUTRAL
            )
        )
        appendGroup(out, "system", "系统与关于", systemItems)

        if (!state.isTabletLandscape) {
            out += SettingsRowModel.DangerButtonRow(
                id = SettingsItemId.LOGOUT,
                label = if (state.isDemoMode) "退出演示模式并登录" else "退出登录并切换账号"
            )
        }

        return out
    }

    private fun appendGroup(
        out: MutableList<SettingsRowModel>,
        key: String,
        title: String,
        items: List<SettingsRowModel>
    ) {
        if (items.isEmpty()) return
        out += SettingsRowModel.SectionHeaderRow(key = key, title = title)
        val lastIndex = items.lastIndex
        items.forEachIndexed { index, item ->
            val pos = when {
                items.size == 1 -> GroupPosition.SINGLE
                index == 0 -> GroupPosition.TOP
                index == lastIndex -> GroupPosition.BOTTOM
                else -> GroupPosition.MIDDLE
            }
            out += when (item) {
                is SettingsRowModel.ActionRow -> item.copy(position = pos)
                is SettingsRowModel.SwitchRow -> item.copy(position = pos)
                else -> item
            }
        }
    }
}
