# 掌上理工 — 实机界面展示与功能导览

> 本页所有教务、课表、成绩、排名、课程门户及选课沙盘截图均采集自应用内置**免登录演示模式**（纯内存模拟数据，不含任何真实个人隐私）；课程直录播截图来自校内测试录播回放，涉及人物面部、教师联系方式及教室/时间叠字的画面均已完成去识别化模糊处理。

返回仓库首页：[README.md](../README.md)

---

## 📱 手机端（深色主题 · Redmi K20 Pro）

| 周课表（含调休停课标识） | 双平台课程门户 | 学业排名与趋势 |
| :---: | :---: | :---: |
| <img src="images/phone_timetable.webp" width="240" alt="手机端周课表" /> | <img src="images/phone_tronclass.webp" width="240" alt="手机端双平台课程门户" /> | <img src="images/phone_ranking.webp" width="240" alt="手机端学业排名统计" /> |
| 13 节新作息、校历调休自动标注 | 一网畅学 + 超星学习通聚合待办与签到卡片 | GPA / 加权分双口径、三级排名与历年曲线 |

| 成绩查询总览 | 培养方案学分节点 | 个人与设置 |
| :---: | :---: | :---: |
| <img src="images/phone_grades.webp" width="240" alt="手机端成绩查询" /> | <img src="images/phone_credits.webp" width="240" alt="手机端学分节点" /> | <img src="images/phone_profile.webp" width="240" alt="手机端个人与设置" /> |
| 累计学分、加权均分与分项占比 | 「已修 + 在修」双段进度条与模块缺口 | 演示模式标识、外观与提醒偏好设置 |

| 选课浏览与预选池 | 模拟预选课表 | 学分缺口分析 |
| :---: | :---: | :---: |
| <img src="images/phone_sandbox.webp" width="240" alt="手机端选课浏览" /> | <img src="images/phone_sandbox_preview.webp" width="240" alt="手机端预选课表" /> | <img src="images/phone_sandbox_gap.webp" width="240" alt="手机端学分缺口分析" /> |
| 预览只读、学分缺口筛选与已选/预选统计 | 叠加教务已选与沙盘预选，直观排查时间冲突 | 「已修 / 在修 / 拟选」三段进度条与直达选课 |

| 考试日程与考场 | 更多功能与官方直通车 |
| :---: | :---: |
| <img src="images/phone_exams.webp" width="240" alt="手机端考试安排" /> | <img src="images/phone_more.webp" width="240" alt="手机端更多功能" /> |
| 倒计时、场次、考场与座位号 | 全校课表、空教室、AI 助手与官方免重登入口 |

---

## 📲 平板端（浅色主题 · Nexus 9 横屏适配）

| 左侧常驻导航 + 宽屏周课表 | 全屏双栏学业排名统计 |
| :---: | :---: |
| <img src="images/tablet_timetable.webp" width="420" alt="平板端周课表" /> | <img src="images/tablet_ranking.webp" width="420" alt="平板端全屏双栏学业排名" /> |
| 平板横屏专属导航栏与宽幅课表网格 | 左栏核心排名卡片，右栏宽屏趋势图与常展开快照 |

| 成绩查询主从双栏 | 培养方案学分节点双栏 |
| :---: | :---: |
| <img src="images/tablet_grades.webp" width="420" alt="平板端成绩双栏" /> | <img src="images/tablet_credits.webp" width="420" alt="平板端学分节点双栏" /> |
| 左栏历年学期筛选，右栏课程成绩明细 | 左栏培养方案模块树，右栏课程修读状态 |

| 课程门户双列待办 | 选课与规划沙盘 |
| :---: | :---: |
| <img src="images/tablet_tronclass.webp" width="420" alt="平板端课程门户" /> | <img src="images/tablet_sandbox.webp" width="420" alt="平板端选课沙盘" /> |
| 顶栏签到卡片与双列待办作业网格 | 宽屏筛选栏与清晰已选/预选状态卡片 |

| 平板预选课表叠加 | 平板学分缺口分析 |
| :---: | :---: |
| <img src="images/tablet_sandbox_preview.webp" width="420" alt="平板端预选课表" /> | <img src="images/tablet_sandbox_gap.webp" width="420" alt="平板端学分缺口分析" /> |
| 宽幅完整显示已选/预选/换班/冲突全部图例 | 宽条三段进度直观展示「已修 / 在修 / 拟选」缺口 |

| 考试日程双列网格 | 个人学籍与设置双栏 |
| :---: | :---: |
| <img src="images/tablet_exams.webp" width="420" alt="平板端考试日程" /> | <img src="images/tablet_profile.webp" width="420" alt="平板端个人与设置" /> |
| 期末考试场次与倒计时双列排布 | 左侧学籍档案卡片，右侧外观与提醒配置 |

---

## 🎬 课程直录播、原生播放器与字幕转写（`:live-media`）

> 通过 `FilteringMediaSource` 实现稳定的「PPT 画面 + 教师声音」合流原生播放，支持全屏沉浸手势、多机位切换、离线字幕对齐跳转与多格式导出。

| 横屏全屏合流主视觉（PPT + 教师声音） | 横屏教室全景 + 悬浮字幕（已脱敏） |
| :---: | :---: |
| <img src="images/live_ppt_merged_landscape.webp" width="420" alt="合流横屏高清课件与悬浮字幕" /> | <img src="images/live_player_landscape_blurred.webp" width="420" alt="教室全景横屏播放与悬浮字幕" /> |
| 高清深色课件与半透明 SRT 悬浮字幕，全屏无系统栏遮挡 | 底部纯黑沉浸边栏与高亮同步字幕（人脸/水印/信息已脱敏） |

| 竖屏合流 + 完整逐字稿 | 竖屏合流（`PPT+教师` 标识） | 多机位 / 音视频合流切换 | 录播与音频导出面板 |
| :---: | :---: | :---: | :---: |
| <img src="images/live_ppt_merged_portrait.webp" width="200" alt="竖屏合流与完整字幕逐字稿" /> | <img src="images/live_ppt_merged_ctrl.webp" width="200" alt="竖屏合流带控制条" /> | <img src="images/live_stream_switcher_blurred.webp" width="200" alt="机位与音视频合流切换弹窗" /> | <img src="images/live_portrait_export_blurred.webp" width="200" alt="录播导出面板" /> |
| 高亮句自动定位与点击跳转 | 一键切换合流/单机位与倍速 | 自动识别教师全景/PPT/白板 | 支持导出 MP4、仅导音频与对齐字幕 |

| 竖屏教室全景 + 专业讲解逐字稿（已脱敏） |
| :---: |
| <img src="images/live_portrait_transcript_blurred.webp" width="320" alt="竖屏教室全景与字幕逐字稿" /> |
| 265 条离线对齐字幕，支持搜索逐字稿、润色、跨应用悬浮窗与导出 |
